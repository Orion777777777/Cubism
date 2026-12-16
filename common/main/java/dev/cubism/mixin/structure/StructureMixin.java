package dev.cubism.mixin.structure;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.cubism.CubismMod;
import dev.cubism.cube.SeamLayout;
import dev.cubism.debug.StructureAudit;
import dev.cubism.worldgen.structure.StructureMargins;
import dev.cubism.worldgen.structure.WholeRooms;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * A face region is wider than its wedge. A structure that starts in the region outside the wedge finds no ground
 * there and would generate in space that belongs to no face, so it does not generate.
 */
@Mixin(Structure.class)
public abstract class StructureMixin {
	@Unique
	private static final int FORTRESS_TRIES = 16;
	/** The longest move of a structure that starts past the square of its face, in blocks. */
	@Unique
	private static final int MAX_SHIFT = 16;

	/**
	 * The start moved by the shortest step that puts all of it inside the square of its face, with its height measured
	 * again at the new place. Null when it is too wide for that or the step is longer than {@link #MAX_SHIFT}.
	 */
	@Unique
	private static @Nullable StructureStart cubism$shiftOntoFace(
		SeamLayout layout, int offset, Structure structure, StructureStart start, ChunkGenerator generator, LevelHeightAccessor heights, RandomState randomState
	) {
		// The box of the start has a margin for the terrain around it, so the box of the pieces is measured.
		BoundingBox box = BoundingBox.encapsulatingBoxes(start.getPieces().stream().map(StructurePiece::getBoundingBox).toList()).orElseThrow();
		int dx = cubism$stepInside(box.minX() - offset, box.maxX() - offset, layout.radius);
		int dz = cubism$stepInside(box.minZ(), box.maxZ(), layout.radius);
		if (Math.abs(dx) > MAX_SHIFT || Math.abs(dz) > MAX_SHIFT) {
			return null;
		}
		int dy = 0;
		Optional<Heightmap.Types> heightmap = structure instanceof JigsawStructureAccessor jigsaw ? jigsaw.cubism$projectStartToHeightmap() : Optional.empty();
		if (heightmap.isPresent()) {
			// The start piece stood on the ground at its own center, as JigsawPlacement measures it.
			BoundingBox first = start.getPieces().getFirst().getBoundingBox();
			int x = (first.minX() + first.maxX()) / 2;
			int z = (first.minZ() + first.maxZ()) / 2;
			dy = generator.getFirstFreeHeight(x + dx, z + dz, heightmap.get(), heights, randomState)
				- generator.getFirstFreeHeight(x, z, heightmap.get(), heights, randomState);
		}
		int moveY = dy;
		List<StructurePiece> pieces = start.getPieces();
		pieces.forEach(piece -> piece.move(dx, moveY, dz));
		return new StructureStart(structure, start.getChunkPos(), start.getReferences(), new PiecesContainer(pieces));
	}

	/**
	 * The move along one axis that puts {@code min} to {@code max} inside the square, off its edge rows, or
	 * {@link Integer#MAX_VALUE} when the span is too wide for that.
	 */
	@Unique
	private static int cubism$stepInside(int min, int max, int r) {
		int inner = r - 1;
		if (max - min > 2 * inner) {
			return Integer.MAX_VALUE;
		}
		return max > inner ? inner - max : min < -inner ? -inner - min : 0;
	}

	@ModifyReturnValue(method = "findValidGenerationPoint", at = @At("RETURN"))
	private Optional<Structure.GenerationStub> cubism$startInsideWedge(Optional<Structure.GenerationStub> stub, Structure.GenerationContext context) {
		SeamLayout layout = SeamLayout.of(context.chunkGenerator());
		if (stub.isEmpty() || layout == null) {
			return stub;
		}
		BlockPos start = stub.get().position();
		// A mineshaft and a stronghold are moved into their wedge when they are generated (see StructureMargins.settle).
		// A stronghold names Y 0 as its position, which is under the center of a cube smaller than Tiny.
		StructureType<?> type = ((Structure) (Object) this).type();
		if (type == StructureType.MINESHAFT || type == StructureType.STRONGHOLD) {
			return stub;
		}
		return layout.insideWedge(start.getX(), start.getY(), start.getZ()) ? stub : Optional.empty();
	}

