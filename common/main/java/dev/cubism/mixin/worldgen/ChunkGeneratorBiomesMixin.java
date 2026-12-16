package dev.cubism.mixin.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorBiomesMixin {
	/**
	 * A chunk samples its biomes from its {@link SeamLayout#generationFloor}, and the cleared part under it takes the
	 * biomes of the lowest sampled row. Past the flat square of a face, every height of a column reads the climate at
	 * another surface point, and the climate under the floor was most of the biome work of the wide face regions.
	 */
	@WrapOperation(
		method = "doCreateBiomes",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/BiomeSource;createResolverForChunk(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/BiomeResolver;")
	)
	private BiomeResolver cubism$biomesFromGenerationFloor(
		BiomeSource source, Climate.Sampler sampler, int minQuartX, int minQuartY, int minQuartZ, int sizeX, int sizeY, int sizeZ,
		Operation<BiomeResolver> original, @Local(argsOnly = true) ChunkAccess chunk
	) {
		SeamLayout layout = SeamLayout.of((ChunkGenerator) (Object) this);
		int floor = layout == null ? Integer.MIN_VALUE : layout.generationFloor(chunk.getPos());
		if (floor == Integer.MIN_VALUE || QuartPos.fromBlock(floor) <= minQuartY) {
			return original.call(source, sampler, minQuartX, minQuartY, minQuartZ, sizeX, sizeY, sizeZ);
		}
		int top = minQuartY + sizeY;
		int from = Math.min(QuartPos.fromBlock(floor), top - 1);
		BiomeResolver resolver = original.call(source, sampler, minQuartX, from, minQuartZ, sizeX, top - from, sizeZ);
		return (x, y, z) -> resolver.getNoiseBiome(x, Math.max(y, from), z);
	}
}
