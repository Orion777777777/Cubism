package dev.cubism.mixin.navigation;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.jspecify.annotations.Nullable;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.CubismMod;
import dev.cubism.cube.SeamLayout;
import dev.cubism.cube.SeamPaths;
import dev.cubism.worldgen.structure.CubeStructureSearch;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * "Nearest" structure for an eye of ender or a locate: the distance over the surface of the cube, not the distance
 * between storage positions, which put the faces side by side. Random spread structures are searched on every face (see
 * {@link CubeStructureSearch}), and the stronghold rings of vanilla are ranked by the distance over the surface.
 */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorDistanceMixin {
	/**
	 * Random spread structures are searched face by face, see {@link CubeStructureSearch}. Other placements, such as the
	 * stronghold rings, keep the vanilla search. The placements pick their chunks in static methods without the
	 * generator, which read the cube of this scope.
	 */
	@WrapMethod(method = "findNearestMapStructure")
	private @Nullable Pair<BlockPos, Holder<Structure>> cubism$searchInCube(
		ServerLevel level, HolderSet<Structure> wanted, BlockPos pos, int maxSearchRadius, boolean createReference,
		Operation<Pair<BlockPos, Holder<Structure>>> original
	) {
		SeamLayout layout = SeamLayout.of((ChunkGenerator) (Object) this);
		if (layout == null) {
			return original.call(level, wanted, pos, maxSearchRadius, createReference);
		}
		ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
		Map<RandomSpreadStructurePlacement, Set<Holder<Structure>>> spread = new LinkedHashMap<>();
		List<Holder<Structure>> others = new ArrayList<>();
		for (Holder<Structure> structure : wanted) {
			for (StructurePlacement placement : state.getPlacementsForStructure(structure)) {
				if (placement instanceof RandomSpreadStructurePlacement random) {
					spread.computeIfAbsent(random, p -> new HashSet<>()).add(structure);
				} else if (!others.contains(structure)) {
					others.add(structure);
				}
			}
		}
		return SeamLayout.withActive(layout, () -> {
			Pair<BlockPos, Holder<Structure>> ring = others.isEmpty() ? null
				: original.call(level, HolderSet.direct(others), pos, maxSearchRadius, createReference);
			if (spread.isEmpty() || !level.getServer().getWorldGenSettings().options().generateStructures()) {
				return ring;
			}
			Pair<BlockPos, Holder<Structure>> found = CubeStructureSearch.nearest(
				level, layout, state.getLevelSeed(), spread, pos, maxSearchRadius, createReference
			);
			if (ring == null || found == null) {
				return found == null ? ring : found;
			}
			Vec3 from = Vec3.atCenterOf(pos);
			double ringDistance = SeamPaths.distance(layout, from, Vec3.atCenterOf(ring.getFirst()));
			double foundDistance = SeamPaths.distance(layout, from, Vec3.atCenterOf(found.getFirst()));
			return ringDistance >= 0.0 && ringDistance <= foundDistance ? ring : found;
		});
	}

	@WrapOperation(
		method = "findNearestMapStructure",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;distSqr(Lnet/minecraft/core/Vec3i;)D")
	)
	private double cubism$surfaceDistance(net.minecraft.core.BlockPos self, Vec3i other, Operation<Double> original) {
		return this.cubism$distance(self, other, original);
	}

	@WrapOperation(
		method = "getNearestGeneratedStructure",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos$MutableBlockPos;distSqr(Lnet/minecraft/core/Vec3i;)D"),
		require = 0
	)
	private double cubism$surfaceDistanceOfRing(net.minecraft.core.BlockPos.MutableBlockPos self, Vec3i other, Operation<Double> original) {
		return this.cubism$distance(self, other, original);
	}

	private double cubism$distance(Vec3i self, Vec3i other, Operation<Double> original) {
		SeamLayout layout = SeamLayout.of((ChunkGenerator) (Object) this);
		if (layout != null) {
			double length = SeamPaths.distance(layout, Vec3.atCenterOf(self), Vec3.atCenterOf(other));
			if (length >= 0.0) {
				return length * length;
			}
		}
		return original.call(self, other);
	}
}
