package dev.cubism.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Settings of one cube world, set in the Customize screen. The overworld generator keeps them, so they are saved in
 * {@code level.dat} with the world. Every field is written, so a change to the preset does not change old worlds.
 *
 * @param pregen what to generate before the first player joins
 * @param temperature a shift of the temperature of the climate, in hundredths of its range: 100 is a full range hotter
 * @param humidity a shift of the humidity of the climate, in hundredths of its range
 * @param land how far the land takes over the sea, from -100, all sea, to 100, all land, see {@link CubeDensityFunctions#land}
 * @param extraItemSources whether trades, gifts and drops give the items that a finite cube may lack, see {@code DESIGN.md}
 * @param deepslateDepth blocks from the surface down to the top of the deepslate, see {@link #layerDepths}
 * @param coreDepth blocks from the surface down to the top of the bedrock core, see {@link #layerDepths}
 * @param climate how the temperature changes over the cube, see {@link CubeClimate}
 * @param faceBiomes the biomes that each face may pick from. A face without biomes picks as vanilla does
 * @param flat the blocks of a flat cube, or empty for the terrain of the noise
 */
public record CubeSettings(
	int diameterChunks, int edgeRounding, Direction spawnFace, Pregen pregen, int temperature, int humidity, int land, boolean extraItemSources,
	int deepslateDepth, int coreDepth, ClimateMode climate, Map<Direction, List<ResourceKey<Biome>>> faceBiomes,
	Optional<FlatLayers> flat
) {
	public static final int MIN_CLIMATE_SHIFT = -100;
	public static final int MAX_CLIMATE_SHIFT = 100;

	/** The cube of worlds made before these settings existed. New worlds take their values from the world preset. */
	public static final CubeSettings DEFAULT = new CubeSettings(
		CubePlanetMath.TINY_DIAMETER_CHUNKS, CubePlanetMath.DEFAULT_EDGE_ROUNDING, Direction.UP, Pregen.OFF, 0, 0, 0, false,
		CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH, CubePlanetMath.DEFAULT_CORE_DEPTH, ClimateMode.EVEN, Map.of(), Optional.empty()
	);

	/** A climate shift in hundredths of its range. Presets share it. */
	public static final Codec<Integer> CLIMATE_SHIFT_CODEC = Codec.intRange(MIN_CLIMATE_SHIFT, MAX_CLIMATE_SHIFT);
	public static final Codec<Map<Direction, List<ResourceKey<Biome>>>> FACE_BIOMES_CODEC =
		Codec.unboundedMap(Direction.CODEC, ResourceKey.codec(Registries.BIOME).listOf());

	public static final Codec<CubeSettings> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.intRange(CubePlanetMath.MIN_DIAMETER_CHUNKS, CubePlanetMath.MAX_DIAMETER_CHUNKS)
			.fieldOf("diameter_chunks").forGetter(CubeSettings::diameterChunks),
		Codec.intRange(CubePlanetMath.MIN_EDGE_ROUNDING, CubePlanetMath.MAX_EDGE_ROUNDING)
			.fieldOf("edge_rounding").forGetter(CubeSettings::edgeRounding),
		Direction.CODEC.fieldOf("spawn_face").forGetter(CubeSettings::spawnFace),
		// Pre-generation runs only when the world is created, so a world without the field loses nothing.
		Pregen.CODEC.optionalFieldOf("pregen", Pregen.OFF).forGetter(CubeSettings::pregen),
		// A world without the fields has the climate of the vanilla noise.
		CLIMATE_SHIFT_CODEC.optionalFieldOf("temperature", 0).forGetter(CubeSettings::temperature),
		CLIMATE_SHIFT_CODEC.optionalFieldOf("humidity", 0).forGetter(CubeSettings::humidity),
		CLIMATE_SHIFT_CODEC.optionalFieldOf("land", 0).forGetter(CubeSettings::land),
		// A world without the field keeps the vanilla trades, gifts and drops.
		Codec.BOOL.optionalFieldOf("extra_item_sources", false).forGetter(CubeSettings::extraItemSources),
		Codec.intRange(1, CubePlanetMath.MAX_CRUST_DEPTH)
			.optionalFieldOf("deepslate_depth", CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH).forGetter(CubeSettings::deepslateDepth),
		Codec.intRange(1, CubePlanetMath.MAX_CRUST_DEPTH)
			.optionalFieldOf("core_depth", CubePlanetMath.DEFAULT_CORE_DEPTH).forGetter(CubeSettings::coreDepth),
		ClimateMode.CODEC.optionalFieldOf("climate", ClimateMode.EVEN).forGetter(CubeSettings::climate),
		FACE_BIOMES_CODEC.optionalFieldOf("face_biomes", Map.of()).forGetter(CubeSettings::faceBiomes),
		// A world without the field has the terrain of the noise.
		FlatLayers.CODEC.optionalFieldOf("flat").forGetter(CubeSettings::flat)
	).apply(i, CubeSettings::new));

	public CubeSettings {
		faceBiomes = Map.copyOf(faceBiomes);
	}

	public enum ClimateMode implements StringRepresentable {
		/** The climate of the noise, as in vanilla. */
		EVEN("even"),
		/** Cold at the two corners that the sun turns about, warm around the middle between them. */
		POLES("poles");

		public static final Codec<ClimateMode> CODEC = StringRepresentable.fromEnum(ClimateMode::values);
		private final String name;

		ClimateMode(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return this.name;
		}
	}

	public enum Pregen implements StringRepresentable {
		OFF("off"),
		/** The spawn face and {@link CubePregen#SPAWN_FACE_MARGIN} chunks over each of its edges. */
		SPAWN_FACE("spawn_face"),
		WHOLE_CUBE("whole_cube");

		public static final Codec<Pregen> CODEC = StringRepresentable.fromEnum(Pregen::values);
		private final String name;

		Pregen(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return this.name;
		}
	}

	public CubeSettings withDiameterChunks(int diameterChunks) {
		return new CubeSettings(diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withEdgeRounding(int edgeRounding) {
		return new CubeSettings(this.diameterChunks, edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withPregen(Pregen pregen) {
		return new CubeSettings(this.diameterChunks, this.edgeRounding, this.spawnFace, pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withTemperature(int temperature) {
		return new CubeSettings(this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withHumidity(int humidity) {
		return new CubeSettings(this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, humidity, this.land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withLand(int land) {
		return new CubeSettings(this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, land, this.extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withExtraItemSources(boolean extraItemSources) {
		return new CubeSettings(this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, extraItemSources, this.deepslateDepth, this.coreDepth, this.climate, this.faceBiomes, this.flat);
	}

	public CubeSettings withLayerDepths(int deepslateDepth, int coreDepth) {
		return new CubeSettings(
			this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, deepslateDepth, coreDepth, this.climate,
			this.faceBiomes, this.flat
		);
	}

	public CubeSettings withClimate(ClimateMode climate) {
		return new CubeSettings(
			this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth,
			this.coreDepth, climate, this.faceBiomes, this.flat
		);
	}

	public CubeSettings withFlat(Optional<FlatLayers> flat) {
		return new CubeSettings(
			this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth,
			this.coreDepth, this.climate, this.faceBiomes, flat
		);
	}

	public CubeSettings withFaceBiomes(Map<Direction, List<ResourceKey<Biome>>> faceBiomes) {
		return new CubeSettings(
			this.diameterChunks, this.edgeRounding, this.spawnFace, this.pregen, this.temperature, this.humidity, this.land, this.extraItemSources, this.deepslateDepth,
			this.coreDepth, this.climate, faceBiomes, this.flat
		);
	}

	/**
	 * The depths of the deepslate and of the bedrock core that fit this cube, as {deepslate, core}. The core keeps a radius
	 * of at least 1, so it is at least 3 blocks across, and at least one block of stone and of deepslate lies over it.
	 * The default layers do not fit a cube smaller than Tiny. There they take the same shares of the radius as on Tiny,
	 * as older worlds saved them. New worlds save {@link #defaultLayerDepths} instead.
	 */
	public int[] layerDepths() {
		int r = CubePlanetMath.getRadiusBlocks(this.diameterChunks);
		int tinyR = CubePlanetMath.getRadiusBlocks(CubePlanetMath.TINY_DIAMETER_CHUNKS);
		int deepslateDepth = this.deepslateDepth;
		int coreDepth = this.coreDepth;
		if (r < tinyR && deepslateDepth == CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH && coreDepth == CubePlanetMath.DEFAULT_CORE_DEPTH) {
			deepslateDepth = Math.max(1, deepslateDepth * r / tinyR);
			coreDepth = coreDepth * r / tinyR;
		}
		int core = Math.clamp(coreDepth, 2, r - 1);
		return new int[] {Math.clamp(deepslateDepth, 1, core - 1), core};
	}

	/**
	 * The layer depths that the Customize screen gives a new cube of this size. A cube smaller than Tiny keeps the
	 * smallest core, 5 blocks across, and the deepslate starts halfway down to it. A world saves these as numbers, so
	 * {@link #layerDepths} still reads the depths of the default layers of an older small world as before.
	 */
	public static int[] defaultLayerDepths(int diameterChunks) {
		int core = Math.min(CubePlanetMath.DEFAULT_CORE_DEPTH, CubePlanetMath.getRadiusBlocks(diameterChunks) - 1);
		return new int[] {Math.min(CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH, core / 2), core};
	}

	/** The storage Y of the bottom of the overworld column, which reaches under the core of these layers. */
	public int columnMinY() {
		return CubePlanetMath.columnMinY(this.layerDepths()[1]);
	}

	/** True when the climate differs from the vanilla noise. */
	public boolean shiftsClimate() {
		return this.temperature != 0 || this.humidity != 0;
	}

	/** Index of the spawn face in {@link SeamLayout#FACES}. */
	public int spawnFaceIndex() {
		return Arrays.asList(SeamLayout.FACES).indexOf(this.spawnFace);
	}

	/** The settings of a seam world generator. Other generators return the defaults. */
	public static CubeSettings of(ChunkGenerator generator) {
		CubeSettings settings = generator instanceof Holder holder ? holder.cubism$settings() : null;
		return settings != null ? settings : DEFAULT;
	}

	/** Implemented on the noise generator by a mixin. */
	public interface Holder {
		@Nullable CubeSettings cubism$settings();

		void cubism$setSettings(@Nullable CubeSettings settings);

		/** The cube of this generator, set when its level makes the random state. Null before that and for other generators. */
		@Nullable SeamLayout cubism$layout();

		void cubism$setLayout(@Nullable SeamLayout layout);
	}
}
