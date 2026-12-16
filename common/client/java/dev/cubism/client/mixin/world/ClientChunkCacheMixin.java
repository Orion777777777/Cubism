package dev.cubism.client.mixin.world;

import dev.cubism.client.debug.LoadTraceClient;
import dev.cubism.client.SeamChunkCacheAccess;
import dev.cubism.client.SeamChunkStorageAccess;
import dev.cubism.client.SeamClient;
import dev.cubism.client.render.SeamRenderer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the chunks of neighbor faces that the server sends across seams. They lie outside the square around the
 * player that vanilla stores, so vanilla would ignore them.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin implements SeamChunkCacheAccess {
	@Shadow @Final ClientLevel level;

	// Section compile workers read chunks while the client thread adds and drops them. Keyed by cubism$key.
	@Unique private final Map<Long, LevelChunk> seamChunks = new ConcurrentHashMap<>();
	// A copy of the range of the private vanilla storage: its center, and its radius from calculateStorageRange.
	@Unique private volatile int centerX;
	@Unique private volatile int centerZ;
	@Unique private volatile int storageRadius;

	/**
	 * The map key of a packed chunk position. Long.hashCode of a packed position is x ^ z: chunks in a 64 by 64 area
	 * share 64 hash values. The map bins turned into trees, and each lookup used reflection (#19). The mix is bijective.
	 */
	@Unique
	private static Long cubism$key(long pos) {
		return it.unimi.dsi.fastutil.HashCommon.mix(pos);
	}

	@Override
	public java.util.Collection<LevelChunk> cubism$seamChunks() {
		return this.seamChunks.values();
	}

	@Inject(method = "<init>", at = @At("TAIL"))
	private void cubism$initRange(ClientLevel level, int serverChunkRadius, CallbackInfo ci) {
		this.storageRadius = Math.max(2, serverChunkRadius) + 3;
		SeamClient.serverViewRadius = serverChunkRadius;
	}

	/**
	 * Vanilla makes a new storage for the new radius and copies only the chunks inside it. The rest were lost without
	 * an unload, so Sodium kept them as drawn, and the server, which sends each chunk once, did not send them again: a
	 * strip of terrain stayed empty until the player went far away. They move to the seam store first.
	 */
	@Inject(method = "updateViewRadius", at = @At("HEAD"))
	private void cubism$keepChunksOnResize(int viewRange, CallbackInfo ci) {
		this.storageRadius = Math.max(2, viewRange) + 3;
		SeamClient.serverViewRadius = viewRange;
		this.cubism$moveToSeamStore();
	}

	/** A larger square takes in seam chunks, which lookups now seek in the vanilla store. */
	@Inject(method = "updateViewRadius", at = @At("TAIL"))
	private void cubism$takeSeamChunksOnResize(int viewRange, CallbackInfo ci) {
		this.cubism$moveToVanillaStore();
	}

	/**
	 * Moves chunks between the two stores when the center moves, as on a teleport or a walk across a region. The
	 * server sends each chunk once, so a chunk that stayed in the wrong store would be lost until it is sent again.
	 */
	@Inject(method = "updateViewCenter", at = @At("HEAD"))
	private void cubism$moveChunksOnRecenter(int x, int z, CallbackInfo ci) {
		this.centerX = x;
		this.centerZ = z;
		SeamClient.viewCenterX = x;
		SeamClient.viewCenterZ = z;
		this.cubism$moveToSeamStore();
		this.cubism$moveToVanillaStore();
	}

	@Unique
	private void cubism$moveToSeamStore() {
		if (SeamClient.layout == null) {
			return;
		}
		SeamChunkStorageAccess access = this.cubism$storage();
		for (int index = 0; index < access.cubism$slotCount(); index++) {
			LevelChunk chunk = access.cubism$detachIfSeam(index, this.centerX, this.centerZ, this.storageRadius);
			if (chunk != null) {
				LoadTraceClient.count("chunk.toSeam");
				this.seamChunks.put(cubism$key(chunk.getPos().pack()), chunk);
				SeamRenderer.onChunkMovedToSeam(chunk.getPos());
				SeamRenderer.onChunkLoaded(chunk.getPos());
			}
		}
	}

	@Unique
	private void cubism$moveToVanillaStore() {
		if (SeamClient.layout == null) {
			return;
		}
		SeamChunkStorageAccess access = this.cubism$storage();
		var iterator = this.seamChunks.values().iterator();
		while (iterator.hasNext()) {
			LevelChunk chunk = iterator.next();
			ChunkPos pos = chunk.getPos();
			if (!this.cubism$isSeamChunk(pos.x(), pos.z())) {
				iterator.remove();
				LoadTraceClient.count("chunk.toVanilla");
				SeamRenderer.onChunkMovedToVanilla(pos);
				access.cubism$attach(chunk);
				this.level.onChunkLoaded(pos);
			}
		}
	}

	/**
	 * The storage class is private, so neither a shadow nor a MixinExtras handler can name its type. This code runs
	 * in ClientChunkCache after the merge, so its lookup has private access.
	 */
	@Unique
	private SeamChunkStorageAccess cubism$storage() {
		try {
			Class<?> type = Class.forName("net.minecraft.client.multiplayer.ClientChunkCache$Storage");
			return (SeamChunkStorageAccess) MethodHandles.lookup().findGetter(ClientChunkCache.class, "storage", type).invoke((ClientChunkCache) (Object) this);
		} catch (Throwable e) {
			throw new IllegalStateException("Could not read the client chunk storage", e);
		}
	}

	@Unique
	private boolean cubism$isSeamChunk(int chunkX, int chunkZ) {
		return SeamClient.isSeamChunk(chunkX, chunkZ, this.centerX, this.centerZ, this.storageRadius);
	}

	@Inject(method = "replaceWithPacketData", at = @At("HEAD"), cancellable = true)
	private void cubism$storeSeamChunk(int chunkX, int chunkZ, ClientboundLevelChunkPacketData data, CallbackInfoReturnable<LevelChunk> cir) {
		if (!this.cubism$isSeamChunk(chunkX, chunkZ)) {
			return;
		}
		ChunkPos pos = new ChunkPos(chunkX, chunkZ);
		LoadTraceClient.count("packet.seamStore");
		LevelChunk chunk = this.seamChunks.get(cubism$key(pos.pack()));
		if (chunk == null) {
			chunk = new LevelChunk(this.level, pos);
			this.seamChunks.put(cubism$key(pos.pack()), chunk);
		}
		chunk.replaceWithPacketData(chunkX, chunkZ, data);
		this.level.onChunkLoaded(pos);
		if (SeamClient.SODIUM) {
			dev.cubism.client.compat.sodium.SodiumLink.blockData(this.level, chunkX, chunkZ);
		}
		SeamRenderer.onChunkLoaded(pos);
		SeamRenderer.markAcrossSeamsDirty(pos);
		cir.setReturnValue(chunk);
	}

	@Inject(method = "replaceWithPacketData", at = @At("RETURN"))
	private void cubism$remeshAcrossSeams(int chunkX, int chunkZ, ClientboundLevelChunkPacketData data, CallbackInfoReturnable<LevelChunk> cir) {
		SeamRenderer.markAcrossSeamsDirty(new ChunkPos(chunkX, chunkZ));
	}

	@Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/LevelChunk;", at = @At("HEAD"), cancellable = true)
	private void cubism$getSeamChunk(int chunkX, int chunkZ, ChunkStatus status, boolean loadOrGenerate, CallbackInfoReturnable<LevelChunk> cir) {
		// Not seamChunks.isEmpty() first: on a ConcurrentHashMap it sums the counters, which cost more than the test.
		if (this.cubism$isSeamChunk(chunkX, chunkZ)) {
			LevelChunk chunk = this.seamChunks.get(cubism$key(ChunkPos.pack(chunkX, chunkZ)));
			if (chunk != null) {
				cir.setReturnValue(chunk);
			}
		}
	}

	@Inject(method = "drop", at = @At("HEAD"))
	private void cubism$dropSeamChunk(ChunkPos pos, CallbackInfo ci) {
		LevelChunk chunk = this.seamChunks.remove(cubism$key(pos.pack()));
		LoadTraceClient.count(chunk != null ? "drop.seamStore" : "drop.vanillaStore");
		if (chunk != null) {
			this.level.unload(chunk);
			SeamRenderer.onChunkUnloaded(pos);
		}
	}
}
