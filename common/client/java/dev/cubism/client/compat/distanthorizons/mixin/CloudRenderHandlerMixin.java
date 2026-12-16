package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.seibel.distanthorizons.core.render.renderer.CloudRenderHandler;
import dev.cubism.client.SeamClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * DH draws its own far clouds in flat layers over storage, which cannot fold over the edges of the cube. On the cube they
 * stay off, and the clouds of Minecraft, which Cubism folds, remain.
 */
@Mixin(value = CloudRenderHandler.class, remap = false)
abstract class CloudRenderHandlerMixin {
	@ModifyExpressionValue(method = "preRender", at = @At(value = "INVOKE", target = "Ljava/lang/Boolean;booleanValue()Z", ordinal = 0))
	private boolean cubism$noCloudsOnCube(boolean enabled) {
		return enabled && SeamClient.layout == null;
	}
}
