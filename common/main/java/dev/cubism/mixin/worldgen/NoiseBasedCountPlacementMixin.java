package dev.cubism.mixin.worldgen;

import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.RepeatingPlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.function.Consumer;

/**
 * Coral reefs and other noise-based counts read their noise at the cube surface point over the chunk. Vanilla reads it at
 * the storage x and z, which jump at each edge, so a reef zone on one face ended at the edge.
 */
@Mixin(NoiseBasedCountPlacement.class)
public abstract class NoiseBasedCountPlacementMixin implements RepeatingPlacement {
	@Shadow
	public abstract int noiseToCountRatio();

	@Shadow
	public abstract double noiseFactor();

	@Shadow
	public abstract double noiseOffset();

	@Override
	public void modify(PlacementContext context, RandomSource random, BlockPos origin, Consumer<BlockPos> output) {
		SeamLayout layout = SeamLayout.of(context.generator());
		int count = layout == null || !layout.inRegion(origin.getX(), origin.getZ()) ? this.count(random, origin) : this.cubism$count(layout, origin);
		for (int i = 0; i < count; i++) {
			output.accept(origin);
		}
	}

	private int cubism$count(SeamLayout layout, BlockPos origin) {
		double[] surface = new double[3];
		layout.surfacePoint(origin.getX(), origin.getZ(), surface);
		double factor = this.noiseFactor();
		double noise = Biome.BIOME_INFO_NOISE.get(surface[0] / factor, surface[1] / factor, surface[2] / factor);
		return (int) Math.ceil((noise + this.noiseOffset()) * this.noiseToCountRatio());
	}
}
