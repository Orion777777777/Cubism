package dev.cubism.compat.voxyworldgenv3;

import dev.cubism.cube.SeamLayout;
import dev.cubism.cube.SeamPaths;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongPredicate;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The order in which Voxygen's ticket engine visits the chunks of a cube level: nearest first by the distance over the
 * surface of the cube. Its own walk goes out in rings in storage, where the six faces lie in a row, so it loaded the
 * faces in their storage order, the bottom face before some side faces next to the player.
 */
public final class CubeWalk {
	/** Voxygen restarts its walk every 2 chunks that the player moves. Sorting the cube again so often costs too much. */
	private static final int REBUILD_CHUNKS = 8;

	private @Nullable SeamLayout layout;
	private long @Nullable [] order;
	private int buildX;
	private int buildZ;
	private @Nullable CompletableFuture<long @Nullable []> pending;
	private int pendingX;
	private int pendingZ;
	private int centerX;
	private int centerZ;
	private int next;

	/**
	 * Follows the center of Voxygen's walk: starts the order again when Voxygen moved its center, and sorts the cube
	 * again in the background when the center moved far or to another face. Sorting a whole cube takes too long for a
	 * server tick. Returns false while there is no order for this cube yet: Voxygen then walks in its own order.
	 */
	public boolean follow(SeamLayout layout, int centerX, int centerZ, int radius) {
		if (this.pending != null && this.pending.isDone()) {
			long[] order = this.pending.join();
			this.pending = null;
			this.layout = order == null ? null : layout;
			this.order = order;
			this.buildX = this.pendingX;
			this.buildZ = this.pendingZ;
			this.next = 0;
		}
		if (this.layout != layout) {
			this.order = null;
		}
		if (this.centerX != centerX || this.centerZ != centerZ) {
			this.centerX = centerX;
			this.centerZ = centerZ;
			this.next = 0;
		}
		boolean stale = this.order == null || layout.faceIndexAt(this.buildX * 16) != layout.faceIndexAt(centerX * 16)
			|| Math.max(Math.abs(this.buildX - centerX), Math.abs(this.buildZ - centerZ)) >= REBUILD_CHUNKS;
		if (stale && this.pending == null) {
			this.pendingX = centerX;
			this.pendingZ = centerZ;
			this.pending = CompletableFuture.supplyAsync(() -> build(layout, centerX, centerZ, radius));
		}
		return this.ready();
	}

	/** The next chunk to visit, or {@link Long#MIN_VALUE} at the end, as Voxygen's own walk returns. */
	public long next() {
		return this.next < this.order.length ? this.order[this.next++] : Long.MIN_VALUE;
	}

	public boolean done() {
		return this.order != null && this.next >= this.order.length;
	}

	public boolean ready() {
		return this.order != null;
	}

	/** The chunks of the order that are not done yet. */
	public int missing(LongPredicate done) {
		int missing = 0;
		for (long chunk : this.order) {
			if (!done.test(chunk)) {
				missing++;
			}
		}
		return missing;
	}

	/** The chunks of every face within {@code radius} chunks of the center over the surface, nearest first. */
	private static long @Nullable [] build(SeamLayout layout, int centerX, int centerZ, int radius) {
		if (!layout.inRegion(centerX * 16 + 8, centerZ * 16 + 8)) {
			return null;
		}
		Vec3 from = new Vec3(centerX * 16 + 8, layout.surfaceY, centerZ * 16 + 8);
		int half = layout.spacing / 2;
		int side = layout.spacing / 16;
		double reach = radius * 16.0;
		LongArrayList chunks = new LongArrayList();
		LongArrayList keys = new LongArrayList();
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			// The center as seen from this face, to bound the chunks that can be in reach on a cube too large to walk whole.
			Vec3 seen = SeamPaths.aim(layout, new Vec3(layout.offsetX(face), layout.surfaceY, 0.0), from);
			int minX = Math.floorDiv(layout.offsetX(face) - half, 16);
			int minZ = Math.floorDiv(-half, 16);
			int x0 = Math.max(minX, (int) Math.floor((seen.x - reach) / 16.0));
			int x1 = Math.min(minX + side - 1, (int) Math.floor((seen.x + reach) / 16.0));
			int z0 = Math.max(minZ, (int) Math.floor((seen.z - reach) / 16.0));
			int z1 = Math.min(minZ + side - 1, (int) Math.floor((seen.z + reach) / 16.0));
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					double distance = SeamPaths.distance(layout, from, new Vec3(x * 16 + 8, layout.surfaceY, z * 16 + 8));
					if (distance >= 0.0 && distance <= reach) {
						keys.add((long) distance << 32 | chunks.size());
						chunks.add(ChunkPos.pack(x, z));
					}
				}
			}
		}
		long[] sorted = keys.toLongArray();
		Arrays.sort(sorted);
		long[] order = new long[sorted.length];
		for (int i = 0; i < sorted.length; i++) {
			order[i] = chunks.getLong((int) sorted[i]);
		}
		return order;
	}
}
