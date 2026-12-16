package dev.cubism.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.client.SeamClient;
import dev.cubism.cube.SeamLayout;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTracker;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Sodium draws a chunk only when its 8 neighbors have block and light data. No chunk loads past the strip of a face,
 * so the outer row of the strip never drew. That row is air, except near the build height over an edge, where the
 * wedge is wider than the strip and a placed block stayed invisible. A neighbor outside every region counts as ready.
 */
@Mixin(value = ChunkTracker.class, remap = false)
public abstract class ChunkTrackerMixin {
	@WrapOperation(method = "updateMerged", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/Long2IntOpenHashMap;get(J)I", ordinal = 1))
	private int cubism$readyPastStrip(Long2IntOpenHashMap statuses, long pos, Operation<Integer> original) {
		SeamLayout layout = SeamClient.layout;
		if (layout != null) {
			int x = ChunkPos.getX(pos) * 16 + 8;
			int z = ChunkPos.getZ(pos) * 16 + 8;
			if (layout.regionAt(x, z) < 0) {
				return 3;
			}
		}
		return original.call(statuses, pos);
	}
}
