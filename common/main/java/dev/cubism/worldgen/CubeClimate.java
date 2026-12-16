package dev.cubism.worldgen;

import com.mojang.datafixers.util.Pair;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * The biome choice of a cube with face biome sets or the climate with poles. Vanilla picks the biome whose climate
 * parameters are nearest to the noise at a position. A face with a set picks only from its set, so the shapes of the
 * biomes still follow the noise.
 *
 * <p>The terrain does not change, so the water of the face stays: where vanilla picks an ocean, a river or a beach,
 * the face keeps water of a temperature that suits its set, or the water biomes of its set if it has any. Cave biomes
 * stay as vanilla picks them.
 *
 * <p>A flat cube has no water, so there a face picks only from its set, water and land alike.
 */
public final class CubeClimate {
	/**
	 * The temperature shift of the climate with poles, in the units of the climate noise, at the equator and at the
	 * poles. The sun turns about the (1, 1, 1) diagonal, so the poles are two opposite corners of the cube and the
	 * equator runs through the middles of six edges.
	 */
	private static final float EQUATOR_SHIFT = 0.45F;
	private static final float POLE_SHIFT = -0.75F;
	private static final float INV_SQRT_3 = 0.57735027F;
	private static final long SURFACE_DEPTH = Climate.quantizeCoord(0.0F);
	private static final long SURFACE_DEEP_DEPTH = Climate.quantizeCoord(1.0F);

	private final Climate.ParameterList<Holder<Biome>> all;
	private final SeamLayout layout;
	private final boolean poles;
	private final boolean flat;
	private final @Nullable FaceRule[] faces;
	/** The kind of each water biome. Water changes only to water of the same kind, so an ocean does not become a shore. */
	private final Map<Holder<Biome>, Water> water = new HashMap<>();
	private final Set<Holder<Biome>> caves = new HashSet<>();

