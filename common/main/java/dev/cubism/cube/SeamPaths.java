package dev.cubism.cube;

import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Directions and distances over the surface of the cube. Storage coordinates only make sense inside one face region, so
 * a target on another face is unfolded into the flat plane of the face that the viewer stands on, over one edge for a
 * neighbor face and over two edges for the opposite face. A straight line in that plane is the way over the edges.
 */
public final class SeamPaths {
	private SeamPaths() {
	}

	/**
	 * Where a target appears for a viewer, as a storage position in the region of the viewer's face. For a target on the
	 * viewer's face that is the target itself. For another face it lies past the edge in the direction that leads there
	 * (usually outside the wedge, which is fine for an angle or a distance). The height is the height of the target.
	 * Returns the target unchanged when either position lies in no region.
	 */
	public static Vec3 aim(SeamLayout layout, Vec3 from, Vec3 target) {
		Vec3 flat = unfold(layout, from, target, false);
		return flat == null ? target : flat;
	}

	/**
	 * As {@link #aim}, for the plane of a map. A target on another face never shows on the face of the map: it stays at
	 * or past the edge line. Where the face of the map shows the diagonal past that line, both sides meet there without
	 * a jump. Where the rounded ground at the diagonal shows short of the line, the marker jumps out to the line as the
	 * target crosses. The {@code y} of {@code target} must be the real height.
	 */
	public static Vec3 aimOnMap(SeamLayout layout, Vec3 from, Vec3 target) {
		Vec3 flat = unfold(layout, from, target, true);
		return flat == null ? target : flat;
	}

	/**
	 * The heading {@code yaw} of something at {@code target}, as seen on a map of the face of {@code from}. Unfolding
	 * turns a face by a multiple of 90 degrees, so the heading turns with it.
	 */
	public static float aimYaw(SeamLayout layout, Vec3 from, Vec3 target, float yaw) {
		double radians = Math.toRadians(yaw);
		Vec3 ahead = target.add(-Math.sin(radians), 0.0, Math.cos(radians));
		Vec3 flat = aim(layout, from, target);
		Vec3 flatAhead = aim(layout, from, ahead);
		return (float) Math.toDegrees(Math.atan2(-(flatAhead.x - flat.x), flatAhead.z - flat.z));
	}

	/** The distance over the surface, which is the length of the straight line in the unfolded plane, or -1 outside the regions. */
	public static double distance(SeamLayout layout, Vec3 from, Vec3 target) {
		Vec3 flat = unfold(layout, from, target, false);
		return flat == null ? -1.0 : Math.hypot(flat.x - from.x, flat.z - from.z);
	}

	/**
	 * The inverse of {@link #aim}: the storage position that a position of the flat plane of the face of {@code from}
	 * stands for. A position past an edge folds down the neighbor face, and on past the next edge to the opposite face.
	 * The height is kept. Returns null for a position that {@link #aim} does not give: past a corner, beyond the opposite
	 * face, or on the opposite face where another way over the edges is shorter. So each place on the surface has one
	 * position in the plane.
	 */
	public static @Nullable Vec3 fold(SeamLayout layout, Vec3 from, Vec3 flat) {
		int fromBlockX = Mth.floor(from.x);
		if (!layout.inRegion(fromBlockX, Mth.floor(from.z))) {
			return null;
		}
		int face = layout.faceIndexAt(fromBlockX);
		double r = layout.radius;
		double[] q = onPlane(centered(layout.storageToCube(face, flat.x, flat.y, flat.z)), normal(face), r);
		for (int folds = 0; ; folds++) {
			int past = -1;
			for (int other = 0; other < SeamLayout.FACES.length; other++) {
				if (SeamLayout.FACES[other].getAxis() != SeamLayout.FACES[face].getAxis() && dot(q, normal(other)) > r) {
					if (past >= 0) {
						return null;
					}
					past = other;
				}
			}
			if (past < 0) {
				break;
			}
			if (folds == 2) {
				return null;
			}
			// The inverse of unfold: the part past the edge goes down the next face.
			double[] n = normal(face);
			double[] next = normal(past);
			double over = dot(q, next) - r;
			for (int i = 0; i < 3; i++) {
				q[i] -= over * (n[i] + next[i]);
			}
			face = past;
		}
		int[] m = layout.rotation(face);
		Vec3 target = new Vec3(
			m[0] * q[0] + m[3] * q[1] + m[6] * q[2] + layout.offsetX(face) + 0.5,
			flat.y,
			m[2] * q[0] + m[5] * q[1] + m[8] * q[2] + 0.5
		);
		Vec3 back = aim(layout, from, target);
		return Math.abs(back.x - flat.x) < 0.5 && Math.abs(back.z - flat.z) < 0.5 ? target : null;
	}

