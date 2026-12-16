package dev.cubism.worldgen;

import com.mojang.serialization.MapCodec;
import dev.cubism.core.CoreCavern;
import dev.cubism.cube.CubePlanetMath;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Interval;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.GradientFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.ShiftNoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.LerpFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SliceFunction;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

public final class CubeDensityFunctions {
	private CubeDensityFunctions() {}

	/**
	 * The router with a shift added to the temperature and to the humidity, which the router calls vegetation. The shifts
	 * are in hundredths of the climate range. The biome search takes the nearest biome, so a climate beyond the range
	 * gives the most extreme biomes.
	 */
	public static NoiseRouter withClimateShift(NoiseRouter router, int temperature, int humidity) {
		if (temperature == 0 && humidity == 0) {
			return router;
		}
		return new NoiseRouter(
			shifted(router.temperature(), temperature),
			shifted(router.vegetation(), humidity),
			router.continents(),
			router.erosion(),
			router.depth(),
			router.ridges(),
			router.chunkSurfaceLevel(),
			router.finalDensity()
		);
	}

	private static DensityFunction shifted(DensityFunction function, int hundredths) {
		return hundredths == 0 ? function : DensityFunctions.add(function, DensityFunctions.constant(hundredths / 100.0F));
	}

	public static NoiseRouter rewriteRouter(
		NoiseRouter router, int centerY, int radiusBlocks, int surfaceY, int innerBedrockRadius, int deepslateDepth, int rounding, int land
	) {
		DfRewriteRule rule = cubeRule(centerY, radiusBlocks, radiusBlocks, surfaceY, innerBedrockRadius, deepslateDepth, rounding, land, false);
		return new NoiseRouter(
			rule.rewrite(router.temperature()),
			rule.rewrite(router.vegetation()),
			rule.rewrite(router.continents()),
			rule.rewrite(router.erosion()),
			rule.rewrite(router.depth()),
			rule.rewrite(router.ridges()),
			rule.rewrite(router.chunkSurfaceLevel()),
			rule.rewrite(router.finalDensity())
		);
	}

	/**
	 * Rewrites a density function to work on the cube in world coordinates. The rule memoizes and is not thread-safe.
	 * 2D noise, such as the climate, is read on the surface of the cube at {@code surfaceNoiseRadius}. With
	 * {@code squareFloor}, gradients that end below {@link #SQUARE_FLOOR_TOP} measure height from the unrounded cube.
	 */
	public static DfRewriteRule cubeRule(
		int centerY, int radiusBlocks, int surfaceNoiseRadius, int surfaceY, int innerBedrockRadius, int deepslateDepth, int rounding,
		int land, boolean squareFloor
	) {
		Map<DensityFunction, DensityFunction> memo = new IdentityHashMap<>();
		return new DfRewriteRule() {
			@Override
			public DensityFunction rewrite(DensityFunction fn) {
				DensityFunction cached = memo.get(fn);
				if (cached != null) {
					return cached;
				}

				DensityFunction unwrapped = fn;
				DensityFunction next = DfRewriteRule.INLINE_REFERENCE.rewrite(unwrapped);
				while (next != unwrapped) {
					unwrapped = next;
					next = DfRewriteRule.INLINE_REFERENCE.rewrite(unwrapped);
				}

				// Strip 2D/1D SliceFunction wrappers so Y is never zeroed before reaching 3D cube samplers
				if (unwrapped instanceof SliceFunction) {
					DensityFunction[] childRef = new DensityFunction[1];
					unwrapped.rewriteChildren(child -> {
						childRef[0] = child;
						return child;
					});
					if (childRef[0] != null) {
						DensityFunction res = this.rewrite(childRef[0]);
						memo.put(fn, res);
						return res;
					}
				}

				if (unwrapped.getClass().getName().equals(TECTONIC_NOISE)) {
					DensityFunction res = this.rewrite(tectonicNoise(unwrapped));
					memo.put(fn, res);
					return res;
				}

				Holder<NormalNoise> autoShiftYNoise = null;
				if (unwrapped instanceof NoiseFunction nf && nf.yScale() == 0.0) {
					DensityFunction rawShiftX = unwrapReferences(nf.shiftX());
					DensityFunction rawShiftY = unwrapReferences(nf.shiftY());
					if (rawShiftX instanceof ShiftNoiseFunction snf && rawShiftY.domainAxes() == DensityFunction.NO_AXES) {
						autoShiftYNoise = snf.offsetNoise();
					}
				}

				DensityFunction rewrittenChildren = unwrapped.rewriteChildren(this);
				DensityFunction transformed = transformNode(
					rewrittenChildren, autoShiftYNoise, centerY, radiusBlocks, surfaceNoiseRadius, surfaceY, innerBedrockRadius, deepslateDepth, rounding,
					land, squareFloor
				);
				memo.put(fn, transformed);
				return transformed;
			}
		};
	}

