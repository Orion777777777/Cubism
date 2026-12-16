package dev.cubism.client.mixin.render;

import dev.cubism.client.render.SeamRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlobalSettingsUniform.class)
public class GlobalSettingsUniformMixin {
	@Inject(method = "update", at = @At("HEAD"))
	private void cubism$keep(int width, int height, double glintAlpha, long gameTime, float partialTicks, int menuBlurRadius, Vec3 cameraPos, boolean useRgss, CallbackInfo ci) {
		SeamRenderer.keepGlobals(width, height, glintAlpha, gameTime, partialTicks, menuBlurRadius, useRgss);
	}
}
