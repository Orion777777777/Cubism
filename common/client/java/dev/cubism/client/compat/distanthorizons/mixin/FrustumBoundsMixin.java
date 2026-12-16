package dev.cubism.client.compat.distanthorizons.mixin;

import com.seibel.distanthorizons.core.render.renderer.cullingFrustum.DhFrustumBounds;
import dev.cubism.client.SeamClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * DH culls its LODs against the camera frustum in storage, where every face but the camera face lies off to the side.
 * On the cube the faces draw folded, so DH keeps them all and the draw of each face clips to the screen.
 */
@Mixin(value = DhFrustumBounds.class, remap = false)
abstract class FrustumBoundsMixin {
	@Inject(method = "intersects", at = @At("HEAD"), cancellable = true)
	private void cubism$keepFoldedFaces(int minX, int minZ, int width, int detail, CallbackInfoReturnable<Boolean> cir) {
		if (SeamClient.layout != null) {
			cir.setReturnValue(true);
		}
	}
}
