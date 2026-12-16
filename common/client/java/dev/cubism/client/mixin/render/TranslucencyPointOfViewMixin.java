package dev.cubism.client.mixin.render;

import dev.cubism.client.render.SeamRenderer;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** The compile and resort tasks record the side the camera sorted from. See {@link SeamRenderer#sortCamera}. */
@Mixin(TranslucencyPointOfView.class)
public class TranslucencyPointOfViewMixin {
	@ModifyVariable(method = "of", at = @At("HEAD"), argsOnly = true)
	private static Vec3 cubism$sortInFace(Vec3 cameraPos, Vec3 unused, long sectionNode) {
		return SeamRenderer.sortCamera(cameraPos, sectionNode);
	}
}
