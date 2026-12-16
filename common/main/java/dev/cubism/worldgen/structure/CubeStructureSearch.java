package dev.cubism.worldgen.structure;

import com.mojang.datafixers.util.Pair;
import dev.cubism.cube.SeamLayout;
import dev.cubism.cube.SeamPaths;
import dev.cubism.mixin.structure.ChunkGeneratorInvoker;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The nearest structure of a random spread placement over the surface of the cube, for /locate, maps and dolphins.
 * <p>
 * Vanilla searches rings of placement cells around the storage position and stops at the first ring with a structure.
 * In storage the faces lie side by side, so a structure across the edge of the face was far away and not found, and a
 * structure in the next region of storage, which can be on a far face of the cube, was found first. Here each face is
 * searched in rings around the point of that face nearest to the source, and every structure found is ranked by its
 * distance over the surface. A face stops when its next ring cannot hold a structure nearer than the best one.
 */
public final class CubeStructureSearch {
	private CubeStructureSearch() {
	}

	/** Must run with the layout active, so that the placements squeeze their chunks as the generator does. */
	public static @Nullable Pair<BlockPos, Holder<Structure>> nearest(
		ServerLevel level, SeamLayout layout, long seed, Map<RandomSpreadStructurePlacement, Set<Holder<Structure>>> placements,
		BlockPos source, int maxRadius, boolean createReference
	) {
		Vec3 from = Vec3.atCenterOf(source);
		if (!layout.inRegion(source.getX(), source.getZ())) {
			// From space, the face under the source.
			from = layout.ownerStorage(from);
			if (!layout.inRegion(Mth.floor(from.x), Mth.floor(from.z))) {
				return null;
			}
		}
		int ownFace = layout.faceIndexAt(Mth.floor(from.x));
		// The distance over the surface is measured between points on the planes of the faces, see SeamPaths.distance. So the
		// bounds start from the source moved onto the plane of its face: from its real height, a source under the ground or on
		// a mountain lay nearer to or farther from the other faces, and the search could stop before a nearer structure.
		Vec3 cube = layout.storageToCube(ownFace, from.x, layout.centerY + layout.radius + 0.5, from.z);
		int half = layout.spacing / 2;
		int faces = SeamLayout.FACES.length;
		int[] anchorX = new int[faces];
		int[] anchorZ = new int[faces];
		double[] below = new double[faces];
		int[] storage = new int[3];
		for (int face = 0; face < faces; face++) {
			// In the storage of a face, X and Z lie in its plane and Y is the height over it. The point of the face nearest
			// to the source is the source with its height dropped, kept inside the region.
			// The cube position of storageToCube is centered on the cube, and the one of toStorage on the storage center.
			layout.toStorage(face, Mth.floor(cube.x), Mth.floor(cube.y) + layout.centerY, Mth.floor(cube.z), storage);
			int offset = layout.offsetX(face);
			anchorX[face] = offset + Math.clamp(storage[0] - offset, -half + 1, half - 1);
			anchorZ[face] = Math.clamp(storage[2], -half + 1, half - 1);
			below[face] = face == ownFace ? 0.0 : Math.max(0.0, layout.radius - (storage[1] - layout.centerY));
		}

		StructureManager structureManager = level.structureManager();
		Pair<BlockPos, Holder<Structure>> best = null;
		double bestDistance = Double.MAX_VALUE;
		for (int ring = 0; ring <= maxRadius; ring++) {
			boolean open = false;
			for (Map.Entry<RandomSpreadStructurePlacement, Set<Holder<Structure>>> entry : placements.entrySet()) {
				RandomSpreadStructurePlacement placement = entry.getKey();
				int spacing = placement.spacing();
				int margin = StructureMargins.of(placement);
				int squeeze = margin == StructureMargins.NONE ? 0 : StructureMargins.maxSqueeze(layout, margin);
				// A structure in this ring is at least this far from the anchor in the plane of its face. Over the surface
				// it is no nearer than in a straight line, and that line also crosses the height of the source over the plane.
				double inPlane = Math.max(0.0, (ring - 1) * spacing * 16.0 - squeeze - 16.0);
				for (int face = 0; face < faces; face++) {
					if (Math.hypot(below[face], inPlane) >= bestDistance) {
						continue;
					}
					open = true;
					int cellX = Math.floorDiv(SectionPos.blockToSectionCoord(anchorX[face]), spacing);
					int cellZ = Math.floorDiv(SectionPos.blockToSectionCoord(anchorZ[face]), spacing);
					int offset = layout.offsetX(face);
					for (int dx = -ring; dx <= ring; dx++) {
						boolean edgeX = dx == -ring || dx == ring;
						for (int dz = -ring; dz <= ring; dz++) {
							if (!edgeX && dz != -ring && dz != ring) {
								continue;
							}
							int x = cellX + dx;
							int z = cellZ + dz;
							// Skip cells outside the region of this face: they belong to other faces or to no face.
							if ((x + 1) * spacing * 16 <= offset - half || x * spacing * 16 >= offset + half
								|| (z + 1) * spacing * 16 <= -half || z * spacing * 16 >= half) {
								continue;
							}
							ChunkPos chunk = placement.getPotentialStructureChunk(seed, x * spacing, z * spacing);
							int middleX = chunk.getMiddleBlockX();
							if (!layout.inRegion(middleX, chunk.getMiddleBlockZ()) || layout.faceIndexAt(middleX) != face) {
								continue;
							}
							Pair<BlockPos, Holder<Structure>> found = ChunkGeneratorInvoker.cubism$structureGeneratingAt(
								entry.getValue(), level, structureManager, createReference, placement, chunk
							);
							if (found == null) {
								continue;
							}
							double distance = SeamPaths.distance(layout, from, Vec3.atCenterOf(found.getFirst()));
							if (distance >= 0.0 && distance < bestDistance) {
								bestDistance = distance;
								best = found;
							}
						}
					}
				}
			}
			if (!open) {
				break;
			}
		}
		return best;
	}
}
