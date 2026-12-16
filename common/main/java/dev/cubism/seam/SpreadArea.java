package dev.cubism.seam;

import dev.cubism.cube.SeamLayout;
import dev.cubism.cube.SeamPaths;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The area of /spreadplayers on a cube. Vanilla spreads over a square of the storage plane, which holds one face and
 * the empty space around it, so a large area put almost every position over nothing and the command failed. Here the
 * square lies on the flat plane of the face of the center, unfolded over the edges as {@link SeamPaths} does. Vanilla
 * spreads the positions in that plane, so the distances between them are distances over the surface, and each read of
 * a column and each teleport folds the position onto its face.
 */
public final class SpreadArea {
	private static final ThreadLocal<@Nullable SpreadArea> ACTIVE = new ThreadLocal<>();

	private final SeamLayout layout;
	private final Vec3 center;

	private SpreadArea(SeamLayout layout, Vec3 center) {
		this.layout = layout;
		this.center = center;
	}

	/** The area around a center, or null off a cube or for a center on no face. */
	public static @Nullable SpreadArea of(ServerLevel level, Vec2 center) {
		SeamLayout layout = SeamLayout.of(level);
		if (layout == null || !layout.inRegion(Mth.floor(center.x), Mth.floor(center.y))) {
			return null;
		}
		return new SpreadArea(layout, new Vec3(center.x, 0.0, center.y));
	}

	/**
	 * The range cut down to the part of the plane that holds the surface: the opposite face lies at most 5 radii from
	 * the middle of the face of the center. A larger range then covers the whole cube once.
	 */
	public float range(float maxRange) {
		int face = this.layout.faceIndexAt(Mth.floor(this.center.x));
		double fromMiddle = Math.max(Math.abs(this.center.x - this.layout.offsetX(face)), Math.abs(this.center.z));
		return (float) Math.min(maxRange, 5.0 * this.layout.radius + fromMiddle);
	}

	public <T> T run(Supplier<T> action) {
		SpreadArea before = ACTIVE.get();
		ACTIVE.set(this);
		try {
			return action.get();
		} finally {
			ACTIVE.set(before);
		}
	}

	/**
	 * The storage column, at its block center, of a position of the plane of the running /spreadplayers, or null when
	 * it stands for no place on the surface. Outside of it the position stays.
	 */
	public static @Nullable Vec3 column(double x, double z) {
		SpreadArea area = ACTIVE.get();
		if (area == null) {
			return new Vec3(x, 0.0, z);
		}
		Vec3 folded = SeamPaths.fold(area.layout, area.center, new Vec3(Mth.floor(x) + 0.5, 0.0, Mth.floor(z) + 0.5));
		return folded == null ? null : new Vec3(Mth.floor(folded.x) + 0.5, 0.0, Mth.floor(folded.z) + 0.5);
	}
}
