package dev.cubism.client.mixin.sky;

import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.cubism.client.render.FaceLightmaps;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Lightmap.class)
public abstract class LightmapMixin {
	@Shadow @Final private GpuTexture texture;

	/** Each lightmap is copied into the stacked one of the faces, see {@link FaceLightmaps#rendered}. */
	@ModifyArg(
		method = "<init>",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"),
		index = 1
	)
	private int cubism$copySource(int usage) {
		return usage | GpuTexture.USAGE_COPY_SRC;
	}

	@Inject(method = "render", at = @At("TAIL"))
	private void cubism$faces(LightmapRenderState state, CallbackInfo ci) {
		FaceLightmaps.rendered(this.texture);
	}
}