	/**
	 * The start chunk is squeezed inward by a margin (see {@link StructureMargins}), and this is the last check: a
	 * structure that does not fit its face and wedge tries again up to {@link StructureMargins#MAX_INWARD} chunks further
	 * inward, and does not generate when no try fits. An ancient city whose center is not whole in its wedge does not
	 * generate. A mineshaft is lifted into its wedge.
	 */
	@WrapMethod(method = "generate")
	private StructureStart cubism$startFits(
		Holder<Structure> selected, ResourceKey<Level> dimension, RegistryAccess registryAccess, ChunkGenerator chunkGenerator,
		BiomeSource biomeSource, Climate.Sampler climateSampler, RandomState randomState, StructureTemplateManager templates, long seed,
		ChunkPos chunk, int references, LevelHeightAccessor heightAccessor, Predicate<Holder<Biome>> validBiome, Operation<StructureStart> original
	) {
		SeamLayout layout = SeamLayout.of(chunkGenerator);
		if (layout != null && layout.nether && selected.is(BuiltinStructures.BASTION_REMNANT)) {
			// The bastions of a finite Nether are guaranteed, and the faces of some seeds are all basalt deltas.
			validBiome = biome -> true;
		}
		StructureStart start = original.call(
			selected, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler, randomState, templates, seed, chunk, references, heightAccessor, validBiome);
		if (!start.isValid() || layout == null) {
			return start;
		}
		boolean jigsaw = !layout.nether && selected.value().type() == StructureType.JIGSAW && !selected.is(BuiltinStructures.ANCIENT_CITY);
		if (jigsaw) {
			// Jigsaw placement has no margin, so a start can lie past the square of its face. Only starts in the square
			// fold onto the next face (see FoldedStarts), so such a structure showed as the slice that lies in its own
			// wedge. A small structure moves inward just far enough to stand whole on its face. A larger one generates
			// again from a chunk inward, as far as the square. Both stay in the chunk of their placement.
			int offset = layout.offsetX(layout.faceIndexAt(chunk.getMiddleBlockX()));
			int cornerX = chunk.getMinBlockX() - offset;
			int cornerZ = chunk.getMinBlockZ();
			int dx = cornerX >= layout.radius ? -1 : cornerX < -layout.radius ? 1 : 0;
			int dz = cornerZ >= layout.radius ? -1 : cornerZ < -layout.radius ? 1 : 0;
			if (dx != 0 || dz != 0) {
				StructureStart shifted = cubism$shiftOntoFace(layout, offset, selected.value(), start, chunkGenerator, heightAccessor, randomState);
				if (shifted != null) {
					return cubism$audit(selected, shifted);
				}
				for (int steps = 1; steps <= StructureMargins.MAX_INWARD; steps++) {
					ChunkPos moved = new ChunkPos(chunk.x() + dx * steps, chunk.z() + dz * steps);
					int x = moved.getMinBlockX() - offset;
					int z = moved.getMinBlockZ();
					if (x >= layout.radius || x < -layout.radius || z >= layout.radius || z < -layout.radius) {
						continue;
					}
					StructureStart retry = original.call(
						selected, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler, randomState, templates, seed, moved, references, heightAccessor, validBiome);
					if (retry.isValid()) {
						return cubism$audit(selected, new StructureStart(selected.value(), chunk, references, new PiecesContainer(WholeRooms.offEdge(layout, retry).getPieces())));
					}
				}
				return cubism$audit(selected, StructureStart.INVALID_START);
			}
		}
		StructureStart settled = StructureMargins.settle(layout, selected, start);
		if (settled != null && jigsaw) {
			settled = WholeRooms.offEdge(layout, settled);
		}
		if (settled != null) {
			return cubism$audit(selected, settled);
		}
		if (layout.nether && selected.is(BuiltinStructures.FORTRESS)) {
			// Vanilla can make a fortress without a blaze spawner room. A finite Nether cannot do without one, so the
			// fortress is generated again from the seeds of nearby chunks, and moved back to the chunk of its placement.
			for (int tries = 1; tries <= FORTRESS_TRIES; tries++) {
				ChunkPos other = new ChunkPos(chunk.x() + tries, chunk.z());
				StructureStart retry = original.call(
					selected, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler, randomState, templates, seed, other, references, heightAccessor, validBiome);
				if (!retry.isValid()) {
					continue;
				}
				retry.getPieces().forEach(piece -> piece.move(-16 * (other.x() - chunk.x()), 0, 0));
				StructureStart moved = new StructureStart(selected.value(), chunk, references, new PiecesContainer(retry.getPieces()));
				if (StructureMargins.settle(layout, selected, moved) != null) {
					return cubism$audit(selected, moved);
				}
			}
		}
		if (StructureMargins.of(selected) == StructureMargins.NONE) {
			return cubism$audit(selected, StructureStart.INVALID_START);
		}
		BoundingBox box = start.getBoundingBox();
		for (int steps = 1; steps <= StructureMargins.MAX_INWARD; steps++) {
			ChunkPos moved = StructureMargins.inward(layout, box, chunk, steps);
			if (moved.equals(chunk)) {
				break;
			}
			StructureStart retry = original.call(
				selected, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler, randomState, templates, seed, moved, references, heightAccessor, validBiome);
			StructureStart settledRetry = retry.isValid() ? StructureMargins.settle(layout, selected, retry) : null;
			if (settledRetry != null) {
				// The start stays in the chunk of its placement, which is where vanilla looks for it.
				return cubism$audit(selected, new StructureStart(selected.value(), chunk, references, new PiecesContainer(settledRetry.getPieces())));
			}
		}
		return cubism$audit(selected, StructureStart.INVALID_START);
	}

	private static StructureStart cubism$audit(Holder<Structure> structure, StructureStart result) {
		if (StructureAudit.ENABLED) {
			StructureAudit.start(structure.unwrapKey().map(key -> key.identifier().toString()).orElse("?"), !result.isValid());
		}
		return result;
	}
}
