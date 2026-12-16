package dev.cubism.client.compat.iris.mixin;

import com.mojang.renderpearl.backend.opengl.GlProgram;
import dev.cubism.client.compat.iris.IrisFaceUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives a folded face the frame of its own face in the program of the pack, see {@link IrisFaceUniforms}. ExtendedShader
 * exists only in Iris 1.11, so it is named by string: the build compiles against Iris 1.12, and CompatMixinPlugin applies
 * this mixin only under Iris 1.11. ExtendedShader extends GlProgram, which has the program id.
 */
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ExtendedShader", remap = false)
public abstract class IrisExtendedShaderMixin {
	@Inject(method = "iris$setupState", at = @At("RETURN"))
	private void cubism$faceFrame(CallbackInfo ci) {
		IrisFaceUniforms.onSetup(((GlProgram) (Object) this).getProgramId());
	}
}
