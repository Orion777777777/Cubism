package dev.cubism.mixin.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SeamContact;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A comparator measures a container or an item frame across a seam at the position of the face that owns it, from
 * the turned side. The cleared position has no block entity and no frame.
 */
@Mixin(ComparatorBlock.class)
public abstract class ComparatorInputMixin {
	@WrapOperation(
		method = "getInputSignal",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;getAnalogOutputSignal(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I")
	)
	private int cubism$measureAcrossSeam(BlockState state, Level level, BlockPos pos, Direction direction, Operation<Integer> original) {
		BlockPos owner = SeamContact.loadedOwner(level, pos);
		return owner == null ? original.call(state, level, pos, direction)
			: original.call(state, level, owner, SeamContact.turned(level, pos, owner, direction));
	}

	@WrapOperation(
		method = "getInputSignal",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/ComparatorBlock;getItemFrame(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/Direction;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/entity/decoration/ItemFrame;")
	)
	private @Nullable ItemFrame cubism$frameAcrossSeam(ComparatorBlock self, Level level, Direction direction, BlockPos pos, Operation<ItemFrame> original) {
		BlockPos owner = SeamContact.loadedOwner(level, pos);
		return owner == null ? original.call(self, level, direction, pos)
			: original.call(self, level, SeamContact.turned(level, pos, owner, direction), owner);
	}
}
