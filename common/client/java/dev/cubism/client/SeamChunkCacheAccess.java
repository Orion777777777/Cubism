package dev.cubism.client;

import java.util.Collection;
import net.minecraft.world.level.chunk.LevelChunk;

/** The chunks of neighbor faces that the client chunk cache keeps outside the vanilla storage. */
public interface SeamChunkCacheAccess {
	Collection<LevelChunk> cubism$seamChunks();
}
