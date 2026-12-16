package dev.cubism.mixin.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.worldgen.CubeClimate;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Every biome of a level comes through the two resolvers of its biome source: the one for a whole chunk and the one
 * for single positions, which structures and {@code /locate} use. Both go through the face rules of the cube.
 */
@Mixin(MultiNoiseBiomeSource.class)
public abstract class MultiNoiseBiomeSourceMixin implements CubeClimate.Source {
	@Unique
	private volatile @Nullable CubeClimate cubism$climate;

	@Shadow
	protected abstract Climate.ParameterList<Holder<Biome>> parameters();

	@Override
	public @Nullable CubeClimate cubism$climate() {
		return this.cubism$climate;
	}

	@Override
	public void cubism$setClimate(@Nullable CubeClimate climate) {
		this.cubism$climate = climate;
	}

	@Override
	public Climate.ParameterList<Holder<Biome>> cubism$parameters() {
		return this.parameters();
	}

	@WrapOperation(
		method = "lambda$createResolver$0",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/MultiNoiseBiomeSource;getNoiseBiome(Lnet/minecraft/world/level/biome/Climate$TargetPoint;)Lnet/minecraft/core/Holder;")
	)
	private Holder<Biome> cubism$faceBiome(
		MultiNoiseBiomeSource source, Climate.TargetPoint target, Operation<Holder<Biome>> original,
		@Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int y, @Local(argsOnly = true, ordinal = 2) int z
	) {
		CubeClimate climate = this.cubism$climate;
		return climate == null ? original.call(source, target) : climate.atStorage(x, y, z, target);
	}

	@WrapOperation(
		method = "lambda$createResolverForChunk$0",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/MultiNoiseBiomeSource;getNoiseBiome(Lnet/minecraft/world/level/biome/Climate$TargetPoint;)Lnet/minecraft/core/Holder;")
	)
	private Holder<Biome> cubism$faceBiomeInChunk(
		MultiNoiseBiomeSource source, Climate.TargetPoint target, Operation<Holder<Biome>> original,
		@Local(argsOnly = true, ordinal = 3) int x, @Local(argsOnly = true, ordinal = 4) int y, @Local(argsOnly = true, ordinal = 5) int z
	) {
		CubeClimate climate = this.cubism$climate;
		return climate == null ? original.call(source, target) : climate.atStorage(x, y, z, target);
	}
}
