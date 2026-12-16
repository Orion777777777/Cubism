package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.common.render.blaze.postProcessing.BlazeVanillaFadeRenderer;
import com.seibel.distanthorizons.common.render.blaze.wrappers.uniform.BlazeUniformBufferWrapper;
import dev.cubism.client.SeamClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Tells the patched fade shader whether the world is a cube, see {@link dev.cubism.client.compat.distanthorizons.DhFaces#patchShader}. */
@Mixin(value = BlazeVanillaFadeRenderer.class, remap = false)
abstract class BlazeVanillaFadeRendererMixin {
	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/wrappers/uniform/BlazeUniformBufferWrapper;finishAndUpload()V"))
	private void cubism$addCubeFlag(BlazeUniformBufferWrapper wrapper, Operation<Void> original) {
		wrapper.putFloat(SeamClient.layout != null ? 1.0F : 0.0F);
		original.call(wrapper);
	}
}
