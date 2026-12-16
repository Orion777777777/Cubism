package dev.cubism.cube;

import com.mojang.math.OctahedralGroup;
import org.joml.Vector3i;
import dev.cubism.CubismMod;
import it.unimi.dsi.fastutil.longs.LongSet;
import dev.cubism.time.CubeTime;
import dev.cubism.worldgen.CubeSettings;
import dev.cubism.worldgen.structure.SeamFold;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.jspecify.annotations.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.chunk.ChunkGenerator;

/**
 * Where each cube face is stored in the level. Every face is stored upright, as the pyramid wedge
 * {@code max(|vx|, |vz|) <= vy - centerY}, in its own region along +X. A storage position maps to the cube with
 * {@code cube = A_face * (storage - offset_face - C) + C}, where {@code C = (0, centerY, 0)} and
 * {@code A_face} is the rotation that turns the UP face onto the face.
 */
public final class SeamLayout {
	/** Faces in storage order. UP and EAST are next to each other so that their shared edge is the one seam. */
	public static final Direction[] FACES = {Direction.UP, Direction.EAST, Direction.DOWN, Direction.WEST, Direction.SOUTH, Direction.NORTH};
	/**
	 * The region of outer space, after the faces. It stores plain cube positions, in the frame of the UP face moved along
	 * X to {@link #SPACE_X}, so an entity there never crosses a diagonal. It holds what no face can store: the air above
	 * the top of the storage and the air past the strip of a face, near an edge. Only the overworld has it.
	 */
	public static final int SPACE = FACES.length;
	/** The storage X of the cube center in the space region, far from the face strips, which start near 0. */
	public static final int SPACE_X = -10_000_000;
	/** Half the width of the space region along X and Z: millions of blocks around the planet. */
	public static final int SPACE_HALF = 8_000_000;
	/** Blocks above the top of the storage where an entity moves into space, and where it comes back. */
	private static final double SPACE_LEAVE_HEIGHT = 24.0;
	private static final double SPACE_RETURN_HEIGHT = 8.0;
	/** Blocks inside the strip edge of a face where an entity moves into space, and where it comes back. */
	private static final double STRIP_LEAVE_MARGIN = 8.0;
	private static final double STRIP_RETURN_MARGIN = 16.0;

	/** The cube levels that the server sent to this client, by dimension, or null before the first seam payload. */
	private static volatile @Nullable Map<ResourceKey<Level>, SeamLayout> clientLevels;
	/** The cube levels of the running server. Filled as each level is made, emptied when the server stops. */
	private static final Map<ResourceKey<Level>, SeamLayout> SERVER_LEVELS = new ConcurrentHashMap<>();
	/**
	 * Layouts of levels that hold a recorded cube without its generator, such as the levels of a Flashback replay. Only
	 * the tracking of chunks and entities across seams reads them, see {@link #forTracking}. Copied on write: the reads
	 * are frequent and the writes rare.
	 */
	private static volatile Map<ServerLevel, SeamLayout> recorded = Map.of();
	private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();

	/** The layout that {@link #withActive} set for this thread. A null layout says that the code works for a generator without a cube. */
	private record Scope(@Nullable SeamLayout layout) {}

	/** Below the floor of the Nether, the vanilla heights of its gradients go on one block per block of depth. */
	private static final int NETHER_DEPTH_SPAN = 128;
	/** Height of the Nether cave, from its floor to the top of its bedrock roof, as in vanilla. */
	private static final int NETHER_CAVE_HEIGHT = 128;
	/** How much smaller than the overworld face the Nether face is at its lava sea, see {@link #nether}. */
	private static final int NETHER_SCALE = 2;
	/** The vanilla lava sea level of the Nether. */
	private static final int NETHER_LAVA_LEVEL = 32;
	/**
	 * The least radius of the Nether floor. The Nether of a cube smaller than Dwarf Planet keeps this size, wider than
	 * half its overworld face, so that its fortress has room.
	 */
	private static final int MIN_NETHER_RADIUS = 16;

	public final int radius;
	public final int centerY;
	/** The storage Y of the top of a face: the overworld surface, or the floor of the Nether. */
	public final int surfaceY;
	/** Height of the open space above the top of a face that the region of the face holds. */
	public final int openHeight;
	/** True for the Nether, whose 3D terrain noise is read in the frame of each face, see {@link SeamDensity}. */
	public final boolean nether;
	private final int edgeRounding;
	public final SeamFold fold;
	public final CubeGravity gravity;
	public final int innerBedrockRadius;
	/** Depths under the surface of the top of the deepslate and of the bedrock core, see {@link CubePlanetMath#vanillaDepth}. */
	public final int deepslateDepth;
	public final int coreDepth;
	/** Distance between region centers. A wedge is 2(R + open height) + 1 blocks wide at the top, and region edges are chunk-aligned. */
	public final int spacing;
	private int overworldRadius;
	private Shape shape;
	/** The land setting of the cube, see {@link CubeSettings#land}. The Nether has no sea, so it keeps 0. */
	private int land;
	/** The blocks of a flat cube, or null for the terrain of the noise. */
	private dev.cubism.worldgen.@Nullable FlatLayers flat;
	private final int[][] rotations = new int[FACES.length + 1][];
	private final int[][][] motions = new int[FACES.length + 1][FACES.length + 1][];
	/** Filled on first use. The search over the 48 rotations ran for each block a collision read across a seam (#19). */
	private final @Nullable OctahedralGroup[][] blockRotations = new OctahedralGroup[FACES.length + 1][FACES.length + 1];

	/** The overworld cube of a size with the default rounding and layers. */
	public SeamLayout(int diameterChunks) {
		this(diameterChunks, CubePlanetMath.DEFAULT_EDGE_ROUNDING, CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH, CubePlanetMath.DEFAULT_CORE_DEPTH);
	}

	public SeamLayout(int diameterChunks, int edgeRounding, int deepslateDepth, int coreDepth) {
		this(
			CubePlanetMath.getRadiusBlocks(diameterChunks), CubePlanetMath.TOP_SURFACE_Y,
			CubePlanetMath.BUILD_TOP_Y - CubePlanetMath.TOP_SURFACE_Y,
			CubePlanetMath.getInnerBedrockRadius(diameterChunks, coreDepth), deepslateDepth, edgeRounding, false
		);
		this.shape = new Shape(diameterChunks, edgeRounding, deepslateDepth, coreDepth, false);
	}