	private static @Nullable Vec3 unfold(SeamLayout layout, Vec3 from, Vec3 target, boolean onMap) {
		int fromBlockX = Mth.floor(from.x);
		int targetBlockX = Mth.floor(target.x);
		if (!layout.inRegion(fromBlockX, Mth.floor(from.z)) || !layout.inRegion(targetBlockX, Mth.floor(target.z))) {
			return null;
		}
		int a = layout.faceIndexAt(fromBlockX);
		int b = layout.faceIndexAt(targetBlockX);
		if (onMap) {
			// An entity crosses a diagonal only some way past it, so it can still be stored in the region of the face it
			// left. The two regions place it differently, and the marker would jump at the crossing.
			Vec3 cube = layout.storageToCube(b, target.x, target.y, target.z);
			target = layout.cubeToStorage(cube.x, cube.y, cube.z);
			b = layout.faceIndexAt(Mth.floor(target.x));
		}
		if (a == b) {
			return target;
		}
		Vec3 viewer = layout.storageToCube(a, from.x, from.y, from.z);
		Vec3 goal = layout.storageToCube(b, target.x, target.y, target.z);
		double r = layout.radius;
		double[] nA = normal(a);
		double[] nB = normal(b);
		double[] p = onPlane(centered(viewer), nA, r);
		double[] q = onPlane(centered(goal), nB, r);
		double[] best;
		if (dot(nA, nB) == 0.0) {
			// Neighbor faces: over the one shared edge.
			best = unfold(nA, nB, q, r);
			if (onMap) {
				// Along nB, plain unfolding puts the target at r - overA, and the face side shows the diagonal at r + overB.
				// A shift of 2 overB makes the two sides meet there, and it fades out over one rounding from the diagonal.
				// Ground higher than the plane of A lies past the edge line, and plain unfolding folds it back onto the face
				// of the map. So a marker of another face never comes closer than the edge line.
				double rounding = layout.edgeRounding();
				double overA = dot(centered(goal), nA) - r;
				double overB = dot(centered(goal), nB) - r;
				double fade = Math.clamp(1.0 - (overB - overA) / rounding, 0.0, 1.0);
				double shift = Math.max(r, r - overA + 2.0 * overB * fade) - (r - overA);
				for (int i = 0; i < 3; i++) {
					best[i] += shift * nB[i];
				}
			}
		} else {
			// Opposite faces: over the edge of the target to a side face, then over the edge of that face to the viewer. The shortest of the four ways wins.
			best = null;
			double bestLength = Double.MAX_VALUE;
			for (int c = 0; c < SeamLayout.FACES.length; c++) {
				double[] nC = normal(c);
				if (dot(nA, nC) != 0.0) {
					continue;
				}
				double[] unfolded = unfold(nA, nC, unfold(nC, nB, q, r), r);
				double length = Math.hypot(unfolded[0] - p[0], Math.hypot(unfolded[1] - p[1], unfolded[2] - p[2]));
				if (length < bestLength) {
					bestLength = length;
					best = unfolded;
				}
			}
		}
		// The vector lies in the plane of the viewer's face, so in the local axes of that face it has no vertical part.
		int[] m = layout.rotation(a);
		double vx = best[0] - p[0];
		double vy = best[1] - p[1];
		double vz = best[2] - p[2];
		double localX = m[0] * vx + m[3] * vy + m[6] * vz;
		double localZ = m[2] * vx + m[5] * vy + m[8] * vz;
		return new Vec3(from.x + localX, target.y, from.z + localZ);
	}

	/** A point on the plane of a neighbor face, unfolded into the plane of {@code face}. The point {@code x} lies on the plane of {@code next}. */
	private static double[] unfold(double[] face, double[] next, double[] x, double r) {
		double alongFace = dot(x, face);
		double[] result = new double[3];
		for (int i = 0; i < 3; i++) {
			// What stays: the part along the shared edge.
			double edge = x[i] - alongFace * face[i] - r * next[i];
			result[i] = edge + r * face[i] + (2.0 * r - alongFace) * next[i];
		}
		return result;
	}

	private static double[] centered(Vec3 cube) {
		return new double[] {cube.x - 0.5, cube.y - 0.5, cube.z - 0.5};
	}

	/** The point moved along the normal onto the plane at the surface of the face. */
	private static double[] onPlane(double[] u, double[] normal, double r) {
		double along = dot(u, normal);
		return new double[] {u[0] + (r - along) * normal[0], u[1] + (r - along) * normal[1], u[2] + (r - along) * normal[2]};
	}

	private static double[] normal(int face) {
		Direction direction = SeamLayout.FACES[face];
		return new double[] {direction.getStepX(), direction.getStepY(), direction.getStepZ()};
	}

	private static double dot(double[] p, double[] q) {
		return p[0] * q[0] + p[1] * q[1] + p[2] * q[2];
	}
}
