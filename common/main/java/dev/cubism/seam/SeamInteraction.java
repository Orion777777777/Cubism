package dev.cubism.seam;

import dev.cubism.mixin.entity.EntityAccessor;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Lets players and mobs act on what they see across a seam. For blocks, the raycast runs in the region of the player
 * and reads each block outside the wedge from the face that owns it. The hit then moves to the owner position, so
 * that breaking, placing and opening act on the real block, and the server checks the reach in the region of the
 * player. For entities, positions move between face regions with the same rigid motion as the seam rendering.
 */
public final class SeamInteraction {
	private SeamInteraction() {}

	/**
	 * True on a thread while it moves campfire smoke: its collision then skips the seam test. Smoke rises, and a wedge
	 * widens upward, so smoke stays in its wedge but for a drift at the diagonal. A village keeps hundreds of smoke
	 * particles alive, and the wedge test of each block they touch was 14% of the render thread (#19).
	 */
	public static final ThreadLocal<Boolean> SMOKE_COLLISION = ThreadLocal.withInitial(() -> Boolean.FALSE);

	/**
	 * The thread that predicts an item use on the client, else null. In singleplayer the server runs in the same
	 * process, so a plain flag would also switch the reads of the server thread.
	 */
	private static volatile @Nullable Thread predicting;

	/** True on the client thread while it predicts an item use, when client reads and writes go across seams. */
	public static boolean predicting() {
		return predicting == Thread.currentThread();
	}

	public static <T> T predict(Supplier<T> use) {
		predicting = Thread.currentThread();
		try {
			return use.get();
		} finally {
			predicting = null;
		}
	}

