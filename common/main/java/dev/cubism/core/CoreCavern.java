package dev.cubism.core;

import com.mojang.serialization.MapCodec;
import dev.cubism.cube.SeamLayout;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BuddingAmethystBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * The face of the inner bedrock cube. The caves of the terrain reach down to it (see {@code CubeCoreFloorFunction}),
 * and this feature only dresses the cube. Its face is made plain bedrock, so the vanilla bedrock noise does not roughen
 * it, and the inside under the shell is made air. A few spots on the corners and edges of the cube, the same for every
 * face, are budding bedrock, moved along the edge to a block that touches air or still water when one is near. Some of
 * the blocks next to it start with heavy cores grown. Each cube position is written by the face that owns it, and the
 * air is read in the frame of that face, so air across a diagonal is not seen by the owner of an edge block.
 *
 * <p>In the Nether, the core is the netherrack cube under the floor, and its face is the bedrock floor at storage Y 0.
 * That core is not stored, so only the loose bedrock over the floor is cleared and the budding bedrock spots on its
 * edges and corners are placed.
 */
public record CoreCavern() implements Feature {
	public static final MapCodec<CoreCavern> CODEC = MapCodec.unit(CoreCavern::new);

	/**
	 * The cube face is the second block of the vanilla bedrock band, and the vanilla rule scatters the rest of the band
	 * over it, which this feature clears (see {@link #LOOSE_BEDROCK}). With the deepest core, the bottom of the band is the bottom of the
	 * storage, so the face cannot be lower and keep the shell under it.
	 */
	public static final int BEDROCK_TOP = 1;
	/** The lava sea over the core reaches this many blocks above its face. */
	public static final int LAVA_SEA_HEIGHT = 8;
	/** The lava sea stays this far, along the face, from every edge of the core. */
	public static final int LAVA_SEA_EDGE_MARGIN = 40;
	/**
	 * The solid bedrock of the core. Vanilla has 1 solid block, but a shell of 1 would put the hollow under budding
	 * bedrock, and heavy cores would grow into it. Inside it is air, down to the center.
	 */
	private static final int SHELL = 2;
	/**
	 * Budding bedrock is counted per core and not given a chance per block: a small core has so few blocks on its shell
	 * that a chance high enough to give it some gave a lucky one dozens. A core without a lava sea has it on 2 or 3
	 * corners, a core with one on all 8, so that a player who reaches a corner of a large core knows to find it there.
	 * The edges have 1 spot more per this many blocks of core width.
	 */
	private static final int BUDDING_CORNERS = 2;
	private static final int WIDTH_PER_EDGE_SPOT = 8;
	/**
	 * The edges of a large core take long to reach, and at the rate of a small one their spots were too far apart to
	 * find. The rate grows with the square root of the core width over this one, up to this many times.
	 */
	private static final int EDGE_RATE_BASE_WIDTH = 129;
	private static final double EDGE_RATE_MAX_SCALE = 3.0;
	/**
	 * How far along the edges a spot looks for open space. It may move into the next chunk of its face, which is in reach
	 * of the feature, and no further, so that the space it reads around the block is in reach too.
	 */
	private static final int SPOT_REACH = 15;
	/** The order in which a spot looks for open space. At equal distance the first one wins. */
	private static final Direction[] ALONG = {Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH};
	private static final double PREGROWN_CHANCE = 1.0 / 3.0;
	private static final int NO_SPOT = 0;
	private static final int SPOT = 1;
	/**
	 * Half the corner spots of a small core, rounded up, and every corner of a large one start with a heavy core, so that
	 * a player who digs to a few corners without Heavy Boots finds one. The rest are left to chance, as the budding blocks
	 * of a geode are.
	 */
	private static final int SURE_SPOT = 2;
	/** The bedrock floor of vanilla reaches this many blocks over the core, see AboveBottomAnchorMixin. */
	private static final int LOOSE_BEDROCK = 5;

	@Override
	public MapCodec<CoreCavern> codec() {
		return CODEC;
	}

	@Override
	public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
		SeamLayout layout = SeamLayout.of(level.getLevel());
		if (layout == null || !layout.inRegion(origin.getX(), origin.getZ())) {
			return false;
		}
		int x0 = origin.getX() & ~15;
		int z0 = origin.getZ() & ~15;
		int face = layout.faceIndexAt(x0);
		int baseA = layout.nether ? layout.radius : layout.innerBedrockRadius + BEDROCK_TOP;
		int y0 = layout.centerY + baseA - 1;
		long seed = level.getSeed();
		// The loose bedrock over the shell turns to deepslate, or netherrack in the Nether, so that the dig to the budding
		// bedrock is not a maze. It lies outside the shell and is never seen from a cavern.
		int top = y0 + 1 + LOOSE_BEDROCK;
		BlockState loose = layout.nether ? Blocks.NETHERRACK.defaultBlockState() : Blocks.DEEPSLATE.defaultBlockState();

		BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState budding = CoreBlocks.BUDDING_BEDROCK.defaultBlockState();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		boolean placed = false;
		List<int[]> spots = new ArrayList<>();
		int[] cube = new int[3];

