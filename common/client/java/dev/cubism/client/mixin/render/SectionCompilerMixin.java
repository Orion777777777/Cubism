package dev.cubism.client.mixin.render;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.client.SeamClient;
import dev.cubism.client.SectionLightAccess;
import dev.cubism.cube.SeamLayout;
import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A section draws only the blocks inside its wedge. The blocks outside it belong to another face, which draws them
 * itself, and leftover feature blocks there, such as tree tops that grew past the diagonal, would float in its sky.
 */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
	/** The section that this worker compiles. Its buffers are made inside the lambdas of compile, which cannot read it. */
	@Unique private static final ThreadLocal<SectionPos> cubism$compiling = new ThreadLocal<>();

	// NeoForge moves the code of compile into an overload with more renderers. When the old one forwards, both set the same section.
	// The section comes as a local, since a handler with the arguments of one overload is not applied to the other.
	@Inject(method = "compile*", at = @At("HEAD"))
	private void cubism$beginSection(CallbackInfoReturnable<?> cir, @Local(argsOnly = true) SectionPos sectionPos) {
		cubism$compiling.set(SeamClient.layout != null && !SeamClient.SODIUM ? sectionPos : null);
	}

	@Inject(method = "getOrBeginLayer", at = @At("RETURN"))
	private void cubism$tagFaceLight(CallbackInfoReturnable<BufferBuilder> cir) {
		SectionPos section = cubism$compiling.get();
		((SectionLightAccess) cir.getReturnValue()).cubism$setSectionOrigin(section == null ? null : section.origin());
	}

	@WrapOperation(
		method = "compile*",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"
		)
	)
	private BlockState cubism$skipOutsideWedge(RenderSectionRegion region, BlockPos pos, Operation<BlockState> original) {
		SeamLayout layout = SeamClient.layout;
		if (layout != null && !layout.drawsBlock(pos.getX(), pos.getY(), pos.getZ())) {
			return Blocks.AIR.defaultBlockState();
		}
		return original.call(region, pos);
	}
}
