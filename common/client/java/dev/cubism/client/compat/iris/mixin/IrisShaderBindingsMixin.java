package dev.cubism.client.compat.iris.mixin;

import dev.cubism.client.compat.iris.IrisFaceUniforms;
import net.irisshaders.iris.opengl.GlShaderBindings;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives a folded face the frame of its own face in the program of the pack, see {@link IrisFaceUniforms}. The frame
 * values reach the program here as loose uniforms.
 */
@Mixin(value = GlShaderBindings.class, remap = false)
public abstract class IrisShaderBindingsMixin {
	@Shadow
	@Final
	public int program;

	@Inject(method = "bind", at = @At("RETURN"))
	private void cubism$faceFrame(CallbackInfo ci) {
		IrisFaceUniforms.onSetup(this.program);
	}
}
