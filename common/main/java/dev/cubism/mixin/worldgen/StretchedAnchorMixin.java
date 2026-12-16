package dev.cubism.mixin.worldgen;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.cubism.worldgen.VanillaHeights;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Anchors at a vanilla Y in the crust take that Y on the stretched stone and deepslate of the cube. */
@Mixin(targets = {"net.minecraft.world.level.levelgen.VerticalAnchor$Absolute", "net.minecraft.world.level.levelgen.VerticalAnchor$RelativeToSeaLevel"})
public abstract class StretchedAnchorMixin {
	@ModifyReturnValue(method = "resolveY", at = @At("RETURN"))
	private int cubism$toLayers(int vanillaY, WorldGenerationContext context) {
		return VanillaHeights.toStorage(context, vanillaY);
	}
}
