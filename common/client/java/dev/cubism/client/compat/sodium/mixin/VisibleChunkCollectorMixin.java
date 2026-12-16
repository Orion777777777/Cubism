package dev.cubism.client.compat.sodium.mixin;

import dev.cubism.client.compat.sodium.SeamFaces;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.FallbackVisibleChunkCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.VisibleChunkCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium draws the sections in a cylinder about the camera, upright in the frame of the manager. For a folded face that
 * frame is turned against the camera face, so its cylinder reaches past the one of the camera face near an edge. The
 * fallback list is the one that Sodium builds while the camera is outside the height of the level, as it is for most
 * folded faces. Both visits also tell Voxy that the section shows, and Voxy hides its level of detail there, so a
 * section cut only from the list would show neither.
 */
@Mixin(value = {VisibleChunkCollector.class, FallbackVisibleChunkCollector.class}, remap = false)
public abstract class VisibleChunkCollectorMixin {
	@Inject(method = "visit(III)V", at = @At("HEAD"), cancellable = true)
	private void cubism$cylinderOfCameraFace(int x, int y, int z, CallbackInfo ci) {
		if (SeamFaces.outsideCameraCylinder(x, y, z)) {
			ci.cancel();
		}
	}
}
