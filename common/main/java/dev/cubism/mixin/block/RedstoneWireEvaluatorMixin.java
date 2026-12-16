package dev.cubism.mixin.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SeamContact;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.RedstoneWireEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Dust takes power from the dust it joins across a seam (see RedstoneWireMixin). */
@Mixin(RedstoneWireEvaluator.class)
public abstract class RedstoneWireEvaluatorMixin {
	@WrapOperation(
		method = "getIncomingWireSignal",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$dustAcrossSeam(Level level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.wire(level, pos, original.call(level, pos));
	}
}
