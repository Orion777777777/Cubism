package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPassWrapper;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import dev.cubism.client.render.FaceLightmaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Each face of DH's terrain takes the lightmap of its face, so a face in night is dark from a face in day, and the
 * lightmaps of the faces across its edges for the blend, see {@link DhFaces#patchShader}.
 */
@Mixin(value = RenderPassWrapper.class, remap = false)
abstract class RenderPassWrapperMixin {
	@WrapOperation(method = "bindTexture", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V"))
	private void cubism$faceLightmap(RenderPass pass, String name, GpuTextureView view, GpuSampler sampler, Operation<Void> original) {
		if (!"uLightMap".equals(name)) {
			original.call(pass, name, view, sampler);
			return;
		}
		int face = DhFaces.face();
		GpuTextureView own = FaceLightmaps.of(face, view);
		original.call(pass, name, own, sampler);
		GpuTextureView[] others = face >= 0 && FaceLightmaps.ready() ? FaceLightmaps.neighbors(face, own) : new GpuTextureView[] {own, own, own, own};
		for (int side = 0; side < 4; side++) {
			original.call(pass, "cubismLightTex" + (side + 1), others[side], sampler);
		}
	}
}
