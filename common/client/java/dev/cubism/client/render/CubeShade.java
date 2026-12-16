package dev.cubism.client.render;

import dev.cubism.client.SeamClient;
import dev.cubism.cube.SeamLayout;
import dev.cubism.time.CubeTime;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Shades block faces near an edge by their direction to a rounded surface over the edge, not to the face. Vanilla shades
 * each face by its direction in its own face frame, so near the diagonal a top face of one face sits in the same plane as
 * a side face of the next, and the two get different shades. Here the frame of the shade turns over the edge, and the
 * two side shades meet at their mean on the diagonal, where the two faces then agree. On the flat part of a face the
 * shade is the one of vanilla.
 *
 * <p>Vanilla, the Indigo renderer of Fabric and the enhanced lighting of NeoForge all read the shade of a face from the
 * {@link CardinalLighting} of the level, so a block gets its own table.
 */
public final class CubeShade {
	private CubeShade() {}

	/** The shade table for the faces of the block at a position. */
	public static CardinalLighting at(CardinalLighting lighting, BlockPos pos) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null) {
			return lighting;
		}
		// The shades of the top and the side of a block swap over the diagonal. Over the rounding of the terrain, as small
		// as 2 blocks, the swap was a line along the edge, so it spreads over the width where the light of the faces blends.
		double radius = Math.max(layout.edgeRounding(), CubeTime.EDGE_BLEND);
		Vec3 gravity = layout.gravity.airGravity(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, radius);
		if (gravity == null) {
			return lighting;
		}
		Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z);
		// Turns a normal into a frame whose up is the surface, the shortest way from the face frame.
		Quaternionf toSurface = new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, up.x, up.y, up.z).conjugate();
		// The tilt is 45 degrees on the diagonal of an edge and more toward a corner.
		float tilt = Mth.clamp((float) Math.acos(Mth.clamp(up.y, -1.0F, 1.0F)) / Mth.HALF_PI * 2.0F, 0.0F, 1.0F);
		float side = (lighting.east() + lighting.north()) / 2.0F;
		float sideX = Mth.lerp(tilt, lighting.east(), side);
		float sideZ = Mth.lerp(tilt, lighting.north(), side);
		float down = shade(lighting, toSurface, Direction.DOWN, sideX, sideZ);
		float upShade = shade(lighting, toSurface, Direction.UP, sideX, sideZ);
		float north = shade(lighting, toSurface, Direction.NORTH, sideX, sideZ);
		float south = shade(lighting, toSurface, Direction.SOUTH, sideX, sideZ);
		float west = shade(lighting, toSurface, Direction.WEST, sideX, sideZ);
		float east = shade(lighting, toSurface, Direction.EAST, sideX, sideZ);
		// Over the diagonal the ground is a staircase whose faces all lean 45 degrees from the surface, which made it
		// darker than flat ground (0.85 for 1.0). The face that leans least takes the shade of up, as flat ground does.
		float scale = lighting.up() / Math.max(Math.max(Math.max(down, upShade), Math.max(north, south)), Math.max(west, east));
		return new CardinalLighting(down * scale, upShade * scale, north * scale, south * scale, west * scale, east * scale);
	}

	private static float shade(CardinalLighting lighting, Quaternionf toSurface, Direction direction, float sideX, float sideZ) {
		Vector3f normal = toSurface.transform(new Vector3f(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
		float above = Math.max(normal.y, 0.0F);
		float below = Math.max(-normal.y, 0.0F);
		return above * above * lighting.up() + below * below * lighting.down() + normal.x * normal.x * sideX + normal.z * normal.z * sideZ;
	}
}
