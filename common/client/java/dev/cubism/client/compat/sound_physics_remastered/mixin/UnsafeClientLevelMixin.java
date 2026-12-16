package dev.cubism.client.compat.sound_physics_remastered.mixin;

import com.sonicether.soundphysics.world.UnsafeClientLevel;
import dev.cubism.client.compat.sound_physics_remastered.SoundSeams;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The direct level access of Sound Physics, with its unsafe level access option. See {@link SoundSeams}. */
@Mixin(value = UnsafeClientLevel.class, remap = false)
public abstract class UnsafeClientLevelMixin {
	@Shadow @Final private ClientLevel clientLevel;

	@Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
	private void cubism$ownerState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
		BlockPos owner = this.cubism$owner(pos);
		if (owner != null) {
			cir.setReturnValue(this.clientLevel.getBlockState(owner));
		}
	}

	@Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
	private void cubism$ownerFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
		BlockPos owner = this.cubism$owner(pos);
		if (owner != null) {
			cir.setReturnValue(this.clientLevel.getFluidState(owner));
		}
	}

	@Unique
	private @Nullable BlockPos cubism$owner(BlockPos pos) {
		SeamLayout layout = SeamLayout.of(this.clientLevel);
		BlockPos owner = layout == null ? null : SoundSeams.owner(layout, pos);
		return owner == null || layout.inSpace(pos.getX(), pos.getZ()) && !this.clientLevel.getBlockState(pos).isAir() ? null : owner;
	}
}
