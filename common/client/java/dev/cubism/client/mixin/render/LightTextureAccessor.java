package dev.cubism.client.mixin.render;

import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LightTexture.class)
public interface LightTextureAccessor {
    @Accessor("blockLightRedFlicker")
    float cubism$getBlockLightRedFlicker();
}
