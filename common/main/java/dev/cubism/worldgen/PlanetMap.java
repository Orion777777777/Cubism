package dev.cubism.worldgen;

import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A coarse picture of the surface of the cube for the view from space: for each face a grid of cells, with the height
 * of the ground over the face and its color at the middle of each cell. The terrain is read from the generator in the
 * storage frame of each face, so it matches the world, and it is not generated into chunks.
 *
 * <p>The grid has {@link #CELLS} cells across the face, and {@link #extraCells} more past each edge over the open
 * height: the terrain of a face goes on past its edge up to the diagonal, as far out as it is high.
 *
 * <p>Data layout: for each face, for each cell (u outer, v inner) a short with the height over the top of the face,
 * then three bytes of color, then a byte that is 1 where the biome is cold enough to snow. The borders of the cells
 * are {@link #bounds}, the same along each axis of the face.
 */
public final class PlanetMap {
	public static final int CELLS = 64;
	public static final int BYTES_PER_CELL = 6;
	private static final int MAX_EXTRA_CELLS = 16;
	/** How far past an edge the map reaches: past the highest ground near an edge, well under the open height. */
	private static final int REACH = 128;
	/** Bumped when the bytes of the map change, so that the copy in a world is made again. */
	private static final int VERSION = 4;
	private static final int SNOW_ABOVE = 110;
	/**
	 * The ground of biomes whose top is not grass. The ground goes by biome and not by height, because terrain mods such as
	 * Tectonic raise forests far over the sea and keep stony shores low.
	 */
	private static final Map<String, Integer> GROUND = Map.of(
		"minecraft:stony_shore", 0x8A8A8A, "minecraft:stony_peaks", 0x8A8A8A, "minecraft:windswept_gravelly_hills", 0x8A8A8A,
		"minecraft:desert", 0xD8C690, "minecraft:beach", 0xD8C690,
		"minecraft:badlands", 0xB0623A, "minecraft:eroded_badlands", 0xB0623A, "minecraft:wooded_badlands", 0xA07850,
		"minecraft:mushroom_fields", 0x8C7A8C);
	/** The temperature at and under which a biome snows, as the snowy biomes of shader packs. */
	private static final float COLD = 0.15F;
	/** A thread for each core, under the chunk workers, so that a new world loads its spawn first. */
	private static final ExecutorService WORKER = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors(), task -> {
		Thread thread = new Thread(task, "Cubism planet map");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		return thread;
	});
	private static final Logger LOGGER = LoggerFactory.getLogger("cubism");
	/**
	 * True on a thread that samples the map. A column past an edge then reads the blocks that stand there, and not the
	 * ground of the neighbor face that structures fold onto (see NoiseBasedChunkGeneratorMixin).
	 */
	public static final ThreadLocal<Boolean> SAMPLING = ThreadLocal.withInitial(() -> false);
	private static @Nullable CompletableFuture<byte[]> pending;

	private PlanetMap() {}

	/** The cells past each edge, about as wide as the cells of the face. */
	public static int extraCells(SeamLayout layout) {
		return Math.clamp(Math.ceilDiv(reach(layout) * CELLS, 2 * layout.radius), 1, MAX_EXTRA_CELLS);
	}

	private static int reach(SeamLayout layout) {
		return Math.min(REACH, layout.openHeight);
	}

	/** The borders of the cells along an axis of a face, from the center of the face. */
	public static double[] bounds(SeamLayout layout) {
		int extra = extraCells(layout);
		int radius = layout.radius;
		double[] bounds = new double[CELLS + 2 * extra + 1];
		for (int k = 0; k < extra; k++) {
			bounds[k] = -radius - (double) reach(layout) * (extra - k) / extra;
			bounds[CELLS + 2 * extra - k] = -bounds[k];
		}
		for (int i = 0; i <= CELLS; i++) {
			bounds[extra + i] = -radius + 2.0 * radius * i / CELLS;
		}
		return bounds;
	}

	/**
	 * The map of the overworld of a server. It is made once on the worker threads and kept in the world, because it
	 * comes from the generator and does not change.
	 */
	public static synchronized CompletableFuture<byte[]> of(ServerLevel level) {
		if (pending == null) {
			SeamLayout layout = SeamLayout.of(level);
			Path file = level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve("cubism_planet.bin");
			byte[] kept = read(file, layout);
			if (kept != null) {
				pending = CompletableFuture.completedFuture(kept);
			} else {
				pending = build(level, layout).thenApply(map -> {
					write(file, layout, map);
					return map;
				});
			}
		}
		return pending;
	}

	/** The map kept in the world, or null when there is none of this version and size. */
	private static byte @Nullable [] read(Path file, SeamLayout layout) {
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
			if (in.readInt() != VERSION || in.readInt() != layout.radius || in.readInt() != layout.edgeRounding() || in.readInt() != bounds(layout).length) {
				return null;
			}
			byte[] map = new byte[in.readInt()];
			in.readFully(map);
			return map;
		} catch (IOException e) {
			LOGGER.warn("Could not read the planet map {}", file, e);
			return null;
		}
	}

	private static void write(Path file, SeamLayout layout, byte[] map) {
		try {
			Files.createDirectories(file.getParent());
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
				out.writeInt(VERSION);
				out.writeInt(layout.radius);
				out.writeInt(layout.edgeRounding());
				out.writeInt(bounds(layout).length);
				out.writeInt(map.length);
				out.write(map);
			}
		} catch (IOException e) {
			LOGGER.warn("Could not keep the planet map {}", file, e);
		}
	}

	public static synchronized void clear() {
		pending = null;
	}

	private static CompletableFuture<byte[]> build(ServerLevel level, SeamLayout layout) {
		long start = System.nanoTime();
		double[] bounds = bounds(layout);
		int cells = bounds.length - 1;
		byte[] map = new byte[SeamLayout.FACES.length * cells * cells * BYTES_PER_CELL];
		// A task for each row, so that the faces of tall terrain do not hold up the rest.
		List<CompletableFuture<Void>> rows = new ArrayList<>();
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			for (int i = 0; i < cells; i++) {
				int f = face, row = i;
				rows.add(CompletableFuture.runAsync(() -> row(level, layout, bounds, f, row, map), WORKER));
			}
		}
		return CompletableFuture.allOf(rows.toArray(CompletableFuture[]::new)).thenApply(done -> {
			LOGGER.info("Planet map made in {} ms", (System.nanoTime() - start) / 1_000_000L);
			return map;
		});
	}

	private static void row(ServerLevel level, SeamLayout layout, double[] bounds, int face, int i, byte[] map) {
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		RandomState random = level.getChunkSource().randomState();
		// The caches of a sampler are not shared between threads.
		BiomeResolver biomes = generator.getBiomeSource().createResolver(random.createClimateSampler(SamplerContext.builder().enableCaches().build()));
		int sea = generator.getSeaLevel();
		int cells = bounds.length - 1;
		int at = (face * cells + i) * cells * BYTES_PER_CELL;
		int x = layout.offsetX(face) + (int) Math.floor((bounds[i] + bounds[i + 1]) / 2.0);
		SAMPLING.set(true);
		try {
			for (int j = 0; j < cells; j++) {
				int z = (int) Math.floor((bounds[j] + bounds[j + 1]) / 2.0);
				int floor = generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, random);
				// The sea bends over each edge with the terrain, and past its curve there is none.
				int localSea = layout.seaLevelAt(x, z, sea);
				boolean water = floor <= localSea;
				int top = water ? localSea : floor;
				Holder<Biome> biome = biomes.getNoiseBiome(x >> 2, top >> 2, z >> 2);
				// Snow goes by the height over the sea along the rounded cube, which holds past the curve of the sea.
				int aboveSea = (int) CubePlanetMath.roundedCubeDistance(x - layout.offsetX(face), top - layout.centerY, z, layout.radius, layout.edgeRounding())
					- (sea - layout.surfaceY);
				int rgb = color(biome, x, z, aboveSea, water, localSea - floor);
				int height = top - layout.surfaceY;
				map[at++] = (byte) (height >> 8);
				map[at++] = (byte) height;
				map[at++] = (byte) (rgb >> 16);
				map[at++] = (byte) (rgb >> 8);
				map[at++] = (byte) rgb;
				map[at++] = (byte) (biome.value().getBaseTemperature() <= COLD ? 1 : 0);
			}
		} finally {
			SAMPLING.set(false);
		}
	}

	/** The color of a node as 0xRRGGBB. */
	private static int color(Holder<Biome> holder, int x, int z, int aboveSea, boolean water, int depth) {
		Biome biome = holder.value();
		float temperature = biome.getBaseTemperature();
		if (water) {
			float shade = Mth.clamp(1.0F - depth / 60.0F, 0.35F, 1.0F);
			return scale(temperature <= 0.0F && depth < 4 ? 0xA8C8E8 : biome.getWaterColor() & 0xFFFFFF, shade);
		}
		if (aboveSea > SNOW_ABOVE || temperature <= COLD) {
			return 0xF2F6F8;
		}
		Integer ground = GROUND.get(holder.getRegisteredName());
		if (ground != null) {
			return ground;
		}
		return biome.getGrassColor(x, z) & 0xFFFFFF;
	}

	private static int scale(int rgb, float factor) {
		int r = (int) (((rgb >> 16) & 0xFF) * factor);
		int g = (int) (((rgb >> 8) & 0xFF) * factor);
		int b = (int) ((rgb & 0xFF) * factor);
		return r << 16 | g << 8 | b;
	}
}
