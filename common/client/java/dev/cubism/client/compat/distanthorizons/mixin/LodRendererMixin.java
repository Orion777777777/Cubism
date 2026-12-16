package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.render.renderer.LodRenderer;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftClientWrapper;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import dev.cubism.cube.SeamLayout;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Draws the LOD terrain of each face folded to the camera face, see {@link DhFaces}. */
@Mixin(value = LodRenderer.class, remap = false)
abstract class LodRendererMixin {
	@WrapOperation(method = "renderTerrain(Lcom/seibel/distanthorizons/api/interfaces/render/renderDef/IDhApiTerrainRenderer;Lcom/seibel/distanthorizons/core/render/RenderBufferHandler;Lcom/seibel/distanthorizons/core/render/RenderParam;Lcom/seibel/distanthorizons/api/enums/rendering/EDhApiTerrainRenderPass;)V",
		at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/api/interfaces/render/renderDef/IDhApiTerrainRenderer;render(Lcom/seibel/distanthorizons/api/methods/events/sharedParameterObjects/DhApiRenderParam;Lcom/seibel/distanthorizons/api/enums/rendering/EDhApiTerrainRenderPass;Lcom/seibel/distanthorizons/api/objects/util/IDhApiReadOnlyList;)V"))
	@SuppressWarnings({"rawtypes", "unchecked"})
	private void cubism$drawPerFace(IDhApiTerrainRenderer renderer, DhApiRenderParam param, EDhApiTerrainRenderPass pass, IDhApiReadOnlyList buffers, Operation<Void> original) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null || !(param instanceof RenderParam renderParam)) {
			original.call(renderer, param, pass, buffers);
			return;
		}
		DhFaces.draw(layout, renderParam, buffers, list -> original.call(renderer, param, pass, list));
	}

	/**
	 * DH turns off the clouds of Minecraft so that they do not draw over its LODs, and draws its own, which cannot fold
	 * (see CloudRenderHandlerMixin). On the cube the clouds of Minecraft stay, folded by Cubism.
	 */
	@WrapOperation(method = "renderTerrain(Lcom/seibel/distanthorizons/core/render/RenderParam;Lcom/seibel/distanthorizons/core/wrapperInterfaces/minecraft/IProfilerWrapper;Z)V",
		at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/wrapperInterfaces/minecraft/IMinecraftClientWrapper;disableVanillaClouds()V"))
	private void cubism$keepCloudsOnCube(IMinecraftClientWrapper minecraft, Operation<Void> original) {
		if (SeamClient.layout == null) {
			original.call(minecraft);
		}
	}
}
