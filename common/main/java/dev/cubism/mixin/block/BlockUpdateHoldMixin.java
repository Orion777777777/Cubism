package dev.cubism.mixin.block;

import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A block next to a seam can stand on a block of the next face: a rail on the edge row of a face stands on the edge
 * block of its neighbor. While that chunk is not loaded, the support reads as air, and any update popped the rail.
 * As vanilla does not update blocks next to a chunk that is not loaded, the update waits until it is loaded.
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockUpdateHoldMixin {
	@Inject(method = "handleNeighborChanged", at = @At("HEAD"), cancellable = true)
	private void cubism$holdNeighborChange(Level level, BlockPos pos, Block block, @Nullable Orientation orientation, boolean movedByPiston, CallbackInfo ci) {
		if (cubism$ownerMissing(level, pos)) {
			ci.cancel();
		}
	}

	@Inject(method = "updateShape", at = @At("HEAD"), cancellable = true)
	private void cubism$holdShapeUpdate(
		LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction direction, BlockPos neighbourPos, BlockState neighbourState, RandomSource random,
		CallbackInfoReturnable<BlockState> cir
	) {
		if (cubism$ownerMissing(level, pos)) {
			cir.setReturnValue((BlockState) (Object) this);
		}
	}

	@Unique
	private static boolean cubism$ownerMissing(LevelReader level, BlockPos pos) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return false;
		}
		SeamLayout layout = SeamLayout.of(serverLevel);
		return layout != null && SeamInteraction.ownerMissing(serverLevel, layout, new AABB(pos).inflate(1.0));
	}
}
