package dev.cubism.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhRoughSurfaceGenerator;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import dev.cubism.compat.voxyworldgenv3.CubeScan;
import dev.cubism.cube.SeamLayout;
import java.util.ArrayList;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Distant Horizons first draws a quick surface from the terrain noise, then replaces it with LODs from generated chunks.
 * The noise has terrain everywhere, but a cube world has blocks only in the six face regions: the chunk generation clears
 * the rest. Without this the quick pass draws vanilla terrain around the faces until the chunk pass removes it.
 */
@Mixin(value = DhRoughSurfaceGenerator.class, remap = false)
abstract class RoughSurfaceGeneratorMixin {
	/** Blocks past the rounded shoulder that the quick pass also leaves without water. */
	@Unique
	private static final int EDGE_MARGIN = 16;
	/** DH's NO_WATER_HEIGHT. */
	@Unique
	private static final int NO_WATER = Integer.MIN_VALUE;

	@Shadow
	@Final
	private IServerLevelWrapper serverLevelWrapper;

	/** The cube of the column whose surface DH is looking for, for the solid test in DH's static search methods. */
	@Unique
	private static final ThreadLocal<@Nullable SeamLayout> SEARCH_LAYOUT = new ThreadLocal<>();

	/** The bottom of the wedge under the column being written, counted from the bottom of the level. */
	@Unique
	private static final ThreadLocal<int[]> WEDGE_FLOOR = ThreadLocal.withInitial(() -> new int[] {Integer.MIN_VALUE});

	/**
	 * Near an edge the terrain noise holds the next face as a wall up to the top of the cube, and the chunk pass clears
	 * it. The quick pass found the top of that wall as the surface and drew tall stone slabs along the edges. The
	 * search now counts only blocks inside the wedge of the column, as the chunk pass keeps them.
	 */
	@Inject(method = "generateSurface", at = @At("HEAD"))
	private void cubism$holdLayout(CallbackInfo ci) {
		SEARCH_LAYOUT.set(SeamLayout.of((ServerLevel) this.serverLevelWrapper.getWrappedMcObject()));
	}

	@Inject(method = "generateSurface", at = @At("RETURN"))
	private void cubism$releaseLayout(CallbackInfo ci) {
		SEARCH_LAYOUT.remove();
	}

	@Inject(method = "isNoiseSolidAtBlockPos", at = @At("HEAD"), cancellable = true)
	private static void cubism$solidInWedge(@Coerce Object params, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
		SeamLayout layout = SEARCH_LAYOUT.get();
		if (layout != null && !layout.insideWedge(x, y, z)) {
			cir.setReturnValue(false);
		}
	}

	/**
	 * DH reads the biome at the surface height counted from the bottom of the level, which is the real height plus
	 * the depth of the level. In vanilla the biome barely changes that far up. On the cube that point lies over another
	 * part of the cube, often over the next face, and the quick pass took that face's climate.
	 */
	@ModifyArg(method = "generateSurface", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/DhRoughSurfaceGenerator;getBiomeAtBlockPos(Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/DhRoughSurfaceGenerator$GenParams;Lcom/seibel/distanthorizons/core/wrapperInterfaces/world/IServerLevelWrapper;III)Lcom/seibel/distanthorizons/core/wrapperInterfaces/world/IBiomeWrapper;"), index = 3)
	private int cubism$biomeAtSurface(int relativeY) {
		return SEARCH_LAYOUT.get() == null ? relativeY : relativeY + this.serverLevelWrapper.getMinHeight();
	}

	@WrapOperation(method = "generateSurface", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/DhRoughSurfaceGenerator;populateApiDataPoints(Lcom/seibel/distanthorizons/api/objects/data/IDhApiFullDataSource;Ljava/util/ArrayList;IIZLcom/seibel/distanthorizons/core/wrapperInterfaces/block/IBlockStateWrapper;Lcom/seibel/distanthorizons/core/wrapperInterfaces/world/IBiomeWrapper;III)V"))
	private void cubism$skipOutsideFaces(DhRoughSurfaceGenerator generator, IDhApiFullDataSource source, ArrayList<?> points, int waterHeight, int surfaceHeight, boolean cold,
			IBlockStateWrapper block, IBiomeWrapper biome, int maxHeight, int x, int z, Operation<Void> original,
			@Local(name = "blockX") int blockX, @Local(name = "blockZ") int blockZ) {
		SeamLayout layout = SEARCH_LAYOUT.get();
		if (layout == null) {
			original.call(generator, source, points, waterHeight, surfaceHeight, cold, block, biome, maxHeight, x, z);
			return;
		}
		if (CubeScan.outside((ServerLevel) this.serverLevelWrapper.getWrappedMcObject(), Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16))) {
			return;
		}
		int fromCenter = Math.max(Math.abs(blockX - layout.offsetX(layout.faceIndexAt(blockX))), Math.abs(blockZ));
		// A face region reaches past the edge of its face. That strip stands for the next face, which draws it from its
		// own region, so the quick pass leaves it empty. It drew tall slabs there, folded along the edge.
		if (fromCenter > layout.radius) {
			return;
		}
		// The quick pass fills water flat to sea level. Near an edge the surface of the cube curves down under sea level,
		// so that flat water stood out over the next face once folded. Those columns keep their land and lose the water
		// until the chunk pass fills them. Leaving the columns out instead left a ring of holes around each face, and
		// DH's fade showed those holes through the vanilla chunks at the end of the render distance.
		int water = fromCenter > layout.radius - layout.edgeRounding() - EDGE_MARGIN ? NO_WATER : waterHeight;
		int[] floor = WEDGE_FLOOR.get();
		floor[0] = layout.nether ? Integer.MIN_VALUE : layout.centerY + fromCenter - this.serverLevelWrapper.getMinHeight();
		try {
			original.call(generator, source, points, water, surfaceHeight, cold, block, biome, maxHeight, x, z);
		} finally {
			floor[0] = Integer.MIN_VALUE;
		}
	}

	/**
	 * The quick pass stands each column on the bottom of the level. Near an edge most of that column lies past the
	 * diagonal, in the wedge of the next face, and once folded it stood out over that face's terrain as a slab. The
	 * column now starts at the bottom of its own wedge, where the chunk pass ends it too.
	 */
	@ModifyArg(method = "populateApiDataPoints", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/api/objects/data/DhApiTerrainDataPoint;create(BIIIILcom/seibel/distanthorizons/api/interfaces/block/IDhApiBlockStateWrapper;Lcom/seibel/distanthorizons/api/interfaces/block/IDhApiBiomeWrapper;)Lcom/seibel/distanthorizons/api/objects/data/DhApiTerrainDataPoint;", ordinal = 0), index = 3)
	private int cubism$standOnWedgeFloor(int bottom, @Local(argsOnly = true, ordinal = 1) int surfaceHeight) {
		int floor = WEDGE_FLOOR.get()[0];
		return floor == Integer.MIN_VALUE ? bottom : Math.max(bottom, Math.min(floor, surfaceHeight - 1));
	}
}
