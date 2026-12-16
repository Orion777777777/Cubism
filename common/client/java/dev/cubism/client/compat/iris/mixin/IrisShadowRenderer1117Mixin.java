package dev.cubism.client.compat.iris.mixin;

import dev.cubism.client.compat.sodium.SeamFaces;
import net.irisshaders.iris.shadows.ShadowRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Iris 1.11 version of {@link IrisShadowRendererMixin}: there is no {@code renderShadowPass} yet, the shadow pass and
 * the end of the shadow scope of the primary manager are both inside {@code renderShadows}.
 */
@Mixin(value = ShadowRenderer.class, remap = false)
public abstract class IrisShadowRenderer1117Mixin {
	@Inject(method = "renderShadows", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/mixinterface/ShadowRenderListAccess;iris$endShadowRenderListScope()V"))
	private void cubism$endFaceShadowScopes(CallbackInfo ci) {
		if (SeamFaces.active()) {
			SeamFaces.endShadowScope();
		}
	}
}
