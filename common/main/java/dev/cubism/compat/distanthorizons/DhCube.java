package dev.cubism.compat.distanthorizons;

import dev.cubism.cube.SeamLayout;

/** Distances on the cube for Distant Horizons, which measures them in storage, where the faces lie in a row. */
public final class DhCube {
	private DhCube() {}

	/**
	 * The distance on the cube from the storage position {@code from} to the column {@code x z} at the surface of its face,
	 * turned into the region of {@code from}, which may be space. NaN where the column lies outside the faces or
	 * {@code from} outside the regions.
	 */
	public static double distance(SeamLayout layout, double fromX, double fromY, double fromZ, int x, int z) {
		int face = layout.regionOfX(x), fromFace = layout.regionOfX((int) Math.floor(fromX));
		if (face < 0 || face >= SeamLayout.FACES.length || fromFace < 0 || fromFace > SeamLayout.SPACE) {
			return Double.NaN;
		}
		int[] m = layout.motion(face, fromFace);
		int y = layout.surfaceY;
		double dx = m[0] * x + m[1] * y + m[2] * z + m[9] - fromX;
		double dy = m[3] * x + m[4] * y + m[5] * z + m[10] - fromY;
		double dz = m[6] * x + m[7] * y + m[8] * z + m[11] - fromZ;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}
}
