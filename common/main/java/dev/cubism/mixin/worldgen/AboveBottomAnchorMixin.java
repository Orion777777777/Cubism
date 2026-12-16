package dev.cubism.mixin.worldgen;

import dev.cubism.cube.SeamLayout;
import dev.cubism.worldgen.VanillaHeights;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Anchors above the bottom count from the top of the core, so that diamonds and the other deepest ores stay over the core
 * at their vanilla depth, however deep the core is.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.VerticalAnchor$AboveBottom")
public abstract class AboveBottomAnchorMixin {
	@Shadow
	@Final
	private int offset;

	@Inject(method = "resolveY", at = @At("HEAD"), cancellable = true)
	private void cubism$overCore(WorldGenerationContext context, CallbackInfoReturnable<Integer> cir) {
		SeamLayout layout = ((VanillaHeights) context).cubism$layout();
		if (layout != null) {
			cir.setReturnValue(layout.surfaceY - layout.coreDepth + this.offset);
		}
	}
}
