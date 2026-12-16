package dev.cubism.mixin.structure;

import dev.cubism.worldgen.structure.LegLanding;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructurePiece.class)
public abstract class StructurePieceMixin {
	@Shadow
	protected BoundingBox boundingBox;

	@Shadow
	protected abstract BlockPos.MutableBlockPos getWorldPos(int x, int y, int z);

	@Inject(method = "fillColumnDown", at = @At("HEAD"), cancellable = true)
	private void cubism$landPastEdge(WorldGenLevel level, BlockState state, int x, int y, int z, BoundingBox box, CallbackInfo ci) {
		if (LegLanding.place(level, state, this.getWorldPos(x, y, z), box, this.boundingBox)) {
			ci.cancel();
		}
	}
}
