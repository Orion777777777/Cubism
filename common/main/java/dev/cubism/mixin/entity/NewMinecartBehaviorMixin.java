package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamCrossing;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The experimental minecart physics goes on past the end of the track in the same tick, and the rest of the movement
 * threw the cart off the edge before the crossing could put it on the rail across. A cart with a rail across the edge
 * ahead waits at the end of the track for the crossing (SeamCrossing.railHandoff). Rail slopes pull along the turned
 * gravity over a rounded edge (SeamCrossing.slopePull).
 */
@Mixin(NewMinecartBehavior.class)
public abstract class NewMinecartBehaviorMixin extends MinecartBehavior {
	protected NewMinecartBehaviorMixin(AbstractMinecart minecart) {
		super(minecart);
	}

	@Inject(method = "calculateSlopeSpeed", require = 1, at = @At("HEAD"), cancellable = true)
	private void cubism$turnedSlope(Vec3 deltaMovement, RailShape shape, CallbackInfoReturnable<Vec3> cir) {
		// The slide speed of vanilla.
		double slideSpeed = Math.max(0.0078125, deltaMovement.horizontalDistance() * 0.02) * (this.minecart.isInWater() ? 0.2 : 1.0);
		Vec3 pull = SeamCrossing.slopePull(this.minecart, shape, slideSpeed);
		if (pull != null) {
			cir.setReturnValue(deltaMovement.add(pull));
		}
	}

	@WrapOperation(method = "moveAlongTrack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;comeOffTrack(Lnet/minecraft/server/level/ServerLevel;)V"))
	private void cubism$waitForRailAcross(AbstractMinecart cart, ServerLevel level, Operation<Void> original) {
		SeamLayout layout = SeamLayout.of(level);
		if (layout != null) {
			Vec3 center = cart.getBoundingBox().getCenter();
			if (SeamCrossing.railHandoff(level, layout, cart, SeamInteraction.regionFace(layout, center.x, center.z)) != null) {
				return;
			}
		}
		original.call(cart, level);
	}
}
