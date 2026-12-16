package dev.cubism.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.seam.SeamContact;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.MushroomBlock;
import net.minecraft.world.level.block.SpreadingSnowyBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Grass, mycelium and small mushrooms spread to a random position near them, then test the blocks above or below it.
 * Bone meal on grass walks the same way to place grass and flowers.
 * Past the wedge the position reads the block of the next face, but above and below there are sideways on that face,
 * so grass spread onto covered dirt and passed over open dirt. The position becomes the one on the next face, where
 * the test and the new block use that face's own up.
 */
@Mixin({SpreadingSnowyBlock.class, MushroomBlock.class, GrassBlock.class})
public abstract class RandomSpreadMixin {
	@ModifyExpressionValue(method = {"randomTick", "performBonemeal"}, require = 1, allow = 2, at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;offset(III)Lnet/minecraft/core/BlockPos;"))
	private BlockPos cubism$spreadAcross(BlockPos target, @Local(argsOnly = true) ServerLevel level) {
		return SeamContact.real(level, target);
	}
}
