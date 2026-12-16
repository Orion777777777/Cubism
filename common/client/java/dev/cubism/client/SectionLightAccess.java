package dev.cubism.client;

import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * A buffer of the vanilla section compiler. With the origin of its section set, it tags the light of each vertex with
 * the face and the weights toward the diagonals, see {@code FaceLightmaps#tagTerrain}.
 */
public interface SectionLightAccess {
	void cubism$setSectionOrigin(@Nullable BlockPos origin);
}
