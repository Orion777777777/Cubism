package dev.cubism.mixin.worldgen;

import com.google.common.base.Suppliers;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.cubism.CubismMod;
import dev.cubism.core.CoreCavern;
import dev.cubism.worldgen.CubeSettings;
import dev.cubism.worldgen.FlatLayers;
import dev.cubism.worldgen.PlanetMap;
import dev.cubism.worldgen.structure.SeamFold;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SpawnTargetPoint;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.server.level.WorldGenRegion;
import org.apache.commons.lang3.mutable.MutableObject;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.blending.Blender;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Outside its wedge, a face region is first filled with the real cube terrain, so that surface rules, aquifers and
 * carvers near the wedge wall see the same neighbors as in the cube. When the terrain step is done, that space is
 * cleared, because it belongs to other faces.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin implements CubeSettings.Holder {
	@Shadow
	@Final
	@Mutable
	public static MapCodec<NoiseBasedChunkGenerator> CODEC;

	@Unique
	private @Nullable CubeSettings cubism$settings;

	@Unique
	private volatile @Nullable SeamLayout cubism$layout;

	/** The noise column of the overworld cube, lowered under a deep core, or null to compute it again. */
	@Unique
	private volatile @Nullable NoiseSettings cubism$column;

	@Unique
	private static final int SEA_BARRIER_RANGE = 24;

	@Unique
	private static final int SEA_SURFACE_DEPTH = 8;

	/** The width of an aquifer cell along the face. */
	@Unique
	private static final int AQUIFER_CELL_WIDTH = 16;

	/**
	 * The vanilla codec, with the cube settings as an optional field. The chunk generator registry takes the codec
	 * from this field after the class is initialized, so the registry gets this one.
	 */
	@Inject(method = "<clinit>", at = @At("TAIL"))
	private static void cubism$codecWithSettings(CallbackInfo ci) {
		CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
			BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
			NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(NoiseBasedChunkGenerator::generatorSettings),
			CubeSettings.CODEC.optionalFieldOf("cubism").forGetter(g -> Optional.ofNullable(((CubeSettings.Holder) (Object) g).cubism$settings()))
		).apply(i, i.stable((biomes, settings, cube) -> {
			NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(biomes, settings);
			((CubeSettings.Holder) (Object) generator).cubism$setSettings(cube.orElse(null));
			return generator;
		})));
	}

	@Override
	public @Nullable CubeSettings cubism$settings() {
		return this.cubism$settings;
	}

	@Override
	public void cubism$setSettings(@Nullable CubeSettings settings) {
		this.cubism$settings = settings;
		this.cubism$column = null;
	}

	/**
	 * Under a core deeper than the default column, terrain noise starts as low as the column of the world, which the
	 * dimension type of its layers sets. The cube keeps its noise settings, by which the mod finds the cube.
	 */
	@ModifyExpressionValue(
		method = {"iterateNoiseColumn", "buildTerrain", "getGenDepth", "getMinY"},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;noiseSettings()Lnet/minecraft/world/level/levelgen/NoiseSettings;")
	)
	private NoiseSettings cubism$deepColumn(NoiseSettings original) {
		NoiseSettings column = this.cubism$column;
		if (column == null) {
			CubeSettings settings = this.cubism$settings;
			int minY = settings == null || !((NoiseBasedChunkGenerator) (Object) this).generatorSettings().is(CubismMod.SEAM_SETTINGS)
				? original.minY()
				: Math.min(original.minY(), settings.columnMinY());
			column = minY == original.minY() ? original : NoiseSettings.create(minY, original.height() + original.minY() - minY);
			this.cubism$column = column;
		}
		return column;
	}

	/** A chunk fills its terrain from its {@link SeamLayout#generationFloor}. The noise under it was wasted work. */
	@ModifyExpressionValue(
		method = "buildTerrain",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;clampToHeightAccessor(Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/NoiseSettings;")
	)
	private NoiseSettings cubism$fromWedgeFloor(NoiseSettings column, @Local(argsOnly = true) ChunkAccess chunk) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		int minY = layout == null ? Integer.MIN_VALUE : layout.generationFloor(chunk.getPos());
		if (minY <= column.minY()) {
			return column;
		}
		return new NoiseSettings(minY, Math.max(0, column.minY() + column.height() - minY));
	}

	/**
	 * Caves are carved with the aquifer of the terrain step, which holds only the part of the column that
	 * {@link #cubism$fromWedgeFloor} fills. A cave under it would read past the aquifer, and that part is cleared anyway.
	 */
	@WrapOperation(
		method = "applyCarvingMask",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/CarvingMask;visit(Lnet/minecraft/world/level/chunk/CarvingMask$Visitor;)V")
	)
	private void cubism$noCaveUnderColumn(
		CarvingMask mask, CarvingMask.Visitor visitor, Operation<Void> original, @Local(argsOnly = true) NoiseChunk noiseChunk
	) {
		int minY = noiseChunk.volume().minBlockY();
		original.call(mask, (CarvingMask.Visitor) (x, z, bottomY, topY) -> {
			if (topY >= minY) {
				visitor.visitColumn(x, z, Math.max(bottomY, minY), topY);
			}
		});
	}

	@Override
	public @Nullable SeamLayout cubism$layout() {
		return this.cubism$layout;
	}

	@Override
	public void cubism$setLayout(@Nullable SeamLayout layout) {
		this.cubism$layout = layout;
	}

	@Shadow
	@Final
	@Mutable
	private Supplier<Aquifer.FluidPicker> globalFluidPicker;

	/**
	 * The vanilla sea is flat in each face frame. Next to an edge the rounded ground sinks under it, and the flat sea
	 * stops at the diagonal as a wall of water. In a seam world, the sea level of a column follows the rounded cube.
	 * The settings and the layout are known only when the first chunk generates, so the choice is made then.
	 * <p>
	 * Vanilla floods everything under storage Y -54 with lava, but the cube has its whole crust over the bedrock, so
	 * that would be the whole deep. In the overworld, lava lies only as a sea over the bedrock cube, away from its edges.
	 * Elsewhere the deep has the water rule of the sea, like the caves above -54 in vanilla. The rule reads the cube
	 * position, so a position that two faces can see gets the same answer from both.
	 */
	@Inject(method = "<init>", at = @At("TAIL"))
	private void cubism$roundedSea(CallbackInfo ci) {
		Supplier<Aquifer.FluidPicker> vanilla = this.globalFluidPicker;
		this.globalFluidPicker = Suppliers.memoize(() -> {
			Aquifer.FluidPicker picker = vanilla.get();
			NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
			SeamLayout layout = SeamLayout.of(generator);
			if (layout == null) {
				return picker;
			}
			int seaLevel = generator.generatorSettings().value().seaLevel();
			BlockState fluid = generator.generatorSettings().value().defaultFluid();
			return (x, y, z) -> {
				Aquifer.FluidStatus status = picker.computeFluid(x, y, z);
				if (status.fluidType().is(Blocks.LAVA)) {
					if (layout.nether) {
						return status;
					}
					if (cubism$inLavaSea(layout, x, y, z)) {
						return new Aquifer.FluidStatus(layout.centerY + layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP + CoreCavern.LAVA_SEA_HEIGHT + 1, status.fluidType());
					}
				}
				return new Aquifer.FluidStatus(layout.seaLevelAt(x, z, seaLevel), fluid);
			};
		});
	}

	/** The edge of the lava sea wanders this far in and out along the face. */
	@Unique
	private static final float LAVA_SHORE_WOBBLE = 12.0F;

	/** Blocks along the face per turn of the shore wobble. */
	@Unique
	private static final float LAVA_SHORE_WAVELENGTH = 96.0F;

	/** The bank under the lava climbs from the floor to over the lava over this many blocks. */
	@Unique
	private static final float LAVA_SHORE_RAMP_IN = 16.0F;

	/** Past the shore, the bank goes down to the floor again over this many blocks, short of the edge of the cube. */
	@Unique
	private static final float LAVA_SHORE_RAMP_OUT = 20.0F;

	@Unique
	private static final SimplexNoise LAVA_SHORE_NOISE = new SimplexNoise(RandomSource.create(0x1A7A5EAL));

	/**
	 * True for the cube position of a storage position that lies over the face of the bedrock cube up to
	 * {@link CoreCavern#LAVA_SEA_HEIGHT}, inside the shore, see {@link #cubism$pastShore}.
	 */
	@Unique
	private static boolean cubism$inLavaSea(SeamLayout layout, int x, int y, int z) {
		int[] cube = new int[3];
		layout.toCube(layout.faceIndexAt(x), x, y, z, cube);
		int half = layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP;
		return cubism$top(cube, layout.centerY) - half <= CoreCavern.LAVA_SEA_HEIGHT && cubism$pastShore(cube, layout.centerY, half) <= 0.0F;
	}

	/** The distance of a cube position from the center along its largest axis. */
	@Unique
	private static int cubism$top(int[] cube, int centerY) {
		return Math.max(Math.abs(cube[0]), Math.max(Math.abs(cube[1] - centerY), Math.abs(cube[2])));
	}

	/**
	 * How far a cube position lies past the shore of the lava sea, toward the nearest edge of the face of the bedrock
	 * cube. The nearest edge is across the larger of the two cube axes that are not the face axis. The shore lies about
	 * {@link CoreCavern#LAVA_SEA_EDGE_MARGIN} in from the edges and wanders, so that it does not run as a straight line across an
	 * open cave of a large cube. The wobble reads the position on the bedrock cube, so two faces that see one position
	 * agree, and the height above the floor does not tilt the shore.
	 */
	@Unique
	private static float cubism$pastShore(int[] cube, int centerY, int half) {
		int a = Math.abs(cube[0]);
		int b = Math.abs(cube[1] - centerY);
		int c = Math.abs(cube[2]);
		int top = Math.max(a, Math.max(b, c));
		int across = a + b + c - top - Math.min(a, Math.min(b, c));
		double k = (double) half / Math.max(1, top) / LAVA_SHORE_WAVELENGTH;
		float wobble = LAVA_SHORE_NOISE.get(cube[0] * k, (cube[1] - centerY) * k, cube[2] * k) * LAVA_SHORE_WOBBLE;
		return across - (half - CoreCavern.LAVA_SEA_EDGE_MARGIN) + wobble;
	}

	/**
	 * The lava sea is decided once per aquifer cell, so it stopped on the cell lines near its edge, as straight walls of
	 * lava with no bank in front of them. A bank of stone now rises under the lava to over its surface at the shore and
	 * goes down again behind it, where open caves reach the floor of the core. Lava of a cell that reaches past the
	 * shore turns to air. Returns null for the bank, air for cut lava, or the state of the aquifer.
	 */
	@Unique
	private static @Nullable BlockState cubism$lavaShore(SeamLayout layout, int x, int y, int z, @Nullable BlockState state) {
		int half = layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP;
		// The face axis of the storage frame is Y, so a block higher than this lies over the band in every frame.
		if (y - layout.centerY > half + CoreCavern.LAVA_SEA_HEIGHT + 1 || half <= CoreCavern.LAVA_SEA_EDGE_MARGIN) {
			return state;
		}
		int[] cube = new int[3];
		layout.toCube(layout.faceIndexAt(x), x, y, z, cube);
		int height = cubism$top(cube, layout.centerY) - half;
		if (height < 1 || height > CoreCavern.LAVA_SEA_HEIGHT + 1) {
			return state;
		}
		float past = cubism$pastShore(cube, layout.centerY, half);
		float crest = CoreCavern.LAVA_SEA_HEIGHT + 1;
		float bank = past <= 0.0F ? crest * (1.0F + past / LAVA_SHORE_RAMP_IN) : crest * (1.0F - past / LAVA_SHORE_RAMP_OUT);
		if (height <= bank) {
			return null;
		}
		return past > 0.0F && state != null && state.is(Blocks.LAVA) ? Blocks.AIR.defaultBlockState() : state;
	}

	/**
	 * Where the sea bends over a rounded edge, its level drops from column to column, but the aquifer takes the level
	 * once per aquifer cell. The sea was then flat over each cell, with cliffs of water and pockets of air between
	 * cells, and the ice of a cold sea showed them as broken shelves. It also built a stone barrier between the water
	 * of one cell and the air of the next, which stood as a ridge in the open sea. In the rounded band, the open space
	 * near the sea surface takes the sea of its own column. A barrier near the sea also turns to sea up to one aquifer
	 * cell in from the band: a cell centered past the edge has no sea, and with a small rounding its barrier stood on
	 * the face, short of the band, as strips of land along the diagonal.
	 */
	@WrapOperation(
		method = "doFill",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/Aquifer;computeSubstance(IIID)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private @Nullable BlockState cubism$seaInsteadOfBarrier(Aquifer aquifer, int x, int y, int z, double density, Operation<BlockState> original) {
		return this.cubism$sea(x, y, z, density, original.call(aquifer, x, y, z, density));
	}

	/**
	 * Caves carve with the aquifer too, and a cave that reached the sea near an edge took the low level of the aquifer
	 * cell there. It left air in the sea, held up by the water around it until a block update next to it.
	 */
	@ModifyExpressionValue(
		method = "applyCarvingMask",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseChunk;aquifer()Lnet/minecraft/world/level/levelgen/Aquifer;")
	)
	private Aquifer cubism$seaInCaves(Aquifer aquifer) {
		return new Aquifer() {
			@Override
			public @Nullable BlockState computeSubstance(int x, int y, int z, double density) {
				return NoiseBasedChunkGeneratorMixin.this.cubism$sea(x, y, z, density, aquifer.computeSubstance(x, y, z, density));
			}

			@Override
			public boolean shouldScheduleFluidUpdate() {
				return aquifer.shouldScheduleFluidUpdate();
			}
		};
	}

	@Unique
	private @Nullable BlockState cubism$sea(int x, int y, int z, double density, @Nullable BlockState state) {
		if (density > 0.0) {
			return state;
		}
		NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
		SeamLayout layout = SeamLayout.of(generator);
		if (layout == null) {
			return state;
		}
		if (!layout.nether) {
			BlockState shore = cubism$lavaShore(layout, x, y, z, state);
			if (shore != state) {
				return shore;
			}
		}
		if (state != null && state.is(Blocks.LAVA)) {
			return state;
		}
		if (state == null) {
			if (!layout.nearEdge(x, z, layout.edgeRounding() + AQUIFER_CELL_WIDTH)) {
				return state;
			}
			Aquifer.FluidStatus sea = this.globalFluidPicker.get().computeFluid(x, y, z);
			return Math.abs(y - sea.fluidLevel()) <= SEA_BARRIER_RANGE ? sea.at(y) : state;
		}
		// The aquifer cell at the edge reaches one cell in from the band, and its low level left air under the sea there.
		if (!layout.nearEdge(x, z, layout.edgeRounding() + AQUIFER_CELL_WIDTH)) {
			return state;
		}
		Aquifer.FluidStatus sea = this.globalFluidPicker.get().computeFluid(x, y, z);
		// Above the flat sea level and deeper than the surface layer, the aquifer keeps its own water and dry caves.
		return y >= sea.fluidLevel() - SEA_SURFACE_DEPTH && y < generator.generatorSettings().value().seaLevel() ? sea.at(y) : state;
	}

	/**
	 * Vanilla searches up to 2048 blocks from the origin for land, which leads into other face regions and the space
	 * between wedges. Here the search stays near the center of the spawn face, away from the mountain rims of the
	 * edges. The fitness is the vanilla one.
	 */
	@WrapOperation(
		method = "getOrigin",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSpawnFinder;findSpawnPosition(Ljava/util/List;Lnet/minecraft/world/level/levelgen/densityfunction/DensitySamplerSet;)Lnet/minecraft/core/BlockPos;")
	)
	private BlockPos cubism$spawnOnTopFace(List<SpawnTargetPoint> targets, DensitySamplerSet samplers, Operation<BlockPos> original) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout == null) {
			return original.call(targets, samplers);
		}
		// Past Huge, the search stays near the face center: a Planetary face has a billion candidate columns.
		int limit = Math.min(layout.radius / 2, 1024);
		int offset = layout.offsetX(CubeSettings.of((ChunkGenerator) (Object) this).spawnFaceIndex());
		BlockPos best = new BlockPos(offset, 0, 0);
		long bestFitness = Long.MAX_VALUE;
		for (int x = -limit; x <= limit; x += 16) {
			for (int z = -limit; z <= limit; z += 16) {
				long fitness = Long.MAX_VALUE;
				for (SpawnTargetPoint target : targets) {
					fitness = Math.min(fitness, target.sampleFitness(samplers, offset + x, 0, z));
				}
				fitness = fitness * 2048L * 2048L + (long) x * x + (long) z * z;
				if (fitness < bestFitness) {
					bestFitness = fitness;
					best = new BlockPos(offset + x, 0, z);
				}
			}
		}
		return best;
	}

	/**
	 * Structures take their height from this column of the terrain density, before the space outside the wedge is
	 * cleared. Past an edge that space holds the next face, which stands as a wall up to the top of the cube, and a
	 * village placed on it floats in the sky of that face. The column reads air there, as the generated chunk does.
	 */
	@WrapOperation(
		method = "iterateNoiseColumn",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/Aquifer;computeSubstance(IIID)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private @Nullable BlockState cubism$airOutsideWedge(Aquifer aquifer, int x, int y, int z, double density, Operation<BlockState> original) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && !layout.insideWedge(x, y, z)) {
			return Blocks.AIR.defaultBlockState();
		}
		return original.call(aquifer, x, y, z, density);
	}

	/**
	 * A structure is laid out on the flat plane of its face, and the plane past an edge is folded onto the neighbor
	 * face (see {@link SeamFold}). The ground of that part is the ground of the neighbor face at the folded column.
	 */
	@WrapMethod(method = "iterateNoiseColumn")
	private OptionalInt cubism$foldedColumn(
		LevelHeightAccessor heights, RandomState randomState, int x, int z, @Nullable MutableObject<NoiseColumn> column,
		@Nullable Predicate<BlockState> tester, Operation<OptionalInt> original
	) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && !PlanetMap.SAMPLING.get()) {
			SeamFold.Fold fold = layout.foldOfColumn(x, z);
			if (fold != null) {
				return original.call(heights, randomState, fold.x(x, z), fold.z(x, z), column, tester);
			}
		}
		return original.call(heights, randomState, x, z, column, tester);
	}

	/** Space and the chunks past every face region have no terrain, see {@code SpaceChunksMixin}. */
	@Inject(method = "buildTerrain", at = @At("HEAD"), cancellable = true)
	private void cubism$noTerrainInEmptyChunks(
		ChunkAccess chunk, Blender blender, RandomState randomState, StructureManager structureManager, BiomeManager biomeManager,
		@Nullable WorldGenRegion carverRegion, Set<Holder<Biome>> possibleBiomes, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
	) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && layout.emptyChunk(chunk.getPos())) {
			cir.setReturnValue(CompletableFuture.completedFuture(chunk));
		}
	}

	@Inject(method = "spawnOriginalMobs", at = @At("HEAD"), cancellable = true)
	private void cubism$noMobsInEmptyChunks(WorldGenRegion region, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && layout.emptyChunk(region.getCenter())) {
			ci.cancel();
		}
	}

	@ModifyReturnValue(method = "buildTerrain", at = @At("RETURN"))
	private CompletableFuture<ChunkAccess> cubism$clearOutsideWedge(CompletableFuture<ChunkAccess> future) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout == null) {
			return future;
		}
		return future.thenApply(chunk -> {
			if (layout.flat() != null) {
				fillFlat(chunk, layout, layout.flat());
			}
			clearOutsideWedge(chunk, layout);
			return chunk;
		});
	}

	/** A flat cube skips the surface rules and the caves: {@link #fillFlat} sets every block. */
	@Inject(method = {"buildSurface", "generateCarvers"}, at = @At("HEAD"), cancellable = true)
	private void cubism$flatSkips(CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && layout.flat() != null) {
			ci.cancel();
		}
	}

	/** Sets every block of a flat cube by its depth, which also removes the water that the aquifer put above the ground. */
	private static void fillFlat(ChunkAccess chunk, SeamLayout layout, FlatLayers flat) {
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				if (!layout.inRegion(minX + x, minZ + z)) {
					continue;
				}
				for (int y = chunk.getMinY(); y < chunk.getMaxY(); y++) {
					BlockState state = flat.at(layout.depthAt(minX + x, y, minZ + z), layout.deepslateDepth, layout.coreDepth - CoreCavern.BEDROCK_TOP);
					LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
					if (section.getBlockState(x, y & 15, z) != state) {
						section.setBlockState(x, y & 15, z, state, false);
					}
				}
			}
		}
		EnumSet<Heightmap.Types> types = EnumSet.noneOf(Heightmap.Types.class);
		for (var entry : chunk.getHeightmaps()) {
			types.add(entry.getKey());
			chunk.setHeightmap(entry.getKey(), new long[entry.getValue().getRawData().length]);
		}
		Heightmap.primeHeightmaps(chunk, types);
	}

	/**
	 * The lowest storage Y of a column inside its wedge, or the top of the chunk. The wedge widens upward, so a column
	 * is outside up to some height and inside above it. That height is about the distance from the face middle, and the
	 * wedge test settles the ties of the diagonal.
	 */
	private static int wedgeBottom(ChunkAccess chunk, SeamLayout layout, int x, int z) {
		if (!layout.inRegion(x, z)) {
			return chunk.getMaxY() + 1;
		}
		int across = Math.max(Math.abs(x - layout.offsetX(layout.faceIndexAt(x))), Math.abs(z));
		int y = Math.clamp(layout.centerY + across, chunk.getMinY(), chunk.getMaxY() + 1);
		while (y > chunk.getMinY() && layout.insideWedge(x, y - 1, z)) {
			y--;
		}
		while (y <= chunk.getMaxY() && !layout.insideWedge(x, y, z)) {
			y++;
		}
		return y;
	}

	private static void clearOutsideWedge(ChunkAccess chunk, SeamLayout layout) {
		BlockState air = Blocks.AIR.defaultBlockState();
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		boolean changed = false;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				int wedgeBottom = wedgeBottom(chunk, layout, minX + x, minZ + z);
				for (int y = chunk.getMinY(); y < wedgeBottom; y++) {
					LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
					if (section.hasOnlyAir()) {
						y |= 15;
						continue;
					}
					if (!section.getBlockState(x, y & 15, z).isAir()) {
						section.setBlockState(x, y & 15, z, air, false);
						changed = true;
					}
				}
			}
		}
		if (changed) {
			EnumSet<Heightmap.Types> types = EnumSet.noneOf(Heightmap.Types.class);
			for (var entry : chunk.getHeightmaps()) {
				types.add(entry.getKey());
				chunk.setHeightmap(entry.getKey(), new long[entry.getValue().getRawData().length]);
			}
			Heightmap.primeHeightmaps(chunk, types);
		}
	}
}
