package dev.cubism.client.mixin.render;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.cubism.client.render.FaceLightmaps;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
	/** A block entity takes the lightmap of its face, see {@link FaceLightmaps#tag}. */
	// NeoForge moves the code into an overload with a frustum. Both overloads tag the light when the old one forwards, which gives the same bits.
	@ModifyReturnValue(method = "tryExtractRenderState*", at = @At("RETURN"))
	private <S extends BlockEntityRenderState> S cubism$faceLight(S state) {
		if (state != null) {
			state.lightCoords = FaceLightmaps.tag(state.lightCoords, state.blockPos.getX() + 0.5, state.blockPos.getY() + 0.5, state.blockPos.getZ() + 0.5);
		}
		return state;
	}
}