		for (int dx = 0; dx < 16; dx++) {
			for (int dz = 0; dz < 16; dz++) {
				int sx = x0 + dx;
				int sz = z0 + dz;
				int from = columnFrom(layout, level, face, sx, sz);
				for (int sy = from; sy <= top; sy++) {
					layout.toCube(face, sx, sy, sz, cube);
					if (layout.ownerFace(cube[0], cube[1], cube[2]) != face) {
						continue;
					}
					int cy = cube[1] - layout.centerY;
					int a = shell(cube[0], cy, cube[2]);
					pos.set(sx, sy, sz);
					if (a > baseA) {
						if (a <= baseA + LOOSE_BEDROCK && level.getBlockState(pos).is(Blocks.BEDROCK)) {
							level.setBlock(pos, loose, 2);
							placed = true;
						}
						continue;
					}
					BlockState state = a <= baseA - SHELL ? air : bedrock;
					int kind = a == baseA ? spotKind(seed, baseA, cube[0], cy, cube[2]) : NO_SPOT;
					if (kind != NO_SPOT) {
						spots.add(new int[] {cube[0], cy, cube[2], kind});
					}
					if (layout.nether) {
						continue;
					}
					BlockState current = level.getBlockState(pos);
					// A spot of the chunk next to this one may have moved here already.
					if (current != state && !current.is(CoreBlocks.BUDDING_BEDROCK)) {
						level.setBlock(pos, state, 2);
						placed = true;
					}
				}
			}
		}

		// The shell is written first, so that the open space next to it is final when a spot looks for it.
		List<int[]> buddingPositions = new ArrayList<>();
		int[] at = new int[3];
		for (int[] spot : spots) {
			int[] chosen = null;
			for (int d = 0; d <= SPOT_REACH && chosen == null; d++) {
				for (int k = 0; k < (d == 0 ? 1 : 6) && chosen == null; k++) {
					Direction step = ALONG[k];
					int cx = spot[0] + step.getStepX() * d;
					int cy = spot[1] + step.getStepY() * d;
					int cz = spot[2] + step.getStepZ() * d;
					if (!onEdge(baseA, cx, cy, cz) || layout.ownerFace(cx, cy + layout.centerY, cz) != face) {
						continue;
					}
					layout.toStorage(face, cx, cy + layout.centerY, cz, at);
					if (at[0] > x0 - 16 && at[0] < x0 + 31 && at[2] > z0 - 16 && at[2] < z0 + 31 && touchesOpen(layout, level, pos, face, baseA, at[0], at[1], at[2])) {
						chosen = new int[] {at[0], at[1], at[2], spot[3]};
					}
				}
			}
			if (chosen == null) {
				layout.toStorage(face, spot[0], spot[1] + layout.centerY, spot[2], at);
				chosen = new int[] {at[0], at[1], at[2], spot[3]};
			}
			level.setBlock(pos.set(chosen[0], chosen[1], chosen[2]), budding, 2);
			buddingPositions.add(chosen);
			placed = true;
		}

