package dev.cubism.mixin.worldgen;

import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.RepeatingPlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.function.Consumer;

/** Patches of flowers and grass read their noise at the cube surface point over the chunk, as coral reefs do. */
@Mixin(NoiseThresholdCountPlacement.class)
public abstract class NoiseThresholdCountPlacementMixin implements RepeatingPlacement {
	/** The noise scale of vanilla. */
	private static final double CUBISM$FACTOR = 200.0;

	@Shadow
	public abstract double noiseLevel();

	@Shadow
	public abstract int belowNoise();

	@Shadow
	public abstract int aboveNoise();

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
		double noise = Biome.BIOME_INFO_NOISE.get(surface[0] / CUBISM$FACTOR, surface[1] / CUBISM$FACTOR, surface[2] / CUBISM$FACTOR);
		return noise < this.noiseLevel() ? this.belowNoise() : this.aboveNoise();
	}
}
