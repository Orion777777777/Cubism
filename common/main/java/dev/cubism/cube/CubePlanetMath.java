package dev.cubism.cube;

public final class CubePlanetMath {
	/** Pocket Edition: 112 blocks across, about the surface of an old Pocket Edition world of 256 by 256 blocks. */
	public static final int MIN_DIAMETER_CHUNKS = 7;
	/** Tiny, the smallest cube with the full vanilla crust under its surface. */
	public static final int TINY_DIAMETER_CHUNKS = 24;
	/** About 1,000,000 blocks across. Storage of the six faces then reaches X 5.5M, inside the world limit and clear of {@code SeamLayout.SPACE_X}. */
	public static final int MAX_DIAMETER_CHUNKS = 62500;
	public static final int TOP_SURFACE_Y = 64;
	/** The deepest crust that fits in the default storage column, from the surface at 64 to the bottom at -64, as in vanilla. */
	public static final int CRUST_THICKNESS = 128;
	public static final int COLUMN_MIN_Y = -64;
	/**
	 * A core deeper than {@link #CRUST_THICKNESS} lowers the bottom of the column in steps of this many blocks. Each
	 * step has its own dimension type, see {@code CubismMod#cubeOverworldType}.
	 */
	public static final int COLUMN_STEP = 64;
	/** The deepest that the Customize screen sets the bedrock core. Every chunk generates its crust down to it. */
	public static final int MAX_CRUST_DEPTH = 512;
	/** The vanilla depths under sea level of the top of the deepslate and of the bedrock floor. */
	public static final int DEFAULT_DEEPSLATE_DEPTH = 64;
	public static final int DEFAULT_CORE_DEPTH = 128;
	/**
	 * The storage Y above the top block of the cube dimension (min_y -64, height 384). Space starts above it. It is 256
	 * blocks over the surface, as in vanilla, so terrain has the room of vanilla mountains (#34).
	 */
	public static final int BUILD_TOP_Y = 320;

	private CubePlanetMath() {}

	public static int getRadiusBlocks(int diameterChunks) {
		return Math.max(MIN_DIAMETER_CHUNKS, diameterChunks) * 8;
	}

	public static int getCenterY(int diameterChunks) {
		return TOP_SURFACE_Y - getRadiusBlocks(diameterChunks);
	}

	/**
	 * The storage Y of the bottom of the column for a core depth. Terrain noise runs over the whole column in every
	 * chunk, so the column reaches only as deep as the core needs.
	 */
	public static int columnMinY(int coreDepth) {
		int extra = coreDepth - CRUST_THICKNESS;
		return extra <= 0 ? COLUMN_MIN_Y : COLUMN_MIN_Y - COLUMN_STEP * Math.ceilDiv(extra, COLUMN_STEP);
	}

	/** The radius of the bedrock core under a crust of {@code coreDepth} blocks. */
	public static int getInnerBedrockRadius(int diameterChunks, int coreDepth) {
		int r = getRadiusBlocks(diameterChunks);
		return Math.max(1, r - coreDepth);
	}

	/**
	 * The depth under the surface that keeps vanilla heights in every layout: river beds, lakes and shallow seas lie
	 * in it. A stretch there would make the rivers of a deep stone layer as deep as canyons. A thin stone layer keeps
	 * half of itself, so the rest still holds the vanilla stone heights below.
	 */
	private static final float KEPT_DEPTH = 16.0F;

	private static float keptDepth(int deepslateDepth) {
		return Math.min(KEPT_DEPTH, deepslateDepth / 2.0F);
	}

	/**
	 * The vanilla depth under the surface of a crust depth. Vanilla has 64 blocks of stone and 64 of deepslate down to
	 * its bedrock floor. Below the kept depth, each band stretches over its own depth here, so the defaults keep vanilla heights. Below the
	 * crust the depth goes on one block per block.
	 */
	public static float vanillaDepth(float depth, int deepslateDepth, int coreDepth) {
		float kept = keptDepth(deepslateDepth);
		if (depth <= kept) {
			return depth;
		}
		if (depth <= deepslateDepth) {
			return kept + (depth - kept) * (64.0F - kept) / (deepslateDepth - kept);
		}
		if (depth <= coreDepth) {
			return 64.0F + (depth - deepslateDepth) * 64.0F / (coreDepth - deepslateDepth);
		}
		return 128.0F + depth - coreDepth;
	}

	/** The crust depth of a vanilla depth under the surface, the inverse of {@link #vanillaDepth}. */
	public static float crustDepth(float vanillaDepth, int deepslateDepth, int coreDepth) {
		float kept = keptDepth(deepslateDepth);
		if (vanillaDepth <= kept) {
			return vanillaDepth;
		}
		if (vanillaDepth <= 64.0F) {
			return kept + (vanillaDepth - kept) * (deepslateDepth - kept) / (64.0F - kept);
		}
		if (vanillaDepth <= 128.0F) {
			return deepslateDepth + (vanillaDepth - 64.0F) * (coreDepth - deepslateDepth) / 64.0F;
		}
		return coreDepth + vanillaDepth - 128.0F;
	}

	public static final int MIN_EDGE_ROUNDING = 2;
	public static final int MAX_EDGE_ROUNDING = 96;
	public static final int DEFAULT_EDGE_ROUNDING = 16;

	/**
	 * Signed distance from the cube of half size {@code r} with edges and corners rounded by {@code rounding}.
	 * The value is negative inside. With this distance as the terrain height, contours of equal height are rounded
	 * boxes, so terrain near an edge bends over the edge. The Chebyshev distance makes square contours, and terrain
	 * on them goes on past the edge as a flat shelf in the sky of the next face.
	 */
	public static double roundedCubeDistance(double dx, double dy, double dz, double r, int rounding) {
		double core = r - rounding;
		double qx = Math.abs(dx) - core;
		double qy = Math.abs(dy) - core;
		double qz = Math.abs(dz) - core;
		double ox = Math.max(qx, 0.0);
		double oy = Math.max(qy, 0.0);
		double oz = Math.max(qz, 0.0);
		return Math.sqrt(ox * ox + oy * oy + oz * oz) + Math.min(Math.max(qx, Math.max(qy, qz)), 0.0) - rounding;
	}

	/**
	 * Writes the nearest point of the rounded cube surface of {@link #roundedCubeDistance} into {@code out}. A point
	 * deeper than the rounding maps straight out along its face axis, so the points of a face column share one
	 * surface point, like a vanilla column. At that depth the map jumps across the diagonal between two faces.
	 */
	public static void roundedCubeSurfacePoint(double dx, double dy, double dz, double r, int rounding, double[] out) {
		double core = r - rounding;
		double cx = Math.clamp(dx, -core, core);
		double cy = Math.clamp(dy, -core, core);
		double cz = Math.clamp(dz, -core, core);
		double ex = dx - cx;
		double ey = dy - cy;
		double ez = dz - cz;
		double length = Math.sqrt(ex * ex + ey * ey + ez * ez);
		if (length > 1.0e-6) {
			double scale = rounding / length;
			out[0] = cx + ex * scale;
			out[1] = cy + ey * scale;
			out[2] = cz + ez * scale;
			return;
		}
		out[0] = dx;
		out[1] = dy;
		out[2] = dz;
		double ax = Math.abs(dx);
		double ay = Math.abs(dy);
		double az = Math.abs(dz);
		if (ay >= ax && ay >= az) {
			out[1] = Math.copySign(r, dy);
		} else if (ax >= az) {
			out[0] = Math.copySign(r, dx);
		} else {
			out[2] = Math.copySign(r, dz);
		}
	}
}
