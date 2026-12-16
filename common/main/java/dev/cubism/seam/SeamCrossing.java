package dev.cubism.seam;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import dev.cubism.gravity.GravityEntityAccess;
import dev.cubism.gravity.GravityLock;
import dev.cubism.cube.SeamLayout;
import dev.cubism.debug.LoadTrace;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Moves entities that pass the diagonal of their wedge into the region of the face that owns their position. The
 * position, velocity and look all go through the same rigid motion as the seam rendering, so the view does not
 * jump; only the direction of gravity changes.
 */
public final class SeamCrossing {
	/**
	 * How far past the diagonal the center of an entity must be before it crosses, in blocks. Under the gravity of
	 * either face, the rounded edge slopes down to the diagonal, so an entity in that valley moves across it often.
	 */
	public static final double MARGIN = 1.0;
	/**
	 * Past this distance an entity crosses without ground under it. Otherwise a fall that goes deep past the diagonal
	 * could leave the entity on a slope with no floor in the new frame, held by the gravity of the wrong face.
	 */
	public static final double FORCED_MARGIN = 3.0;
	/** Spectators fly near the corners, where three diagonals meet and each crossing turns the view. */
	private static final double SPECTATOR_MARGIN = 4.0;
	/**
	 * A player crosses on its own client, at {@link #MARGIN}, and the server follows with the first movement in the new
	 * region. The server crosses a player itself only when the client did not, so that its late teleport does not pull
	 * back a client that crossed already. The same goes for a vehicle that a player steers.
	 */
	private static final double PLAYER_BACKUP_MARGIN = 4.0;
	/** The client moves its player into and out of space, and the server does it only this many blocks later. */
	private static final double PLAYER_SPACE_SLACK = 4.0;
	/** How far below the feet the ground must be in the new frame, in blocks. */
	private static final double GROUND_DEPTH = 0.5;

	/** How far from the middle of the rail across an edge, toward the edge, a minecart arrives at most, in blocks. */
	private static final double RAIL_EDGE_INSET = 0.45;
	/** The level top of an edge for a minecart: this far either side of the diagonal, in blocks, the rail across a cut corner and one beside it. */
	private static final double LEVEL_TOP = 1.5;

	/**
	 * A minecart on its way from the rail before an edge to the rail across it, see {@link #guideAcross}.
	 * {@code velocity} is the level velocity of the cart per block of its steps, which it gets back on the rail across.
	 */
	private record Guide(TeleportTransition arrival, double speed, double velocity) {}

	private static final Map<AbstractMinecart, Guide> GUIDED = new WeakHashMap<>();
	/**
	 * A cart slower than this speeds up to it over the gap, in blocks per tick, so it does not stop on the edge. At a
	 * fixed 0.05 from the start, a cart that crept over the top of the edge shot across the gap and stopped on the rail.
	 */
	private static final double MIN_GUIDE_SPEED = 0.03;
	/** How much a slow cart speeds up over the gap each tick, in blocks per tick. */
	private static final double GUIDE_ACCELERATION = 0.002;

	private SeamCrossing() {}

