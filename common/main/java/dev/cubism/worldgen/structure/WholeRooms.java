package dev.cubism.worldgen.structure;

import dev.cubism.cube.SeamLayout;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;

import java.util.List;

/**
 * Keeps the rooms of an underground jigsaw structure (an ancient city, trial chambers) whole at the diagonal. The fold
 * about the hinge (see {@link SeamFold.Fold#atDepth}) lets each face draw its own side of the diagonal. For a passage
 * that makes a clean corner, because its cross section is the same along its length. For a room it shows a sliver: the
 * part of the room near the diagonal appears on both faces. So a room must lie wholly on one face, and only that face
 * draws it. Passages and small pieces still cross.
 */
public final class WholeRooms {
	/** Pieces this low, such as a chest or a spawner, are no taller than the slivers of the corner. */
	private static final int SMALL_HEIGHT = 4;
	private static final String[] PASSAGES = {
		"trial_chambers/corridor/", "trial_chambers/hallway/", "ancient_city/walls/", "ancient_city/city_center/walls/", "ancient_city/city/entrance/"
	};

	/** The tallest piece, in blocks, that the fold bends without a visible cut. */
	private static final int FLAT_HEIGHT = 3;
	/** The farthest, in blocks, that a jigsaw structure moves to take its start piece off an edge row. */
	private static final int MAX_NUDGE = 4;

	private WholeRooms() {
	}

	/**
	 * Whether the jigsaw placer must refuse a child piece. The fold opens a gap above an edge, so a house on both sides
	 * of it would show a cut. A flat piece, such as a road or a field, bends over the edge without a cut and stays. An
	 * underground room must lie wholly on one face. {@code template} is the box of the template, whose height counts:
	 * {@code placed} is taller for a piece with connectors of its own, which the expansion hack makes room for, so a road
	 * would pass as tall. {@code first} is the box of the first piece of the structure, which sets the hinge.
	 */
	public static boolean refusesChild(SeamLayout layout, StructurePoolElement element, BoundingBox placed, BoundingBox template, BoundingBox first) {
		if (layout.splitsAtEdge(placed, template.getYSpan() > FLAT_HEIGHT)) {
			return true;
		}
		// In the Nether each piece folds at its own height (see FoldedStarts#copy).
		int hinge = layout.hingeDepth((layout.nether ? placed : first).getCenter().getY());
		return hinge != 0 && isRoom(element, placed) && !onOneFace(layout, placed, hinge);
	}

	/**
	 * Moves a jigsaw structure whose start piece reaches a few blocks over an edge row, so that the start piece lies
	 * wholly on one side. The placer checks only the children, so a one-piece structure, such as a tower, could stand
	 * on the edge row with the rest of it past the edge. The edge row folds onto both faces, so each face drew its own
	 * copy of that column. The structure moves to the side that holds more of the start piece. Returns the start
	 * unchanged when the move is too far or would put another tall piece across an edge.
	 */
	public static StructureStart offEdge(SeamLayout layout, StructureStart start) {
		List<StructurePiece> pieces = start.getPieces();
		if (pieces.isEmpty()) {
			return start;
		}
		BoundingBox first = pieces.getFirst().getBoundingBox();
		if (!layout.splitsAtEdge(first, first.getYSpan() > FLAT_HEIGHT)) {
			return start;
		}
		int offset = layout.offsetX(layout.faceIndexAt((first.minX() + first.maxX()) / 2));
		int dx = nudge(first.minX() - offset, first.maxX() - offset, layout.radius);
		int dz = nudge(first.minZ(), first.maxZ(), layout.radius);
		if (dx == 0 && dz == 0) {
			return start;
		}
		for (StructurePiece piece : pieces) {
			BoundingBox moved = piece.getBoundingBox().moved(dx, 0, dz);
			if (layout.splitsAtEdge(moved, moved.getYSpan() > FLAT_HEIGHT)) {
				return start;
			}
		}
		pieces.forEach(piece -> piece.move(dx, 0, dz));
		return new StructureStart(start.getStructure(), start.getChunkPos(), start.getReferences(), new PiecesContainer(pieces));
	}

	/**
	 * The move along one axis that takes {@code min} to {@code max} off the edge row at {@code r} or {@code -r}, to the
	 * side that holds more of it, or 0 when it is not on an edge row or the move is longer than {@link #MAX_NUDGE}.
	 */
	private static int nudge(int min, int max, int r) {
		int move;
		if (min <= r && max > r) {
			int inside = r - min + 1;
			int past = max - r;
			move = past >= inside ? inside : -past;
		} else if (max >= -r && min < -r) {
			int inside = max + r + 1;
			int past = -r - min;
			move = past >= inside ? -inside : past;
		} else {
			return 0;
		}
		return Math.abs(move) <= MAX_NUDGE ? move : 0;
	}

	/** Every piece taller than a small one is a room, unless it is a single template from a passage pool. */
	public static boolean isRoom(StructurePoolElement element, BoundingBox box) {
		if (box.getYSpan() <= SMALL_HEIGHT) {
			return false;
		}
		if (!(element instanceof SinglePoolElement single)) {
			return true;
		}
		String path = single.getTemplateLocation().getPath();
		if (path.contains("/atrium/")) {
			return true;
		}
		for (String passage : PASSAGES) {
			if (path.startsWith(passage)) {
				return false;
			}
		}
		return true;
	}

	public static boolean isRoom(StructurePiece piece) {
		return piece instanceof PoolElementStructurePiece pool && isRoom(pool.getElement(), piece.getBoundingBox());
	}

	/**
	 * Whether a room of a structure with its hinge at {@code hingeDepth} lies wholly on one face: in the wedge of its own
	 * face, or, folded over the nearest edge, in the wedge of the next face, but not both.
	 */
	public static boolean onOneFace(SeamLayout layout, BoundingBox box, int hingeDepth) {
		int face = layout.faceIndexAt((box.minX() + box.maxX()) / 2);
		int dx = (box.minX() + box.maxX()) / 2 - layout.offsetX(face);
		int dz = (box.minZ() + box.maxZ()) / 2;
		int edge = Math.abs(dx) >= Math.abs(dz) ? (dx > 0 ? 0 : 1) : (dz > 0 ? 2 : 3);
		BoundingBox folded = layout.fold.get(face, edge).atDepth(hingeDepth).apply(box);
		return inWedge(layout, box) != inWedge(layout, folded);
	}

	/** Whether all of the box lies in the wedge of the face whose region holds it. */
	public static boolean inWedge(SeamLayout layout, BoundingBox box) {
		for (int y : new int[] {box.minY(), box.maxY()}) {
			for (int x : new int[] {box.minX(), box.maxX()}) {
				for (int z : new int[] {box.minZ(), box.maxZ()}) {
					if (!layout.insideWedge(x, y, z)) {
						return false;
					}
				}
			}
		}
		return true;
	}
}
