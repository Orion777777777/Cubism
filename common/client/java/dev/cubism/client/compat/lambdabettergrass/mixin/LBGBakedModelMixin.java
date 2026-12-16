package dev.cubism.client.compat.lambdabettergrass.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.cubism.client.SeamClient;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * LambdaBetterGrass covers the side of a grass block with grass where the same block sits a step down in front of it,
 * so a slope looks whole. Over an edge of the cube the block under a grass block can belong to the next face, turned so
 * that its top faces out, in the plane of the side above it. That side then gets grass too, so the grass runs on around
 * the edge.
 */
@Mixin(targets = "dev.lambdaurora.lambdabettergrass.model.LBGBakedModel", remap = false)
public abstract class LBGBakedModelMixin {
	@ModifyReturnValue(method = "canFullyConnect", at = @At("RETURN"))
	private boolean cubism$connectOverEdge(boolean connects, BlockAndTintGetter level, BlockState state, BlockPos pos, Direction side) {
		SeamLayout layout = SeamClient.layout;
		int x = pos.getX(), y = pos.getY(), z = pos.getZ();
		if (connects || layout == null || !layout.insideWedge(x, y, z) || layout.insideWedge(x, y - 1, z)) {
			return connects;
		}
		// The next face is the one across the edge that the block is nearer to; at a corner, it is not one face.
		int lx = x - layout.offsetX(layout.faceIndexAt(x));
		if (Math.abs(lx) == Math.abs(z)) {
			return false;
		}
		Direction out = Math.abs(lx) > Math.abs(z) ? (lx > 0 ? Direction.EAST : Direction.WEST) : (z > 0 ? Direction.SOUTH : Direction.NORTH);
		return side == out && level.getBlockState(pos.below()) == state;
	}
}
