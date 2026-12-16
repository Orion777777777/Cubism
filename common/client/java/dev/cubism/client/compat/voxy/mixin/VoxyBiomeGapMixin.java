package dev.cubism.client.compat.voxy.mixin;

import java.util.List;
import me.cortex.voxy.client.core.model.ModelFactory;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Voxy announces a new biome only after it releases the lock that gave the biome its id, so with two threads a higher id
 * can arrive first. The model factory fills the ids between with null, and the colour table that it builds over every
 * biome then crashed the render thread. A cube world sees many biomes at once on six faces, which makes this likely. The
 * table is built again over every biome when the missing one arrives, so the colour for the gap only holds until then.
 */
@Mixin(value = ModelFactory.class, remap = false)
public abstract class VoxyBiomeGapMixin {
	@Inject(method = "captureColourConstant", at = @At("HEAD"), cancellable = true)
	private static void cubism$skipMissingBiome(
		List<BlockTintSource> sources, BlockState state, Biome biome, CallbackInfoReturnable<Integer> cir
	) {
		if (biome == null) {
			cir.setReturnValue(0);
		}
	}
}
