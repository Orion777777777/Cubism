package dev.cubism.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.core.CoreCavern;
import dev.cubism.cube.SeamLayout;
import dev.cubism.worldgen.VanillaHeights;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A start projected to a heightmap takes its start height as a vanilla offset above the ground.
 * <p>
 * The ancient city starts where its biome is. Vanilla puts the start at one height, and the deep dark is there. In a cube
 * world the deep dark begins much lower, so the city would find its biome almost nowhere. The start moves down to the
 * first height where the biome fits, and a city whose biome is nowhere in the column does not generate.
 * <p>
 * The city then rises out of the lava sea over the bedrock core if it reaches it (#47). Vanilla keeps its floor a few
 * blocks over the lava of the deep. On the cube, the vanilla start height takes the stretch of the layers, so with a thin
 * band between the deepslate and the core it lands in the lava sea and in the bedrock. Its biome stays checked at the start,
 * where it was found. Trial chambers rise the same way, as their vanilla depth also takes the stretch.
 */
@Mixin(JigsawStructure.class)
public abstract class JigsawStructureMixin {
	/** Room for the center piece below its start: it reaches 24 blocks down, and the lowest 8 are kept free. */
	private static final int FLOOR_MARGIN = 32;
	private static final int STEP = 4;
	/** Blocks of rock between the floor of a risen structure and the top of the lava sea. Vanilla keeps 2 over its lava. */
	@Unique
	private static final int LAVA_CLEARANCE = 4;
	/** Blocks of rock that a risen structure keeps under the surface of the cube. */
	@Unique
	private static final int SURFACE_COVER = 16;
	/** The pieces of a vanilla city reach this far below and above its start. */
	@Unique
	private static final int CITY_BELOW_START = 25;
	@Unique
	private static final int CITY_ABOVE_START = 17;

	@WrapOperation(
		method = "findGenerationPoint",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/heightproviders/HeightProvider;sample(Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/WorldGenerationContext;)I")
	)
	private int cubism$startInBiome(
		HeightProvider provider, RandomSource random, WorldGenerationContext heights, Operation<Integer> original,
		@Local(argsOnly = true) Structure.GenerationContext context
	) {
		// With a heightmap, the start height is a distance above the ground, not a vanilla Y, so the layers of the cube
		// do not move it. Moved, it stood the start of a village or a modded tower in the air, by the stretch at Y 0.
		if (((JigsawStructureAccessor) this).cubism$projectStartToHeightmap().isPresent()) {
			VanillaHeights vanilla = (VanillaHeights) heights;
			SeamLayout layout = vanilla.cubism$layout();
			vanilla.cubism$setLayout(null);
			try {
				return original.call(provider, random, heights);
			} finally {
				vanilla.cubism$setLayout(layout);
			}
		}
		int height = original.call(provider, random, heights);
		if (SeamLayout.of(context.chunkGenerator()) == null || !BuiltinStructures.ANCIENT_CITY.equals(this.cubism$key(context))) {
			return height;
		}
		int x = QuartPos.fromBlock(context.chunkPos().getMinBlockX());
		int z = QuartPos.fromBlock(context.chunkPos().getMinBlockZ());
		for (int y = height; y >= context.heightAccessor().getMinY() + FLOOR_MARGIN; y -= STEP) {
			if (context.validBiome().test(context.biomeResolver().getNoiseBiome(x, QuartPos.fromBlock(y), z))) {
				return y;
			}
		}
		return height;
	}

	@WrapOperation(
		method = "findGenerationPoint",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/pools/JigsawPlacement;addPieces(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;Lnet/minecraft/core/Holder;Ljava/util/Optional;ILnet/minecraft/core/BlockPos;ZLjava/util/Optional;Lnet/minecraft/world/level/levelgen/structure/structures/JigsawStructure$MaxDistance;Lnet/minecraft/world/level/levelgen/structure/pools/alias/PoolAliasLookup;Lnet/minecraft/world/level/levelgen/structure/pools/DimensionPadding;Lnet/minecraft/world/level/levelgen/structure/templatesystem/LiquidSettings;)Ljava/util/Optional;")
	)
	private Optional<Structure.GenerationStub> cubism$clearOfTheLavaSea(
		Structure.GenerationContext context, Holder<StructureTemplatePool> pool, Optional<Identifier> startJigsaw, int maxDepth, BlockPos start,
		boolean expansionHack, Optional<Heightmap.Types> heightmap, JigsawStructure.MaxDistance maxDistance, PoolAliasLookup aliases,
		DimensionPadding padding, LiquidSettings liquids, Operation<Optional<Structure.GenerationStub>> original
	) {
		SeamLayout layout = SeamLayout.of(context.chunkGenerator());
		ResourceKey<Structure> key = layout == null || layout.nether ? null : this.cubism$key(context);
		boolean city = BuiltinStructures.ANCIENT_CITY.equals(key);
		if (!city && !BuiltinStructures.TRIAL_CHAMBERS.equals(key)) {
			return original.call(context, pool, startJigsaw, maxDepth, start, expansionHack, heightmap, maxDistance, aliases, padding, liquids);
		}
		// The aquifer fills the lava sea below this Y, see NoiseBasedChunkGeneratorMixin.
		int floor = layout.centerY + layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP + CoreCavern.LAVA_SEA_HEIGHT + 1 + LAVA_CLEARANCE;
		int ceiling = layout.surfaceY - SURFACE_COVER;
		// The pieces join at the risen start. Joined low, the pieces under the bottom of the column were left out, and only
		// the center piece was left.
		int lift = city ? cubism$lift(start.getY() - CITY_BELOW_START, start.getY() + CITY_ABOVE_START, floor, ceiling) : 0;
		Optional<Structure.GenerationStub> stub = original.call(
			context, pool, startJigsaw, maxDepth, start.above(lift), expansionHack, heightmap, maxDistance, aliases, padding, liquids
		);
		Optional<Consumer<StructurePiecesBuilder>> pieces = stub.flatMap(s -> s.generator().left());
		if (pieces.isEmpty()) {
			return stub;
		}
		// The biome is checked at the position of the stub, so it stays where the biome was found.
		return Optional.of(new Structure.GenerationStub(stub.get().position().below(lift), builder -> {
			pieces.get().accept(builder);
			BoundingBox box = builder.getBoundingBox();
			int rest = cubism$lift(box.minY(), box.maxY(), floor, ceiling);
			if (rest > 0) {
				builder.offsetPiecesVertically(rest);
			}
		}));
	}

	/** How far a city from {@code bottom} to {@code top} rises to stand on {@code floor}, without its top passing {@code ceiling}. */
	@Unique
	private static int cubism$lift(int bottom, int top, int floor, int ceiling) {
		return Math.max(0, Math.min(floor - bottom, ceiling - top));
	}

	@Unique
	private @Nullable ResourceKey<Structure> cubism$key(Structure.GenerationContext context) {
		return context.registryAccess().lookupOrThrow(Registries.STRUCTURE).getResourceKey((Structure) (Object) this).orElse(null);
	}
}
