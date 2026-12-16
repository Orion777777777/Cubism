package dev.cubism.mixin.worldgen;

import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.MonsterRoomFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A dungeon whose spawner falls outside its wedge does not generate. The wedge refuses the spawner, so vanilla logged
 * "Failed to fetch mob spawner entity", and the cut dungeon was undone after it, see {@code FeatureTransaction}.
 */
@Mixin(MonsterRoomFeature.class)
public abstract class MonsterRoomFeatureMixin {
	@Inject(method = "place(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true)
	private void cubism$spawnerInWedge(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin, CallbackInfoReturnable<Boolean> cir) {
		SeamLayout layout = SeamLayout.of(level.getLevel());
		if (layout != null && !layout.insideWedge(origin.getX(), origin.getY(), origin.getZ())) {
			cir.setReturnValue(false);
		}
	}
}
