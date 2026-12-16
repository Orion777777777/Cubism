package dev.cubism.client.compat.sound_physics_remastered;

import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Sound Physics traces its rays in the region of the camera, where the sounds of other faces play. Outside its wedge, a
 * face region holds only cleared air, so a ray that passed the diagonal went through the rock of the next face, and a
 * sound underground near an edge played as if in the open. The rays read those blocks from the face that owns them,
 * as collision does.
 */
public final class SoundSeams {
	private SoundSeams() {}

	/**
	 * Where the block of a storage position is stored, or null when the position holds its own block. A position of
	 * space reads the face under it, unless a block was placed there, which the caller checks.
	 */
	public static @Nullable BlockPos owner(SeamLayout layout, BlockPos pos) {
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();
		if (layout.insideWedge(x, y, z)) {
			return null;
		}
		int[] owner = new int[3];
		if (layout.ownerStorage(x, y, z, owner) || layout.spaceOwnerStorage(x, y, z, owner)) {
			return new BlockPos(owner[0], owner[1], owner[2]);
		}
		return null;
	}
}
