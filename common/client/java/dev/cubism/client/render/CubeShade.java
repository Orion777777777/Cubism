
package dev.cubism.client.render;

import dev.cubism.client.SeamClient;
import dev.cubism.cube.SeamLayout;
import dev.cubism.time.CubeTime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.phys.Vec3;

import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class CubeShade {
	private CubeShade() {}

	/**
	 * Equivalent of CardinalLighting for Minecraft 1.21.1.
	 */
	public record FaceLighting(
			float down,
			float up,
			float north,
			float south,
			float west,
			float east
	) {}

	/**
	 * Gets vanilla directional lighting at a block position.
	 */
	public static FaceLighting at(BlockAndTintGetter level, BlockPos pos) {
		return at(new FaceLighting(
				level.getShade(Direction.DOWN, true),
				level.getShade(Direction.UP, true),
				level.getShade(Direction.NORTH, true),
				level.getShade(Direction.SOUTH, true),
				level.getShade(Direction.WEST, true),
				level.getShade(Direction.EAST, true)
		), pos);
	}

	/**
	 * Shades block faces relative to the rounded surface.
	 */
	public static FaceLighting at(FaceLighting lighting, BlockPos pos) {
		SeamLayout layout = SeamClient.layout;

		if (layout == null) {
			return lighting;
		}

		double radius = Math.max(
				layout.edgeRounding(),
				CubeTime.EDGE_BLEND
		);

		Vec3 gravity = layout.gravity.airGravity(
				pos.getX() + 0.5,
				pos.getY() + 0.5,
				pos.getZ() + 0.5,
				radius
		);

		if (gravity == null) {
			return lighting;
		}

		Vector3f up = new Vector3f(
				(float) -gravity.x,
				(float) -gravity.y,
				(float) -gravity.z
		);

		Quaternionf toSurface = new Quaternionf()
				.rotationTo(
						0.0F, 1.0F, 0.0F,
						up.x, up.y, up.z
				)
				.conjugate();

		float tilt = Mth.clamp(
				(float) Math.acos(
						Mth.clamp(up.y, -1.0F, 1.0F)
				) / Mth.HALF_PI * 2.0F,
				0.0F,
				1.0F
		);

		float side = (lighting.east() + lighting.north()) / 2.0F;

		float sideX = Mth.lerp(tilt, lighting.east(), side);
		float sideZ = Mth.lerp(tilt, lighting.north(), side);

		float down = shade(
				lighting, toSurface, Direction.DOWN, sideX, sideZ
		);

		float upShade = shade(
				lighting, toSurface, Direction.UP, sideX, sideZ
		);

		float north = shade(
				lighting, toSurface, Direction.NORTH, sideX, sideZ
		);

		float south = shade(
				lighting, toSurface, Direction.SOUTH, sideX, sideZ
		);

		float west = shade(
				lighting, toSurface, Direction.WEST, sideX, sideZ
		);

		float east = shade(
				lighting, toSurface, Direction.EAST, sideX, sideZ
		);

		float scale = lighting.up() / Math.max(
				Math.max(
						Math.max(down, upShade),
						Math.max(north, south)
				),
				Math.max(west, east)
		);

		return new FaceLighting(
				down * scale,
				upShade * scale,
				north * scale,
				south * scale,
				west * scale,
				east * scale
		);
	}

	private static float shade(
			FaceLighting lighting,
			Quaternionf toSurface,
			Direction direction,
			float sideX,
			float sideZ
	) {
		Vector3f normal = toSurface.transform(
				new Vector3f(
						direction.getStepX(),
						direction.getStepY(),
						direction.getStepZ()
				)
		);

		float above = Math.max(normal.y, 0.0F);
		float below = Math.max(-normal.y, 0.0F);

		return above * above * lighting.up()
				+ below * below * lighting.down()
				+ normal.x * normal.x * sideX
				+ normal.z * normal.z * sideZ;
	}
}