	/**
	 * The 2D noise of Tectonic: {@code noise(x * scale + shiftX, 0, z * scale + shiftZ) * multiplier + offset}. It is
	 * not a vanilla noise, so the cube rule did not read it on the cube surface. Each face read it at its own storage
	 * X and Z, the faces did not meet, and on the side faces it ran in stripes.
	 */
	private static final String TECTONIC_NOISE = "dev.worldgen.tectonic.worldgen.densityfunction.ConfigNoise";

	/** The vanilla 2D noise that does what a Tectonic noise does, so that the rule rewrites it like the others. */
	@SuppressWarnings("unchecked")
	private static DensityFunction tectonicNoise(DensityFunction fn) {
		try {
			Map<String, Object> parts = new HashMap<>();
			for (RecordComponent component : fn.getClass().getRecordComponents()) {
				parts.put(component.getName(), component.getAccessor().invoke(fn));
			}
			DensityFunction noise = new NoiseFunction(
				(Holder<NormalNoise>) parts.get("noise"), (Float) parts.get("scale"), 0.0,
				(DensityFunction) parts.get("shiftX"), DensityFunctions.zero(), (DensityFunction) parts.get("shiftZ")
			);
			return DensityFunctions.add(
				DensityFunctions.mul(noise, DensityFunctions.constant((Float) parts.get("multiplier"))),
				DensityFunctions.constant((Float) parts.get("offset"))
			);
		} catch (ReflectiveOperationException | ClassCastException e) {
			throw new IllegalStateException("Unknown shape of the Tectonic noise " + fn, e);
		}
	}

	private static DensityFunction unwrapReferences(DensityFunction fn) {
		DensityFunction cur = fn;
		DensityFunction next = DfRewriteRule.INLINE_REFERENCE.rewrite(cur);
		while (next != cur) {
			cur = next;
			next = DfRewriteRule.INLINE_REFERENCE.rewrite(cur);
		}
		return cur;
	}

	private static DensityFunction transformNode(
		DensityFunction fn,
		Holder<NormalNoise> autoShiftYNoise,
		int centerY,
		int radiusBlocks,
		int surfaceNoiseRadius,
		int surfaceY,
		int innerBedrockRadius,
		int deepslateDepth,
		int rounding,
		int land,
		boolean squareFloor
	) {
		if (fn instanceof NoiseFunction nf && nf.yScale() == 0.0) {
			DensityFunction shiftY = autoShiftYNoise != null
				? new CubeShiftNoiseFunction(autoShiftYNoise, ShiftAxis.Y, centerY, surfaceNoiseRadius, rounding, nf.shiftX().range())
				: nf.shiftY();

			return new CubeSurfaceNoiseFunction(
				nf.noise(),
				nf.xzScale(),
				nf.shiftX(),
				shiftY,
				nf.shiftZ(),
				centerY,
				surfaceNoiseRadius,
				rounding,
				land,
				surfaceOnly(nf.shiftX()) && surfaceOnly(shiftY) && surfaceOnly(nf.shiftZ()),
				nf.range()
			);
		}

		if (fn instanceof ShiftNoiseFunction snf) {
			ShiftAxis axis = (snf instanceof ShiftNoiseFunction.ShiftB) ? ShiftAxis.Z : ShiftAxis.X;
			return new CubeShiftNoiseFunction(snf.offsetNoise(), axis, centerY, surfaceNoiseRadius, rounding, snf.range());
		}

		// The slide over the world bottom fades the density to a solid constant. Over a patch it fades to air instead.
		if (fn instanceof LerpFunction lerp && lerp.alpha() instanceof CubeRadialGradientFunction slide && slide.fromCoordinate() == -64 && slide.toCoordinate() == -40
			&& lerp.first() instanceof ConstantFunction solid) {
			return new LerpFunction(lerp.alpha(), new CubeCoreFloorFunction(solid.value(), centerY, innerBedrockRadius + CoreCavern.BEDROCK_TOP), lerp.second());
		}

		if (fn instanceof GradientFunction gf && gf.axis() == Direction.Axis.Y) {
			return new CubeRadialGradientFunction(
				gf.fromCoordinate(),
				gf.toCoordinate(),
				gf.fromValue(),
				gf.toValue(),
				centerY,
				radiusBlocks,
				surfaceY,
				innerBedrockRadius,
				deepslateDepth,
				rounding,
				squareFloor && Math.max(gf.fromCoordinate(), gf.toCoordinate()) <= SQUARE_FLOOR_TOP,
				gf.range()
			);
		}

		return fn;
	}

