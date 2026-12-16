package dev.cubism.worldgen;

import dev.cubism.cube.SeamLayout;
import dev.cubism.mixin.worldgen.RandomStateAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

/** Added to {@link net.minecraft.world.level.levelgen.RandomState} so that its samplers work in seam storage. */
public interface SeamRandomState {
	void cubism$enableSeams(SeamLayout layout);

	/**
	 * On a flat cube, gives {@code finalDensity}, the terrain density of the generator settings, the flat ground of the
	 * cube, so that heights, spawn and structures find the ground that the flat blocks fill.
	 */
	void cubism$enableFlat(net.minecraft.world.level.levelgen.densityfunction.DensityFunction finalDensity);

	/**
	 * Sets up a random state and biome source for a cube: seams, flat ground, climate shift and climate rules. Set the edge rounding first. The world
	 * and the structure check of the Customize screen both use it, so that they place the same structures.
	 */
	static void setUp(RandomState random, CubeSettings settings, SeamLayout layout, NoiseGeneratorSettings noise, BiomeSource biomes) {
		((SeamRandomState) (Object) random).cubism$enableSeams(layout);
		if (layout.flat() != null) {
			((SeamRandomState) (Object) random).cubism$enableFlat(noise.noiseRouter().finalDensity());
		}
		if (settings.shiftsClimate()) {
			RandomStateAccessor router = (RandomStateAccessor) (Object) random;
			router.cubism$setRouter(CubeDensityFunctions.withClimateShift(router.cubism$getRouter(), settings.temperature(), settings.humidity()));
		}
		if (biomes instanceof CubeClimate.Source source) {
			source.cubism$setClimate(CubeClimate.of(settings, source.cubism$parameters(), layout));
		}
	}
}
