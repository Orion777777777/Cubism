package dev.cubism.client;

import dev.cubism.client.compat.BarrelRoll;
import dev.cubism.client.render.SeamRenderer;
import dev.cubism.cube.SeamLayout;
import dev.cubism.debug.LoadTrace;
import dev.cubism.gravity.GravityEntityAccess;
import dev.cubism.gravity.GravityLock;
import dev.cubism.seam.SeamCrossing;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The frame of the air for the local player in flight: with an elytra, or in creative or spectator flight. Its up is
 * the direction of the rounded cube surface under the player, the reverse of {@code CubeGravity.airGravity}. Above the
 * flat part of a face it is the frame of the face. Over an edge it turns with the surface, and on the diagonal it is
 * half way between the two faces, so the frame has no step at a crossing.
 *
 * <p>The flight physics, the mouse look and the camera all work in this frame. A look in the face frame becomes yaw
 * and pitch in the air frame, vanilla moves the player there, and the result turns back. The frame eases in and out
 * over {@link #EASE_TICKS} ticks when flight starts and stops. All state here is used on the client thread only.
 */
public final class CubeFlight {
	private static final float EASE_TICKS = 8.0F;
	/** The radius of the view turn over an edge with the Edge Camera Tilt option off. */
	private static final double TILT_OFF_RADIUS = 2.0;
	/** The pitch in the air frame stays this far from straight up or down, where it gives no yaw. */
	private static final float MAX_PITCH = 89.9F;

	private static float weight;
	private static float weightO;
	/** How far the player flies in creative or spectator mode, which turns over an edge with a radius that grows with height. */
	private static float wideWeight;
	private static float wideWeightO;
	/** How far a Steadfast lock holds the frame, and the last frame it held, so the frame eases when the lock begins or ends. */
	private static float lockWeight;
	private static float lockWeightO;
	private static final Quaternionf lastLocked = new Quaternionf();
	private static boolean hasLastLocked;
	/** True while vanilla moves the player in the air frame, where velocity and look are in that frame. */
	private static boolean inFrame;
	private static final Quaternionf physicsFrame = new Quaternionf();
	private static float worldYRot;
	private static float worldXRot;
	/**
	 * The view frame of the local player in the space region, carried from tick to tick by the shortest turn of its up.
	 * Space is stored in the frame of the UP face, and a frame made from that up alone spun about its up directly
	 * under the DOWN face, where the turn to the up is half a turn about no clear axis.
	 */
	private static final Quaternionf spaceFrame = new Quaternionf();
	private static boolean hasSpaceFrame;
	/**
	 * The view frame of flight in the space region and of space past the exosphere. It does not follow the pull:
	 * the look turns about its up, as on the ground, and a look past straight up or down turns the frame over with it,
	 * so the view can loop with no roll.
	 */
	private static final Quaternionf freeFrame = new Quaternionf();
	/** Whether {@link #freeFrame} holds. It starts and ends at once: the camera eases the end (see {@link #freeEnded}). */
	private static boolean free;
	private static int freeRegion = -1;
	private static final Quaternionf lastView = new Quaternionf();
	private static final double FREE_RETURN_GAP = 8.0;
	private static boolean freeEnded;
	/** The last ticks before a crossing and the ticks after it, for the load trace. */
	private static final ArrayDeque<String> RECENT_TICKS = new ArrayDeque<>();
	private static int traceTicksLeft;

	private CubeFlight() {}

	/**
	 * Where the view frame of the player is taken, as an offset from the player. The turn over an edge depends on the
	 * height, so a step of a stair or a slab tilted the view by a few degrees in one tick, and a jump bobbed it. On foot
	 * the point eases after the ground, and a jump does not raise it. In a vehicle it is at the player. A glide eases it
	 * to the player, and creative flight holds it until the view has blended into the flight frame (see freeViewFrame).
	 */
	private static Vec3 viewOffset = Vec3.ZERO;
	private static Vec3 viewOffsetO = Vec3.ZERO;
	private static double groundY;
	private static int viewFace = -1;
	private static final double VIEW_EASE = 0.35;
	/**
	 * The most the eased point trails the target. A fall then moves the view at the speed of the fall, a block behind,
	 * where a snap at a larger gap tilted the view by up to 20 degrees in one tick.
	 */
	private static final double VIEW_MAX_LAG = 1.0;

	private static void tickViewY(LocalPlayer player, boolean flies) {
		SeamLayout layout = SeamLayout.of(player.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
		double y = player.getY();
		viewOffsetO = viewOffset;
		if (face != viewFace && face >= 0 && viewFace >= 0) {
			// The up of the old face is sideways in the new one. Kept as a height in the new face, a lag of half a block
			// moved the view 4 to 7 degrees at the crossing.
			int[] m = layout.motion(viewFace, face);
			viewOffset = SeamInteraction.rotate(m, viewOffset);
			viewOffsetO = SeamInteraction.rotate(m, viewOffsetO);
			// A fall over the edge moves up in the frame of the new face. Held as a jump from the crossing, the view
			// fell a third of a block behind and the turn slowed to half for two ticks. Until the next landing there is
			// no ground to hold to.
			groundY = Double.POSITIVE_INFINITY;
			traceLine(String.format(Locale.ROOT, "  view: face %d -> %d ground=%b y=%.2f offset=%.2f %.2f %.2f", viewFace, face, player.onGround(), y, viewOffset.x, viewOffset.y, viewOffset.z));
		}
		if (player.onGround()) {
			groundY = y;
		}
		// Held at the ground of the take-off, a flight that ends high up would blend the view back in from a point far below.
		boolean flown = flies && wideWeightO >= 1.0F;
		if (player.isPassenger() || face < 0 || viewFace < 0 || flown) {
			viewOffset = Vec3.ZERO;
			viewOffsetO = Vec3.ZERO;
			groundY = y;
		} else if (player.isFallFlying()) {
			// A glide starts in the air, where the point was held at the ground. Set to the player at once, it moved up
			// to a block in one tick and the tilt jumped.
			viewOffset = viewOffset.scale(1.0 - VIEW_EASE);
			groundY = y;
		} else {
			Vec3 target = new Vec3(0.0, player.onGround() ? 0.0 : Math.min(0.0, groundY - y), 0.0);
			// The point stays at its height as the player moves up or down, then eases after the target. Eased as an
			// offset alone, it rose with the player: about 0.4 blocks in a jump, and a full step on stairs.
			Vec3 held = viewOffset.subtract(0.0, y - player.yo, 0.0);
			Vec3 lag = held.add(target.subtract(held).scale(VIEW_EASE)).subtract(target);
			viewOffset = target.add(lag.length() > VIEW_MAX_LAG ? lag.scale(VIEW_MAX_LAG / lag.length()) : lag);
		}
		viewFace = face;
	}

	/** Eases the frame in or out, then makes a crossing of a diagonal when the player flew past it. */
	public static void tick(LocalPlayer player) {
		weightO = weight;
		wideWeightO = wideWeight;
		lockWeightO = lockWeight;
		SeamLayout tickLayout = SeamLayout.of(player.level());
		boolean wide = tickLayout != null && player.getAbilities().flying && !player.isFallFlying() && !player.isPassenger();
		// The free frame hides the flight radius, so behind it the weight goes to its target at once. Eased after the
		// free frame ended, it tilted the view for some ticks, and the look turned with that tilt.
		wideWeight = free ? (wide ? 1.0F : 0.0F) : Mth.clamp(wideWeight + (wide ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
		boolean held = tickLayout != null && GravityLock.locked(player);
		lockWeight = Mth.clamp(lockWeight + (held ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
		if (held) {
			lastLocked.set(lockedFrame(tickLayout, player));
			hasLastLocked = true;
		}
		boolean flies = SeamLayout.of(player.level()) != null && SeamCrossing.flies(player);
		weight = Mth.clamp(weight + (flies ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
		float startYRot = player.getYRot();
		float startXRot = player.getXRot();
		if (flies || !player.isPassenger() && !player.isSpectator() || SeamCrossing.ridden(player.getRootVehicle()) == player) {
			cross(player, flies);
		}
		float crossYRot = player.getYRot();
		float crossXRot = player.getXRot();
		tickSpaceFrame(player);
		tickFreeFrame(player, wide, held);
		tickViewY(player, flies);
		carryLook(player);
		traceTick(player);
		traceLook(player);
	}

	/** The up of the view frame at the end of the last tick, in the face frame, and the face region it was in. */
	private static final Vector3f lastUp = new Vector3f(0.0F, 1.0F, 0.0F);
	private static int lastUpFace = -1;

	/** The cosine of the largest turn of the up at a crossing that the look turns with: 30 degrees. */
	private static final float SEAM_CARRY_MIN_COS = 0.866F;

	/** The roll of the screen about the look that eases out after a glide tilted the view frame, in radians. */
	private static float glideRoll;
	private static float glideRollO;
	private static final float GLIDE_ROLL_KEEP = 0.9F;

	private static Vec3 lastPosition = Vec3.ZERO;
	private static final double TELEPORT_DISTANCE = 8.0;

	/** Whether the player is farther from where the last tick put it, carried over a face change, than a step can reach. */
	private static boolean teleported(SeamLayout layout, int lastFace, int face, Vec3 position) {
		Vec3 last = lastPosition;
		if (face != lastFace) {
			int[] m = layout.motion(lastFace, face);
			if (m[4] == -1 && lastFace != SeamLayout.SPACE && face != SeamLayout.SPACE) {
				return true;
			}
			last = new Vec3(
				m[0] * last.x + m[1] * last.y + m[2] * last.z + m[9],
				m[3] * last.x + m[4] * last.y + m[5] * last.z + m[10],
				m[6] * last.x + m[7] * last.y + m[8] * last.z + m[11]);
		}
		return last.distanceToSqr(position) > TELEPORT_DISTANCE * TELEPORT_DISTANCE;
	}

	/**
	 * Turns the look with the up of the view frame, by the shortest turn from the last up to this one, as games with
	 * round planets do. The look then keeps its angle to the up: a look that stood still in the face while the frame
	 * tilted under it went over straight down of the frame, where the yaw in the frame flips, so the keys walked the
	 * other way and the camera rolled over, back and forth each tick.
	 */
	private static void carryLook(LocalPlayer player) {
		glideRollO = glideRoll;
		glideRoll *= GLIDE_ROLL_KEEP;
		SeamLayout layout = SeamLayout.of(player.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
		Quaternionf view = viewFrame(player, 1.0F);
		Vector3f up = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		Vector3f last = new Vector3f(lastUp);
		int lastFace = lastUpFace;
		lastUp.set(up);
		lastUpFace = face;
		if (inFrame || face < 0) {
			return;
		}
		if (BarrelRoll.rolling(player)) {
			// The roll of the mod holds the screen up. When it stops, the screen up starts again from the yaw.
			screenUpState = ScreenUp.NONE;
			glideRoll = 0.0F;
			glideRollO = 0.0F;
			return;
		}
		boolean tiltEnds = screenUpState == ScreenUp.TILTED && isIdentity(view);
		// A world that was just joined or a teleport keeps no screen up from before: it would stay in the frame of the old
		// place, tilted wrong, until the look changed.
		Vec3 position = player.position();
		boolean placed = lastFace < 0 || teleported(layout, lastFace, face, position);
		lastPosition = position;
		if (placed) {
			screenUpState = ScreenUp.NONE;
		}
		syncScreenUp(player, view);
		if (placed) {
			upright(screenUp, syncedLook, view);
			lastUp.set(up);
		}
		screenUpO.set(screenUp);
		// The free frame turns only with the look. When it ends, the screen turns upright in the frame of the pull and
		// the look stays: carried, a look at the planet would swing to the horizon.
		if (free || freeEnded) {
			upright(screenUp, syncedLook, view);
			// At the end the camera eases from the last view, so the screen up does not also move over the tick.
			screenUpO.set(screenUp);
			return;
		}
		// The tilt ended and the yaw took the screen heading. The last step of the tilt is a fraction of a degree, but
		// carried after that it moved a yaw close to straight down by 20 degrees, and the screen rolled with it.
		if (placed || tiltEnds) {
			return;
		}
		if (face != lastFace) {
			// The crossing turned the look by the face motion, so the last up turns the same way.
			int[] m = layout.motion(lastFace, face);
			last.set(m[0] * last.x + m[1] * last.y + m[2] * last.z, m[3] * last.x + m[4] * last.y + m[5] * last.z, m[6] * last.x + m[7] * last.y + m[8] * last.z);
		}
		if (last.distanceSquared(up) < 1.0E-12F) {
			return;
		}
		// A glide keeps its look where the player put it: carried, a fast glide over a small rounding turned the look 90
		// degrees in a few ticks, down to the new face and into the ground there. The screen still levels with the tilt.
		// The level comes over some ticks: at once, a fast glide over a small rounding rolled the screen with a jerk.
		if (player.isFallFlying()) {
			Vector3f before = new Vector3f(screenUp);
			upright(screenUp, syncedLook, view);
			glideRoll += (float) Math.atan2(new Vector3f(screenUp).cross(before).dot(syncedLook), screenUp.dot(before));
			return;
		}
		if (face != lastFace && last.dot(up) < SEAM_CARRY_MIN_COS) {
			// The view did not tilt with the ground, so the up turns by a whole face at the seam. The camera eases that
			// turn (see CameraMixin), and the look keeps its direction. Carried, it turned 90 degrees in one tick.
			return;
		}
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		Quaternionf carry = new Quaternionf().rotationTo(last, up);
		Vector3f carried = carry.transform(look(yRot, xRot));
		player.setYRot(yaw(carried, yRot));
		player.setXRot(pitch(carried));
		// The camera shows the carry from the last look over the tick, so the sway moves only at the end of the tick.
		player.yBob += player.getYRot() - yRot;
		player.xBob += player.getXRot() - xRot;
		// The head and body keep their yaw relative to the look, or the model in third person turns a tick late.
		player.yHeadRot += player.getYRot() - yRot;
		player.yBodyRot += player.getYRot() - yRot;
		carry.transform(screenUp);
		syncedLook.set(look(player.getYRot(), player.getXRot()));
		upright(screenUp, syncedLook, view);
	}

	/**
	 * The up of the screen for the local player in the face frame, at the end of this tick and at its start. It is kept
	 * as a direction and turned with the look, as games with round planets keep the camera. Worked out from the
	 * angles, it comes from the small part of a look close to straight down that is not straight down, so near there
	 * a small change spun the screen, and the screen shook or rolled over.
	 */
	private static final Vector3f screenUp = new Vector3f(0.0F, 1.0F, 0.0F);
	private static final Vector3f screenUpO = new Vector3f(0.0F, 1.0F, 0.0F);
	/** The look that {@link #screenUp} belongs to. */
	private static final Vector3f syncedLook = new Vector3f(0.0F, 0.0F, 1.0F);
	/** Whether {@link #screenUp} is unset, or was last synced in the face frame or in a tilted view frame. */
	private enum ScreenUp { NONE, FLAT, TILTED }
	private static ScreenUp screenUpState = ScreenUp.NONE;

	/**
	 * Gives the yaw the heading of the screen when the view frame turns back to the face frame, where the screen up
	 * comes from the yaw again. A look near straight down can be a little past it, and its yaw then points away from
	 * the screen heading: the screen spun half a turn the tick the tilt ended, and the keys walked the other way.
	 */
	private static void yawToScreenHeading(LocalPlayer player) {
		float yRot = player.getYRot();
		float change = yaw(heading(look(yRot, player.getXRot()), new Quaternionf()), yRot) - yRot;
		player.setYRot(yRot + change);
		player.yRotO += change;
		swayHand(player, change, 0.0F);
	}

	/**
	 * Moves the sway of the held item with a change of the look that the screen does not show. The sway trails the yaw
	 * and pitch, so a yaw that jumps half a turn at a look close to straight down swung the hand across the screen.
	 */
	private static void swayHand(LocalPlayer player, float yawChange, float pitchChange) {
		player.yBob += yawChange;
		player.yBobO += yawChange;
		player.xBob += pitchChange;
		player.xBobO += pitchChange;
	}

	/** The up of the screen that vanilla shows for a look of yaw and pitch in the face frame. */
	private static Vector3f faceScreenUp(float yRot, float xRot) {
		return new Quaternionf().rotationYXZ((float) Math.PI - yRot * Mth.DEG_TO_RAD, -xRot * Mth.DEG_TO_RAD, 0.0F).transform(new Vector3f(0.0F, 1.0F, 0.0F));
	}

	/**
	 * Brings the screen up in line with the look of the player. Over a flat face it is the up that vanilla shows. A
	 * change of the look from elsewhere, such as vanilla or the server, carries it along by the shortest turn.
	 */
	private static void syncScreenUp(LocalPlayer player, Quaternionf view) {
		boolean identity = isIdentity(view);
		if (identity && screenUpState == ScreenUp.TILTED) {
			yawToScreenHeading(player);
		}
		Vector3f look = look(player.getYRot(), player.getXRot());
		if (screenUpState == ScreenUp.NONE || identity) {
			screenUp.set(faceScreenUp(player.getYRot(), player.getXRot()));
			screenUpO.set(faceScreenUp(player.yRotO, player.xRotO));
		} else if (!look.equals(syncedLook, 1.0E-6F)) {
			new Quaternionf().rotationTo(syncedLook, look).transform(screenUp);
			upright(screenUp, look, view);
		}
		syncedLook.set(look);
		screenUpState = identity ? ScreenUp.FLAT : ScreenUp.TILTED;
	}

	/**
	 * Makes the screen up upright in the view frame where that is clear. Within 10 degrees of straight down or up it
	 * only stays square to the look, as every turn here keeps it upright already.
	 */
	private static void upright(Vector3f up, Vector3f look, Quaternionf view) {
		Vector3f viewUp = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		float along = viewUp.dot(look);
		if (Math.abs(along) < 0.985F) {
			up.set(viewUp).fma(-along, look).normalize();
		} else {
			up.fma(-up.dot(look), look).normalize();
		}
	}

	/** The direction the screen faces level in the view frame, from the look and the screen up. */
	private static Vector3f heading(Vector3f look, Quaternionf view) {
		Vector3f viewUp = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		return new Vector3f(look).mul(screenUp.dot(viewUp)).fma(-look.dot(viewUp), screenUp).normalize();
	}

	/** The up of the screen of the local player for the camera, in the face frame. */
	public static Vector3f screenUp(LocalPlayer player, float partialTicks) {
		syncScreenUp(player, viewFrame(player, 1.0F));
		return new Vector3f(screenUpO).lerp(screenUp, partialTicks);
	}

	/** The roll about the look that the camera adds to {@link #screenUp}, in radians. */
	public static float glideRoll(float partialTicks) {
		return Mth.lerp(partialTicks, glideRollO, glideRoll);
	}

	/** Ticks before Steadfast ends in which the view wobbles, and the largest roll of the wobble in degrees. */
	private static final float WOBBLE_TICKS = 100.0F;
	private static final float WOBBLE_DEGREES = 5.0F;

	/**
	 * A roll of the view, in radians, that warns that Steadfast runs out: it grows over the last 5 s. The effect of
	 * worn heavy boots is ambient and lasts 1 s at a time, and it does not wobble.
	 */
	public static float steadfastWobble(LocalPlayer player, float partialTicks) {
		MobEffectInstance effect = player.getEffect(GravityLock.STEADFAST);
		if (effect == null || effect.isAmbient() || effect.isInfiniteDuration()) {
			return 0.0F;
		}
		float left = effect.getDuration() - partialTicks;
		if (left >= WOBBLE_TICKS) {
			return 0.0F;
		}
		float strength = 1.0F - Math.max(left, 0.0F) / WOBBLE_TICKS;
		return strength * WOBBLE_DEGREES * Mth.DEG_TO_RAD * Mth.sin((player.tickCount + partialTicks) * Mth.TWO_PI / 20.0F);
	}

	/** The up of the screen that vanilla shows, for the camera. */
	public static Vector3f vanillaScreenUp(float yRot, float xRot) {
		return faceScreenUp(yRot, xRot);
	}

	private static java.io.PrintWriter lookLog;
	private static int lookTicksLeft;

	/** Writes a line to the look log when {@link ClientConfig#traceLook} is on. */
	public static void traceLine(String line) {
		if (!ClientConfig.traceLook || lookLog == null || lookTicksLeft <= 0) {
			return;
		}
		lookLog.println(line);
	}

	/** Writes one line per tick while the view frame is tilted and for 20 ticks after: for finding where the look and the keys disagree. */
	private static void traceLook(LocalPlayer player) {
		if (!ClientConfig.traceLook) {
			return;
		}
		Quaternionf view = viewFrame(player, 1.0F);
		if (!isIdentity(view) || BarrelRoll.rolling(player) || player.hasEffect(GravityLock.STEADFAST)) {
			lookTicksLeft = 20;
		} else if (lookTicksLeft > 0) {
			lookTicksLeft--;
		} else {
			// The log flushes once a run ends: a flush on every line stalled the frame on a slow disk.
			if (lookLog != null) {
				lookLog.flush();
			}
			return;
		}
		try {
			if (lookLog == null) {
				java.nio.file.Path file = dev.cubism.platform.Platform.INSTANCE.gameDir().resolve("logs").resolve("cubism-look.log");
				lookLog = new java.io.PrintWriter(java.nio.file.Files.newBufferedWriter(file), false);
			}
			SeamLayout layout = SeamLayout.of(player.level());
			int face = layout == null ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
			float[] angles = anglesIn(view, player.getYRot(), player.getXRot());
			Vec3 delta = player.getDeltaMovement();
			lookLog.println(String.format(Locale.ROOT, "t=%d face=%d pos=%.2f %.2f %.2f yaw=%.1f pitch=%.1f roll=%.1f airYaw=%.1f airPitch=%.1f moveYaw=%.1f tilt=%.1f vel=%.3f %.3f %.3f move=%s ground=%b viewY=%.2f lag=%.2f %.2f %.2f groundY=%.2f lock=%s fly=%b glide=%b sneak=%b",
				player.tickCount, face, player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(), BarrelRoll.roll(player), angles[0], angles[1], moveYaw(player),
				Math.toDegrees(view.angle()), delta.x, delta.y, delta.z, player.input.getMoveVector(), player.onGround(), player.getY() + viewOffset.y, viewOffset.x, viewOffset.y, viewOffset.z, groundY,
				player.hasEffect(GravityLock.STEADFAST) ? player.getEffect(GravityLock.STEADFAST).getAmplifier() : "none",
				player.getAbilities().flying, player.isFallFlying(), player.isShiftKeyDown()));
		} catch (java.io.IOException e) {
			lookLog = null;
		}
	}

	/** Logs the position, velocity and view of the player for 10 ticks before and 30 after each crossing. */
	private static void traceTick(LocalPlayer player) {
		if (!LoadTrace.active()) {
			return;
		}
		Quaternionf view = viewFrame(player, 1.0F);
		Vec3 delta = player.getDeltaMovement();
		String line = String.format(Locale.ROOT, "  tick pos=%.3f %.3f %.3f vel=%.3f %.3f %.3f yaw=%.1f pitch=%.1f ground=%b tilt=%.1f",
			player.getX(), player.getY(), player.getZ(), delta.x, delta.y, delta.z, player.getYRot(), player.getXRot(),
			player.onGround(), Math.toDegrees(view.angle()));
		// The server crosses a vehicle that the player does not steer, so no client crossing starts the tick lines.
		Entity vehicle = player.getVehicle();

		if (vehicle != null) {
			double dx = vehicle.lerpTargetX() - vehicle.getX();
			double dy = vehicle.lerpTargetY() - vehicle.getY();
			double dz = vehicle.lerpTargetZ() - vehicle.getZ();

			boolean isInterpolating =
					dx * dx + dy * dy + dz * dz > 1.0E-5;

			LoadTrace.event(line + String.format(Locale.ROOT, " vehicle=%d %.3f %.3f %.3f rot=%.1f %.1f interpolating=%b",
				vehicle.getId(), vehicle.getX(), vehicle.getY(), vehicle.getZ(), vehicle.getYRot(), vehicle.getXRot(), isInterpolating));
			return;
		}
		if (traceTicksLeft > 0) {
			traceTicksLeft--;
			LoadTrace.event(line);
			return;
		}
		RECENT_TICKS.addLast(line);
		if (RECENT_TICKS.size() > 10) {
			RECENT_TICKS.removeFirst();
		}
	}

	/** The rotation from the air frame into the face frame of the region the entity is in. Identity for other entities. */
	public static Quaternionf frame(Entity entity, float partialTicks) {
		SeamLayout layout = SeamLayout.of(entity.level());
		float t = Mth.lerp(partialTicks, weightO, weight);
		if (layout == null || !(entity instanceof LocalPlayer) || t <= 0.0F) {
			return new Quaternionf();
		}
		Vec3 center = entity.getPosition(partialTicks).add(0.0, entity.getBbHeight() / 2.0, 0.0);
		return withLock(layout, entity, partialTicks, () -> frameAt(layout, center, t, radiusAt(layout, center, layout.gravity.turnRadius(), partialTicks), true, free));
	}

	/**
	 * The turn radius at a body center: the given one, and for creative and spectator flight a radius that grows with
	 * the height over the ground (see {@code CubeGravity.flightRadius}), eased in and out with the flight.
	 */
	private static double radiusAt(SeamLayout layout, Vec3 center, double base, float partialTicks) {
		float wide = Mth.lerp(partialTicks, wideWeightO, wideWeight);
		return wide <= 0.0F ? base : Mth.lerp(wide, base, flightRadiusAt(layout, center, base));
	}

	private static double flightRadiusAt(SeamLayout layout, Vec3 center, double base) {
		int region = SeamInteraction.regionFace(layout, center.x, center.z);
		if (region < 0) {
			return base;
		}
		Vec3 c = layout.cubeOffset(region, center.x, center.y, center.z);
		double level = Math.max(Math.abs(c.x), Math.max(Math.abs(c.y), Math.abs(c.z)));
		return layout.gravity.flightRadius(level);
	}

	/**
	 * The frame of a lock for the local player, eased with the lock: a lock that begins or ends in the air would turn
	 * the view in one tick from the frame of its face to the frame of the pull. Other entities have the frame of the lock at once.
	 */
	private static Quaternionf withLock(SeamLayout layout, Entity entity, float partialTicks, java.util.function.Supplier<Quaternionf> free) {
		boolean locked = GravityLock.locked(entity);
		float t = entity instanceof LocalPlayer ? Mth.lerp(partialTicks, lockWeightO, lockWeight) : locked ? 1.0F : 0.0F;
		if (t <= 0.0F || !locked && !hasLastLocked) {
			return free.get();
		}
		Quaternionf held = locked ? lockedFrame(layout, entity) : new Quaternionf(lastLocked);
		return t >= 1.0F ? held : free.get().slerp(held, t * t * (3.0F - 2.0F * t));
	}

	/** The air frame at a body center for a radius of the turn over an edge, eased in by a weight. */
	private static Quaternionf frameAt(SeamLayout layout, Vec3 center, float t, double radius, boolean local, boolean useFree) {
		if (t <= 0.0F) {
			return new Quaternionf();
		}
		Vec3 gravity = layout.gravity.pullAt(center.x, center.y, center.z, radius);
		Quaternionf full = new Quaternionf();
		if (gravity != null) {
			Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z);
			full = local && hasSpaceFrame && SeamInteraction.regionFace(layout, center.x, center.z) == SeamLayout.SPACE
				? new Quaternionf().rotationTo(spaceFrame.transform(new Vector3f(0.0F, 1.0F, 0.0F)), up).mul(spaceFrame)
				: new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), up);
		}
		if (useFree) {
			full.set(freeFrame);
		}
		return new Quaternionf().slerp(full, t * t * (3.0F - 2.0F * t));
	}

	/**
	 * Carries {@link #spaceFrame} to the up at the player. It starts upright in the storage frame, or turned half a turn
	 * when the up points down there, so the first turn is never more than a quarter turn.
	 */
	private static void tickSpaceFrame(LocalPlayer player) {
		SeamLayout layout = SeamLayout.of(player.level());
		Vec3 center = player.position().add(0.0, player.getBbHeight() / 2.0, 0.0);
		Vec3 gravity = layout == null || SeamInteraction.regionFace(layout, center.x, center.z) != SeamLayout.SPACE ? null
			: layout.gravity.pullAt(center.x, center.y, center.z, layout.gravity.turnRadius());
		if (gravity == null || gravity.lengthSqr() < 1.0E-12) {
			hasSpaceFrame = false;
			return;
		}
		Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z).normalize();
		if (!hasSpaceFrame) {
			spaceFrame.identity();
			if (up.y < 0.0F) {
				spaceFrame.rotationX((float) Math.PI);
			}
			hasSpaceFrame = true;
		}
		spaceFrame.premul(new Quaternionf().rotationTo(spaceFrame.transform(new Vector3f(0.0F, 1.0F, 0.0F)), up)).normalize();
	}

	/**
	 * Starts, keeps or ends {@link #freeFrame}. It holds in creative or spectator flight in the space region, and for
	 * every player past the exosphere, where the pull fades out. It starts from the view frame of the last tick,
	 * which leaves the screen as it was: past the pull, the view frame of this tick is the storage frame. When it ends,
	 * the view frame of the pull holds at once and the camera eases to it, as at a crossing (see {@link #freeEnded}).
	 */
	private static void tickFreeFrame(LocalPlayer player, boolean flying, boolean held) {
		SeamLayout layout = SeamLayout.of(player.level());
		int region = layout == null || !layout.hasSpace() ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
		if (freeRegion >= 0 && region >= 0 && region != freeRegion) {
			Quaternionf motion = SeamRenderer.motionRotation(layout.motion(freeRegion, region));
			freeFrame.premul(motion);
			lastView.premul(motion);
		}
		freeRegion = region;
		boolean holds = false;
		if (region >= 0 && !held && !player.isFallFlying() && !player.isPassenger() && !BarrelRoll.rolling(player)) {
			Vec3 p = layout.cubeOffset(region, player.getX(), player.getY(), player.getZ());
			// A gap on the way back keeps the frame from starting and ending each tick at the exosphere. The space
			// region has its own gap between the limits to leave and to come back.
			double gap = free ? FREE_RETURN_GAP : 0.0;
			holds = region == SeamLayout.SPACE && (flying || p.length() > layout.gravity.exosphereRadius() - gap);
		}
		if (!holds) {
			if (free) {
				free = false;
				freeEnded = true;
			}
			lastView.set(viewFrame(player, 1.0F));
			return;
		}
		if (!free) {
			freeFrame.set(lastView);
			free = true;
		}
	}

	/** True once after the free frame ended, for the camera to ease from the view it showed. */
	public static boolean takeFreeEnded() {
		boolean ended = freeEnded;
		freeEnded = false;
		return ended;
	}

	public static boolean isIdentity(Quaternionf q) {
		return Math.abs(q.x) < 1.0E-6F && Math.abs(q.y) < 1.0E-6F && Math.abs(q.z) < 1.0E-6F;
	}

	/** The look of yaw and pitch, in degrees, as a unit direction. */
	public static Vector3f look(float yRot, float xRot) {
		Vec3 look = Vec3.directionFromRotation(xRot, yRot);
		return new Vector3f((float) look.x, (float) look.y, (float) look.z);
	}

	/**
	 * Yaw of a unit direction, in degrees, near a yaw it continues from. A look straight down or up keeps the yaw it
	 * continues from: vanilla stops the pitch at exactly 90 degrees, where the look of a yaw has a level part of about
	 * 1E-4 that can point back, and the yaw read from it turned the screen half a turn.
	 */
	private static float yaw(Vector3f look, float near) {
		if (look.x * look.x + look.z * look.z < 1.0E-6F) {
			return near;
		}
		return near + Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-look.x, look.z)) - near);
	}

	private static float pitch(Vector3f look) {
		return (float) Math.toDegrees(Math.asin(Mth.clamp(-look.y, -1.0F, 1.0F)));
	}

	/**
	 * A living mount turns into the view frame of its rider about its own feet, as a player on the ground does, and the
	 * saddle moves with it. Vanilla draws the rider at the saddle of the upright mount. A minecart does not turn into
	 * the frame: vanilla tilts it with its rail about a point 0.375 above it, and a rider that turned about its own feet,
	 * 0.79 below that point, floated half a block off the seat on the curve of an edge. The rider turns about that point
	 * instead. Null when nothing turns.
	 */
	public static @Nullable Vec3 seatShift(LocalPlayer player, float partialTicks) {
		Entity vehicle = player.getVehicle();
		if (!(vehicle instanceof LivingEntity || vehicle instanceof AbstractMinecart)) {
			return null;
		}
		Quaternionf frame = viewFrame(player, partialTicks);
		if (isIdentity(frame)) {
			return null;
		}
		Vec3 pivot = vehicle.getPosition(partialTicks).add(0.0, vehicle instanceof AbstractMinecart ? 0.375 : 0.0, 0.0);
		Vec3 seat = player.getPosition(partialTicks).subtract(pivot);
		Vector3f turned = frame.transform(new Vector3f((float) seat.x, (float) seat.y, (float) seat.z));
		return new Vec3(turned.x - seat.x, turned.y - seat.y, turned.z - seat.z);
	}

	/** Yaw and pitch in a frame for a look of yaw and pitch in the face frame. */
	public static float[] anglesIn(Quaternionf frame, float yRot, float xRot) {
		Vector3f local = new Quaternionf(frame).conjugate().transform(look(yRot, xRot));
		return new float[] {yaw(local, yRot), pitch(local)};
	}

	/**
	 * The frame of the view: the air frame at the entity, at full weight, also on the ground. Over a rounded edge the
	 * ground is a slope of the face frame, up to 45 degrees on a seam, and this frame turns the view with the surface so
	 * that the ground looks level. It is the identity above the flat part of a face. Unlike {@link #frame} it does not
	 * ease with the flight. The eye stands along its up, on the ground too: the eye of vanilla stands along the up of
	 * the face, and at a crossing it swung about 1 block to the up of the next face.
	 */
	public static Quaternionf viewFrame(Entity entity, float partialTicks) {
		SeamLayout layout = SeamLayout.of(entity.level());
		// Under Steadfast the pull stays straight down in the face frame, so the view does too.
		if (layout == null || entity instanceof LocalPlayer && BarrelRoll.rolling(entity)) {
			return new Quaternionf();
		}
		return withLock(layout, entity, partialTicks, () -> freeViewFrame(layout, entity, partialTicks));
	}

	private static Quaternionf freeViewFrame(SeamLayout layout, Entity entity, float partialTicks) {
		Vec3 center = entity.getPosition(partialTicks).add(0.0, entity.getBbHeight() / 2.0, 0.0);
		double base = layout.gravity.turnRadius();
		if (!(entity instanceof LocalPlayer)) {
			return frameAt(layout, center, 1.0F, base, false, false);
		}
		// With the tilt off the view on the ground turns only over the last blocks before the diagonal, so it does not
		// snap at the crossing.
		boolean tilt = ClientConfig.edgeCameraTilt();
		Quaternionf ground = frameAt(layout, center.add(viewOffsetO.lerp(viewOffset, partialTicks)), 1.0F, tilt ? base : TILT_OFF_RADIUS, true, free);
		float wide = Mth.lerp(partialTicks, wideWeightO, wideWeight);
		float blend = tilt ? wide : flightWeight(partialTicks);
		if (blend <= 0.0F) {
			return ground;
		}
		// The frames blend, not the radius and the point: those two moved the tilt at different rates, and a take-off
		// whose tilt began and ended the same still swung between.
		Quaternionf air = frameAt(layout, center, 1.0F, wide > 0.0F ? flightRadiusAt(layout, center, base) : base, true, free);
		return ground.slerp(air, blend * blend * (3.0F - 2.0F * blend));
	}

	/**
	 * The frame of a Steadfast lock: the face frame, which is the storage frame on a face. In space, whose storage is in
	 * the frame of the UP face, it is the frame of the face of the lock.
	 */
	private static Quaternionf lockedFrame(SeamLayout layout, Entity entity) {
		if (SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()) != SeamLayout.SPACE) {
			return new Quaternionf();
		}
		Vec3 down = layout.faceDown(GravityLock.lockFace(layout, entity));
		return new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) -down.x, (float) -down.y, (float) -down.z);
	}

	/** How far the body is in flight, from 0 on the ground to 1 in flight. */
	public static float flightWeight(float partialTicks) {
		return Mth.lerp(partialTicks, weightO, weight);
	}

	/**
	 * Turns the look by mouse movement about the up of the frame the camera stands in: the air frame in flight, the
	 * view frame near an edge. Vanilla turns about the up of the face, which the camera does not show there, so a move to the
	 * right turned the view sideways, and at a pitch of 90 it did nothing. Returns false when the camera stands in the
	 * face frame and vanilla can turn the look.
	 */
	public static boolean turn(LocalPlayer player, double xo, double yo) {
		Quaternionf frame = viewFrame(player, 1.0F);
		// Past the exosphere the frame can be the storage frame, where vanilla would clamp the pitch.
		if (isIdentity(frame) && !free) {
			return false;
		}
		// The mouse handler turns the player every frame, also by nothing. The look through the frame and back changes
		// by a rounding error each time, which adds up to a slow drift.
		if (xo == 0.0 && yo == 0.0) {
			return true;
		}
		float yawChange = (float) xo * 0.15F;
		float pitchChange = (float) yo * 0.15F;
		syncScreenUp(player, frame);
		Vector3f look = look(player.getYRot(), player.getXRot());
		Vector3f up = frame.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		// The pitch from the look and the screen up, which goes past 90 where the look went over straight down.
		float pitch = (float) Math.toDegrees(Math.atan2(-look.dot(up), screenUp.dot(up)));
		float change = Mth.clamp(pitch + pitchChange, -MAX_PITCH, MAX_PITCH) - pitch;
		// Past the exosphere the pitch past the limit turns the frame over with the look, about the screen right.
		float over = free ? pitch + pitchChange - Mth.clamp(pitch + pitchChange, -MAX_PITCH, MAX_PITCH) : 0.0F;
		change += over;
		// Down about the right of the screen, then right about the up of the frame. Both keep the screen upright. The
		// last look turns the same way, as vanilla adds the change to both.
		Vector3f right = new Vector3f(screenUp).cross(look).normalize();
		Quaternionf turn = new Quaternionf().rotationAxis(-yawChange * Mth.DEG_TO_RAD, up)
			.mul(new Quaternionf().rotationAxis(change * Mth.DEG_TO_RAD, right));
		Vector3f turned = turn.transform(new Vector3f(look));
		Vector3f oldLook = turn.transform(look(player.yRotO, player.xRotO));
		turn.transform(screenUp);
		turn.transform(screenUpO);
		if (over != 0.0F) {
			freeFrame.premul(new Quaternionf().rotationAxis(over * Mth.DEG_TO_RAD, right));
		}
		float newYRot = yaw(turned, player.getYRot());
		float newXRot = pitch(turned);
		// The hand sways by the turn the screen shows, as in vanilla, and not by the larger turn of the yaw near straight down.
		swayHand(player, newYRot - player.getYRot() - yawChange, newXRot - player.getXRot() - change);
		player.setYRot(newYRot);
		player.setXRot(newXRot);
		player.yRotO = yaw(oldLook, newYRot);
		player.xRotO = pitch(oldLook);
		syncedLook.set(look(player.getYRot(), player.getXRot()));
		return true;
	}

	/**
	 * The yaw that the movement keys walk along: the forward of the screen, level in the view frame. Near an edge the
	 * view frame tilts the camera, so a look that the screen shows 45 degrees down can be straight down in the face.
	 * There the yaw of the face turned far with a small mouse move and flipped past the vertical, and W walked away
	 * from where the screen looked.
	 */
	public static float moveYaw(LocalPlayer player) {
		Quaternionf frame = viewFrame(player, 1.0F);
		if (inFrame || isIdentity(frame)) {
			return player.getYRot();
		}
		syncScreenUp(player, frame);
		return yaw(heading(look(player.getYRot(), player.getXRot()), frame), player.getYRot());
	}

	/**
	 * The view frame for the movement keys of a player that floats in the space region, or null elsewhere. Space is
	 * stored in the frame of the UP face, so vanilla moved the player level in that frame, which the view shows tilted
	 * or upside down on the other sides of the cube. Flight already moves in the air frame.
	 */
	public static @Nullable Quaternionf spaceMoveFrame(LocalPlayer player) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (inFrame || layout == null || SeamInteraction.regionFace(layout, player.getX(), player.getZ()) != SeamLayout.SPACE) {
			return null;
		}
		Quaternionf frame = viewFrame(player, 1.0F);
		return isIdentity(frame) ? null : frame;
	}

	/** The yaw in a view frame of the heading of the screen, for {@link #spaceMoveFrame}. */
	public static float yawInFrame(LocalPlayer player, Quaternionf frame) {
		syncScreenUp(player, frame);
		Vector3f heading = new Quaternionf(frame).conjugate().transform(heading(look(player.getYRot(), player.getXRot()), frame));
		return yaw(heading, player.getYRot());
	}

	/** A vector in a frame, turned into the face frame. */
	public static Vec3 fromFrame(Quaternionf frame, Vec3 v) {
		return turn(frame, v);
	}

	/**
	 * Starts vanilla flight physics in the air frame: the velocity and look turn into the frame. Returns false when the
	 * player does not fly or the frame is the face frame, and nothing changes. After a landing the camera eases back to
	 * the face frame, but walking is in the face frame at once.
	 */
	public static boolean enterFrame(LocalPlayer player) {
		Quaternionf frame = frame(player, 1.0F);
		if (!SeamCrossing.flies(player) || isIdentity(frame)) {
			return false;
		}
		physicsFrame.set(frame);
		worldYRot = player.getYRot();
		worldXRot = player.getXRot();
		syncScreenUp(player, viewFrame(player, 1.0F));
		// The yaw comes from the heading of the screen, which a look close to straight down of the frame still has.
		Quaternionf toAir = new Quaternionf(frame).conjugate();
		Vector3f look = look(worldYRot, worldXRot);
		Vector3f heading = toAir.transform(heading(look, frame));
		player.setDeltaMovement(turn(toAir, player.getDeltaMovement()));
		player.setYRot(yaw(heading, worldYRot));
		player.setXRot(pitch(toAir.transform(look)));
		inFrame = true;
		return true;
	}

	/** Ends flight physics in the air frame: the velocity turns back, and the look is the one from before. */
	public static void leaveFrame(LocalPlayer player) {
		inFrame = false;
		player.setDeltaMovement(turn(physicsFrame, player.getDeltaMovement()));
		player.setYRot(worldYRot);
		player.setXRot(worldXRot);
	}

	public static boolean inFrame() {
		return inFrame;
	}

	/**
	 * Runs a move of vanilla, which collides with blocks in the face frame, from inside the air frame: the move and the
	 * velocity turn into the face frame for it and back after.
	 */
	public static void moveInFaceFrame(LocalPlayer player, Vec3 delta, Consumer<Vec3> move) {
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		leaveFrame(player);
		try {
			move.accept(turn(physicsFrame, delta));
		} finally {
			player.setDeltaMovement(turn(new Quaternionf(physicsFrame).conjugate(), player.getDeltaMovement()));
			player.setYRot(yRot);
			player.setXRot(xRot);
			inFrame = true;
		}
	}

	/** A change of velocity along the up of the face, turned to the up of the air frame. */
	public static Vec3 upInFrame(LocalPlayer player, Vec3 change) {
		return turn(frame(player, 1.0F), change);
	}

	/**
	 * The eye as the camera shows it: the eye stands along the up of the air frame, about the center of the body. The
	 * eye of vanilla stands along the up of the face.
	 */
	public static Vec3 eyePosition(Entity entity, float partialTicks, Vec3 vanillaEye) {
		Quaternionf frame = viewFrame(entity, partialTicks);
		if (isIdentity(frame)) {
			return vanillaEye;
		}
		float halfHeight = entity.getBbHeight() / 2.0F;
		Vector3f eye = frame.transform(new Vector3f(0.0F, entity.getEyeHeight() - halfHeight, 0.0F));
		return SeamCrossing.clearEye(entity, vanillaEye, entity.getPosition(partialTicks).add(eye.x, halfHeight + eye.y, eye.z));
	}

	/** A direction in the face frame, turned into the air frame. */
	public static Vec3 inAirFrame(LocalPlayer player, Vec3 v) {
		return turn(frame(player, 1.0F).conjugate(), v);
	}

	private static Vec3 turn(Quaternionf q, Vec3 v) {
		Vector3f turned = q.transform(new Vector3f((float) v.x, (float) v.y, (float) v.z));
		return new Vec3(turned.x, turned.y, turned.z);
	}

	/**
	 * Moves the player into the region of the next face when it flew or walked past the diagonal, the same way the server
	 * moves other entities. The server follows with the first movement in the new region, so a walker does not wait a
	 * tick for the server to move it. The last tick moves along, so the frame between the two ticks stays in place.
	 */
	private static void cross(LocalPlayer player, boolean flies) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (layout == null) {
			return;
		}
		// A ridden vehicle carries the player over, as the player alone would cross.
		Entity body = player.isPassenger() ? player.getRootVehicle() : player;
		Vec3 center = body.getBoundingBox().getCenter();
		int region = SeamInteraction.regionFace(layout, center.x, center.z);
		int forced = GravityLock.forcedFace(player);
		int toFace = layout.spaceHandoff(region, center.x, center.y, center.z, GravityLock.lockFace(layout, player), 0.0);
		if (toFace < 0) {
			if (region == SeamLayout.SPACE) {
				return;
			}
			toFace = forced >= 0 ? (forced == region ? -1 : forced)
				: GravityLock.locked(player) ? -1 : layout.crossingFace(center.x, center.y, center.z, SeamCrossing.MARGIN);
			if (toFace < 0) {
				return;
			}
			toFace = layout.crossingTarget(region, toFace, center.x, center.y, center.z);
		}
		// A walker crosses by the rule of the server: far enough past the diagonal, or with ground under it in the new frame.
		if (forced < 0 && !flies && toFace != SeamLayout.SPACE && region != SeamLayout.SPACE
			&& layout.crossingFace(center.x, center.y, center.z, SeamCrossing.FORCED_MARGIN) < 0
			&& !SeamCrossing.landsOn(player.level(), body, SeamCrossing.turned(layout, body, toFace).position())) {
			return;
		}
		if (toFace == SeamLayout.SPACE) {
			((GravityEntityAccess) player).cubism$setSpaceFace(region);
			((GravityEntityAccess) body).cubism$setSpaceFace(region);
		}
		int[] m = layout.motion(region, toFace);
		SeamCrossing.Turned turned = SeamCrossing.turned(layout, player, toFace);
		if (body != player) {
			float yawChange = turnBody(body, m, SeamCrossing.turned(layout, body, toFace));
			if (body instanceof LivingEntity living) {
				living.yBodyRot += yawChange;
				living.yBodyRotO += yawChange;
				living.yHeadRot += yawChange;
				living.yHeadRotO += yawChange;
			}
		}
		turnPlayer(player, m, turned);
	}

	/**
	 * Turns the player into the region of the next face when the server moved the vehicle it rides and does not steer
	 * there. The vehicle then places it as its rider, after this.
	 */
	public static void carriedAcross(LocalPlayer player, int from, int to, double vehiclePivotY) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (layout != null) {
			int[] m = layout.motion(from, to);
			SeamCrossing.Turned turned = SeamCrossing.turned(layout, player, to);
			// The rider stands upright about the pivot of its vehicle, as the vehicle does (ClientPacketListenerMixin).
			// About its own center it came out a few tenths of a block off the seat, and the camera swept there.
			Vec3 pivot = new Vec3(0.0, vehiclePivotY - player.getY(), 0.0);
			turned = new SeamCrossing.Turned(SeamInteraction.move(m, player.position().add(pivot)).subtract(pivot), turned.velocity(), turned.yRot(), turned.xRot());
			turnPlayer(player, m, turned);
		}
	}

	private static void turnPlayer(LocalPlayer player, int[] m, SeamCrossing.Turned turned) {
		Vector3f oldLook = turnLook(m, look(player.yRotO, player.xRotO));
		turnBody(player, m, turned);
		// The chunk cache sorts chunks into the vanilla and the seam store by this center. The server moves it only when
		// it follows the crossing, and until then the chunks of the new region would be seam chunks.
		((ClientLevel) player.level()).getChunkSource().updateViewCenter(SectionPos.blockToSectionCoord(player.getX()), SectionPos.blockToSectionCoord(player.getZ()));
		// The hand sways behind the look. It keeps the same lag behind the turned look, or it swings at the crossing.
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		player.yBob = turned.yRot() - Mth.wrapDegrees(yRot - player.yBob);
		player.yBobO = turned.yRot() - Mth.wrapDegrees(yRot - player.yBobO);
		player.xBob = turned.xRot() - (xRot - player.xBob);
		player.xBobO = turned.xRot() - (xRot - player.xBobO);
		// The body and head keep their yaw relative to the look, or the model spins to catch up.
		float yawChange = turned.yRot() - yRot;
		player.yBodyRot += yawChange;
		player.yBodyRotO += yawChange;
		player.yHeadRot += yawChange;
		player.yHeadRotO += yawChange;
		player.setYRot(turned.yRot());
		player.setXRot(turned.xRot());
		player.yRotO = yaw(oldLook, turned.yRot());
		player.xRotO = pitch(oldLook);
		screenUp.set(turnLook(m, screenUp));
		// A rider crosses when the packet of its vehicle comes, between two ticks, and the frames until the next tick
		// blend from the last screen up. Unturned, it rolled the view about 30 degrees, and the seam correction held that
		// roll and the light of entities and the held item that turns with it, then eased it out.
		screenUpO.set(turnLook(m, screenUpO));
		syncedLook.set(look(player.getYRot(), player.getXRot()));
		((TurnableAvatarState) player.avatarState()).cubism$turn(m, player.getBbHeight() / 2.0);
		if (LoadTrace.active()) {
			RECENT_TICKS.forEach(LoadTrace::event);
			RECENT_TICKS.clear();
			traceTicksLeft = 30;
		}
	}

	/** The camera rotation that vanilla, with the roll of the Do a Barrel Roll mod, shows for a look in the face frame. */
	public static Quaternionf rolledView(float yRot, float xRot, float roll) {
		return new Quaternionf().rotationYXZ((float) Math.PI - yRot * Mth.DEG_TO_RAD, -xRot * Mth.DEG_TO_RAD, -roll * Mth.DEG_TO_RAD);
	}

	/** Where the sky and the light read the local time: the body center, which a crossing carries over exactly. */
	public static Vec3 timeFocus(Entity body, float partialTicks) {
		return body.getPosition(partialTicks).add(0.0, body.getBbHeight() / 2.0, 0.0);
	}

	/**
	 * Puts a body where the crossing turns it, with its velocity and yaw. The last positions turn along, so the frame
	 * between the two ticks stays in place. The crossing can move the body off a block (see SeamCrossing.turned); the
	 * last positions move with it, or the camera passes through that block on the way during the first tick. Returns
	 * how far the yaw of a body other than the player turned, in degrees.
	 */
	private static float turnBody(Entity body, int[] m, SeamCrossing.Turned turned) {
		double halfHeight = body.getBbHeight() / 2.0;
		Vec3 old = SeamInteraction.move(m, new Vec3(body.xo, body.yo + halfHeight, body.zo));
		Vec3 walked = SeamInteraction.move(m, new Vec3(body.xOld, body.yOld + halfHeight, body.zOld));
		Vec3 here = SeamInteraction.move(m, new Vec3(body.getX(), body.getY() + halfHeight, body.getZ()));
		body.setPos(turned.position());
		body.setDeltaMovement(turned.velocity());
		Vec3 nudge = turned.position().subtract(here.subtract(0.0, halfHeight, 0.0));
		body.xo = old.x + nudge.x;
		body.yo = old.y - halfHeight + nudge.y;
		body.zo = old.z + nudge.z;
		body.xOld = walked.x + nudge.x;
		body.yOld = walked.y - halfHeight + nudge.y;
		body.zOld = walked.z + nudge.z;
		if (body instanceof LocalPlayer) {
			return 0.0F;
		}
		float yawChange = Mth.wrapDegrees(turned.yRot() - body.getYRot());
		body.setYRot(turned.yRot());
		body.yRotO += yawChange;
		return yawChange;
	}

	private static Vector3f turnLook(int[] m, Vector3f v) {
		Vec3 turned = SeamInteraction.rotate(m, new Vec3(v.x, v.y, v.z));
		return new Vector3f((float) turned.x, (float) turned.y, (float) turned.z);
	}
}
