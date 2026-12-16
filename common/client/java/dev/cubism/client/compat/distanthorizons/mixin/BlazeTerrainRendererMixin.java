package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.common.render.blaze.BlazeDhTerrainRenderer;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPipelineBuilderWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.uniform.BlazeUniformBufferWrapper;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Adds the region of the face that draws to the shared uniforms of the terrain shader, see {@link DhFaces#patchShader}. */
@Mixin(value = BlazeDhTerrainRenderer.class, remap = false)
abstract class BlazeTerrainRendererMixin {
	@Shadow
	@Final
	private BlazeUniformBufferWrapper vertSharedUniformBufferWrapper;

	/** The lightmaps of the four faces across the edges, for the blend in {@link DhFaces#patchShader}. */
	@WrapOperation(method = "tryInit", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/wrappers/RenderPipelineBuilderWrapper;withSampler(Ljava/lang/String;)Lcom/seibel/distanthorizons/common/render/blaze/wrappers/RenderPipelineBuilderWrapper;"))
	private RenderPipelineBuilderWrapper cubism$neighborLightmaps(RenderPipelineBuilderWrapper builder, String name, Operation<RenderPipelineBuilderWrapper> original) {
		RenderPipelineBuilderWrapper result = original.call(builder, name);
		if ("uLightMap".equals(name)) {
			for (int side = 1; side <= 4; side++) {
				result = original.call(result, "cubismLightTex" + side);
			}
		}
		return result;
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/wrappers/uniform/BlazeUniformBufferWrapper;finishAndUpload()V"))
	private void cubism$addFaceRegion(BlazeUniformBufferWrapper wrapper, Operation<Void> original) {
		if (wrapper == this.vertSharedUniformBufferWrapper) {
			float[] r = DhFaces.region();
			wrapper.putVec4f(r[0], r[1], r[2], r[3]);
			float[] b = DhFaces.blend();
			wrapper.putVec4f(b[0], b[1], b[2], b[3]);
		}
		original.call(wrapper);
	}
}
