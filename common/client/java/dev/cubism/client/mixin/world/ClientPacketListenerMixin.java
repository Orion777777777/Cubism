package dev.cubism.client.mixin.world;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.client.CrossingCarts;
import dev.cubism.client.CubeFlight;
import dev.cubism.client.debug.LoadTraceClient;
import dev.cubism.debug.LoadTrace;
import dev.cubism.seam.SeamCrossing;
import dev.cubism.seam.SeamInteraction;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LinearInterpolationHandler;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A move across a seam is too far to interpolate, so vanilla puts the old position on the new one. The entity then
 * stands still until the next tick, a skip of a frame or two. Here the old position goes through the same face
 * motion, and the entity moves on smoothly in the new region.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
	/** A seam crossing moves the entity less than this far from where the face motion puts it, in blocks. */
	@Unique private static final double MAX_CROSSING_JUMP = 8.0;
	/** The most ticks a crossing cart takes to catch up with the server, so that a slow cart does not trail far behind. */
	@Unique private static final int MAX_CATCH_UP_STEPS = 8;
	/** The carried positions, from the {@code setPos} call to the {@code setOldPosAndRot} call that follows it. */
	@Unique private static CrossingCarts.@Nullable Carried cubism$crossed;
	/** Whether the vehicle of the player just crossed and turned the player with it, until vanilla places the rider. */
	@Unique private static boolean cubism$riderCarried;

	@Inject(method = "handleLogin", at = @At("TAIL"))
	private void cubism$traceLogin(CallbackInfo ci) {
		LoadTrace.event("client: login packet handled");
	}

	/** Vanilla runs the handler again on the main thread. The first run, on the network thread, does not reach the end. */
	@Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
	private void cubism$countChunk(CallbackInfo ci) {
		LoadTraceClient.CHUNK_PACKETS.incrementAndGet();
	}

	@Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER))
	private void cubism$traceMovePlayer(net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		if (LoadTrace.active()) {
			LoadTrace.event("client: player position packet " + packet.change().position() + " passenger=" + net.minecraft.client.Minecraft.getInstance().player.isPassenger());
		}
	}

	@Inject(method = "handleTeleportEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER))
	private void cubism$traceTeleportEntity(net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
		if (LoadTrace.active()) {
			LoadTrace.event("client: teleport entity " + packet.id() + " to " + packet.change().position());
		}
	}

	@WrapOperation(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setPos(Lnet/minecraft/world/phys/Vec3;)V"))
	private static void cubism$carryOldPosition(Entity entity, Vec3 pos, Operation<Void> original) {
		Vec3 before = entity.position();
		Vec3 oldBefore = entity.oldPosition();
		original.call(entity, pos);
		cubism$crossed = cubism$carried(entity, before, oldBefore);
	}

	@WrapOperation(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setOldPosAndRot(Lnet/minecraft/world/phys/Vec3;FF)V"))
	private static void cubism$setCarriedOldPosition(Entity entity, Vec3 oldPos, float yRot, float xRot, Operation<Void> original) {
		if (cubism$crossed == null) {
			original.call(entity, oldPos, yRot, xRot);
		} else {
			cubism$easeFrom(entity, cubism$crossed, yRot, xRot);
		}
		cubism$crossed = null;
	}

	@WrapOperation(method = "handleEntityPositionSync", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;snapTo(Lnet/minecraft/world/phys/Vec3;FF)V"))
	private void cubism$carryOldPositionOnSync(Entity entity, Vec3 pos, float yRot, float xRot, Operation<Void> original) {
		Vec3 before = entity.position();
		Vec3 oldBefore = entity.oldPosition();
		original.call(entity, pos, yRot, xRot);
		CrossingCarts.Carried carried = cubism$carried(entity, before, oldBefore);
		if (carried != null) {
			cubism$easeFrom(entity, carried, yRot, xRot);
		}
	}

	/**
	 * Puts an entity back where it was, carried into the new region, and eases it to where the server put it, as vanilla
	 * eases an ordinary move. A minecart goes from the rail before an edge to the rail across it, a block or two along
	 * the curve, and its client lags behind the server: the snap moved the rider and turned the edge camera at once.
	 */
	@Unique
	private static void cubism$easeFrom(Entity entity, CrossingCarts.Carried carried, float yRot, float xRot) {
		if (entity == Minecraft.getInstance().player || entity.isLocalInstanceAuthoritative()) {
			entity.setOldPosAndRot(carried.old(), yRot, xRot);
			return;
		}
		Vec3 target = entity.position();
		entity.setPos(carried.position());
		entity.setOldPosAndRot(carried.old(), yRot, xRot);
		// The experimental minecart physics eases on through its steps, and the steps the server sends next end where
		// it put the cart. Eased to that place, the cart went back a block on the steps that were left, and the rider bobbed.
		if (entity instanceof AbstractMinecart cart) {
			if (cart.getBehavior() instanceof NewMinecartBehavior) {
				return;
			}
			CrossingCarts.easing(cart, carried.railWay());
			// The client draws a cart about four ticks behind the server, and vanilla eases to the place of the crossing
			// in three: the cart sped up by a third over the edge, coasted on at that speed, then crawled until the next
			// update. It eases there at the speed it had.
			double step = carried.position().distanceTo(carried.old());
			if (step >= 1.0E-3 && cart.getInterpolation() instanceof LinearInterpolationHandler linear) {
				int steps = (int) Math.round(carried.position().distanceTo(target) / step);
				linear.setInterpolationLength(Mth.clamp(steps, LinearInterpolationHandler.DEFAULT_INTERPOLATION_STEPS, MAX_CATCH_UP_STEPS));
				entity.moveOrInterpolateTo(target, entity.getYRot(), entity.getXRot());
				linear.setInterpolationLength(LinearInterpolationHandler.DEFAULT_INTERPOLATION_STEPS);
				return;
			}
		}
		entity.moveOrInterpolateTo(target, entity.getYRot(), entity.getXRot());
	}

	@Inject(method = {"handleTeleportEntity", "handleEntityPositionSync"}, at = @At("TAIL"))
	private void cubism$endRiderCarry(CallbackInfo ci) {
		cubism$riderCarried = false;
	}

	/**
	 * The server turns the look of a rider, but the client ignores the position and look the server sends a player who
	 * rides. The rider then kept the look and the last positions of the old region: the view turned 90 degrees at once
	 * and the camera went through the void between the regions for a tick.
	 */
	@Unique
	private static void cubism$carryRider(Entity vehicle, int from, int to, double pivotY) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && vehicle.hasIndirectPassenger(player)) {
			CubeFlight.carriedAcross(player, from, to, pivotY);
			cubism$riderCarried = true;
		}
	}

	/** Vanilla puts the last position of the rider on the new one, and the camera stood still for a tick. */
	@WrapOperation(method = {"handleTeleportEntity", "handleEntityPositionSync"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;setOldPosAndRot()V"))
	private void cubism$keepCarriedRider(LocalPlayer player, Operation<Void> original) {
		if (!cubism$riderCarried) {
			original.call(player);
		}
		cubism$riderCarried = false;
	}

	/**
	 * Steps of the experimental minecart physics in another region than the steps before them are of a crossing that
	 * the cart drawn here has not reached yet, see {@link CrossingCarts#crossWhenThere}. They go back into the region
	 * of the cart until it gets there.
	 */
	@Inject(method = "handleMinecartAlongTrack", at = @At(value = "INVOKE", target = "Ljava/util/List;addAll(Ljava/util/Collection;)Z", shift = At.Shift.AFTER))
	private void cubism$holdMinecartSteps(ClientboundMoveMinecartPacket packet, CallbackInfo ci, @Local AbstractMinecart cart, @Local NewMinecartBehavior behavior) {
		SeamLayout layout = SeamLayout.of(cart.level());
		int count = packet.lerpSteps().size();
		if (layout == null || count == 0) {
			return;
		}
		List<NewMinecartBehavior.MinecartStep> steps = behavior.lerpSteps;
		int first = steps.size() - count;
		Vec3 last = first > 0 ? steps.get(first - 1).position()
			: !behavior.currentLerpSteps.isEmpty() ? behavior.currentLerpSteps.getLast().position() : cart.position();
		Vec3 next = steps.get(first).position();
		int from = SeamInteraction.regionFace(layout, last.x, last.z);
		int to = SeamInteraction.regionFace(layout, next.x, next.z);
		if (from >= 0 && to >= 0 && from != to) {
			CrossingCarts.holdCrossing(cart, from, to);
		}
		int[] back = CrossingCarts.heldMotionBack(cart, layout);
		if (back != null) {
			for (int i = first; i < steps.size(); i++) {
				steps.set(i, SeamCrossing.turnedStep(back, steps.get(i), cart));
			}
		}
	}

	/**
	 * Where the entity was and its old position, carried into the new region, or null when the move from
	 * {@code before} is no seam crossing.
	 */
	@Unique
	private static CrossingCarts.@Nullable Carried cubism$carried(Entity entity, Vec3 before, Vec3 oldBefore) {
		SeamLayout layout = SeamLayout.of(entity.level());
		int[] m = layout == null ? null : SeamInteraction.regionMotion(layout, before.x, before.z, entity.getX(), entity.getZ());
		// A minecart eases to the positions the server sent over the next ticks, and the teleport does not stop that.
		// The cart then went on to a target in the old region: back to it, or on a line through the void between them.
		if (m != null) {
			entity.getInterpolation().cancel();
			// The client draws a cart of the experimental physics up to three ticks behind the server, before the edge.
			// Moved to the new region at once, it went on along its steps past the diagonal there: it lay flat on the
			// wall of the edge, and the rider sat out of it. It stays and crosses when it gets there.
			if (entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior && !cart.isLocalInstanceAuthoritative()) {
				CrossingCarts.holdCrossing(cart, SeamInteraction.regionFace(layout, before.x, before.z), SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()));
				// Vanilla puts the last position of the rider on its place now, and the camera stood still for a tick.
				cubism$riderCarried = entity.hasIndirectPassenger(Minecraft.getInstance().player);
				return new CrossingCarts.Carried(before, oldBefore, null);
			}
			cubism$carryRider(entity, SeamInteraction.regionFace(layout, before.x, before.z), SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()), before.y + entity.getBbHeight() / 2.0);
		}
		double maxSqr = MAX_CROSSING_JUMP * MAX_CROSSING_JUMP;
		// A new entity has no old position yet: it is at the origin.
		Vec3 turned = m == null ? null : SeamCrossing.turnedFeet(m, entity, before);
		if (turned == null || turned.distanceToSqr(entity.position()) > maxSqr || oldBefore.distanceToSqr(before) > maxSqr) {
			return null;
		}
		return new CrossingCarts.Carried(turned, SeamCrossing.turnedFeet(m, entity, oldBefore), cubism$turnedRail(m, entity, before));
	}

	/**
	 * The way along the rail that a cart of the old physics left, turned into the new region, or null. The cart stands
	 * still for a few ticks after a crossing while the client waits for the server, and without a way it drew flat.
	 */
	@Unique
	private static @Nullable Vec3 cubism$turnedRail(int[] m, Entity entity, Vec3 before) {
		if (!(entity instanceof AbstractMinecart cart) || !(cart.getBehavior() instanceof OldMinecartBehavior)) {
			return null;
		}
		// The way of vanilla, from the front to the back, but by the shape: a point 0.3 blocks along can be past the rail.
		BlockPos pos = BlockPos.containing(before);
		BlockState state = cart.level().getBlockState(pos.below()).is(BlockTags.RAILS) ? cart.level().getBlockState(pos.below()) : cart.level().getBlockState(pos);
		if (!BaseRailBlock.isRail(state)) {
			return null;
		}
		return SeamInteraction.rotate(m, SeamCrossing.railWay(SeamCrossing.railShape(state)));
	}
}
