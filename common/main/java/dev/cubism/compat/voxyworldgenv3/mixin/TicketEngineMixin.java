package dev.cubism.compat.voxyworldgenv3.mixin;

import com.ethan.voxyworldgenv3.engine.Target;
import com.ethan.voxyworldgenv3.engine.scan.RingCursor;
import com.ethan.voxyworldgenv3.engine.ticket.TicketEngine;
import com.ethan.voxyworldgenv3.ledger.Ledger;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.compat.voxyworldgenv3.CubeScan;
import dev.cubism.compat.voxyworldgenv3.CubeWalk;
import dev.cubism.cube.SeamLayout;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The ticket engine walks every face of a cube level, nearest first over the surface (see {@link CubeWalk}). Until the
 * order of a cube is sorted it walks its own circle around the player in storage, widened to the whole face rectangle,
 * where the chunks outside the rectangle count as done, so that each one costs one step of the scan budget and no
 * generation.
 */
@Mixin(value = TicketEngine.class, remap = false)
public abstract class TicketEngineMixin {
	/** The target that {@code dispatch} is walking for. {@code nextCandidate} gets only its private Dim and Walk. */
	@Unique
	private @Nullable Target cubism$target;
	@Unique
	private @Nullable ServerLevel cubism$level;

	@WrapOperation(method = "dispatch", at = @At(value = "INVOKE", target = "Lcom/ethan/voxyworldgenv3/engine/Target;level()Lnet/minecraft/server/level/ServerLevel;"))
	private ServerLevel cubism$walkLevel(Target target, Operation<ServerLevel> original) {
		this.cubism$target = target;
		this.cubism$level = original.call(target);
		return this.cubism$level;
	}

	@ModifyExpressionValue(method = "nextCandidate", at = @At(value = "FIELD", target = "Lcom/ethan/voxyworldgenv3/config/ConfigData;radius:I"))
	private int cubism$walkRadius(int radius) {
		return CubeScan.radius(this.cubism$level, radius);
	}

	@WrapOperation(method = "nextCandidate", at = @At(value = "INVOKE", target = "Lcom/ethan/voxyworldgenv3/ledger/Ledger;contains(J)Z"))
	private boolean cubism$skipOutside(Ledger ledger, long chunk, Operation<Boolean> original) {
		return CubeScan.outside(this.cubism$level, ChunkPos.getX(chunk), ChunkPos.getZ(chunk)) || original.call(ledger, chunk);
	}

	/** The cube order of the walk of each target, by its id, as Voxygen keeps its walks. Voxygen walks on the server thread only. */
	@Unique
	private final Map<UUID, CubeWalk> cubism$walks = new HashMap<>();

	@WrapOperation(method = "nextCandidate", at = @At(value = "INVOKE", target = "Lcom/ethan/voxyworldgenv3/engine/scan/RingCursor;next(I)J"))
	private long cubism$walkByCubeDistance(RingCursor cursor, int radius, Operation<Long> original) {
		SeamLayout layout = this.cubism$level == null ? null : SeamLayout.of(this.cubism$level);
		if (layout == null || this.cubism$target == null) {
			return original.call(cursor, radius);
		}
		CubeWalk walk = this.cubism$walks.computeIfAbsent(this.cubism$target.id(), key -> new CubeWalk());
		return walk.follow(layout, cursor.centerX(), cursor.centerZ(), radius) ? walk.next() : original.call(cursor, radius);
	}

	/** Voxygen starts its walk again once it is done and the player moved, so it must see when the cube order is done. */
	@WrapOperation(method = "dispatch", at = @At(value = "INVOKE", target = "Lcom/ethan/voxyworldgenv3/engine/scan/RingCursor;isDone()Z"))
	private boolean cubism$walkDone(RingCursor cursor, Operation<Boolean> original) {
		CubeWalk walk = this.cubism$target == null ? null : this.cubism$walks.get(this.cubism$target.id());
		return walk != null && walk.done() || original.call(cursor);
	}

	/**
	 * Voxygen counts the chunks left in a square around the player in storage, which holds other chunks than the walk:
	 * parts of the faces next to the player's face in storage, and the empty storage between them.
	 */
	@WrapOperation(method = "countRemaining", at = @At(value = "INVOKE", target = "Lcom/ethan/voxyworldgenv3/engine/scan/ScanMath;countMissing(Lcom/ethan/voxyworldgenv3/engine/Target;Lcom/ethan/voxyworldgenv3/ledger/Ledger;I)I"))
	private int cubism$countWalk(Target target, Ledger ledger, int radius, Operation<Integer> original) {
		CubeWalk walk = SeamLayout.of(target.level()) == null ? null : this.cubism$walks.get(target.id());
		return walk != null && walk.ready() ? walk.missing(ledger::contains) : original.call(target, ledger, radius);
	}

	@Inject(method = "forget", at = @At("HEAD"))
	private void cubism$forget(UUID id, CallbackInfo ci) {
		this.cubism$walks.remove(id);
	}

	@ModifyExpressionValue(method = "countRemaining", at = @At(value = "FIELD", target = "Lcom/ethan/voxyworldgenv3/config/ConfigData;radius:I"))
	private int cubism$countRadius(int radius, Target target) {
		return CubeScan.radius(target.level(), radius);
	}
}