	/**
	 * What a client needs to build the same layout as the server: the size, rounding and layers of an overworld cube,
	 * and whether the layout is the Nether made from that cube. The land and flat settings only shape generation.
	 */
	public record Shape(int diameterChunks, int edgeRounding, int deepslateDepth, int coreDepth, boolean nether) {}

	public static SeamLayout of(Shape shape) {
		SeamLayout cube = new SeamLayout(shape.diameterChunks(), shape.edgeRounding(), shape.deepslateDepth(), shape.coreDepth());
		return shape.nether() ? nether(cube) : cube;
	}

	public Shape shape() {
		return this.shape;
	}

	public static SeamLayout of(CubeSettings settings) {
		int[] depths = settings.layerDepths();
		SeamLayout layout = new SeamLayout(settings.diameterChunks(), settings.edgeRounding(), depths[0], depths[1]);
		// A flat cube has no sea, so the land setting would only move the ocean biomes.
		layout.land = settings.flat().isPresent() ? 0 : settings.land();
		layout.flat = settings.flat().orElse(null);
		return layout;
	}

	private SeamLayout(int radius, int surfaceY, int openHeight, int innerBedrockRadius, int deepslateDepth, int edgeRounding, boolean nether) {
		this.nether = nether;
		// The lower bound keeps the vanilla sea level, one block under the surface, on the rounded part of the contour,
		// where seaLevelAt can solve it.
		this.edgeRounding = Math.clamp(edgeRounding, CubePlanetMath.MIN_EDGE_ROUNDING, CubePlanetMath.MAX_EDGE_ROUNDING);
		this.radius = radius;
		this.overworldRadius = radius;
		this.surfaceY = surfaceY;
		this.centerY = surfaceY - radius;
		this.openHeight = openHeight;
		this.innerBedrockRadius = innerBedrockRadius;
		this.coreDepth = radius - innerBedrockRadius;
		this.deepslateDepth = Math.clamp(deepslateDepth, 1, this.coreDepth - 1);
		this.spacing = (Math.floorDiv(this.radius + openHeight, 16) + 1) * 32;
		for (int i = 0; i < FACES.length; i++) {
			this.rotations[i] = rotation(FACES[i]);
		}
		this.rotations[SPACE] = rotation(Direction.UP);
		for (int from = 0; from < this.motions.length; from++) {
			for (int to = 0; to < this.motions.length; to++) {
				this.motions[from][to] = this.computeMotion(from, to);
			}
		}
		this.fold = new SeamFold(this);
		this.gravity = new CubeGravity(this);
	}

	/**
	 * The Nether of a cube world: a netherrack core whose faces carry the vanilla Nether cave, from the floor at storage
	 * Y 0 to the roof at 128. Portals map a position on a face to half its distance from the face center, so the core
	 * is sized for the Nether face at the lava sea to be half as wide as the overworld face.
	 */
	public static SeamLayout nether(SeamLayout overworld) {
		int radius = Math.max(MIN_NETHER_RADIUS, overworld.radius / NETHER_SCALE - NETHER_LAVA_LEVEL);
		SeamLayout nether = new SeamLayout(radius, 0, NETHER_CAVE_HEIGHT, Math.max(1, radius - NETHER_DEPTH_SPAN), NETHER_DEPTH_SPAN / 2, CubePlanetMath.MIN_EDGE_ROUNDING, true);
		nether.overworldRadius = overworld.radius;
		Shape cube = overworld.shape;
		nether.shape = new Shape(cube.diameterChunks(), cube.edgeRounding(), cube.deepslateDepth(), cube.coreDepth(), true);
		return nether;
	}

	/**
	 * The storage Y of a vanilla Y. Ores, carvers, structures and the deepslate rule pick their heights in vanilla Y,
	 * and the crust bands stretch them to the layers of this cube. Above the surface the two are the same.
	 */
	public int storageY(int vanillaY) {
		int depth = this.surfaceY - vanillaY;
		return depth <= 0 ? vanillaY : this.surfaceY - Math.round(CubePlanetMath.crustDepth(depth, this.deepslateDepth, this.coreDepth));
	}

	/** The radius of the overworld cube that this cube belongs to. */
	public int overworldRadius() {
		return this.overworldRadius;
	}

	/** Blocks that a portal exit stays inside the edges of its face, so that a new portal and its platform fit on the face. */
	private static final int PORTAL_EDGE_MARGIN = 8;

	/**
	 * Where a portal of the overworld or the Nether leads in this level, for an entity at a storage position of
	 * {@code from}: the same face, with the position on the face scaled by {@link #NETHER_SCALE} about the face center.
	 * The Nether face is wider than half the overworld face above the lava sea, so its outer part maps past the edge of
	 * the overworld face. The exit is then moved in to the edge, as vanilla moves an exit in to the world border.
	 */
	public BlockPos portalExit(SeamLayout from, double x, double y, double z) {
		return BlockPos.containing(this.portalPosition(from, x - 0.5, y, z - 0.5).add(0.5, 0.0, 0.5));
	}

	/** The exact position that {@link #portalExit} maps to, for a position of {@code from} that is not a block. */
	public Vec3 portalPosition(SeamLayout from, double x, double y, double z) {
		int face = from.faceIndexAt(Mth.floor(x + 0.5));
		double scale = this.nether ? 1.0 / NETHER_SCALE : NETHER_SCALE;
		// The face width at the lava sea, which is also where most portals in the Nether stand.
		double limit = (this.nether ? this.radius + NETHER_LAVA_LEVEL : this.radius) - PORTAL_EDGE_MARGIN;
		double u = Math.clamp((x - from.offsetX(face)) * scale, -limit, limit);
		double v = Math.clamp(z * scale, -limit, limit);
		return new Vec3(this.offsetX(face) + u, y, v);
	}

	/**
	 * The layout that {@link #withActive} set for this thread, or null. Code that runs for a generator but does not
	 * get it, such as the chunk choice of a structure placement, reads its cube here.
	 */
	public static @Nullable SeamLayout active() {
		Scope scope = SCOPE.get();
		return scope != null ? scope.layout() : null;
	}

	/**
	 * Runs {@code action} with {@code layout} as the active layout of this thread only, see {@link #active}. The
	 * Customize screen uses it to generate structures for the settings that it shows, while no level exists.
	 */
	public static <T> T withActive(@Nullable SeamLayout layout, Supplier<T> action) {
		Scope before = SCOPE.get();
		SCOPE.set(new Scope(layout));
		try {
			return action.get();
		} finally {
			SCOPE.set(before);
		}
	}

