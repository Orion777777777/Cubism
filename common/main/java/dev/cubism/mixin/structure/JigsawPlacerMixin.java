package dev.cubism.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.CubismMod;
import dev.cubism.cube.SeamLayout;
import dev.cubism.worldgen.structure.WholeRooms;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/**
 * A jigsaw structure is laid out on the flat plane of its face, and the part past an edge is folded onto the next face
 * (see {@link dev.cubism.worldgen.structure.FoldedStarts}). The fold opens a gap above an edge, so a house on both sides of it
 * would show a cut. The placer does not take such a piece and tries another one for the connector. A flat piece, such
 * as a road or a field, bends over the edge without a cut and stays. An underground structure folds about the diagonal
 * at the depth of its first piece (see {@link dev.cubism.worldgen.structure.SeamFold.Fold#atDepth}), and a structure in the
 * Nether cave folds each piece at its own height. Its passages cross the
 * diagonal, and a room must lie wholly on one face (see {@link WholeRooms#refusesChild}). The corner is refused for every
 * piece. Lithostitched has its own copy of the placer, see {@link dev.cubism.compat.lithostitched.mixin.StructurePoolGeneratorMixin}.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
public abstract class JigsawPlacerMixin {
	@Shadow
	@Final
	private ChunkGenerator chunkGenerator;

	@Shadow
	@Final
	private List<? super PoolElementStructurePiece> pieces;

	@WrapOperation(
		method = "tryPlacingChildren",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z")
	)
	private boolean cubism$refuseSplitPiece(
		VoxelShape free, VoxelShape piece, BooleanOp op, Operation<Boolean> original,
		@Local(ordinal = 2) BoundingBox template, @Local(ordinal = 3) BoundingBox placed, @Local(ordinal = 1) StructurePoolElement element
	) {
		SeamLayout layout = SeamLayout.of(this.chunkGenerator);
		if (layout != null && WholeRooms.refusesChild(layout, element, placed, template, ((StructurePiece) this.pieces.getFirst()).getBoundingBox())) {
			return true;
		}
		return original.call(free, piece, op);
	}
}
