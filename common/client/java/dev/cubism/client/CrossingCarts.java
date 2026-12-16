package dev.cubism.client;

import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamCrossing;
import dev.cubism.seam.SeamInteraction;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.MinecartRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Minecarts that go from the rail before an edge to the rail across it, where no rail is under them. A cart of the old
 * physics eases there and points along its way, as on a slope: vanilla drew it flat in the frame of the new face. A cart
 * of the experimental physics crosses on the client when it gets to the diagonal, see {@link #crossWhenThere}.
 */
public final class CrossingCarts {
	/**
	 * An entity that crossed on the server, carried into the new region: where it was, its old position, and for a
	 * cart of the old physics the way along the rail it left, turned (see {@link #easing}).
	 */
	public record Carried(Vec3 position, Vec3 old, @Nullable Vec3 railWay) {}

	/** The carts that crossed, with the tick of the crossing and the last pose, yaw and pitch. */
	private static final Map<AbstractMinecart, Easing> EASING = new WeakHashMap<>();
	/**
	 * A crossing cart that finds no rail in this many ticks is off the track, and is drawn as vanilla draws it. It coasts
	 * for as long. A slow cart takes about 3 s over the gap at an edge, and at 2 s it went flat on the way.
	 */
	private static final int MAX_TICKS = 200;
	/** A crossing cart moves on by its last step for at most this many ticks without an update of the server. */
	private static final int MAX_COAST = 2;

	/** The client draws a cart about three ticks behind the server, and some more after a slow update. */
	private static final int MAX_HELD_TICKS = 40;
	/** The steepest way a cart is posed along, the tangent of 50 degrees: a little past the 45 of a slope rail. */
	private static final double MAX_POSE_SLOPE = 1.2;

	/** A crossing from region {@code from} to {@code to}. One that does not get there in {@link #MAX_HELD_TICKS} crosses where it is. */
	private record Held(int from, int to, int since) {}

	/** Carts of the experimental physics that crossed on the server and not yet here, see {@link #crossWhenThere}. */
	private static final Map<AbstractMinecart, Held> HELD = new WeakHashMap<>();
	/** Carts of the experimental physics that crossed here and have not found a rail since, with the tick of the crossing. */
	private static final Map<AbstractMinecart, Integer> OVER_GAP = new WeakHashMap<>();

	private CrossingCarts() {}

	/**
	 * Whether a cart of the experimental physics is on its way over the gap at an edge, where it has no rail. Vanilla
	 * stops the sound of such a cart off its rail, and takes the speed of the sound from the horizontal move, which is
	 * none where the cart goes straight up or down: the sound cut out at each crossing.
	 */
	public static boolean overGap(AbstractMinecart cart) {
		if (HELD.containsKey(cart)) {
			return true;
		}
		Integer since = OVER_GAP.get(cart);
		if (since == null) {
			return false;
		}
		if (cart.isOnRails() || cart.tickCount - since > MAX_HELD_TICKS) {
			OVER_GAP.remove(cart);
			return false;
		}
		return true;
	}

	/**
	 * Holds the crossing of a cart of the experimental physics from region {@code from} to {@code to}. A crossing back
	 * before the cart got there cancels the held one.
	 */
	public static void holdCrossing(AbstractMinecart cart, int from, int to) {
		Held held = HELD.get(cart);
		if (held == null) {
			HELD.put(cart, new Held(from, to, cart.tickCount));
		} else if (held.from == to && held.to == from) {
			HELD.remove(cart);
		}
	}

	/** The face motion from the region a held cart goes to back to the one it is in, or null when it is not held. */
	public static int @Nullable [] heldMotionBack(AbstractMinecart cart, SeamLayout layout) {
		Held held = HELD.get(cart);
		return held == null ? null : layout.motion(held.to, held.from);
	}

	/**
	 * Where a cart of the experimental physics, or one who rides it, is drawn in addition to vanilla, or null. A
	 * crossing turns the cart about the middle of its box, as on the server, and vanilla hangs the model below that
	 * middle along the up of the face. That up turns by 90 degrees at the diagonal, so the model and its rider jumped
	 * half a block back along the way at each crossing. Over the curve of an edge the model hangs along the up of the
	 * curve instead, which is the same in both regions at the diagonal and the up of the face where the face is flat.
	 */
	public static @Nullable Vec3 curveOffset(Entity entity, float partialTicks) {
		AbstractMinecart cart = entity instanceof AbstractMinecart self ? self : entity.getVehicle() instanceof AbstractMinecart vehicle ? vehicle : null;
		SeamLayout layout = cart == null ? null : SeamLayout.of(cart.level());
		if (layout == null || !(cart.getBehavior() instanceof NewMinecartBehavior behavior)) {
			return null;
		}
		double halfHeight = cart.getBbHeight() / 2.0;
		Vec3 middle = (behavior.cartHasPosRotLerp() ? behavior.getCartLerpPosition(partialTicks) : cart.getPosition(partialTicks)).add(0.0, halfHeight, 0.0);
		int region = SeamInteraction.regionFace(layout, middle.x, middle.z);
		Vec3 gravity = region < 0 || region == SeamLayout.SPACE ? null : layout.gravity.airGravity(middle.x, middle.y, middle.z, layout.edgeRounding());
		if (gravity == null || gravity.lengthSqr() < 1.0E-12) {
			return null;
		}
		Vec3 offset = new Vec3(0.0, 1.0, 0.0).add(gravity.normalize()).scale(halfHeight);
		return offset.lengthSqr() < 1.0E-10 ? null : offset;
	}

	/**
	 * Runs after the interpolation of a tick. The client draws a cart of the experimental physics up to three ticks
	 * behind the server, so the crossing reaches it before the edge. The cart, its steps and its rider move into the
	 * new region when the middle of the cart passes the diagonal. The server hands a cart on a rail across before the
	 * diagonal, but there the camera tilt of the two faces is not the same: crossed at that place, the camera of the
	 * rider jumped by 15 degrees. A cart that stands with no steps left crosses where it is, or it stayed in the wall.
	 */
	public static void crossWhenThere(AbstractMinecart cart) {
		Held held = HELD.get(cart);
		SeamLayout layout = SeamLayout.of(cart.level());
		if (held == null || layout == null || !(cart.getBehavior() instanceof NewMinecartBehavior behavior)) {
			HELD.remove(cart);
			return;
		}
		Vec3 middle = cart.getBoundingBox().getCenter();
		boolean stands = behavior.lerpSteps.isEmpty() && behavior.currentLerpSteps.isEmpty() && cart.position().distanceToSqr(cart.oldPosition()) < 1.0E-8;
		if (layout.crossingFace(middle.x, middle.y, middle.z, 0.0) < 0 && !stands && cart.tickCount - held.since <= MAX_HELD_TICKS) {
			return;
		}
		HELD.remove(cart);
		OVER_GAP.put(cart, cart.tickCount);
		int[] m = layout.motion(held.from, held.to);
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && cart.hasIndirectPassenger(player)) {
			CubeFlight.carriedAcross(player, held.from, held.to, middle.y);
		}
		behavior.lerpSteps.replaceAll(step -> SeamCrossing.turnedStep(m, step, cart));
		behavior.currentLerpSteps.replaceAll(step -> SeamCrossing.turnedStep(m, step, cart));
		behavior.oldLerp = SeamCrossing.turnedStep(m, behavior.oldLerp, cart);
		// Without steps left the cart is drawn with its own rotation, which was still the one of the old region.
		NewMinecartBehavior.MinecartStep pose = SeamCrossing.turnedStep(m, new NewMinecartBehavior.MinecartStep(cart.position(), Vec3.ZERO, cart.getYRot(), cart.getXRot(), 0.0F), cart);
		cart.setYRot(pose.yRot());
		cart.setXRot(pose.xRot());
		Vec3 old = cart.oldPosition();
		cart.setPos(SeamCrossing.turnedFeet(m, cart, cart.position()));
		cart.setOldPosAndRot(SeamCrossing.turnedFeet(m, cart, old), pose.yRot(), pose.xRot());
	}

	private static final class Easing {
		private final int since;
		private float yRot = Float.NaN;
		private float xRot;
		private Vec3 step = Vec3.ZERO;
		private int coasted;
		private Vec3 beforeCoast = Vec3.ZERO;
		/** The cart went back to where it stopped, and coasts again only after an update of the server. */
		private boolean stopped;
		private boolean onRail;
		/** The unit way that the pose points along, or null before the first. */
		private @Nullable Vec3 way;

		private Easing(int since) {
			this.since = since;
		}

		/** Vanilla points a cart on a rail the same, by its unit way. */
		private void point(Vec3 way) {
			this.way = way;
			this.yRot = (float) Math.toDegrees(Math.atan2(way.z, way.x));
			// Vanilla takes atan(y) * 73, which is close to the true angle up to the 45 degrees of a rail and stops at 57.
			// Over the curve the way gets upright, and a cart there lay 33 degrees off the face it was on.
			this.xRot = (float) Math.toDegrees(Math.asin(Mth.clamp(way.y, -1.0, 1.0)));
		}
	}

	/** Starts the pose of a crossing cart along {@code way}, the rail it left turned into the new region, if known. */
	public static void easing(AbstractMinecart cart, @Nullable Vec3 way) {
		Easing easing = new Easing(cart.tickCount);
		way = way == null ? null : acrossEdge(cart, way);
		if (way != null && way.lengthSqr() >= 1.0E-6) {
			easing.point(way.normalize());
		}
		EASING.put(cart, easing);
	}

	/**
	 * Runs after the interpolation of a tick. The crossing reaches the client between two updates of the server, so
	 * the cart eased to it and then stood still until the next update, and it stood still again when the server lagged.
	 * A crossing cart without a move moves on by its last step. If no update comes, it goes back to where it stopped:
	 * the server sends nothing for a cart that stands still.
	 */
	public static void coast(AbstractMinecart cart) {
		Easing easing = EASING.get(cart);
		if (easing == null || !(cart.getBehavior() instanceof OldMinecartBehavior)) {
			return;
		}
		if (cart.tickCount - easing.since > MAX_TICKS) {
			EASING.remove(cart);
			return;
		}
		if (easing.stopped) {
			var target = cart.getInterpolation().target();
			if (target == null || target.position().equals(easing.beforeCoast)) {
				return;
			}
			easing.stopped = false;
		}
		Vec3 moved = cart.position().subtract(cart.oldPosition());
		if (moved.lengthSqr() >= 1.0E-6 && easing.coasted == 0) {
			easing.step = moved;
		} else if (cart.getInterpolation().hasActiveInterpolation()) {
			// An update came while the cart coasted.
			easing.coasted = 0;
		} else if (easing.coasted < MAX_COAST && easing.step.lengthSqr() >= 1.0E-6) {
			if (easing.coasted++ == 0) {
				easing.beforeCoast = cart.position();
			}
			cart.setPos(cart.position().add(easing.step));
		} else if (easing.coasted == MAX_COAST) {
			easing.coasted = 0;
			easing.step = Vec3.ZERO;
			easing.stopped = true;
			cart.moveOrInterpolateTo(easing.beforeCoast, cart.getYRot(), cart.getXRot());
		}
	}

	/**
	 * Vanilla draws a cart on a rail at the middle of the rail 0.3 blocks ahead and behind, and takes the cart itself
	 * for a side with no rail. On the last rail before the gap at an edge the cart then floated or sank by 0.15 blocks
	 * and tilted half as much. The missing side goes on in a straight line instead.
	 */
	private static void endOfRail(MinecartRenderState state) {
		if (state.posOnRail == null || state.frontPos == null || state.backPos == null || state.frontPos == state.backPos) {
			return;
		}
		if (state.frontPos == state.posOnRail) {
			state.frontPos = state.posOnRail.scale(2.0).subtract(state.backPos);
		} else if (state.backPos == state.posOnRail) {
			state.backPos = state.posOnRail.scale(2.0).subtract(state.frontPos);
		}
	}

	/**
	 * The way of a cart over the curve of an edge: straight across the edge and along the curve, to the side the cart
	 * goes. A pose has a yaw and a pitch but no roll, so it lies on the curve only while it points straight across the
	 * edge. A cart that came off a corner rail at the edge also went along the edge, and it was drawn on its side. The
	 * server also moves the cart steeper than the curve there, and a pose along that move stood the cart on its end.
	 */
	private static Vec3 acrossEdge(AbstractMinecart cart, Vec3 way) {
		SeamLayout layout = SeamLayout.of(cart.level());
		Vec3 middle = cart.getBoundingBox().getCenter();
		int region = layout == null ? -1 : SeamInteraction.regionFace(layout, middle.x, middle.z);
		Vec3 gravity = region < 0 || region == SeamLayout.SPACE ? null : layout.gravity.airGravity(middle.x, middle.y, middle.z, layout.edgeRounding());
		Vec3 along = gravity == null ? Vec3.ZERO : gravity.cross(new Vec3(0.0, 1.0, 0.0));
		if (along.lengthSqr() < 1.0E-4) {
			return way;
		}
		Vec3 across = along.cross(gravity).normalize();
		double side = way.dot(across);
		if (Math.abs(side) < 1.0E-4) {
			return way;
		}
		across = across.scale(Math.signum(side));
		// Between two slope rails the cart goes in a straight line at the 45 degrees of the rails, above the curve. Right
		// after the crossing the curve there is close to upright, and before the next rail it is at 30 degrees: posed
		// along the curve, the cart tipped to 90 degrees and back to 30, then snapped to the 45 of the rail. It points
		// along its own way across the edge, unless that way is steeper than a rail.
		Vec3 level = new Vec3(across.x, 0.0, across.z);
		if (level.lengthSqr() > 1.0E-8) {
			level = level.normalize();
			double ahead = way.dot(level);
			if (Math.abs(ahead) > 1.0E-4 && Math.abs(way.y) <= Math.abs(ahead) * MAX_POSE_SLOPE) {
				return level.scale(ahead).add(0.0, way.y, 0.0);
			}
		}
		// Past the diagonal the curve stands upright in this region, and a yaw from a way straight up or down is noise:
		// the cart turned along the edge, onto its side. It leans the way the curve comes from, down the way gravity pulls.
		Vec3 lean = new Vec3(gravity.x, 0.0, gravity.z).normalize().scale(-Math.signum(across.y));
		return across.add(lean.scale(1.0E-3));
	}

	/**
	 * Vanilla finds the rail of a drawn cart in the block of the cart and the block below. A cart that came up the
	 * curve of an edge onto a slope is drawn a little below the rail at the top of the slope, in the block below
	 * that rail, and for a frame it was drawn with no rail: flat and turned around.
	 */
	private static void railBelowTop(AbstractMinecart cart, MinecartRenderState state) {
		if (state.posOnRail != null || !(cart.getBehavior() instanceof OldMinecartBehavior behavior) || SeamLayout.of(cart.level()) == null) {
			return;
		}
		double y = state.y + 0.125;
		Vec3 pos = behavior.getPos(state.x, y, state.z);
		if (pos != null) {
			Vec3 front = behavior.getPosOffs(state.x, y, state.z, 0.3F);
			Vec3 back = behavior.getPosOffs(state.x, y, state.z, -0.3F);
			state.posOnRail = pos;
			state.frontPos = front == null ? pos : front;
			state.backPos = back == null ? pos : back;
		}
	}

	/** Points a cart of the old physics that crossed, until it is on a rail again, along its way; vanilla tilts it on a rail the same. */
	public static void pose(AbstractMinecart cart, MinecartRenderState state) {
		railBelowTop(cart, state);
		endOfRail(state);
		Easing easing = EASING.get(cart);
		if (easing == null) {
			return;
		}
		// The interpolation of vanilla stops between the updates of the server, so it does not tell when the way ends.
		// The cart stays listed after it finds a rail, for coast().
		easing.onRail |= state.posOnRail != null;
		if (easing.onRail || cart.tickCount - easing.since > MAX_TICKS) {
			return;
		}
		Vec3 way = acrossEdge(cart, cart.position().subtract(cart.oldPosition()));
		// A tick without a move, while the client waits for the server, keeps the last pose. Vanilla drew it flat.
		if (way.lengthSqr() >= 1.0E-6) {
			way = way.normalize();
			// Vanilla points a cart along its rail, at times against the way it goes. The pose keeps the end it had,
			// or the cart turned around on the way into the gap and again on the rail across, and its shading flipped.
			if (easing.way != null && way.dot(easing.way) < 0.0) {
				way = way.scale(-1.0);
			}
			easing.point(way);
		}
		if (!Float.isNaN(easing.yRot)) {
			state.yRot = easing.yRot;
			state.xRot = easing.xRot;
		}
	}
}
