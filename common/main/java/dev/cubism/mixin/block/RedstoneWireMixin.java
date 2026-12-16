package dev.cubism.mixin.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SeamContact;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Dust connects to dust across a seam. Seen from one face, the dust at the edge of the next face lies on the side of
 * the edge block one step down, so the two lines join as dust joins down a step in vanilla.
 */
@Mixin(RedstoneWireBlock.class)
public abstract class RedstoneWireMixin {
	@WrapOperation(
		method = {
			"getConnectingSide(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Z)Lnet/minecraft/world/level/block/state/properties/RedstoneSide;",
			"shouldConnectTo(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"
		},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/BlockGetter;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private static BlockState cubism$dustAcrossSeam(BlockGetter level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.wire(level, pos, original.call(level, pos));
	}

	/** The dust one step down or up across a seam hears that this dust changed its shape, and joins back. */
	@WrapOperation(
		method = "updateIndirectNeighbourShapes",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelAccessor;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$indirectAcrossSeam(LevelAccessor level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.wire(level, pos, original.call(level, pos));
	}

	/** The dust one step down or up across a seam hears that this dust was placed or removed, and takes its power again. */
	@WrapOperation(
		method = "checkCornerChangeAt",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$cornerAcrossSeam(Level level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.wire(level, pos, original.call(level, pos));
	}
}