	private CubeClimate(Climate.ParameterList<Holder<Biome>> all, SeamLayout layout, CubeSettings settings) {
		this.all = all;
		this.layout = layout;
		this.poles = settings.climate() == CubeSettings.ClimateMode.POLES;
		this.flat = settings.flat().isPresent();
		for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : all.values()) {
			Water kind = Water.of(entry.getSecond());
			if (kind != null) {
				this.water.put(entry.getSecond(), kind);
			}
		}
		this.caves.addAll(caveBiomes(all));
		this.faces = new FaceRule[SeamLayout.FACES.length];
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			List<ResourceKey<Biome>> keys = settings.faceBiomes().get(SeamLayout.FACES[face]);
			if (keys != null && !keys.isEmpty()) {
				this.faces[face] = this.rule(Set.copyOf(keys));
			}
		}
	}

	/** The rules of the settings, or null when the cube picks its biomes as vanilla does. */
	public static @Nullable CubeClimate of(CubeSettings settings, Climate.ParameterList<Holder<Biome>> biomes, SeamLayout layout) {
		if (settings.climate() == CubeSettings.ClimateMode.EVEN && settings.faceBiomes().values().stream().allMatch(List::isEmpty)) {
			return null;
		}
		return new CubeClimate(biomes, layout, settings);
	}

	/** Biomes that only the cave layers have, which a face set does not change. */
	public static Set<Holder<Biome>> caveBiomes(Climate.ParameterList<Holder<Biome>> biomes) {
		Set<Holder<Biome>> surface = new HashSet<>();
		Set<Holder<Biome>> caves = new HashSet<>();
		for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : biomes.values()) {
			(isSurface(entry.getFirst()) ? surface : caves).add(entry.getSecond());
		}
		caves.removeAll(surface);
		return caves;
	}

	/** The biome at a quart position of the level, where vanilla would pick it for {@code target}. */
	public Holder<Biome> atStorage(int quartX, int quartY, int quartZ, Climate.TargetPoint target) {
		int x = QuartPos.toBlock(quartX) + 2;
		int z = QuartPos.toBlock(quartZ) + 2;
		int[] cube = new int[3];
		this.layout.toCube(this.layout.faceIndexAt(x), x, QuartPos.toBlock(quartY) + 2, z, cube);
		return this.atCube(cube[0], cube[1], cube[2], target);
	}

	/** The biome at a cube position, with Y counted as in the level, where vanilla would pick it for {@code target}. */
	public Holder<Biome> atCube(int x, int y, int z, Climate.TargetPoint target) {
		if (this.poles) {
			target = this.poles(x, y - this.layout.centerY, z, target);
		}
		Holder<Biome> vanilla = this.all.findValue(target);
		FaceRule rule = this.faces[this.layout.ownerFace(x, y, z)];
		if (rule == null || this.caves.contains(vanilla)) {
			return vanilla;
		}
		if (this.flat && rule.exact != null) {
			return rule.exact.findValue(target);
		}
		Water kind = this.water.get(vanilla);
		if (kind != null) {
			Climate.ParameterList<Holder<Biome>> list = rule.water.get(kind);
			return list == null || rule.waterBiomes.contains(vanilla) ? vanilla : list.findValue(target);
		}
		return rule.landList == null || rule.land.contains(vanilla) ? vanilla : rule.landList.findValue(target);
	}

	private Climate.TargetPoint poles(int x, int y, int z, Climate.TargetPoint target) {
		// The latitude of the surface point over the position, as the climate noise reads it. The direction of the
		// position itself moves toward a corner with depth, so a temperate river froze far under its own surface.
		double[] surface = new double[3];
		CubePlanetMath.roundedCubeSurfacePoint(x, y, z, this.layout.radius, this.layout.edgeRounding(), surface);
		double length = Math.sqrt(surface[0] * surface[0] + surface[1] * surface[1] + surface[2] * surface[2]);
		if (length == 0.0) {
			return target;
		}
		// The sine of the latitude: 0 on the equator, 1 at a pole.
		float pole = (float) (Math.abs(surface[0] + surface[1] + surface[2]) * INV_SQRT_3 / length);
		float shift = EQUATOR_SHIFT + (POLE_SHIFT - EQUATOR_SHIFT) * pole;
		return new Climate.TargetPoint(
			target.temperature() + Climate.quantizeCoord(shift), target.humidity(), target.continentalness(), target.erosion(), target.depth(),
			target.weirdness()
		);
	}

	private FaceRule rule(Set<ResourceKey<Biome>> keys) {
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> land = new ArrayList<>();
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> chosenWater = new ArrayList<>();
		long minTemperature = Long.MAX_VALUE;
		long maxTemperature = Long.MIN_VALUE;
		for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : this.all.values()) {
			Holder<Biome> biome = entry.getSecond();
			if (biome.unwrapKey().filter(keys::contains).isEmpty() || this.caves.contains(biome)) {
				continue;
			}
			if (this.water.containsKey(biome)) {
				chosenWater.add(entry);
			} else if (isSurface(entry.getFirst())) {
				land.add(entry);
				minTemperature = Math.min(minTemperature, entry.getFirst().temperature().min());
				maxTemperature = Math.max(maxTemperature, entry.getFirst().temperature().max());
			}
		}
		Map<Water, Climate.ParameterList<Holder<Biome>>> water = new EnumMap<>(Water.class);
		Set<Holder<Biome>> waterBiomes = new HashSet<>();
		for (Water kind : Water.values()) {
			// Water biomes of the set come first. A kind that the set lacks takes the water that suits its land.
			List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = this.ofKind(chosenWater, kind);
			if (entries.isEmpty() && !land.isEmpty()) {
				entries = this.suited(kind, minTemperature, maxTemperature);
			}
			if (!entries.isEmpty()) {
				water.put(kind, new Climate.ParameterList<>(entries));
				entries.forEach(entry -> waterBiomes.add(entry.getSecond()));
			}
		}
		Set<Holder<Biome>> landBiomes = new HashSet<>();
		land.forEach(entry -> landBiomes.add(entry.getSecond()));
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> exact = new ArrayList<>(land);
		exact.addAll(chosenWater);
		return new FaceRule(
			landBiomes, land.isEmpty() ? null : new Climate.ParameterList<>(land), waterBiomes, water, exact.isEmpty() ? null : new Climate.ParameterList<>(exact)
		);
	}

	/**
	 * The water of a kind with the temperatures of the land of the set, so frozen oceans lie beside ice and warm oceans
	 * beside desert. When no water of the kind has those temperatures, the water of the nearest temperature.
	 */
	private List<Pair<Climate.ParameterPoint, Holder<Biome>>> suited(Water kind, long min, long max) {
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> water = this.ofKind(this.all.values(), kind);
		long nearest = Long.MAX_VALUE;
		for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : water) {
			nearest = Math.min(nearest, gap(entry.getFirst().temperature(), min, max));
		}
		long best = nearest;
		return water.stream().filter(entry -> gap(entry.getFirst().temperature(), min, max) == best).toList();
	}

	/** How far a range lies outside [min, max]: 0 when the two share more than an end point. */
	private static long gap(Climate.Parameter range, long min, long max) {
		if (range.max() > min && range.min() < max) {
			return 0;
		}
		return range.max() <= min ? min - range.max() + 1 : range.min() - max + 1;
	}

	private List<Pair<Climate.ParameterPoint, Holder<Biome>>> ofKind(List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries, Water kind) {
		return entries.stream().filter(entry -> this.water.get(entry.getSecond()) == kind).toList();
	}

	/** Vanilla gives each surface biome a point at depth 0 and one at depth 1. Cave biomes have ranges between. */
	private static boolean isSurface(Climate.ParameterPoint point) {
		Climate.Parameter depth = point.depth();
		return depth.min() == depth.max() && (depth.min() == SURFACE_DEPTH || depth.min() == SURFACE_DEEP_DEPTH);
	}

	private enum Water {
		OCEAN, DEEP_OCEAN, RIVER, BEACH, SHORE;

		static @Nullable Water of(Holder<Biome> biome) {
			String path = biome.unwrapKey().map(key -> key.identifier().getPath()).orElse("");
			boolean vanilla = biome.unwrapKey().filter(key -> key.identifier().getNamespace().equals(Identifier.DEFAULT_NAMESPACE)).isPresent();
			if (biome.is(BiomeTags.IS_DEEP_OCEAN) || vanilla && path.startsWith("deep_") && path.endsWith("ocean")) {
				return DEEP_OCEAN;
			}
			if (biome.is(BiomeTags.IS_OCEAN) || vanilla && path.endsWith("ocean")) {
				return OCEAN;
			}
			if (biome.is(BiomeTags.IS_RIVER) || vanilla && path.endsWith("river")) {
				return RIVER;
			}
			if (biome.is(BiomeTags.IS_BEACH) || vanilla && path.endsWith("beach")) {
				return BEACH;
			}
			return vanilla && path.equals("stony_shore") ? SHORE : null;
		}
	}

	/**
	 * The biomes of one face. A set without land biomes leaves the land of the face as vanilla picks it.
	 *
	 * @param landList null when the land of the face is not limited
	 * @param water the water biomes that each kind of water may change to. A kind without a list stays as vanilla picks it
	 * @param exact every surface biome of the set, which a flat face picks from
	 */
	private record FaceRule(
		Set<Holder<Biome>> land, Climate.@Nullable ParameterList<Holder<Biome>> landList, Set<Holder<Biome>> waterBiomes,
		Map<Water, Climate.ParameterList<Holder<Biome>>> water, Climate.@Nullable ParameterList<Holder<Biome>> exact
	) {}

	/** Implemented on the multi-noise biome source by a mixin, which then picks biomes through the rules. */
	public interface Source {
		@Nullable CubeClimate cubism$climate();

		void cubism$setClimate(@Nullable CubeClimate climate);

		Climate.ParameterList<Holder<Biome>> cubism$parameters();
	}
}