		// Like a geode, a budding block starts with some cores already grown, and a sure spot with at least one. Only this
		// face and the space outside the shell is written, so that the shell of a chunk next to this one, when it is
		// dressed later, does not take the cores back.
		for (int[] b : buddingPositions) {
			if (!pregrow(layout, level, pos, face, baseA, seed, b, false) && b[3] == SURE_SPOT) {
				pregrow(layout, level, pos, face, baseA, seed, b, true);
			}
		}
		return placed;
	}

	/** Grows heavy cores next to a budding block, each with {@link #PREGROWN_CHANCE} unless sure. True if one grew. */
	private static boolean pregrow(SeamLayout layout, WorldGenLevel level, BlockPos.MutableBlockPos pos, int face, int baseA, long seed, int[] b, boolean sure) {
		int[] cube = new int[3];
		boolean grew = false;
		for (Direction step : Direction.values()) {
			pos.set(b[0], b[1], b[2]).move(step);
			layout.toCube(face, pos.getX(), pos.getY(), pos.getZ(), cube);
			if (shell(cube[0], cube[1] - layout.centerY, cube[2]) <= baseA || layout.ownerFace(cube[0], cube[1], cube[2]) != face
				|| !sure && unit(seed + 37L, cube[0], cube[1], cube[2]) >= PREGROWN_CHANCE) {
				continue;
			}
			BlockState there = level.getBlockState(pos);
			if (BuddingBedrockBlock.canGrowInto(there)) {
				level.setBlock(pos, BuddingBedrockBlock.grown(there), 2);
				grew = true;
			}
		}
		return grew;
	}

	/**
	 * Which kind of spot of budding bedrock a block of the shell is, in cube coordinates around the center, if any. The
	 * spots are worked out from the seed alone, so every chunk and face agrees on them. Edge spots are spread over the
	 * edges in turn and over even stretches of each edge, so that they do not bunch up.
	 */
	private static int spotKind(long seed, int baseA, int x, int y, int z) {
		int sides = (Math.abs(x) == baseA ? 1 : 0) + (Math.abs(y) == baseA ? 1 : 0) + (Math.abs(z) == baseA ? 1 : 0);
		if (sides == 3 && baseA > LAVA_SEA_EDGE_MARGIN) {
			return SURE_SPOT;
		}
		if (sides == 3) {
			int corners = BUDDING_CORNERS + (unit(seed + 43L, 0, 0, 0) < 0.5 ? 1 : 0);
			// The corners are hashed by index: unit gives (x, y, z) and (x, -y, -z) the same value, and opposite corners
			// tied for a rank, which gave 4 corners.
			int rank = rank(seed + 41L, (x > 0 ? 1 : 0) | (y > 0 ? 2 : 0) | (z > 0 ? 4 : 0), 8);
			return rank < (corners + 1) / 2 ? SURE_SPOT : rank < corners ? SPOT : NO_SPOT;
		}
		if (sides != 2) {
			return NO_SPOT;
		}
		int axis = Math.abs(x) != baseA ? 0 : Math.abs(y) != baseA ? 1 : 2;
		int first = axis == 0 ? y : x;
		int second = axis == 2 ? y : z;
		int edge = axis * 4 + (first > 0 ? 1 : 0) + (second > 0 ? 2 : 0);
		long width = 2L * baseA + 1;
		double rate = Math.clamp(Math.sqrt((double) width / EDGE_RATE_BASE_WIDTH), 1.0, EDGE_RATE_MAX_SCALE);
		long total = (long) (rate * (1 + (width + (long) (unit(seed + 45L, 0, 0, 0) * WIDTH_PER_EDGE_SPOT)) / WIDTH_PER_EDGE_SPOT));
		long count = total / 12 + (rank(seed + 47L, edge, 12) < total % 12 ? 1 : 0);
		long length = 2L * baseA - 1;
		long i = (axis == 0 ? x : axis == 1 ? y : z) + baseA - 1;
		if (count == 0 || length <= 0) {
			return NO_SPOT;
		}
		// Stretch s runs from s * length / count, rounded down, to the start of the next; this is the last that starts at i or before.
		long stretch = ((i + 1) * count - 1) / length;
		long start = stretch * length / count;
		long end = (stretch + 1) * length / count;
		return i == start + (long) (unit(seed + 53L, edge, (int) stretch, 0) * (end - start)) ? SPOT : NO_SPOT;
	}

	/** Whether a cube position around the center lies on an edge or corner of the shell. */
	private static boolean onEdge(int baseA, int x, int y, int z) {
		return shell(x, y, z) == baseA && (Math.abs(x) == baseA ? 1 : 0) + (Math.abs(y) == baseA ? 1 : 0) + (Math.abs(z) == baseA ? 1 : 0) >= 2;
	}

	/** The distance of a cube position around the center from the center, along the axis where it is largest. */
	private static int shell(int x, int y, int z) {
		return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
	}

	/** The place of item {@code index} among {@code count} items ordered by their hash. */
	private static int rank(long seed, int index, int count) {
		double own = unit(seed, index, 0, 0);
		int rank = 0;
		for (int i = 0; i < count; i++) {
			if (unit(seed, i, 0, 0) < own) {
				rank++;
			}
		}
		return rank;
	}

	/** Neighbors outside the wedge are skipped: reading one counts as a refused block and would undo the whole feature. */
	private static boolean touchesOpen(SeamLayout layout, WorldGenLevel level, BlockPos.MutableBlockPos pos, int face, int baseA, int sx, int sy, int sz) {
		int[] cube = new int[3];
		for (Direction step : Direction.values()) {
			pos.set(sx, sy, sz).move(step);
			if (!layout.insideWedge(pos.getX(), pos.getY(), pos.getZ())) {
				continue;
			}
			// The shell of a chunk that is not dressed yet can still be open, but it turns to bedrock.
			layout.toCube(face, pos.getX(), pos.getY(), pos.getZ(), cube);
			if (shell(cube[0], cube[1] - layout.centerY, cube[2]) > baseA && BuddingAmethystBlock.canClusterGrowAtState(level.getBlockState(pos))) {
				return true;
			}
		}
		return false;
	}

	/** The lowest storage Y of a column that belongs to the wedge of the face, or above the work area if it has none. */
	private static int columnFrom(SeamLayout layout, WorldGenLevel level, int face, int sx, int sz) {
		int lx = sx - layout.offsetX(face);
		return Math.max(level.getMinY(), layout.centerY + Math.max(Math.abs(lx), Math.abs(sz)));
	}

	private static double unit(long seed, int x, int y, int z) {
		long h = seed ^ (x * 341873128712L) ^ (y * 132897987541L) ^ (z * 42317861L);
		h = (h ^ (h >>> 33)) * 0xff51afd7ed558ccdL;
		h = (h ^ (h >>> 33)) * 0xc4ceb9fe1a85ec53L;
		h ^= h >>> 33;
		return (h >>> 11) * 0x1.0p-53;
	}
}