	/**
	 * The vanilla raycast, except that a block outside the wedge is tested in the frame of its owner face: the ray
	 * moves there with the face motion, and the hit comes back. So the shape of the block has the orientation that
	 * the seam rendering shows.
	 */
	public static BlockHitResult clip(Level level, SeamLayout layout, ClipContext context) {
		int[] owner = new int[3];
		return BlockGetter.traverseBlocks(context.getFrom(), context.getTo(), context, (c, pos) -> {
			if (layout.insideWedge(pos.getX(), pos.getY(), pos.getZ()) || !layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner)) {
				return clipBlock(level, c, c.getFrom(), c.getTo(), pos);
			}
			int face = layout.faceIndexAt(pos.getX());
			int ownerFace = layout.faceIndexAt(owner[0]);
			int[] there = layout.motion(face, ownerFace);
			BlockHitResult hit = clipBlock(level, c, move(there, c.getFrom()), move(there, c.getTo()), new BlockPos(owner[0], owner[1], owner[2]));
			if (hit == null) {
				return null;
			}
			int[] back = layout.motion(ownerFace, face);
			Vec3 normal = rotate(back, Vec3.atLowerCornerOf(hit.getDirection().getUnitVec3i()));
			return new BlockHitResult(move(back, hit.getLocation()), Direction.getApproximateNearest(normal.x, normal.y, normal.z), pos.immutable(), hit.isInside());
		}, c -> {
			Vec3 delta = c.getFrom().subtract(c.getTo());
			return BlockHitResult.miss(c.getTo(), Direction.getApproximateNearest(delta.x, delta.y, delta.z), BlockPos.containing(c.getTo()));
		});
	}

	/** The per-block step of the vanilla raycast in {@link BlockGetter#clip}, for a ray from {@code from} to {@code to}. */
	private static @Nullable BlockHitResult clipBlock(Level level, ClipContext context, Vec3 from, Vec3 to, BlockPos pos) {
		BlockState blockState = level.getBlockState(pos);
		FluidState fluidState = level.getFluidState(pos);
		BlockHitResult blockResult = level.clipWithInteractionOverride(from, to, pos, context.getBlockShape(blockState, level, pos), blockState);
		BlockHitResult liquidResult = context.getFluidShape(fluidState, level, pos).clip(from, to, pos);
		double blockDistanceSquared = blockResult == null ? Double.MAX_VALUE : from.distanceToSqr(blockResult.getLocation());
		double liquidDistanceSquared = liquidResult == null ? Double.MAX_VALUE : from.distanceToSqr(liquidResult.getLocation());
		return blockDistanceSquared <= liquidDistanceSquared ? blockResult : liquidResult;
	}

	public static Vec3 move(int[] m, Vec3 v) {
		return rotate(m, v).add(m[9], m[10], m[11]);
	}

	/** Moves a block hit outside its wedge to the owner position, with the same rigid motion as the rendering. */
	public static HitResult toOwner(SeamLayout layout, HitResult hit) {
		if (!(hit instanceof BlockHitResult block) || hit.getType() == HitResult.Type.MISS) {
			return hit;
		}
		BlockPos pos = block.getBlockPos();
		int[] owner = new int[3];
		if (layout.insideWedge(pos.getX(), pos.getY(), pos.getZ()) || !layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner)) {
			return hit;
		}
		int[] m = layout.motionBetween(pos.getX(), owner[0]);
		Vec3 location = move(m, block.getLocation());
		Vec3 normal = rotate(m, Vec3.atLowerCornerOf(block.getDirection().getUnitVec3i()));
		Direction direction = Direction.getApproximateNearest(normal.x, normal.y, normal.z);
		return new BlockHitResult(location, direction, new BlockPos(owner[0], owner[1], owner[2]), block.isInside());
	}

	/**
	 * Where a block of another face region shows in the region of {@code storageX}: outside the wedge of that
	 * region, at the place that the seam rendering draws it, or at its cube position in space. Returns null when both are in the same region.
	 */
	public static @Nullable BlockPos inRegionOf(SeamLayout layout, BlockPos pos, int storageX) {
		if (!layout.inRegion(pos.getX(), pos.getZ())) {
			return null;
		}
		int from = layout.faceIndexAt(pos.getX());
		// From space, a block of a face shows at its cube position in the space region.
		int to = layout.regionOfX(storageX);
		if (from == to) {
			return null;
		}
		int[] p = new int[3];
		layout.toCube(from, pos.getX(), pos.getY(), pos.getZ(), p);
		layout.toStorage(to, p[0], p[1], p[2], p);
		return new BlockPos(p[0], p[1], p[2]);
	}

	/** The position of the real block for a storage position: itself inside its wedge, else the owner position. */
	public static BlockPos owner(SeamLayout layout, BlockPos pos) {
		int[] owner = new int[3];
		if (layout.insideWedge(pos.getX(), pos.getY(), pos.getZ()) || !layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner)) {
			return pos;
		}
		return new BlockPos(owner[0], owner[1], owner[2]);
	}

	/** The owner position of a storage position when the chunk of the owner is loaded, else null. */
	public static @Nullable BlockPos loadedOwner(Level level, SeamLayout layout, BlockPos pos) {
		BlockPos owner = owner(layout, pos);
		return owner == pos || level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(owner.getX()), SectionPos.blockToSectionCoord(owner.getZ())) != null
			? owner
			: null;
	}

	/**
	 * True when a block in {@code box} lies past the wedge and the chunk of its owner is not loaded. That block reads
	 * as cleared air, with no collision and no support, until the chunk loads. Vanilla never ticks next to a chunk
	 * that is not loaded, and the chunks across a seam are not part of that rule.
	 */
	public static boolean ownerMissing(Level level, SeamLayout layout, AABB box) {
		Vec3 center = box.getCenter();
		int face = regionFace(layout, center.x, center.z);
		double size = Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize()));
		if (face < 0 || face == SeamLayout.SPACE || layout.pastWedge(face, center.x, center.y, center.z) < -size - 1.0) {
			return false;
		}
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			if (loadedOwner(level, layout, pos) == null) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The real block for a storage position, read from the owner face outside the wedge. While the owner chunk is not
	 * loaded, this gives a barrier, so that nothing falls or flows into the cleared space next to the wedge.
	 */
	public static BlockState stateAcrossSeam(ServerLevel level, SeamLayout layout, BlockPos pos) {
		BlockPos owner = owner(layout, pos);
		if (level.isOutsideBuildHeight(owner)) {
			return level.getBlockState(owner);
		}
		// Level.getBlockState waits for a chunk that is not full yet. Fluid in a chunk that finishes generating reads
		// the chunks around it, and the wait held the server thread for 5 s while they generated.
		LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(owner.getX()), SectionPos.blockToSectionCoord(owner.getZ()));
		return chunk == null ? Blocks.BARRIER.defaultBlockState() : chunk.getBlockState(owner);
	}

	public static int @Nullable [] regionMotion(SeamLayout layout, double fromX, double fromZ, double toX, double toZ) {
		int from = regionFace(layout, fromX, fromZ);
		int to = regionFace(layout, toX, toZ);
		return from < 0 || to < 0 || from == to ? null : layout.motion(from, to);
	}

	/** Where a position of one face region shows in the region of {@code (atX, atZ)}, across the seam. */
	public static Vec3 intoRegionOf(SeamLayout layout, Vec3 pos, double atX, double atZ) {
		int[] m = regionMotion(layout, pos.x, pos.z, atX, atZ);
		return m == null ? pos : move(m, pos);
	}

	/** Where a box of one face region shows in the region of {@code (atX, atZ)}. The center gives the region of the box. */
	public static AABB intoRegionOf(SeamLayout layout, AABB box, double atX, double atZ) {
		Vec3 center = box.getCenter();
		int[] m = regionMotion(layout, center.x, center.z, atX, atZ);
		return m == null ? box : new AABB(move(m, box.getMinPosition()), move(m, box.getMaxPosition()));
	}

	/** A direction of the region of {@code (fromX, fromZ)} turned into the region of {@code (toX, toZ)}. */
	public static Vec3 turnIntoRegionOf(SeamLayout layout, Vec3 direction, double fromX, double fromZ, double toX, double toZ) {
		int[] m = regionMotion(layout, fromX, fromZ, toX, toZ);
		return m == null ? direction : rotate(m, direction);
	}

	/** The motion from the face region of {@code from} to that of {@code to}, or null when they share a region or one is in none. */
	public static int @Nullable [] blockMotion(SeamLayout layout, BlockPos from, BlockPos to) {
		return regionMotion(layout, from.getX() + 0.5, from.getZ() + 0.5, to.getX() + 0.5, to.getZ() + 0.5);
	}

	public static Direction rotate(int[] m, Direction direction) {
		Vec3 v = rotate(m, Vec3.atLowerCornerOf(direction.getUnitVec3i()));
		return Direction.getApproximateNearest(v.x, v.y, v.z);
	}

	/**
	 * The horizontal direction that a player faces, in the frame of a block position in another face region, or
	 * null when the player is in the same region. Where the facing turns vertical, as for a player who looks over an
	 * edge at the next face, the turned downward direction gives the facing instead.
	 */
	public static @Nullable Vec3 placerFacing(Level level, @Nullable Player player, BlockPos pos) {
		SeamLayout layout = SeamLayout.of(level);
		int[] m = layout == null || player == null ? null
			: regionMotion(layout, player.getX(), player.getZ(), pos.getX() + 0.5, pos.getZ() + 0.5);
		if (m == null) {
			return null;
		}
		Vec3 turned = rotate(m, player.getViewVector(1.0F));
		if (turned.x * turned.x + turned.z * turned.z < 1.0E-4) {
			turned = rotate(m, new Vec3(0.0, -1.0, 0.0));
		}
		return new Vec3(turned.x, 0.0, turned.z).normalize();
	}

	/**
	 * Runs a mob attack with the target moved into the region of the mob, where the seam rendering shows it. So aim,
	 * fireball direction and lead use the shown position. Afterwards the target moves back with the inverse motion,
	 * which also keeps a knockback that the attack gave, turned into the real frame. Only the fields move: the target
	 * does not change entity section or chunk.
	 */
	public static void withTargetShown(Entity mob, @Nullable Entity target, Runnable action) {
		SeamLayout layout = target == null ? null : SeamLayout.of(mob.level());
		int[] m = layout == null ? null : regionMotion(layout, target.getX(), target.getZ(), mob.getX(), mob.getZ());
		if (m == null) {
			action.run();
			return;
		}
		int[] back = layout.motion(regionFace(layout, mob.getX(), mob.getZ()), regionFace(layout, target.getX(), target.getZ()));
		Vec3 before = target.position();
		place(target, m);
		try {
			action.run();
		} finally {
			place(target, back);
			if (dev.cubism.debug.LoadTrace.active() && target.position().distanceToSqr(before) > 1.0E-6) {
				dev.cubism.debug.LoadTrace.event("target not back after a seam attack: " + target + " was " + before + " by " + mob);
			}
		}
	}

	private static void place(Entity entity, int[] m) {
		EntityAccessor access = (EntityAccessor) entity;
		AABB box = entity.getBoundingBox();
		access.cubism$setPositionField(move(m, entity.position()));
		access.cubism$setBoundingBoxField(new AABB(move(m, box.getMinPosition()), move(m, box.getMaxPosition())));
		access.cubism$setDeltaMovementField(rotate(m, entity.getDeltaMovement()));
	}

	/**
	 * An entity search in a box of the region of {@code (atX, atZ)} that also finds the entities that show in the box
	 * across a seam. The box moves into each neighbor face region for a second search. The found entities keep their
	 * stored positions.
	 */
	public static <T> List<T> acrossSeams(SeamLayout layout, double atX, double atZ, AABB box, Function<AABB, List<T>> search) {
		List<T> found = search.apply(box);
		int face = regionFace(layout, atX, atZ);
		if (face < 0) {
			return found;
		}
		List<T> all = new ArrayList<>(found);
		int regions = layout.hasSpace() ? SeamLayout.SPACE + 1 : SeamLayout.FACES.length;
		for (int other = 0; other < regions; other++) {
			int[] m = layout.motion(face, other);
			// Space shares the air with every face.
			if (layout.sharesSeam(face, other) || other != face && (face == SeamLayout.SPACE || other == SeamLayout.SPACE)) {
				all.addAll(search.apply(new AABB(move(m, box.getMinPosition()), move(m, box.getMaxPosition()))));
			}
		}
		return all;
	}

	/** The region of a position: a face index, {@link SeamLayout#SPACE}, or -1 for none. */
	public static int regionFace(SeamLayout layout, double x, double z) {
		return layout.regionAt(Mth.floor(x), Mth.floor(z));
	}

	public static Vec3 rotate(int[] m, Vec3 v) {
		return new Vec3(
			m[0] * v.x + m[1] * v.y + m[2] * v.z,
			m[3] * v.x + m[4] * v.y + m[5] * v.z,
			m[6] * v.x + m[7] * v.y + m[8] * v.z
		);
	}
}
