package dev.cubism.worldgen;

import dev.cubism.cube.SeamLayout;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/** The terrain density of a flat cube: the depth under the cube surface, so the ground is solid up to the surface. */
public record FlatDensitySampler(SeamLayout layout) implements DensitySampler {
	@Override
	public float sampleValue(SamplerContext context, int x, int y, int z) {
		return this.layout.inRegion(x, z) ? (float) this.layout.depthAt(x, y, z) : -1.0F;
	}

	@Override
	public void sampleVolume(SamplerContext context, DensityBuffer buffer, DensityVolume volume) {
		DensitySampler.sampleVolumeNaive(context, buffer, volume, this);
	}
}
