package dev.cubism.client.mixin.render;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.opengl.DirectStateAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The copy from texture to texture of vanilla hands the width and height to OpenGL where it takes the far corners, so a
 * copy away from the corner lands flipped and stretched in the wrong place. Vanilla copies only from corner to corner,
 * which this leaves as it is; the lightmaps of the faces are copied one under the other, see FaceLightmaps#rendered.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder")
public abstract class GlCommandEncoderMixin {
	@WrapOperation(
		method = "copyTextureToTexture",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/DirectStateAccess;blitFrameBuffers(IIIIIIIIIIII)V")
	)
	private void cubism$farCorners(DirectStateAccess access, int source, int dest, int srcX0, int srcY0, int width, int height,
		int dstX0, int dstY0, int dstWidth, int dstHeight, int mask, int filter, Operation<Void> original) {
		original.call(access, source, dest, srcX0, srcY0, srcX0 + width, srcY0 + height, dstX0, dstY0, dstX0 + dstWidth, dstY0 + dstHeight, mask, filter);
	}
}