	public static void tick(ServerLevel level) {
		SeamLayout layout = SeamLayout.of(level);
		if (layout == null) {
			return;
		}
		List<Entity> crossing = new ArrayList<>();
		List<TeleportTransition> transitions = new ArrayList<>();
		// landsOn can wait for a chunk to load, and the tasks that run meanwhile add entities to the level.
		List<Entity> entities = new ArrayList<>();
		level.getAllEntities().forEach(entities::add);
		for (Entity entity : entities) {
			// A passenger crosses with the vehicle that carries it. A player in flight crosses on its own client, which
			// the server follows when the movement arrives: a crossing from here would pull a fast glider back.
			// A guided cart is past the diagonal on its way to the rail across, and stays in that face.
			if (entity.isPassenger() || entity instanceof Player player && flies(player) || entity instanceof AbstractMinecart guided && GUIDED.containsKey(guided)) {
				continue;
			}
			Vec3 middle = entity.getBoundingBox().getCenter();
			int region = SeamInteraction.regionFace(layout, middle.x, middle.z);
			int toSpace = spaceTarget(layout, entity, region, entity instanceof ServerPlayer || ridden(entity) != null ? PLAYER_SPACE_SLACK : 0.0);
			if (toSpace >= 0) {
				crossing.add(entity);
				transitions.add(transition(level, layout, entity, toSpace));
				continue;
			}
			// In space no diagonal is near, and a lock pulls along the down of its face (see GravityLock.lockFace).
			if (region == SeamLayout.SPACE) {
				continue;
			}
			// A forced face moves the entity there at once. A player moves on its own client, as for a crossing.
			int forced = GravityLock.forcedFace(entity);
			if (forced >= 0 && !(entity instanceof Player) && forced != SeamInteraction.regionFace(layout, entity.getX(), entity.getZ())) {
				crossing.add(entity);
				transitions.add(transition(level, layout, entity, forced));
				continue;
			}
			if (GravityLock.locked(entity)) {
				continue;
			}
			TeleportTransition onRail = railHandoff(level, layout, entity, region);
			if (onRail != null) {
				// The cart turns over the edge as any body, and travels the gap to the rail across from there.
				AbstractMinecart cart = (AbstractMinecart) entity;
				// The gap goes at the speed the cart went on the rail: its last step. Vanilla moves a fast cart less than
				// its velocity, at most 0.4 blocks a tick level, so the velocity was slower on a slope and faster on the flat.
				double step = cart.position().distanceTo(new Vec3(cart.xo, cart.yo, cart.zo));
				double horizontal = cart.getDeltaMovement().horizontalDistance();
				GUIDED.put(cart, new Guide(onRail, step, step > 1.0E-4 ? horizontal / step : 1.0));
				if (LoadTrace.active()) {
					LoadTrace.event("cart " + cart.getId() + " guided to " + onRail.position() + " from step " + step + " velocity " + horizontal);
				}
				crossing.add(entity);
				// The speed along the rail goes on along the rail across. Turned with the body it pointed up or down, and
				// the client stopped the rolling sound until the next update.
				Turned turned = turned(layout, entity, SeamInteraction.regionFace(layout, onRail.position().x, onRail.position().z));
				transitions.add(new TeleportTransition(level, turned.position(), onRail.deltaMovement().scale(cart.getDeltaMovement().horizontalDistance()),
					turned.yRot(), turned.xRot(), TeleportTransition.DO_NOTHING));
				continue;
			}
			Vec3 center = entity.getBoundingBox().getCenter();
			if (LoadTrace.active() && !(entity instanceof Player) && SeamInteraction.regionFace(layout, center.x, center.z) < 0) {
				LoadTrace.event("entity outside every face: " + entity);
			}
			boolean spectator = entity.isSpectator();
			int face = layout.crossingFace(center.x, center.y, center.z, spectator ? SPECTATOR_MARGIN : entity instanceof ServerPlayer || ridden(entity) != null ? PLAYER_BACKUP_MARGIN : MARGIN);
			if (face < 0) {
				continue;
			}
			face = layout.crossingTarget(region, face, center.x, center.y, center.z);
			TeleportTransition transition = transition(level, layout, entity, face);
			if (spectator || face == SeamLayout.SPACE || layout.crossingFace(center.x, center.y, center.z, FORCED_MARGIN) >= 0 || landsOn(level, entity, transition.position())) {
				crossing.add(entity);
				transitions.add(transition);
			}
		}
		for (int i = 0; i < crossing.size(); i++) {
			Entity entity = crossing.get(i);
			Vec3 to = transitions.get(i).position();
			int toFace = SeamInteraction.regionFace(layout, to.x, to.z);
			if (toFace == SeamLayout.SPACE) {
				((GravityEntityAccess) entity).cubism$setSpaceFace(SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()));
			}
			// Vanilla moves the passengers by their unturned offset and turns only their yaw. Each passenger gets its
			// own turned transition after the vehicle, so that a rider keeps its view.
			List<Entity> passengers = new ArrayList<>();
			entity.getIndirectPassengers().forEach(passengers::add);
			List<TeleportTransition> passengerTransitions = new ArrayList<>();
			for (Entity passenger : passengers) {
				passengerTransitions.add(transition(level, layout, passenger, toFace).transitionAsPassenger());
				if (LoadTrace.active()) {
					LoadTrace.event(String.format(Locale.ROOT, "server: vehicle %d crosses %s -> %s, passenger %d %s -> %s",
						entity.getId(), entity.position(), to, passenger.getId(), passenger.position(), passengerTransitions.getLast().position()));
				}
			}
			if (entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior behavior) {
				carrySteps(layout, cart, behavior, SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()), toFace, transitions.get(i));
			}
			stopPath(entity.teleport(transitions.get(i)));
			// Vanilla sends a rider the teleport of its vehicle at once, between the position updates of every few ticks.
			// The client eased the vehicle to it and then stood still until the next update, a bob in the ride. The
			// updates start again from this tick. The client of the experimental minecart physics eases through every
			// update in three ticks: an update one tick after the last held one step alone, and the cart slowed to a third.
			if (!passengers.isEmpty() && !(entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior)) {
				entity.syncPosition = true;
			}
			for (int j = 0; j < passengers.size(); j++) {
				TeleportTransition passengerTransition = passengerTransitions.get(j);
				// The client of a rider turns its look when the vehicle arrives in the new region (CubeFlight.carriedAcross).
				// A rotation packet from here came before the vehicle and turned the view a tick early.
				stopPath(passengers.get(j).teleport(passengerTransition));
			}
		}
	}

	/**
	 * The steps of the experimental minecart physics that this tick went, which the client eases through, move with the
	 * cart into the new region, and the place on the rail across ends them. Steps in two regions eased the cart through
	 * the void between them.
	 */
	private static void carrySteps(SeamLayout layout, AbstractMinecart cart, NewMinecartBehavior behavior, int from, int to, TeleportTransition end) {
		int[] m = layout.motion(from, to);
		boolean flipped = cart.isFlipped();
		behavior.lerpSteps.replaceAll(step -> turnedStep(m, step, cart));
		// The client eases on from where it drew the cart to this end, and does not go to the place of the teleport.
		Vec3 last = behavior.lerpSteps.isEmpty() ? end.position() : behavior.lerpSteps.getLast().position();
		if (behavior.lerpSteps.isEmpty() || last.distanceToSqr(end.position()) > 1.0E-10) {
			// The cart points along the way across the gap between the two rails, as on a slope.
			Vec3 across = end.position().subtract(last);
			float[] rotation = across.horizontalDistanceSqr() > 1.0E-10 ? stepRotation(across, flipped) : new float[] {end.yRot(), end.xRot()};
			behavior.lerpSteps.add(new NewMinecartBehavior.MinecartStep(end.position(), end.deltaMovement(), rotation[0], rotation[1], (float) Math.max(across.length(), 1.0E-3)));
		}
	}

	/**
	 * A step of the experimental minecart physics moved into another face region, with the cart pointing the same way.
	 * The step turns about the middle of the cart, as the cart does (see {@link #turned}). About its feet the steps came
	 * out 0.35 blocks from the cart, and the cart went back and forth between them.
	 * <p>
	 * The client does not know {@code isFlipped} of the server, but a wrong one reverses the step and then the turned
	 * step back, which gives the same step.
	 */
	public static NewMinecartBehavior.MinecartStep turnedStep(int[] m, NewMinecartBehavior.MinecartStep step, AbstractMinecart cart) {
		boolean flipped = cart.isFlipped();
		float yRot = flipped ? step.yRot() - 180.0F : step.yRot();
		float xRot = flipped ? -step.xRot() : step.xRot();
		double yaw = Math.toRadians(180.0F - yRot);
		double pitch = Math.toRadians(xRot);
		Vec3 facing = SeamInteraction.rotate(m, new Vec3(Math.cos(yaw) * Math.cos(pitch), Math.sin(pitch), Math.sin(yaw) * Math.cos(pitch)));
		Vec3 heading = facing.horizontal();
		// A cart that goes at the edge points straight up or down in the new region, and the yaw of the rest was noise:
		// the cart spun from step to step. Up goes on away from the edge, as over the top of it.
		if (heading.lengthSqr() < 1.0E-6) {
			heading = SeamInteraction.rotate(m, new Vec3(0.0, -1.0, 0.0)).horizontal().scale(Math.signum(facing.y));
		}
		// The pitch is the one of the turned facing. The pitch of a rail is at most 45 degrees, but a turned one is up
		// to 90: held to 45, the cart lay flatter than its way near the edge and then tipped over at the crossing.
		float yRotTurned = stepYaw(heading);
		float xRotTurned = (float) Math.toDegrees(Math.asin(Math.clamp(facing.y, -1.0, 1.0)));
		return new NewMinecartBehavior.MinecartStep(turnedFeet(m, cart, step.position()), SeamInteraction.rotate(m, step.movement()),
			flipped ? yRotTurned + 180.0F : yRotTurned, flipped ? -xRotTurned : xRotTurned, step.weight());
	}

	/** The feet of {@code entity} at {@code feet} moved by the face motion {@code m} about its middle, as {@link #turned} turns a body. */
	public static Vec3 turnedFeet(int[] m, Entity entity, Vec3 feet) {
		double halfHeight = entity.getBbHeight() / 2.0;
		return SeamInteraction.move(m, feet.add(0.0, halfHeight, 0.0)).subtract(0.0, halfHeight, 0.0);
	}

	/** The yaw of the experimental minecart physics for a cart that moves along {@code direction}. */
	private static float stepYaw(Vec3 direction) {
		return 180.0F - (float) Math.toDegrees(Math.atan2(direction.z, direction.x));
	}

	/** The yaw and pitch of the experimental minecart physics for a cart that moves along {@code direction}. */
	private static float[] stepRotation(Vec3 direction, boolean flipped) {
		float yRot = stepYaw(direction);
		float xRot = Math.clamp((float) Math.toDegrees(Math.atan2(direction.y, direction.horizontalDistance())), -45.0F, 45.0F);
		return flipped ? new float[] {yRot + 180.0F, -xRot} : new float[] {yRot, xRot};
	}

	/**
	 * Moves a minecart from the last rail before an edge onto the rail that goes on across it, or returns null. The
	 * rail across reads as air from this face, as a rail cannot turn 90 degrees, so vanilla runs the cart off the end:
	 * it dropped onto the next face with its speed turned downward and rolled back. The handoff starts on the outer
	 * half of the last rail, where the cart stopped against the next face, and keeps the speed, turned to point away
	 * from the edge.
	 */
	public static @Nullable TeleportTransition railHandoff(ServerLevel level, SeamLayout layout, Entity entity, int region) {
		if (!(entity instanceof AbstractMinecart cart)) {
			return null;
		}
		Vec3 velocity = cart.getDeltaMovement();
		if (velocity.horizontalDistanceSqr() < 1.0E-6) {
			return null;
		}
		BlockPos rail = cart.getCurrentBlockPosOrRailBelow();
		if (!BaseRailBlock.isRail(level.getBlockState(rail))) {
			// The experimental physics moves the cart to the end of the last rail before it finds no rail after it.
			BlockPos behind = BlockPos.containing(cart.position().subtract(velocity.horizontal().normalize().scale(0.5)));
			rail = BaseRailBlock.isRail(level.getBlockState(behind)) ? behind : behind.below();
		}
		BlockState state = level.getBlockState(rail);
		if (!BaseRailBlock.isRail(state)) {
			return null;
		}
		Pair<Vec3i, Vec3i> exits = AbstractMinecart.exits(railShape(state));
		for (Vec3i exit : List.of(exits.getFirst(), exits.getSecond())) {
			double along = velocity.x * exit.getX() + velocity.z * exit.getZ();
			double past = (cart.getX() - rail.getX() - 0.5) * exit.getX() + (cart.getZ() - rail.getZ() - 0.5) * exit.getZ();
			if (along <= 0.0 || past < 0.0) {
				continue;
			}
			BlockPos next = rail.offset(exit.getX(), 0, exit.getZ());
			TeleportTransition handoff = null;
			// The next rail can be a block up or down, as on a slope. A rail on this face there is plain track.
			for (BlockPos cell : List.of(next.above(), next, next.below())) {
				if (layout.insideWedge(cell.getX(), cell.getY(), cell.getZ())) {
					if (BaseRailBlock.isRail(level.getBlockState(cell))) {
						return null;
					}
				} else if (handoff == null) {
					handoff = railAcross(level, layout, cart, region, cell, exit);
				}
			}
			if (handoff != null) {
				return handoff;
			}
		}
		return null;
	}

	/**
	 * The place on the rail across an edge near {@code cell}, a position past the wedge of {@code region}: a rail of the
	 * owner face, within a block of the owner position, that has an exit toward the edge. The nearest one to the turned
	 * cart wins.
	 */
	private static @Nullable TeleportTransition railAcross(ServerLevel level, SeamLayout layout, AbstractMinecart cart, int region, BlockPos cell, Vec3i exit) {
		BlockPos owner = SeamInteraction.loadedOwner(level, layout, cell);
		if (owner == null || owner == cell) {
			return null;
		}
		int face = layout.faceIndexAt(owner.getX());
		Vec3 away = awayFromEdge(layout, region, face);
		Vec3 turned = turned(layout, cart, face).position();
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(owner.offset(-1, -1, -1), owner.offset(1, 1, 1))) {
			BlockState state = level.getBlockState(pos);
			if (!BaseRailBlock.isRail(state) || !layout.insideWedge(pos.getX(), pos.getY(), pos.getZ())) {
				continue;
			}
			Pair<Vec3i, Vec3i> exits = AbstractMinecart.exits(railShape(state));
			boolean towardEdge = false;
			for (Vec3i e : List.of(exits.getFirst(), exits.getSecond())) {
				towardEdge |= e.getX() * away.x + e.getZ() * away.z < -0.5;
			}
			double distance = turned.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
			if (towardEdge && distance < bestDistance) {
				best = pos.immutable();
				bestDistance = distance;
			}
		}
		if (best == null) {
			return null;
		}
		// The cart keeps its yaw relative to the direction it moves in, so its flipped state stays right. The yaw of the
		// experimental physics turns the other way.
		float turn = (float) Math.toDegrees(Math.atan2(away.z, away.x) - Math.atan2(exit.getZ(), exit.getX()));
		float yRot = cart.getYRot() + (cart.getBehavior() instanceof NewMinecartBehavior ? -turn : turn);
		// The cart arrives where the turn put it along the rail, but not closer to the edge than the end of the rail.
		RailShape shape = railShape(level.getBlockState(best));
		double along = (turned.x - best.getX() - 0.5) * away.x + (turned.z - best.getZ() - 0.5) * away.z;
		along = Math.clamp(along, -RAIL_EDGE_INSET, 0.5);
		double x = best.getX() + 0.5 + away.x * along;
		double z = best.getZ() + 0.5 + away.z * along;
		return new TeleportTransition(level, new Vec3(x, best.getY() + 0.0625 + railHeight(shape, x - best.getX(), z - best.getZ()), z),
			// The way on from the rail end, which the guide gives the speed of the cart when it gets there.
			new Vec3(away.x, 0.0, away.z), yRot, cart.getXRot(), TeleportTransition.DO_NOTHING);
	}

	/** The way away from the edge on the face {@code to}, for something that comes from the face {@code from}: the down of {@code from}, turned. */
	public static Vec3 awayFromEdge(SeamLayout layout, int from, int to) {
		return SeamInteraction.rotate(layout.motion(from, to), new Vec3(0.0, -1.0, 0.0));
	}

	/**
	 * The rail of the next face that a rail at {@code rail} meets across the edge on its side {@code way}, or null. As
	 * in vanilla, the neighbor rail is beside it, one block up or one block down. Past the wedge, those cells are read
	 * at their owners. A rail on this face there is a vanilla neighbor, and the result is null.
	 */
	public static @Nullable BlockPos railMeeting(ServerLevel level, SeamLayout layout, BlockPos rail, Direction way) {
		BlockPos next = rail.relative(way);
		for (BlockPos cell : List.of(next, next.above(), next.below())) {
			BlockPos owner = SeamInteraction.loadedOwner(level, layout, cell);
			if (owner != null && BaseRailBlock.isRail(level.getBlockState(owner))) {
				return owner == cell ? null : owner;
			}
		}
		return null;
	}

	/** The side of the rail at {@code across} that faces the edge it shares with the face of {@code from}. */
	public static Direction towardEdge(SeamLayout layout, BlockPos from, BlockPos across) {
		Vec3 away = awayFromEdge(layout, layout.faceIndexAt(from.getX()), layout.faceIndexAt(across.getX()));
		return Direction.getApproximateNearest(-away.x, 0.0, -away.z);
	}

	/**
	 * True when the rail at {@code pos} can take a connection on its side {@code side}: it has one there, or it has a
	 * free end, as in vanilla. A straight rail, such as a powered rail, takes it only in line with the end it keeps.
	 */
	public static boolean railCanMeet(ServerLevel level, SeamLayout layout, BlockPos pos, Direction side) {
		return railShapeMeeting(level, layout, pos, side) != null;
	}

	/** True when a rail in {@code state} has an end on its side {@code side}. */
	public static boolean railShapeEnds(BlockState state, Direction side) {
		return railEnds(railShape(state)).contains(side);
	}

	/** The two sides of a rail of {@code shape} that it ends on. */
	private static List<Direction> railEnds(RailShape shape) {
		Pair<Vec3i, Vec3i> exits = AbstractMinecart.exits(shape);
		return List.of(Direction.getApproximateNearest(exits.getFirst().getX(), 0.0, exits.getFirst().getZ()),
			Direction.getApproximateNearest(exits.getSecond().getX(), 0.0, exits.getSecond().getZ()));
	}

	/** Turns the rail at {@code pos} to connect on its side {@code side}, when it can (see {@link #railCanMeet}). */
	public static void meetRail(ServerLevel level, SeamLayout layout, BlockPos pos, Direction side) {
		BlockState state = level.getBlockState(pos);
		RailShape shape = railShapeMeeting(level, layout, pos, side);
		if (shape != null && shape != railShape(state)) {
			level.setBlockAndUpdate(pos, state.setValue(((BaseRailBlock) state.getBlock()).getShapeProperty(), shape));
		}
	}

	private static @Nullable RailShape railShapeMeeting(ServerLevel level, SeamLayout layout, BlockPos pos, Direction side) {
		BlockState state = level.getBlockState(pos);
		if (!(state.getBlock() instanceof BaseRailBlock block)) {
			return null;
		}
		RailShape shape = railShape(state);
		List<Direction> ends = railEnds(shape);
		if (ends.contains(side)) {
			return shape;
		}
		List<Direction> joined = new ArrayList<>();
		for (Direction end : ends) {
			BlockPos next = pos.relative(end);
			for (BlockPos cell : List.of(next.above(), next, next.below())) {
				if (layout.insideWedge(cell.getX(), cell.getY(), cell.getZ()) && BaseRailBlock.isRail(level.getBlockState(cell))) {
					joined.add(end);
					break;
				}
			}
		}
		if (joined.size() >= 2) {
			return null;
		}
		Direction other = joined.isEmpty() ? side.getOpposite() : joined.get(0);
		if (other == side.getOpposite()) {
			return side.getAxis() == Direction.Axis.Z ? RailShape.NORTH_SOUTH : RailShape.EAST_WEST;
		}
		if (block.isStraight()) {
			return null;
		}
		boolean north = side == Direction.NORTH || other == Direction.NORTH;
		boolean east = side == Direction.EAST || other == Direction.EAST;
		return north ? (east ? RailShape.NORTH_EAST : RailShape.NORTH_WEST) : (east ? RailShape.SOUTH_EAST : RailShape.SOUTH_WEST);
	}

	/** The shape of a rail block. */
	public static RailShape railShape(BlockState rail) {
		return rail.getValue(((BaseRailBlock) rail.getBlock()).getShapeProperty());
	}

	/**
	 * The way along a rail of {@code shape}, from its first exit to its second: a level unit way, and on an ascending
	 * rail 1 up or down, as it rises one block over one block though its exits are two blocks apart.
	 */
	public static Vec3 railWay(RailShape shape) {
		Pair<Vec3i, Vec3i> exits = AbstractMinecart.exits(shape);
		Vec3i span = exits.getFirst().subtract(exits.getSecond());
		return new Vec3(span.getX(), 0.0, span.getZ()).normalize().add(0.0, Math.signum(span.getY()), 0.0);
	}

	/** How high a cart stands on a rail of {@code shape} above the bottom of the rail, at a place within the block. */
	private static double railHeight(RailShape shape, double x, double z) {
		return switch (shape) {
			case ASCENDING_EAST -> x;
			case ASCENDING_WEST -> 1.0 - x;
			case ASCENDING_SOUTH -> z;
			case ASCENDING_NORTH -> 1.0 - z;
			default -> 0.0;
		};
	}

	/**
	 * The speed that a rail slope adds to a cart under the turned gravity over a rounded edge, or null where gravity
	 * points straight down and vanilla adds it. Vanilla pulls a cart down an ascending rail by the storage down. Both
	 * faces fall toward the diagonal in storage, so a cart that crossed an edge met a slope up and rolled back. This
	 * pull is the part of gravity along the rail: the same as vanilla under straight gravity, so a 45 degree rail on
	 * the diagonal is level, and a flat rail across the turn is a slope.
	 * <p>
	 * Gravity only reaches 45 degrees on the diagonal, so a 45 degree rail across a cut corner is steeper than level
	 * on both sides and the seam was the bottom of a dip. An edge rides as a hill instead, like the edge of a cube
	 * under gravity toward its center: the rails within {@link #LEVEL_TOP} of the diagonal are level, and a rail that
	 * pulls toward the edge farther out pulls away from it as a flat rail there does.
	 */
	public static @Nullable Vec3 slopePull(AbstractMinecart cart, RailShape shape, double slideSpeed) {
		SeamLayout layout = SeamLayout.of(cart.level());
		if (layout == null) {
			return null;
		}
		Vec3 center = cart.getBoundingBox().getCenter();
		Vec3 gravity = layout.gravity.airGravity(center.x, center.y, center.z);
		if (gravity == null) {
			return null;
		}
		Vec3 way = railWay(shape);
		Vec3 flat = way.horizontal().normalize();
		Vec3 along = way.normalize();
		// On a 45 degree rail under straight gravity this is the horizontal slideSpeed of vanilla.
		double pull = gravity.dot(along) * 2.0 * slideSpeed;
		// The level part of gravity points away from the edge.
		double level = flat.x * gravity.x + flat.z * gravity.z;
		double tilt = Math.toDegrees(Math.atan2(Math.abs(level), -gravity.y));
		// The turn is fastest on the diagonal, about 56 / radius degrees per block (CubeGravity.airGravity).
		if (tilt >= 45.0 - LEVEL_TOP * 56.0 / layout.gravity.turnRadius()) {
			return Vec3.ZERO;
		}
		if (pull * level < 0.0) {
			pull = level * 2.0 * slideSpeed;
			return new Vec3(flat.x * pull, 0.0, flat.z * pull);
		}
		return new Vec3(along.x * pull, 0.0, along.z * pull);
	}

	/**
	 * Moves a cart that crosses an edge one tick along the gap between the rail it left and the rail across, straight
	 * at its speed, in place of the minecart physics. The gap is a block or two along the curve with no rail in either
	 * face, and a jump over it sped the cart up for a moment, which the rider felt. Returns -1 when the cart is not
	 * guided, or else the part of this tick that the minecart physics still moves the cart: more than 0 only on the
	 * tick it gets to the rail. Else a fast cart lost most of that tick, a hitch.
	 */
	public static double guideAcross(AbstractMinecart cart) {
		Guide guide = GUIDED.get(cart);
		if (guide == null) {
			return -1.0;
		}
		TeleportTransition arrival = guide.arrival();
		double speed = guide.speed() < MIN_GUIDE_SPEED ? Math.min(guide.speed() + GUIDE_ACCELERATION, MIN_GUIDE_SPEED) : guide.speed();
		Vec3 way = arrival.position().subtract(cart.position());
		double left = way.length();
		if (left <= speed) {
			GUIDED.remove(cart);
			guidedStep(cart, way);
			cart.setPos(arrival.position());
			// The cart goes on at the speed it crossed the gap with, away from the edge.
			cart.setDeltaMovement(arrival.deltaMovement().scale(speed * guide.velocity()));
			cart.setYRot(arrival.yRot());
			return 1.0 - left / speed;
		}
		GUIDED.put(cart, new Guide(arrival, speed, guide.velocity()));
		Vec3 step = way.scale(speed / left);
		guidedStep(cart, step);
		cart.setPos(cart.position().add(step));
		cart.setDeltaMovement(step);
		if (cart.getBehavior() instanceof NewMinecartBehavior) {
			float[] rotation = stepRotation(step, cart.isFlipped());
			cart.setYRot(rotation[0]);
			cart.setXRot(rotation[1]);
		}
		return 0.0;
	}

	/**
	 * Adds the move of a guided cart of the experimental physics to the steps that the client eases through, weighted
	 * by its length as the physics weights its steps. A tick without steps went to the client as one step of weight 1,
	 * and the step of the tick that got to the rail weighed only the part of the physics. The client shares out its
	 * time by weight: the cart crawled over the gap and then jumped forward by two steps.
	 */
	private static void guidedStep(AbstractMinecart cart, Vec3 move) {
		if (cart.getBehavior() instanceof NewMinecartBehavior behavior && move.lengthSqr() > 1.0E-10) {
			float[] rotation = stepRotation(move, cart.isFlipped());
			behavior.lerpSteps.add(new NewMinecartBehavior.MinecartStep(cart.position().add(move), move, rotation[0], rotation[1], (float) move.length()));
		}
	}

	/**
	 * The region that an entity in {@code region} moves to for space, see {@link SeamLayout#spaceHandoff}, or -1. A
	 * Steadfast lock brings it back only to the face of the lock.
	 */
	public static int spaceTarget(SeamLayout layout, Entity entity, int region, double slack) {
		Vec3 center = entity.getBoundingBox().getCenter();
		return layout.spaceHandoff(region, center.x, center.y, center.z, GravityLock.lockFace(layout, entity), slack);
	}

	/**
	 * The pull on an entity in space, in the frame of the space region, or null when the entity is not in space. A
	 * Steadfast lock pulls along the down of its face at full strength, without end. Else the pull is
	 * {@code CubeGravity.spacePull}, which is zero past the exosphere.
	 */
	public static @Nullable Vec3 spacePull(SeamLayout layout, Entity entity) {
		if (layout.regionAt(Mth.floor(entity.getX()), Mth.floor(entity.getZ())) != SeamLayout.SPACE) {
			return null;
		}
		int lock = GravityLock.lockFace(layout, entity);
		if (lock >= 0) {
			return layout.faceDown(lock);
		}
		Vec3 center = entity.getBoundingBox().getCenter();
		Vec3 p = layout.cubeOffset(SeamLayout.SPACE, center.x, center.y, center.z);
		Vec3 pull = layout.gravity.spacePull(p.x, p.y, p.z);
		return pull == null ? Vec3.ZERO : pull;
	}

	/** False on the server while a chunk under the box is not loaded, where a block read would wait for it. */
	private static boolean loaded(Level level, AABB box) {
		if (level instanceof ServerLevel server) {
			for (int chunkX = SectionPos.blockToSectionCoord(box.minX); chunkX <= SectionPos.blockToSectionCoord(box.maxX); chunkX++) {
				for (int chunkZ = SectionPos.blockToSectionCoord(box.minZ); chunkZ <= SectionPos.blockToSectionCoord(box.maxZ); chunkZ++) {
					if (!server.getChunkSource().hasChunk(chunkX, chunkZ)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/** A path holds block positions of the old region. The mob plans a new one on its next tick. */
	private static void stopPath(@Nullable Entity entity) {
		if (entity instanceof Mob mob) {
			mob.getNavigation().stop();
		}
	}

	/**
	 * True when the entity at the new feet position is free of blocks and has ground under it or a fluid around it in
	 * the new frame. Without the ground, a jump over the diagonal would cross, fall in the new gravity and cross back.
	 * A swimmer has no ground, and before the fluid counted it crossed only at the forced margin.
	 */
	public static boolean landsOn(Level level, Entity entity, Vec3 feet) {
		AABB box = entity.getBoundingBox().move(feet.subtract(entity.position()));
		// A block read in a chunk that is not loaded makes the server thread wait for it, and a chunk that has to
		// generate first held a tick for 8 s. The entity crosses once the chunk is there.
		if (!loaded(level, box)) {
			return false;
		}
		return level.noBlockCollision(entity, box)
			&& (!level.noBlockCollision(entity, box.move(0.0, -GROUND_DEPTH, 0.0)) || level.containsAnyLiquid(box));
	}

	/** The player that steers a vehicle, whose client moves the vehicle and so makes its crossing, else null. */
	public static @Nullable Player ridden(Entity vehicle) {
		return vehicle.getControllingPassenger() instanceof Player player ? player : null;
	}

	/** True when the player flies with an elytra or in creative or spectator mode, which uses the frame of the air. */
	public static boolean flies(Player player) {
		return !player.isPassenger() && (player.isFallFlying() || player.getAbilities().flying);
	}

	/**
	 * The eye of a player as the client camera shows it: along the up of the air, about the center of the body.
	 * The crosshair starts there, so rays of the server that must hit the same block start there too.
	 */
	public static Vec3 shownEye(Player player, Vec3 vanillaEye) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (layout == null || GravityLock.locked(player)) {
			return vanillaEye;
		}
		Vec3 center = player.position().add(0.0, player.getBbHeight() / 2.0, 0.0);
		Vec3 gravity = layout.gravity.airGravity(center.x, center.y, center.z);
		return gravity == null ? vanillaEye : clearEye(player, vanillaEye, center.subtract(gravity.scale(player.getEyeHeight() - player.getBbHeight() / 2.0)));
	}

	/**
	 * Room kept between the eye and a block, so that the corners of the near plane of the view (0.05 ahead) do not
	 * reach into it either. With a field of view of 110 (Quake Pro) and the sprint widening on a wide screen they lie
	 * about 0.21 from the eye. The vanilla eye keeps 0.3 to the side of the body box.
	 */
	private static final double EYE_MARGIN = 0.22;

	/**
	 * The eye along the up of the air frame, held out of blocks. That eye leaves the upright box of the body over an
	 * edge, by up to 0.2 blocks at a seam, and against a wall it showed and picked through the wall. It goes back on the
	 * way to the vanilla eye, which stays inside the box, to the last point where it is clear. The first step is
	 * found walking, so that a thin block on the way still stops it.
	 */
	public static Vec3 clearEye(Entity entity, Vec3 vanillaEye, Vec3 wanted) {
		if (vanillaEye.distanceToSqr(wanted) < 1.0E-8) {
			return wanted;
		}
		Level level = entity.level();
		// A block within the margin of the vanilla eye, such as a ceiling at the top of a jump, only stops the eye where
		// it comes closer than the vanilla eye is. Vanilla shows it well there, and with the full margin the eye snapped
		// back to the vanilla eye on every jump.
		List<AABB> near = boxes(level, entity, vanillaEye);
		int steps = 8;
		for (int i = 1; i <= steps; i++) {
			if (!eyeClear(level, entity, vanillaEye, vanillaEye.lerp(wanted, (double) i / steps), near)) {
				double low = (i - 1.0) / steps;
				double high = (double) i / steps;
				for (int j = 0; j < 4; j++) {
					double mid = (low + high) * 0.5;
					if (eyeClear(level, entity, vanillaEye, vanillaEye.lerp(wanted, mid), near)) {
						low = mid;
					} else {
						high = mid;
					}
				}
				return vanillaEye.lerp(wanted, low);
			}
		}
		return wanted;
	}

	private static boolean eyeClear(Level level, Entity entity, Vec3 vanillaEye, Vec3 eye, List<AABB> near) {
		for (AABB box : boxes(level, entity, eye)) {
			double allowed = near.contains(box) ? gap(vanillaEye, box) : EYE_MARGIN;
			if (gap(eye, box) < allowed - 1.0E-6) {
				return false;
			}
		}
		return true;
	}

	/** The distance from a point to a box along the axis where it is largest, as the margin cube measures it. */
	private static double gap(Vec3 p, AABB box) {
		double x = Math.max(Math.max(box.minX - p.x, p.x - box.maxX), 0.0);
		double y = Math.max(Math.max(box.minY - p.y, p.y - box.maxY), 0.0);
		double z = Math.max(Math.max(box.minZ - p.z, p.z - box.maxZ), 0.0);
		return Math.max(x, Math.max(y, z));
	}

	private static List<AABB> boxes(Level level, Entity entity, Vec3 eye) {
		AABB margin = AABB.ofSize(eye, 2.0 * EYE_MARGIN, 2.0 * EYE_MARGIN, 2.0 * EYE_MARGIN);
		List<AABB> boxes = new ArrayList<>();
		for (VoxelShape shape : level.getBlockCollisions(entity, margin)) {
			for (AABB box : shape.toAabbs()) {
				if (box.intersects(margin)) {
					boxes.add(box);
				}
			}
		}
		return boxes;
	}

	/** Where a crossing to another face puts an entity: its position, velocity and look in the region of that face. */
	public record Turned(Vec3 position, Vec3 velocity, float yRot, float xRot) {}

	private static TeleportTransition transition(ServerLevel level, SeamLayout layout, Entity entity, int toFace) {
		Turned turned = turned(layout, entity, toFace);
		return new TeleportTransition(level, turned.position(), turned.velocity(), turned.yRot(), turned.xRot(), TeleportTransition.DO_NOTHING);
	}

	public static Turned turned(SeamLayout layout, Entity entity, int toFace) {
		int[] m = layout.motion(SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()), toFace);
		// The body turns about its center, so the entity stands upright in the new frame at the same place.
		double halfHeight = entity.getBbHeight() / 2.0;
		Vec3 center = SeamInteraction.rotate(m, entity.position().add(0.0, halfHeight, 0.0)).add(m[9], m[10], m[11]);
		Vec3 look = SeamInteraction.rotate(m, Vec3.directionFromRotation(entity.getXRot(), entity.getYRot()));
		// The turned downward direction points away from the edge, the way the entity moves on.
		Vec3 away = SeamInteraction.rotate(m, new Vec3(0.0, -1.0, 0.0));
		float yRot;
		float xRot;
		if (entity instanceof Player) {
			// The camera keeps the exact turned look. A look along the edge normal turns vertical, where it gives no
			// yaw, so the away direction gives it.
			Vec3 heading = look.x * look.x + look.z * look.z < 1.0E-6 ? away : look;
			yRot = (float) Math.toDegrees(Math.atan2(-heading.x, heading.z));
			xRot = (float) Math.toDegrees(Math.asin(Mth.clamp(-look.y, -1.0, 1.0)));
		} else if (entity instanceof Projectile && entity.getDeltaMovement().lengthSqr() > 1.0E-7) {
			// A projectile points along its flight, with its own sign convention, and eases to that direction each
			// tick. Any other rotation here shows as a swing after the crossing.
			Vec3 flight = SeamInteraction.rotate(m, entity.getDeltaMovement());
			yRot = (float) Math.toDegrees(Math.atan2(flight.x, flight.z));
			xRot = (float) Math.toDegrees(Math.atan2(flight.y, flight.horizontalDistance()));
		} else {
			// A body rolls over the edge: the part of its facing toward the edge, which turns up, points away from the
			// edge instead. Else a boat that comes at the edge a little to the side faces along the edge.
			Vec3 facing = SeamInteraction.rotate(m, Vec3.directionFromRotation(0.0F, entity.getYRot()));
			Vec3 heading = new Vec3(facing.x + facing.y * away.x, 0.0, facing.z + facing.y * away.z);
			yRot = (float) Math.toDegrees(Math.atan2(-heading.x, heading.z));
			xRot = entity.getXRot();
		}
		return new Turned(free(entity, center.subtract(0.0, halfHeight, 0.0)), SeamInteraction.rotate(m, entity.getDeltaMovement()), yRot, xRot);
	}

	/**
	 * The nearest place to the turned feet where the body box is free of blocks, up to {@link #FREE_SEARCH} away. The box
	 * stands upright in the new frame, and before the crossing it lay along the old one, so a tall box can stick into
	 * a block beside it. On the client the server then refused the move and set the player back, and the camera looked
	 * through the world for a frame. A box that stays stuck keeps the turned feet.
	 */
	private static Vec3 free(Entity entity, Vec3 feet) {
		Level level = entity.level();
		AABB box = entity.getBoundingBox().move(feet.subtract(entity.position()));
		if (!loaded(level, box.inflate(FREE_SEARCH)) || level.noBlockCollision(entity, box)) {
			return feet;
		}
		for (double d = FREE_STEP; d <= FREE_SEARCH + 1.0E-9; d += FREE_STEP) {
			for (Direction direction : FREE_ORDER) {
				Vec3 offset = new Vec3(direction.getStepX() * d, direction.getStepY() * d, direction.getStepZ() * d);
				if (level.noBlockCollision(entity, box.move(offset))) {
					return feet.add(offset);
				}
			}
		}
		return feet;
	}

	private static final double FREE_STEP = 0.05;
	private static final double FREE_SEARCH = 1.0;
	private static final Direction[] FREE_ORDER = {Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
}
