package dev.cubism.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.iris.CubeShaderPatch;
import dev.cubism.client.compat.sodium.FaceLightBlend;
import dev.cubism.client.compat.sodium.SeamFaces;
import dev.cubism.client.render.FaceLightmaps;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class DefaultChunkRendererMixin {
	/** Binds the lightmap of the face in place of the one of the camera, then what the patched terrain shader blends it with. */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V")
	)
	private void cubism$blendLight(
		RenderPass pass, String name, GpuTextureView view, GpuSampler sampler, Operation<Void> original, @Local(argsOnly = true) CameraTransform camera
	) {
		boolean light = "u_LightTex".equals(name);
		GpuTextureView own = light ? FaceLightmaps.of(SeamFaces.currentFace(), view) : view;
		original.call(pass, name, own, sampler);
		// The light group always holds the extra slots, so they must be bound even when a shader pack draws, which does
		// its own light. Then they hold neutral values.
		if (light) {
			FaceLightBlend.bind(pass, own, sampler, camera.x, camera.y, camera.z, !(SeamClient.IRIS && CubeShaderPatch.packInUse()));
		}
	}
}
