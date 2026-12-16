package dev.cubism.mixin.block;

import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamContact;
import dev.cubism.seam.SeamCrossing;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A powered rail takes power along a line of up to 8 rails. A rail across an edge cannot turn 90 degrees and read as
 * air, so the line stopped at the edge. Past the wedge, the line goes on at the owner of the cell vanilla looks at,
 * when a powered rail there points at the edge, in the direction away from the edge.
 */
@Mixin(PoweredRailBlock.class)
public abstract class PoweredRailMixin {
	@Shadow
	protected abstract boolean findPoweredRailSignal(Level level, BlockPos pos, BlockState state, boolean forward, int searchDepth);

	@Inject(method = "isSameRailWithPower", at = @At("HEAD"), cancellable = true)
	private void cubism$lineAcrossEdge(Level level, BlockPos pos, boolean forward, int searchDepth, RailShape dir, CallbackInfoReturnable<Boolean> cir) {
		BlockPos owner = level instanceof ServerLevel ? SeamContact.loadedOwner(level, pos) : null;
		if (owner == null) {
			return;
		}
		SeamLayout layout = SeamLayout.of(level);
		cir.setReturnValue(false);
		BlockState state = level.getBlockState(owner);
		if (!state.is((PoweredRailBlock) (Object) this) || !state.getValue(PoweredRailBlock.POWERED) || !SeamCrossing.railShapeEnds(state, SeamCrossing.towardEdge(layout, pos, owner))) {
			return;
		}
		Vec3 away = SeamCrossing.awayFromEdge(layout, layout.faceIndexAt(pos.getX()), layout.faceIndexAt(owner.getX()));
		// Vanilla searches forward toward +Z on a north-south rail and toward -X on an east-west rail.
		boolean forwardAway = Math.abs(away.z) > 0.5 ? away.z > 0.0 : away.x < 0.0;
		cir.setReturnValue(level.hasNeighborSignal(owner) || this.findPoweredRailSignal(level, owner, state, forwardAway, searchDepth + 1));
	}
}