	/**
	 * The cube of a generator. A seam generator that made no random state yet, such as the one of the Customize screen,
	 * has the layout of {@link #withActive}.
	 */
	public static @Nullable SeamLayout of(ChunkGenerator generator) {
		if (!(generator instanceof NoiseBasedChunkGenerator noise) || !isSeam(noise)) {
			return null;
		}
		SeamLayout own = ((CubeSettings.Holder) (Object) noise).cubism$layout();
		return own != null ? own : active();
	}

	/** True for a generator whose settings store a cube in seam regions. */
	public static boolean isSeam(NoiseBasedChunkGenerator generator) {
		return generator.generatorSettings().is(CubismMod.SEAM_SETTINGS) || isNether(generator);
	}

	public static boolean isNether(NoiseBasedChunkGenerator generator) {
		return generator.generatorSettings().is(CubismMod.NETHER_SEAM_SETTINGS);
	}

	/** The layout of a level whose generator stores the cube in seam regions, or null for any other level. */
	public static @Nullable SeamLayout of(ServerLevel level) {
		return of(level.getChunkSource().getGenerator());
	}

	/** The layout of a level of the running server by its key, for code that has no level, such as map data. */
	public static @Nullable SeamLayout ofServerLevel(ResourceKey<Level> dimension) {
		return SERVER_LEVELS.get(dimension);
	}

	public static void registerServerLevel(ServerLevel level) {
		SeamLayout layout = of(level);
		if (layout != null) {
			SERVER_LEVELS.put(level.dimension(), layout);
		}
	}

	public static void clearServerLevels() {
		SERVER_LEVELS.clear();
		recorded = Map.of();
	}

	/**
	 * The layout for the tracking of chunks and entities across seams: that of the level, or a recorded one. A replay
	 * sends the recorded chunks of every face, and its levels have no cube generator. The rest of the server code also
	 * reads the generator, so it keeps to {@link #of(ServerLevel)}.
	 */
	public static @Nullable SeamLayout forTracking(Level level) {
		SeamLayout layout = of(level);
		if (layout != null || !(level instanceof ServerLevel serverLevel)) {
			return layout;
		}
		Map<ServerLevel, SeamLayout> recorded = SeamLayout.recorded;
		return recorded.isEmpty() ? null : recorded.get(serverLevel);
	}

	/** Sets the layout of a level that holds a recorded cube, or removes it with null. See {@link #forTracking}. */
	public static synchronized void setRecorded(ServerLevel level, @Nullable SeamLayout layout) {
		Map<ServerLevel, SeamLayout> next = new java.util.HashMap<>(recorded);
		if (layout == null) {
			next.remove(level);
		} else {
			next.put(level, layout);
		}
		recorded = Map.copyOf(next);
	}

	/** The cube levels that the server sent to this client, or null. The client sets them on join and clears them on leave. */
	public static void setClient(@Nullable Map<ResourceKey<Level>, SeamLayout> levels) {
		clientLevels = levels == null ? null : Map.copyOf(levels);
	}

	/** True once this client knows every cube level of the server, so a client level without a layout has no cube. */
	public static boolean clientLevelsKnown() {
		return clientLevels != null;
	}

	/** The layout of a server or client level, or null when the level has no seams. */
	public static @Nullable SeamLayout of(Level level) {
		if (level instanceof ServerLevel serverLevel) {
			return of(serverLevel);
		}
		if (!level.isClientSide()) {
			return null;
		}
		Map<ResourceKey<Level>, SeamLayout> levels = clientLevels;
		return levels == null ? null : levels.get(level.dimension());
	}

