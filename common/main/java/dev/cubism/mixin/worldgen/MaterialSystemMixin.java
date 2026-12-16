package dev.cubism.mixin.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.cube.SeamLayout;
import dev.cubism.worldgen.VanillaHeights;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The icebergs of a frozen ocean and the hoodoos of eroded badlands fill the air of a column from a height down to the
 * ground. The space outside the wedge is cleared before the surface is built, so past an edge they filled that air, and
 * the part above the diagonal stood in the sky with no ground under it. They now grow only on ground of their own face,
 * and only inside the wedge.
 *
 * <p>Their height also goes down to nothing toward an edge. Each face grows them up along its own up, so a shape that
 * reached the edge ended in a flat cut there, and a shape cannot bend over the edge: noise read on the cube surface
 * stretched a tall hoodoo into a wall over the edge. With the taper, a shape near an edge slopes down and ends whole on
 * its own face.
 */
@Mixin(MaterialSystem.class)
public abstract class MaterialSystemMixin {
	/** Blocks in from an edge over which the height of an iceberg or a hoodoo goes from nothing to its vanilla value. */
	@Unique
	private static final double TAPER = 16.0;

	@WrapOperation(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/material/MaterialSystem;erodedBadlandsExtension(Lnet/minecraft/world/level/chunk/BlockColumn;IIILnet/minecraft/world/level/LevelHeightAccessor;)V")
	)
	private void cubism$hoodoosOnOwnGround(
		MaterialSystem system, BlockColumn column, int x, int z, int height, LevelHeightAccessor heights, Operation<Void> original,
		@Local(argsOnly = true) WorldGenerationContext context
	) {
		cubism$inWedge(context, column, x, z, height, wedge -> original.call(system, wedge, x, z, height, heights));
	}

	@WrapOperation(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/material/MaterialSystem;frozenOceanExtension(ILnet/minecraft/world/level/biome/Biome;Lnet/minecraft/world/level/chunk/BlockColumn;Lnet/minecraft/core/BlockPos$MutableBlockPos;III)V")
	)
	private void cubism$icebergsOnOwnGround(
		MaterialSystem system, int minSurface, Biome biome, BlockColumn column, BlockPos.MutableBlockPos pos, int x, int z, int height,
		Operation<Void> original, @Local(argsOnly = true) WorldGenerationContext context
	) {
		cubism$inWedge(context, column, x, z, height, wedge -> original.call(system, minSurface, biome, wedge, pos, x, z, height));
	}

	/** The second Math.min of each extension is the height of the shape: over Y 64 for a hoodoo, over the sea for an iceberg. */
	@WrapOperation(method = "erodedBadlandsExtension", at = @At(value = "INVOKE", target = "Ljava/lang/Math;min(DD)D", ordinal = 1))
	private double cubism$taperHoodoo(
		double a, double b, Operation<Double> original,
		@Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int z
	) {
		return original.call(a, b) * cubism$taper(x, z);
	}

	@WrapOperation(method = "frozenOceanExtension", at = @At(value = "INVOKE", target = "Ljava/lang/Math;min(DD)D", ordinal = 1))
	private double cubism$taperIceberg(
		double a, double b, Operation<Double> original,
		@Local(argsOnly = true, ordinal = 1) int x, @Local(argsOnly = true, ordinal = 2) int z
	) {
		return original.call(a, b) * cubism$taper(x, z);
	}

	@Unique
	private static double cubism$taper(int x, int z) {
		SeamLayout layout = SeamLayout.active();
		if (layout == null || !layout.inRegion(x, z)) {
			return 1.0;
		}
		int distance = Math.max(Math.abs(x - layout.offsetX(layout.faceIndexAt(x))), Math.abs(z));
		return Math.clamp((layout.radius - distance) / TAPER, 0.0, 1.0);
	}

	/**
	 * Runs an extension on the column with writes outside the wedge left out, and with the layout active for the taper.
	 * Skips it when the top block of the column, one below {@code height}, is not in the wedge.
	 */
	@Unique
	private static void cubism$inWedge(WorldGenerationContext context, BlockColumn column, int x, int z, int height, Consumer<BlockColumn> extension) {
		SeamLayout layout = ((VanillaHeights) context).cubism$layout();
		if (layout == null) {
			extension.accept(column);
			return;
		}
		if (!layout.insideWedge(x, height - 1, z)) {
			return;
		}
		BlockColumn wedge = new BlockColumn() {
			@Override
			public BlockState getBlock(int y) {
				return column.getBlock(y);
			}

			@Override
			public void setBlock(int y, BlockState state) {
				if (layout.insideWedge(x, y, z)) {
					column.setBlock(y, state);
				}
			}
		};
		SeamLayout.withActive(layout, () -> {
			extension.accept(wedge);
			return null;
		});
	}
}
