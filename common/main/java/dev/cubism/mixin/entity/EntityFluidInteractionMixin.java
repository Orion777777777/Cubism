package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.cube.SeamLayout;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla skips the fluid test when no section under the entity holds a fluid. Outside its wedge, a section holds
 * only cleared air, but the fluid reads go across the seam. The test runs whenever the box reaches out of the wedge.
 * <p>
 * On the server, the vanilla test asks for each chunk with {@code getChunk(..., false)}, which waits on the server
 * thread while the chunk is still loading or generating. Vanilla never meets such a chunk next to an entity, but a cube
 * level does: a profile of a server showed 7% of the tick in that wait (issue #38). The test across the seam then
 * read the chunk with a load. A chunk that is not ready yet now skips the test, as an absent chunk does in vanilla.
 */
@Mixin(EntityFluidInteraction.class)
public abstract class EntityFluidInteractionMixin {
	// The wildcard reaches the code on NeoForge too, which moves it into an overload with one more parameter.
	@WrapOperation(
		method = "update*",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityFluidInteraction;hasFluidAndLoaded(Lnet/minecraft/world/level/Level;IIIIII)Z")
	)
	private boolean cubism$fluidAcrossSeam(Level level, int x0, int y0, int z0, int x1, int y1, int z1, Operation<Boolean> original) {
		SeamLayout layout = SeamLayout.of(level);
		if (layout == null) {
			return original.call(level, x0, y0, z0, x1, y1, z1);
		}
		if (!level.isClientSide() && !cubism$chunksReady(level, x0, z0, x1, z1)) {
			return false;
		}
		if (original.call(level, x0, y0, z0, x1, y1, z1)) {
			return true;
		}
		// A wedge is convex, so the box is in it when all its corners are.
		for (int x : new int[] {x0, x1}) {
			for (int y : new int[] {y0, y1}) {
				for (int z : new int[] {z0, z1}) {
					if (!layout.insideWedge(x, y, z)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean cubism$chunksReady(Level level, int x0, int z0, int x1, int z1) {
		for (int chunkZ = SectionPos.blockToSectionCoord(z0); chunkZ <= SectionPos.blockToSectionCoord(z1); chunkZ++) {
			for (int chunkX = SectionPos.blockToSectionCoord(x0); chunkX <= SectionPos.blockToSectionCoord(x1); chunkX++) {
				if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
					return false;
				}
			}
		}
		return true;
	}
}