	/** The height above the square cube along the axis of the face, which is the height in storage. */
	private static double squareCubeDistance(int x, int y, int z, int r) {
		return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))) - r;
	}

	/**
	 * The highest vanilla Y of the floor gradient of the Nether. The rounded cube lies outside the square one, so on a
	 * rounded floor the ground near an edge sinks under storage Y 0, and lava floods the bedrock there. A square floor
	 * keeps the ground at the bedrock, and the roof still bends over each edge.
	 */
	private static final int SQUARE_FLOOR_TOP = 64;

	public enum ShiftAxis {
		X, Y, Z
	}

	public record CubeSurfaceNoiseFunction(
		Holder<NormalNoise> noise,
		double scale,
		DensityFunction shiftX,
		DensityFunction shiftY,
		DensityFunction shiftZ,
		int centerY,
		int radiusBlocks,
		int rounding,
		int land,
		/** True when the shifts also depend only on the surface point, so that the whole value does. */
		boolean surfaceShifts,
		Interval range
	) implements DensityFunction {
		@Override
		public DensitySampler compileSampler(CompileContext context) {
			Noise compiledNoise = context.createNoiseSampler(this.noise);
			boolean surfaceShifts = this.surfaceShifts;
			ThreadLocal<SurfaceCache> cache = ThreadLocal.withInitial(SurfaceCache::new);
			DensitySampler sxSampler = this.shiftX.compileSampler(context);
			DensitySampler sySampler = this.shiftY.compileSampler(context);
			DensitySampler szSampler = this.shiftZ.compileSampler(context);
			double s = this.scale;
			int cy = this.centerY;
			double r = this.radiusBlocks;
			int rounding = this.rounding;
			int land = this.land;
			boolean continentalness = this.noise.is(Noises.CONTINENTALNESS) || this.noise.is(Noises.CONTINENTALNESS_LARGE);

			return new DensitySampler() {
				@Override
				public void sampleVolume(SamplerContext ctx, DensityBuffer buffer, DensityVolume volume) {
					if (surfaceShifts) {
						sampleBySurface(ctx, buffer, volume, cy, r, rounding, cache.get(), this::value);
					} else {
						DensitySampler.sampleVolumeNaive(ctx, buffer, volume, this);
					}
				}

				@Override
				public float sampleValue(SamplerContext ctx, int x, int y, int z) {
					double[] surface = new double[3];
					CubePlanetMath.roundedCubeSurfacePoint(x, y - cy, z, r, rounding, surface);
					return surfaceShifts ? cache.get().get(ctx, x, y, z, surface, this::value) : this.value(ctx, x, y, z, surface);
				}

				private float value(SamplerContext ctx, int x, int y, int z, double[] surface) {
					double nx = surface[0] * s + sxSampler.sampleValue(ctx, x, y, z);
					double ny = surface[1] * s + sySampler.sampleValue(ctx, x, y, z);
					double nz = surface[2] * s + szSampler.sampleValue(ctx, x, y, z);
					float value = (float) compiledNoise.get(nx, ny, nz);
					return continentalness ? CubeDensityFunctions.land(value, land) + edgeLandBias(surface, r, rounding) : value;
				}
			};
		}

		@Override
		public DensityFunction rewriteChildren(DfRewriteRule rule) {
			DensityFunction nx = rule.rewrite(this.shiftX);
			DensityFunction ny = rule.rewrite(this.shiftY);
			DensityFunction nz = rule.rewrite(this.shiftZ);
			if (nx == this.shiftX && ny == this.shiftY && nz == this.shiftZ) {
				return this;
			}
			return new CubeSurfaceNoiseFunction(
				this.noise, this.scale, nx, ny, nz, this.centerY, this.radiusBlocks, this.rounding, this.land, this.surfaceShifts, this.range
			);
		}

		@Override
		public int domainAxes() {
			return DensityFunction.ALL_AXES;
		}

		@Override
		public MapCodec<? extends DensityFunction> codec() {
			return NoiseFunction.CODEC;
		}
	}

	/** A shift that is a cube shift noise or a constant, under any caches, depends only on the surface point. */
	private static boolean surfaceOnly(DensityFunction fn) {
		DensityFunction f = unwrapReferences(fn);
		while (f instanceof CacheFunction cache) {
			f = unwrapReferences(cache.input());
		}
		return f instanceof CubeShiftNoiseFunction || f instanceof ConstantFunction;
	}

	private interface SurfaceValue {
		float get(SamplerContext ctx, int x, int y, int z, double[] surface);
	}

	/**
	 * Values of one function by surface point, for one thread. A face column has one surface point outside the rounding
	 * of an edge, and vanilla reads its 2D noise once per column. Sampled per position, as for each 4-block section
	 * of the biomes, these noises took a quarter of the generation time. Each slot keeps the last point that hashed to it.
	 */
	private static final class SurfaceCache {
		private static final int SLOTS = 2048;
		/** Surface points closer than this share a value. Along a face column they differ only by rounding errors. */
		private static final double SAME_POINT = 1.0e-6;
		private final double[] points = new double[SLOTS * 3];
		private final float[] values = new float[SLOTS];

		SurfaceCache() {
			Arrays.fill(this.points, Double.NaN);
		}

		float get(SamplerContext ctx, int x, int y, int z, double[] surface, SurfaceValue value) {
			long hash = Math.round(surface[0] * 4.0) * 0x9E3779B97F4A7C15L
				^ Math.round(surface[1] * 4.0) * 0xC2B2AE3D27D4EB4FL
				^ Math.round(surface[2] * 4.0) * 0x165667B19E3779F9L;
			int slot = (int) (hash >>> 40) & (SLOTS - 1);
			int at = slot * 3;
			if (Math.abs(this.points[at] - surface[0]) < SAME_POINT && Math.abs(this.points[at + 1] - surface[1]) < SAME_POINT
				&& Math.abs(this.points[at + 2] - surface[2]) < SAME_POINT) {
				return this.values[slot];
			}
			float result = value.get(ctx, x, y, z, surface);
			this.points[at] = surface[0];
			this.points[at + 1] = surface[1];
			this.points[at + 2] = surface[2];
			this.values[slot] = result;
			return result;
		}
	}

	/** Samples a value that depends only on the surface point under each position, through the cache. */
	private static void sampleBySurface(
		SamplerContext ctx, DensityBuffer buffer, DensityVolume volume, int centerY, double r, int rounding, SurfaceCache cache, SurfaceValue value
	) {
		double[] surface = new double[3];
		int index = 0;
		for (int z = 0; z < volume.sizeZ(); z++) {
			int blockZ = volume.blockZ(z);
			for (int x = 0; x < volume.sizeX(); x++) {
				int blockX = volume.blockX(x);
				for (int y = 0; y < volume.sizeY(); y++) {
					int blockY = volume.blockY(y);
					CubePlanetMath.roundedCubeSurfacePoint(blockX, blockY - centerY, blockZ, r, rounding, surface);
					buffer.set(index++, cache.get(ctx, blockX, blockY, blockZ, surface, value));
				}
			}
		}
	}

	/** Continentalness under -0.19 is sea, and over -0.11 is land. */
	private static final float ALL_SEA_CENTER = -0.62F;
	private static final float ALL_SEA_TOP = -0.22F;
	private static final float ALL_LAND_CENTER = 0.5F;
	private static final float ALL_LAND_BOTTOM = 0.05F;
	/** How much of the variation of the noise stays at the ends of the setting, so that the floor and the hills are not flat. */
	private static final float END_VARIATION = 0.4F;

	/**
	 * Continentalness for the land setting, from -100 to 100. At an end every value is sea or land, with some of the
	 * variation of the noise, which also keeps deep and shallow sea. Between, the noise moves toward that end by the
	 * share of the setting, so that only the most inland ground stays land on a mostly sea cube.
	 */
	public static float land(float value, int land) {
		if (land == 0) {
			return value;
		}
		float end = land < 0
			? Math.min(ALL_SEA_TOP, value * END_VARIATION + ALL_SEA_CENTER)
			: Math.max(ALL_LAND_BOTTOM, value * END_VARIATION + ALL_LAND_CENTER);
		return Mth.lerp(Math.abs(land) / 100.0F, value, end);
	}

	/**
	 * How far continentalness rises at an edge. Inland starts near 0.03 and oceans are under -0.19. Off for now, so
	 * that the seed alone decides the terrain. A setting for edge gravity can bring it back.
	 */
	private static final float EDGE_LAND_BIAS = 0.0f;
	/** How far the edge bias reaches into a face beyond the rounded shoulder, in blocks. */
	private static final int EDGE_LAND_WIDTH = 48;

	/**
	 * Raises continentalness near the cube edges. The ground of the rounded shoulder sinks below the face plane, and
	 * a sea there coats the slope as a thin sheet that bends over the edge. With the bias, shoulders are land, and
	 * the sea gathers toward the face centers, a mild version of the bowl that real cube gravity would make.
	 */
	private static float edgeLandBias(double[] surface, double r, int rounding) {
		double ax = Math.abs(surface[0]);
		double ay = Math.abs(surface[1]);
		double az = Math.abs(surface[2]);
		// The distance to the nearest edge, along the face: the largest coordinate is the face axis, the next is the edge.
		double second = Math.max(Math.min(ax, ay), Math.min(Math.max(ax, ay), az));
		double width = rounding + EDGE_LAND_WIDTH;
		double t = Mth.clamp(1.0 - (r - second) / width, 0.0, 1.0);
		return (float) (EDGE_LAND_BIAS * t * t * (3.0 - 2.0 * t));
	}

	public record CubeShiftNoiseFunction(
		Holder<NormalNoise> offsetNoise,
		ShiftAxis axis,
		int centerY,
		int radiusBlocks,
		int rounding,
		Interval range
	) implements DensityFunction {
		@Override
		public DensitySampler compileSampler(CompileContext context) {
			Noise compiledNoise = context.createNoiseSampler(this.offsetNoise);
			ShiftAxis ax = this.axis;
			int cy = this.centerY;
			double r = this.radiusBlocks;
			int rounding = this.rounding;
			ThreadLocal<SurfaceCache> cache = ThreadLocal.withInitial(SurfaceCache::new);

			return new DensitySampler() {
				private final SurfaceValue value = (c, x, y, z, surface) -> this.value(surface);

				@Override
				public void sampleVolume(SamplerContext ctx, DensityBuffer buffer, DensityVolume volume) {
					sampleBySurface(ctx, buffer, volume, cy, r, rounding, cache.get(), this.value);
				}

				@Override
				public float sampleValue(SamplerContext ctx, int x, int y, int z) {
					double[] surface = new double[3];
					CubePlanetMath.roundedCubeSurfacePoint(x, y - cy, z, r, rounding, surface);
					return cache.get().get(ctx, x, y, z, surface, this.value);
				}

				private float value(double[] surface) {
					double sx = surface[0] * 0.25;
					double sy = surface[1] * 0.25;
					double sz = surface[2] * 0.25;

					float raw = switch (ax) {
						case X -> compiledNoise.get(sx, sy, sz);
						case Y -> compiledNoise.get(sy, sz, sx);
						case Z -> compiledNoise.get(sz, sx, sy);
					};
					return raw * 4.0f;
				}
			};
		}

		@Override
		public DensityFunction rewriteChildren(DfRewriteRule rule) {
			return this;
		}

		@Override
		public int domainAxes() {
			return DensityFunction.ALL_AXES;
		}

		@Override
		public MapCodec<? extends DensityFunction> codec() {
			return ShiftNoiseFunction.ShiftA.CODEC;
		}
	}

	/** Where this noise is above {@link #PATCH_THRESHOLD}, the bottom slide fades to air, and the bedrock cube is open to the caves. */
	private static final double PATCH_THRESHOLD = 0.22;
	private static final double PATCH_FADE = 0.1;
	private static final int PATCH_OCTAVE = -7;
	/** A bedrock face narrower than this gets finer patches, so that a small cube has some of each. */
	private static final double PATCH_MIN_FACE_WIDTH = 256.0;
	/** The density that the slide fades to in a patch. Positive is solid. */
	private static final float PATCH_DENSITY = -0.4f;

	/**
	 * The density that the bottom slide fades to. It is the solid constant of vanilla, and in the patches of a noise it
	 * is {@link #PATCH_DENSITY}. The noise is read at the point of the bedrock cube under the position, in cube coordinates,
	 * so it is the same on every face, whole across a diagonal, and does not change with the height.
	 */
	public record CubeCoreFloorFunction(float solid, int centerY, int bedrockHalf) implements DensityFunction {
		@Override
		public DensitySampler compileSampler(CompileContext context) {
			Noise noise = NormalNoise.builder().setBaseOctave(PATCH_OCTAVE).setOctaveCount(3).build()
				.create(context.createRandom(Identifier.fromNamespaceAndPath("cubism", "core_patches")));
			float solid = this.solid;
			int cy = this.centerY;
			double half = this.bedrockHalf;
			double scale = Math.max(1.0, PATCH_MIN_FACE_WIDTH / (2.0 * half));
			return new DensitySampler() {
				@Override
				public void sampleVolume(SamplerContext ctx, DensityBuffer buffer, DensityVolume volume) {
					DensitySampler.sampleVolumeNaive(ctx, buffer, volume, this);
				}

				@Override
				public float sampleValue(SamplerContext ctx, int x, int y, int z) {
					int dy = y - cy;
					double k = scale * half / Math.max(1, Math.max(Math.abs(x), Math.max(Math.abs(dy), Math.abs(z))));
					float patch = Mth.clamp((float) ((noise.get(x * k, dy * k, z * k) - PATCH_THRESHOLD) / PATCH_FADE), 0.0f, 1.0f);
					return solid + patch * (PATCH_DENSITY - solid);
				}
			};
		}

		@Override
		public DensityFunction rewriteChildren(DfRewriteRule rule) {
			return this;
		}

		@Override
		public Interval range() {
			return Interval.of(Math.min(PATCH_DENSITY, this.solid), Math.max(PATCH_DENSITY, this.solid));
		}

		@Override
		public int domainAxes() {
			return DensityFunction.ALL_AXES;
		}

		@Override
		public MapCodec<ConstantFunction> codec() {
			return ConstantFunction.CODEC;
		}
	}

	public record CubeRadialGradientFunction(
		int fromCoordinate,
		int toCoordinate,
		float fromValue,
		float toValue,
		int centerY,
		int radiusBlocks,
		int surfaceY,
		int innerBedrockRadius,
		int deepslateDepth,
		int rounding,
		boolean squareFloor,
		Interval range
	) implements DensityFunction {
		@Override
		public DensitySampler compileSampler(CompileContext context) {
			int fromC = this.fromCoordinate;
			float invSpan = 1.0f / (float) (this.toCoordinate - this.fromCoordinate);
			float fromV = this.fromValue;
			float deltaV = this.toValue - this.fromValue;
			int cy = this.centerY;
			int r = this.radiusBlocks;
			int innerR = this.innerBedrockRadius;
			int rounding = this.rounding;
			boolean squareFloor = this.squareFloor;
			float surface = this.surfaceY;
			int core = r - innerR;
			int deepslate = this.deepslateDepth;

			return new DensitySampler() {
				@Override
				public void sampleVolume(SamplerContext ctx, DensityBuffer buffer, DensityVolume volume) {
					DensitySampler.sampleVolumeNaive(ctx, buffer, volume, this);
				}

				@Override
				public float sampleValue(SamplerContext ctx, int x, int y, int z) {
					float height = (float) (squareFloor ? squareCubeDistance(x, y - cy, z, r) : CubePlanetMath.roundedCubeDistance(x, y - cy, z, r, rounding));
					// The crust down to the inner bedrock takes the 128 vanilla heights below the surface, band by band.
					float vanillaY = height >= 0.0f ? surface + height
						: height <= -core ? surface - 128.0f
						: surface - CubePlanetMath.vanillaDepth(-height, deepslate, core);

					float t = Mth.clamp((vanillaY - fromC) * invSpan, 0.0f, 1.0f);
					return fromV + t * deltaV;
				}
			};
		}

		@Override
		public DensityFunction rewriteChildren(DfRewriteRule rule) {
			return this;
		}

		@Override
		public int domainAxes() {
			return DensityFunction.ALL_AXES;
		}

		@Override
		public MapCodec<? extends DensityFunction> codec() {
			return GradientFunction.CODEC;
		}
	}
}