	/** Row-major 3x3 matrix of the rotation that turns the UP face onto {@code face}. */
	private static int[] rotation(Direction face) {
		return switch (face) {
			case UP -> new int[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
			case DOWN -> new int[] {-1, 0, 0, 0, -1, 0, 0, 0, 1};
			case SOUTH -> new int[] {1, 0, 0, 0, 0, -1, 0, 1, 0};
			case NORTH -> new int[] {1, 0, 0, 0, 0, 1, 0, -1, 0};
			case EAST -> new int[] {0, 1, 0, -1, 0, 0, 0, 0, 1};
			case WEST -> new int[] {0, -1, 0, 1, 0, 0, 0, 0, 1};
		};
	}

	public int[] rotation(int faceIndex) {
		return this.rotations[faceIndex];
	}

	public int offsetX(int faceIndex) {
		return faceIndex == SPACE ? SPACE_X : faceIndex * this.spacing;
	}

	/** True when this cube has a space region: the overworld. The Nether has a roof. */
	public boolean hasSpace() {
		return !this.nether;
	}

	public boolean inSpace(int storageX, int storageZ) {
		return this.hasSpace() && Math.abs(storageX - SPACE_X) < SPACE_HALF && Math.abs(storageZ) < SPACE_HALF;
	}

	/** The region of a storage X: {@link #SPACE}, else the face strip, clamped to a valid face as {@link #faceIndexAt}. */
	public int regionOfX(int storageX) {
		return this.hasSpace() && Math.abs(storageX - SPACE_X) < SPACE_HALF ? SPACE : this.faceIndexAt(storageX);
	}

	/** The region of a storage column: a face index, {@link #SPACE}, or -1 for none. */
	public int regionAt(int storageX, int storageZ) {
		return this.inRegion(storageX, storageZ) ? this.faceIndexAt(storageX) : this.inSpace(storageX, storageZ) ? SPACE : -1;
	}

	/** Face region that contains storage X. The result is clamped to a valid face. */
	public int faceIndexAt(int storageX) {
		int index = Math.floorDiv(storageX + this.spacing / 2, this.spacing);
		return Math.clamp(index, 0, FACES.length - 1);
	}

	/** The fold that carries a storage column past an edge of its face, or null for a column on the face or past a corner. */
	public SeamFold.@Nullable Fold foldOfColumn(int storageX, int storageZ) {
		if (!this.inRegion(storageX, storageZ)) {
			return null;
		}
		int face = this.faceIndexAt(storageX);
		int x = storageX - this.offsetX(face);
		boolean beyondX = Math.abs(x) > this.radius;
		boolean beyondZ = Math.abs(storageZ) > this.radius;
		if (beyondX == beyondZ) {
			return null;
		}
		int edge = beyondX ? (x > 0 ? 0 : 1) : (storageZ > 0 ? 2 : 3);
		return this.fold.get(face, edge);
	}

	/**
	 * True for a chunk that stays empty: in space, or touching no face region. A region-less chunk would hold only
	 * what the wedge clearing erases, and a view distance past the region loads many of them (issue #28).
	 */
	public boolean emptyChunk(ChunkPos pos) {
		if (this.inSpace(pos.getMiddleBlockX(), pos.getMiddleBlockZ())) {
			return true;
		}
		return !this.inRegion(pos.getMinBlockX(), pos.getMinBlockZ()) && !this.inRegion(pos.getMaxBlockX(), pos.getMinBlockZ())
			&& !this.inRegion(pos.getMinBlockX(), pos.getMaxBlockZ()) && !this.inRegion(pos.getMaxBlockX(), pos.getMaxBlockZ());
	}

	/** Blocks under the wedge floor that a chunk still generates, for the caves and aquifers next to the wedge wall. */
	private static final int WEDGE_FLOOR_MARGIN = 16;

	/**
	 * The storage Y, a section boundary, from which a chunk generates its terrain and biomes: a little under the lowest
	 * wedge floor in it. Everything under the floor is cleared, and near the side of a face region the floor is high.
	 * {@link Integer#MIN_VALUE} for a chunk that generates its whole column.
	 */
	public int generationFloor(ChunkPos pos) {
		if (this.nether || !this.inRegion(pos.getMiddleBlockX(), pos.getMiddleBlockZ())) {
			return Integer.MIN_VALUE;
		}
		int offset = this.offsetX(this.faceIndexAt(pos.getMiddleBlockX()));
		int across = Math.max(
			distanceFromZero(pos.getMinBlockX() - offset, pos.getMaxBlockX() - offset), distanceFromZero(pos.getMinBlockZ(), pos.getMaxBlockZ())
		);
		return Math.floorDiv(this.centerY + across - WEDGE_FLOOR_MARGIN, 16) * 16;
	}

	private static int distanceFromZero(int min, int max) {
		return min > 0 ? min : max < 0 ? -max : 0;
	}

	public boolean inRegion(int storageX, int storageZ) {
		int index = Math.floorDiv(storageX + this.spacing / 2, this.spacing);
		return index >= 0 && index < FACES.length && Math.abs(storageZ) < this.spacing / 2;
	}

	/**
	 * Writes the point of the rounded cube surface over a storage column into {@code out}, centered on the cube. Noise
	 * that vanilla reads at the x and z of a column reads here instead, so that it goes on across an edge.
	 */
	public void surfacePoint(int storageX, int storageZ, double[] out) {
		int[] cube = new int[3];
		this.toCube(this.faceIndexAt(storageX), storageX, this.surfaceY, storageZ, cube);
		CubePlanetMath.roundedCubeSurfacePoint(cube[0], cube[1] - this.centerY, cube[2], this.radius, this.edgeRounding(), out);
	}

	/** Writes the cube position of a storage position of the given face into {@code out}. */
	public void toCube(int faceIndex, int sx, int sy, int sz, int[] out) {
		int[] m = this.rotations[faceIndex];
		int x = sx - this.offsetX(faceIndex);
		int y = sy - this.centerY;
		out[0] = m[0] * x + m[1] * y + m[2] * sz;
		out[1] = m[3] * x + m[4] * y + m[5] * sz + this.centerY;
		out[2] = m[6] * x + m[7] * y + m[8] * sz;
	}

	/** Writes the storage position of a cube position, in the region of the given face, into {@code out}. */
	public void toStorage(int faceIndex, int cx, int cy, int cz, int[] out) {
		int[] m = this.rotations[faceIndex];
		int y = cy - this.centerY;
		out[0] = m[0] * cx + m[3] * y + m[6] * cz + this.offsetX(faceIndex);
		out[1] = m[1] * cx + m[4] * y + m[7] * cz + this.centerY;
		out[2] = m[2] * cx + m[5] * y + m[8] * cz;
	}

	/**
	 * The cube position, in the convention of the F3 screen, of a continuous storage position in the region of the
	 * given face: centered on the cube, the same axes on every face. The center of the cube is the center of a block.
	 */
	public Vec3 storageToCube(int faceIndex, double x, double y, double z) {
		int[] m = this.rotations[faceIndex];
		double lx = x - this.offsetX(faceIndex) - 0.5;
		double ly = y - this.centerY - 0.5;
		double lz = z - 0.5;
		return new Vec3(
			m[0] * lx + m[1] * ly + m[2] * lz + 0.5,
			m[3] * lx + m[4] * ly + m[5] * lz + 0.5,
			m[6] * lx + m[7] * ly + m[8] * lz + 0.5
		);
	}

	/** The cube position of a continuous storage position, or null when it lies in no region. */
	public @Nullable Vec3 storageToCube(Vec3 storage) {
		int region = this.regionAt(Mth.floor(storage.x), Mth.floor(storage.z));
		return region < 0 ? null : this.storageToCube(region, storage.x, storage.y, storage.z);
	}

	/**
	 * The storage position of a cube position in the convention of {@link #storageToCube}: in the region of the face
	 * that owns it, or in space where an entity there would move to space (see {@link #spaceHandoff}).
	 */
	public Vec3 cubeToStorage(double cx, double cy, double cz) {
		double x = cx - 0.5;
		double y = cy - 0.5;
		double z = cz - 0.5;
		int face = dominantFace(x, y, z);
		if (this.hasSpace() && (Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))) > this.stratosphereTop() + SPACE_LEAVE_HEIGHT
			|| !this.storable(face, new Vec3(x, y, z), STRIP_LEAVE_MARGIN))) {
			face = SPACE;
		}
		int[] m = this.rotations[face];
		return new Vec3(
			m[0] * x + m[3] * y + m[6] * z + this.offsetX(face) + 0.5,
			m[1] * x + m[4] * y + m[7] * z + this.centerY + 0.5,
			m[2] * x + m[5] * y + m[8] * z + 0.5
		);
	}

	/**
	 * A storage position for reads of biome and sky: a position of space moves into the region of the face that owns
	 * it, at most as high as the top of the stratosphere. Space chunks are the void biome, which has a dark sky, but
	 * an entity that falls through space still has the sky and the biome of the face under it. Other positions stay.
	 */
	public Vec3 ownerStorage(Vec3 storage) {
		if (this.regionAt(Mth.floor(storage.x), Mth.floor(storage.z)) != SPACE) {
			return storage;
		}
		Vec3 p = this.cubeOffset(SPACE, storage.x, storage.y, storage.z);
		// A face region is only this wide, whatever the build height is: a lateral coordinate past it lands in the next region.
		double top = Math.min(this.stratosphereTop(), this.spacing / 2.0 - 1.0);
		// Only the part past the core is scaled. The local time follows the direction of that part (see CubeTime.surfaceNormal),
		// so the owner position has the local time of the position, and no edge of a face lies between them.
		double inner = this.radius - CubeTime.EDGE_BLEND;
		double cx = Mth.clamp(p.x, -inner, inner);
		double cy = Mth.clamp(p.y, -inner, inner);
		double cz = Mth.clamp(p.z, -inner, inner);
		double ex = p.x - cx;
		double ey = p.y - cy;
		double ez = p.z - cz;
		double excess = Math.max(Math.abs(ex), Math.max(Math.abs(ey), Math.abs(ez)));
		double scale = excess > top - inner ? (top - inner) / excess : 1.0;
		double x = cx + ex * scale;
		double y = cy + ey * scale;
		double z = cz + ez * scale;
		int face = dominantFace(x, y, z);
		int[] m = this.rotations[face];
		return new Vec3(
			m[0] * x + m[3] * y + m[6] * z + this.offsetX(face) + 0.5,
			m[1] * x + m[4] * y + m[7] * z + this.centerY + 0.5,
			m[2] * x + m[5] * y + m[8] * z + 0.5
		);
	}

	/**
	 * Face that owns a cube position. Positions on a diagonal between faces go to the first face in the order
	 * Y, X, Z, so that every position has exactly one owner.
	 */
	public int ownerFace(int cx, int cy, int cz) {
		int x = cx;
		int y = cy - this.centerY;
		int z = cz;
		return dominantFace(x, y, z);
	}

	/** Face index of the axis with the largest magnitude, with ties broken in the order Y, X, Z. */
	private static int dominantFace(double x, double y, double z) {
		double ax = Math.abs(x);
		double ay = Math.abs(y);
		double az = Math.abs(z);
		Direction face;
		if (ay >= ax && ay >= az) {
			face = y >= 0 ? Direction.UP : Direction.DOWN;
		} else if (ax >= az) {
			face = x > 0 ? Direction.EAST : Direction.WEST;
		} else {
			face = z > 0 ? Direction.SOUTH : Direction.NORTH;
		}
		return indexOf(face);
	}

	/**
	 * The rigid motion {@code s_to = R s_from + t} from the storage frame of one face to the storage frame of
	 * another, for continuous positions. Returns {@code {R (row-major, 9 values), t (3 values)}}. The block map of
	 * {@link #toCube} and {@link #toStorage} sends block s to block {@code R s + t0}. A block fills
	 * {@code [s, s + 1)}, so on each axis that R negates, a continuous position needs one more block than t0. The array
	 * is shared by all callers and must not be changed.
	 */
	public int[] motion(int fromFace, int toFace) {
		return this.motions[fromFace][toFace];
	}

	/** The block rotation of the face motion between two faces, for shapes that turn about the block center. */
	public OctahedralGroup blockRotation(int fromFace, int toFace) {
		OctahedralGroup cached = this.blockRotations[fromFace][toFace];
		if (cached != null) {
			return cached;
		}
		int[] m = this.motion(fromFace, toFace);
		for (OctahedralGroup group : OctahedralGroup.values()) {
			Vector3i x = group.rotate(new Vector3i(1, 0, 0));
			Vector3i y = group.rotate(new Vector3i(0, 1, 0));
			Vector3i z = group.rotate(new Vector3i(0, 0, 1));
			if (x.x == m[0] && x.y == m[3] && x.z == m[6] && y.x == m[1] && y.y == m[4] && y.z == m[7] && z.x == m[2] && z.y == m[5] && z.z == m[8]) {
				this.blockRotations[fromFace][toFace] = group;
				return group;
			}
		}
		throw new IllegalStateException("The face motion is not a block rotation");
	}

	/** The motion from the face region of storage X {@code fromX} to that of {@code toX}. */
	public int[] motionBetween(int fromX, int toX) {
		return this.motions[this.faceIndexAt(fromX)][this.faceIndexAt(toX)];
	}

	/** True when two faces meet at an edge: they differ and are not opposite. */
	public boolean sharesSeam(int face, int other) {
		return other != face && this.motions[face][other][4] != -1;
	}

	/**
	 * How far a continuous storage position lies past the wedge of the given face, along the face, measured from the
	 * diagonal: negative inside the wedge. The center of the cube is the center of a block, as in the wedge test.
	 */
	public double pastWedge(int face, double x, double y, double z) {
		return Math.max(Math.abs(x - this.offsetX(face) - 0.5), Math.abs(z - 0.5)) - (y - this.centerY - 0.5);
	}

	private int[] computeMotion(int fromFace, int toFace) {
		int[] a = this.rotations[toFace];
		int[] b = this.rotations[fromFace];
		int[] m = new int[12];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				int sum = 0;
				for (int k = 0; k < 3; k++) {
					sum += a[k * 3 + i] * b[k * 3 + j];
				}
				m[i * 3 + j] = sum;
			}
		}
		int[] from = {this.offsetX(fromFace), this.centerY, 0};
		int[] to = {this.offsetX(toFace), this.centerY, 0};
		for (int i = 0; i < 3; i++) {
			int t = to[i];
			int rowSum = 0;
			for (int j = 0; j < 3; j++) {
				t -= m[i * 3 + j] * from[j];
				rowSum += m[i * 3 + j];
			}
			m[9 + i] = rowSum < 0 ? t + 1 : t;
		}
		return m;
	}

	/**
	 * The face that a continuous storage position crosses into, or -1 when the position is still in its own wedge
	 * or less than {@code margin} blocks past it. The margin keeps an entity on the diagonal from crossing back and
	 * forth: after a crossing, it is that far inside the new wedge.
	 */
	public int crossingFace(double x, double y, double z, double margin) {
		int bx = Mth.floor(x);
		int bz = Mth.floor(z);
		if (!this.inRegion(bx, bz)) {
			return -1;
		}
		int face = this.faceIndexAt(bx);
		// Relative to the center of the cube, which is the center of a block in the integer wedge test.
		if (this.pastWedge(face, x, y, z) <= margin) {
			return -1;
		}
		double cx = x - this.offsetX(face) - 0.5;
		double cy = y - this.centerY - 0.5;
		double cz = z - 0.5;
		int[] m = this.rotations[face];
		int owner = dominantFace(
			m[0] * cx + m[1] * cy + m[2] * cz,
			m[3] * cx + m[4] * cy + m[5] * cz,
			m[6] * cx + m[7] * cy + m[8] * cz
		);
		return owner == face ? -1 : owner;
	}

	/**
	 * The position of a continuous storage position of a region relative to the cube center, in the cube frame. The
	 * center of the cube is the center of a block, as in {@link #crossingFace}.
	 */
	public Vec3 cubeOffset(int region, double x, double y, double z) {
		int[] m = this.rotations[region];
		double lx = x - this.offsetX(region) - 0.5;
		double ly = y - this.centerY - 0.5;
		double lz = z - 0.5;
		return new Vec3(m[0] * lx + m[1] * ly + m[2] * lz, m[3] * lx + m[4] * ly + m[5] * lz, m[6] * lx + m[7] * ly + m[8] * lz);
	}

	/** The box level of the top of the storage, relative to the cube center: the top of the stratosphere. */
	public double stratosphereTop() {
		return CubePlanetMath.BUILD_TOP_Y - this.centerY - 0.5;
	}

	/** Blocks that the body of the horizon test is smaller than the ground, so hills and trees over the horizon stay in view. */
	private static final double HORIZON_SLACK = 64.0;

	/**
	 * False when the planet hides a whole face from a camera at {@code c}, relative to the cube center in the cube frame.
	 * The ground is a rounded cube, which is convex: a point of the ground can be seen when its normal {@code n} has
	 * {@code n.c} over the support {@code h(n)} of the body. The normals of the ground of a face are the ones that
	 * lean to the face axis at least as much as to any other axis, so it tests the corners and the edge centers of that
	 * cone of normals, and the direction of the camera inside it.
	 */
	public boolean faceCanBeSeen(int face, Vec3 c) {
		double reach = Math.max(Math.abs(c.x), Math.max(Math.abs(c.y), Math.abs(c.z)));
		if (reach <= this.radius) {
			return true;
		}
		Vec3 down = this.faceDown(face);
		double[] axis = {-down.x, -down.y, -down.z};
		double[] camera = {c.x, c.y, c.z};
		int a = Math.abs(axis[0]) > 0.5 ? 0 : Math.abs(axis[1]) > 0.5 ? 1 : 2;
		int b = (a + 1) % 3;
		int d = (a + 2) % 3;
		double sign = axis[a] > 0.0 ? 1.0 : -1.0;
		double core = this.radius - CubeTime.EDGE_BLEND - HORIZON_SLACK;
		double edge = CubeTime.EDGE_BLEND;
		for (int i = 0; i < 10; i++) {
			double[] n = new double[3];
			n[a] = sign;
			if (i < 9) {
				n[b] = i % 3 - 1;
				n[d] = i / 3 - 1;
			} else {
				// The direction of the camera, put inside the cone.
				double along = Math.max(sign * camera[a], 1.0E-9);
				n[b] = Math.clamp(camera[b] / along, -1.0, 1.0);
				n[d] = Math.clamp(camera[d] / along, -1.0, 1.0);
			}
			double length = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
			double support = core * (Math.abs(n[0]) + Math.abs(n[1]) + Math.abs(n[2])) / length + edge;
			if ((n[0] * camera[0] + n[1] * camera[1] + n[2] * camera[2]) / length > support) {
				return true;
			}
		}
		return false;
	}

	/** The pull of a face, straight down in its frame, in the cube frame: where a Steadfast lock pulls in space. */
	public Vec3 faceDown(int face) {
		int[] m = this.rotations[face];
		return new Vec3(-m[1], -m[4], -m[7]);
	}

	/**
	 * Where an entity whose center is at a storage position of a region moves for space, or -1 when it stays. Above
	 * the top of the storage, or near the edge of its strip, an entity on a face moves into space. In space it comes
	 * back once it is low enough and the face can store it well inside the strip: the face that owns its position, or
	 * {@code lockedFace} for a Steadfast lock. The gaps between the two limits keep it from moving back and forth.
	 * {@code slack} widens the limits to leave, for the server, which only follows a player that its client moved.
	 */
	public int spaceHandoff(int region, double x, double y, double z, int lockedFace, double slack) {
		if (region < 0 || !this.hasSpace()) {
			return -1;
		}
		Vec3 p = this.cubeOffset(region, x, y, z);
		double level = Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z)));
		if (region != SPACE) {
			return level > this.stratosphereTop() + SPACE_LEAVE_HEIGHT + slack || !this.storable(region, p, STRIP_LEAVE_MARGIN - slack) ? SPACE : -1;
		}
		if (level >= this.stratosphereTop() + SPACE_RETURN_HEIGHT) {
			return -1;
		}
		int face = lockedFace >= 0 ? lockedFace : dominantFace(p.x, p.y, p.z);
		return this.storable(face, p, STRIP_RETURN_MARGIN) ? face : -1;
	}

	/** The region that a crossing to {@code face} moves an entity at a storage position to: the face, or space when the face cannot store it. */
	public int crossingTarget(int region, int face, double x, double y, double z) {
		return this.hasSpace() && !this.storable(face, this.cubeOffset(region, x, y, z), STRIP_LEAVE_MARGIN) ? SPACE : face;
	}

	/**
	 * The second largest distance from the cube center along an axis at which an entity moves to space, whatever its
	 * height: the side limit of {@link #storable} for the face it is over. Near an edge it is far under the stratosphere.
	 */
	public double sideSpaceLevel() {
		return this.spacing / 2.0 - STRIP_LEAVE_MARGIN;
	}

	/** True when a face stores a position relative to the cube center more than {@code margin} blocks inside its strip. */
	private boolean storable(int face, Vec3 p, double margin) {
		int[] m = this.rotations[face];
		double u = m[0] * p.x + m[3] * p.y + m[6] * p.z;
		double w = m[2] * p.x + m[5] * p.y + m[8] * p.z;
		return Math.max(Math.abs(u), Math.abs(w)) < this.spacing / 2.0 - margin;
	}

	public static int indexOf(Direction face) {
		for (int i = 0; i < FACES.length; i++) {
			if (FACES[i] == face) {
				return i;
			}
		}
		throw new IllegalArgumentException(face.toString());
	}

	/** A structure whose middle lies deeper below the top of a face than this folds about a hinge at its depth. */
	private static final int UNDERGROUND = 32;

	/** Blocks before an edge at which the faces behind its far side start to load for a viewer. */
	private static final int CROSSING_LEAD = 96;

	/**
	 * The depth of the hinge for a structure whose middle is at {@code y}, or 0 for a structure on the surface (see
	 * {@link SeamFold.Fold#atDepth}). In the Nether every structure is inside the cave, so it folds about the diagonal
	 * at its height, which is a negative depth. A fold about the edge of the floor would open a gap as wide as the height.
	 */
	public int hingeDepth(int y) {
		int depth = this.surfaceY - y;
		if (this.nether) {
			return depth;
		}
		return depth > UNDERGROUND ? depth : 0;
	}

	/**
	 * Whether a piece of a structure, laid out on the flat plane of a face, cannot be folded without a cut: it lies in
	 * the corner past two edges, which has no ground on any face, or it is {@code tall} and lies on both sides of an
	 * edge row. The fold opens a gap above an edge, so a tall piece there would show a cut. An underground piece folds
	 * about the diagonal at its depth, which cuts a piece of any height along the diagonal, so only the corner counts
	 * for it, and the corner starts at the hinge.
	 */
	public boolean splitsAtEdge(BoundingBox box, boolean tall) {
		int offset = this.offsetX(this.faceIndexAt((box.minX() + box.maxX()) / 2));
		int depth = this.hingeDepth((box.minY() + box.maxY()) / 2);
		int r = this.radius - depth;
		int minX = box.minX() - offset;
		int maxX = box.maxX() - offset;
		boolean pastX = maxX > r || minX < -r;
		boolean pastZ = box.maxZ() > r || box.minZ() < -r;
		if (pastX && pastZ) {
			return true;
		}
		if (depth != 0) {
			return false;
		}
		boolean straddlesX = maxX > r && minX <= r || minX < -r && maxX >= -r;
		boolean straddlesZ = box.maxZ() > r && box.minZ() <= r || box.minZ() < -r && box.maxZ() >= -r;
		return (straddlesX || straddlesZ) && tall;
	}

	/**
	 * True where storage holds a real block to draw: in the wedge of a face, or in space, whose chunks hold only blocks
	 * that no face has room for. Unlike {@link #insideWedge}, it is true in space, where readers of a face block must
	 * not look.
	 */
	public boolean drawsBlock(int sx, int sy, int sz) {
		return this.insideWedge(sx, sy, sz) || this.inSpace(sx, sz);
	}

	/** True when the storage position is part of the wedge of the face whose region contains it. */
	public boolean insideWedge(int sx, int sy, int sz) {
		if (!this.inRegion(sx, sz)) {
			return false;
		}
		int face = this.faceIndexAt(sx);
		int[] cube = new int[3];
		this.toCube(face, sx, sy, sz, cube);
		return this.ownerFace(cube[0], cube[1], cube[2]) == face;
	}

	/**
	 * Writes into {@code out} where the block that a storage position stands for is stored: the position in the
	 * region of the face that owns its cube position. Outside its wedge, a region holds no real blocks, so readers
	 * near a seam look there instead. Returns false when the position is in no region.
	 */
	public boolean ownerStorage(int sx, int sy, int sz, int[] out) {
		if (!this.inRegion(sx, sz)) {
			return false;
		}
		this.toCube(this.faceIndexAt(sx), sx, sy, sz, out);
		this.toStorage(this.ownerFace(out[0], out[1], out[2]), out[0], out[1], out[2], out);
		return true;
	}

	/**
	 * Writes into {@code out} where a face stores the block that a position of the space region stands for: the
	 * region of the face that owns its cube position. Near an edge, an entity moves into space well under the top of
	 * the storage, while the face still stores the terrain around it. Returns false outside space, and where the
	 * owner face has no room for the position, past its strip.
	 */
	public boolean spaceOwnerStorage(int sx, int sy, int sz, int[] out) {
		if (!this.inSpace(sx, sz)) {
			return false;
		}
		this.toCube(SPACE, sx, sy, sz, out);
		int owner = this.ownerFace(out[0], out[1], out[2]);
		this.toStorage(owner, out[0], out[1], out[2], out);
		return this.inRegion(out[0], out[2]) && this.faceIndexAt(out[0]) == owner;
	}

	public dev.cubism.worldgen.@Nullable FlatLayers flat() {
		return this.flat;
	}

	/** Blocks under the surface at a storage position: 1 for the top block, 0 or less above the ground. */
	public double depthAt(int sx, int sy, int sz) {
		int[] cube = new int[3];
		this.toCube(this.faceIndexAt(sx), sx, sy, sz, cube);
		return -CubePlanetMath.roundedCubeDistance(cube[0], cube[1] - this.centerY, cube[2], this.radius, this.edgeRounding());
	}

	public int land() {
		return this.land;
	}

	/**
	 * The radius of the rounded edges and corners of this cube, which gravity and the camera also follow. The Nether
	 * has the smallest rounding at every setting: its cave noise is flat on each face, and a rounded floor sinks under
	 * storage Y 0. A rounded Nether needs storage below its floor, as the overworld has under its surface.
	 */
	public int edgeRounding() {
		return this.edgeRounding;
	}

	/** True when the storage position maps to a cube position below the rounded cube surface. */
	public boolean belowCubeSurface(int sx, int sy, int sz) {
		int[] cube = new int[3];
		this.toCube(this.faceIndexAt(sx), sx, sy, sz, cube);
		return CubePlanetMath.roundedCubeDistance(cube[0], cube[1] - this.centerY, cube[2], this.radius, this.edgeRounding()) < 0.0;
	}

	/**
	 * The storage Y under which a storage column is sea, for a vanilla sea level. The sea surface is the contour of
	 * the rounded cube at the height of the sea, so it bends over each edge with the terrain, and two faces meet at
	 * the diagonal at the same level. Past the curve of the sea, the column gets the vanilla level for no fluid.
	 */
	public int seaLevelAt(int sx, int sz, int seaLevel) {
		int rounding = this.edgeRounding();
		double core = this.radius - rounding;
		double ex = Math.max(Math.abs(sx - this.offsetX(this.faceIndexAt(sx))) - core, 0.0);
		double ez = Math.max(Math.abs(sz) - core, 0.0);
		double contour = rounding + seaLevel - this.surfaceY;
		double rise = contour * contour - ex * ex - ez * ez;
		return rise < 0.0 ? DimensionType.MIN_Y * 2 : (int) Math.ceil(this.centerY + core + Math.sqrt(rise));
	}

	/** True when a storage column lies over the rounded part of an edge, where {@link #seaLevelAt} drops with the column. */
	public boolean inRoundedEdgeBand(int sx, int sz) {
		return this.nearEdge(sx, sz, this.edgeRounding());
	}

	/**
	 * True when a storage position lies within {@code reach} blocks of the diagonal of its face, measured along the face
	 * at its own height. At the surface this is the column band of {@link #nearEdge}. That band widens by a block for
	 * each block of height, to 34 blocks at the lava sea of the Nether, and this one does not.
	 */
	public boolean nearDiagonal(int sx, int sy, int sz, int reach) {
		if (!this.inRegion(sx, sz)) {
			return false;
		}
		int[] cube = new int[3];
		this.toCube(this.faceIndexAt(sx), sx, sy, sz, cube);
		int a = Math.abs(cube[0]);
		int b = Math.abs(cube[1] - this.centerY);
		int c = Math.abs(cube[2]);
		int high = Math.max(a, Math.max(b, c));
		int middle = a + b + c - high - Math.min(a, Math.min(b, c));
		return high - middle <= reach;
	}

	/** True when a storage column lies within {@code reach} blocks of an edge of its face, measured along the face. */
	public boolean nearEdge(int sx, int sz, int reach) {
		double core = this.radius - reach;
		return Math.abs(sx - this.offsetX(this.faceIndexAt(sx))) > core || Math.abs(sz) > core;
	}

	/**
	 * Adds the chunks of the neighbor faces that a viewer at the storage position can see across a seam. A chunk
	 * counts when part of its wedge is within {@code viewDistance} chunks of the viewer in cube space. The test runs
	 * in the frame of the neighbor face, where the viewer stands outside the wedge, next to the shared edge.
	 */
	public void collectNeighborChunks(int sx, int sy, int sz, int viewDistance, LongSet out) {
		int region = this.regionAt(sx, sz);
		int face = region < 0 ? this.faceIndexAt(sx) : region;
		int[] cube = new int[3];
		this.toCube(face, sx, sy, sz, cube);
		this.collectAround(face, cube, viewDistance, out);
		if (face == SPACE) {
			return;
		}
		if (this.hasSpace()) {
			this.collectSpace(face, cube, Math.min(viewDistance, SPACE_VIEW_CHUNKS), out);
		}
		// A face is the opposite of the viewer face only until the viewer crosses an edge. The faces behind the neighbor
		// that the viewer is about to cross to join early, so that a crossing does not send a whole face at once.
		for (int g = 0; g < FACES.length; g++) {
			if (g != face && FACES[g] != FACES[face].getOpposite() && this.edgeDistance(g, cube) < CROSSING_LEAD) {
				this.collectAround(g, cube, viewDistance, out);
			}
		}
	}

	/** Blocks from a cube position to the edge that its face shares with the given neighbor face. */
	private int edgeDistance(int neighbor, int[] cube) {
		Direction side = FACES[neighbor];
		return this.radius - (side.getStepX() * cube[0] + side.getStepY() * (cube[1] - this.centerY) + side.getStepZ() * cube[2]);
	}

	/**
	 * Chunks of space that a viewer on a face sees within this many chunks. Space shows only near its lower edge, and
	 * a face viewer loads its chunks only there, as each chunk costs the same as a chunk of ground to send. They let a
	 * viewer see the entities in space, and they are there when the viewer moves into space.
	 */
	private static final int SPACE_VIEW_CHUNKS = 6;

	/** Adds the chunks of space around the cube position of a viewer on a face, when space is within the distance. */
	private void collectSpace(int face, int[] cube, int viewDistance, LongSet out) {
		int reach = viewDistance * 16;
		Vec3 p = new Vec3(cube[0], cube[1] - this.centerY, cube[2]);
		double level = Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z)));
		if (level + reach < this.stratosphereTop() && this.storable(face, p, reach + STRIP_LEAVE_MARGIN)) {
			return;
		}
		int x = cube[0] + SPACE_X;
		int z = cube[2];
		for (int chunkX = Math.floorDiv(x - reach, 16); chunkX <= Math.floorDiv(x + reach, 16); chunkX++) {
			for (int chunkZ = Math.floorDiv(z - reach, 16); chunkZ <= Math.floorDiv(z + reach, 16); chunkZ++) {
				long dx = Math.max(0, Math.abs(x - (chunkX * 16 + 8)) - 8);
				long dz = Math.max(0, Math.abs(z - (chunkZ * 16 + 8)) - 8);
				if (dx * dx + dz * dz <= (long) reach * reach) {
					out.add(ChunkPos.pack(chunkX, chunkZ));
				}
			}
		}
	}

	/** The neighbor chunks of a viewer, as if the viewer stood on the given face at the cube position. In space every face counts. */
	private void collectAround(int face, int[] cube, int viewDistance, LongSet out) {
		int[] viewer = new int[3];
		int reach = viewDistance * 16;
		int top = this.surfaceY + this.openHeight;
		int half = this.spacing / 2;
		for (int g = 0; g < FACES.length; g++) {
			// The opposite face counts too: its wedge meets this one only at the center, so the distance test below keeps it
			// out from the surface of a large cube and lets it in near the core.
			if (face != SPACE && g == face) {
				continue;
			}
			this.toStorage(g, cube[0], cube[1], cube[2], viewer);
			int offset = this.offsetX(g);
			int minChunkX = Math.floorDiv(Math.max(viewer[0] - reach, offset - half), 16);
			int maxChunkX = Math.floorDiv(Math.min(viewer[0] + reach, offset + half - 1), 16);
			int minChunkZ = Math.floorDiv(Math.max(viewer[2] - reach, -half), 16);
			int maxChunkZ = Math.floorDiv(Math.min(viewer[2] + reach, half - 1), 16);
			for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
				for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
					int midX = chunkX * 16 + 8;
					int midZ = chunkZ * 16 + 8;
					long dx = Math.max(0, Math.abs(viewer[0] - midX) - 8);
					long dz = Math.max(0, Math.abs(viewer[2] - midZ) - 8);
					// The wedge floor under the chunk, lowered by the half width of the chunk.
					int floor = this.centerY + Math.max(Math.abs(midX - offset), Math.abs(midZ)) - 8;
					long dy = viewer[1] - Math.clamp(viewer[1], floor, top);
					if (dx * dx + dy * dy + dz * dz <= (long) reach * reach) {
						out.add(ChunkPos.pack(chunkX, chunkZ));
					}
				}
			}
		}
	}
}
