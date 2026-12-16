package dev.cubism.client.mixin.render;

import dev.cubism.client.render.FaceLightmaps;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla prepares the draws of all entities, block entities and particles of a frame at once, each with the lightmap
 * that it asks for then. They get the lightmaps of all faces, and each reads the one of its face, see
 * {@link FaceLightmaps#tag}.
 */
@Mixin(FeatureRenderDispatcher.class)
public abstract class FeatureRenderDispatcherMixin {
	@Inject(method = "prepareFrame", at = @At("HEAD"))
	private void cubism$stackedLight(SubmitNodeStorage storage, CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
		FaceLightmaps.preparingFeatures(true);
	}

	@Inject(method = "prepareFrame", at = @At("RETURN"))
	private void cubism$cameraLight(SubmitNodeStorage storage, CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
		FaceLightmaps.preparingFeatures(false);
	}
}
