package dev.cubism.seam;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The eye of the rays of buckets, boats and lily pads. The crosshair starts at the eye of the camera, which the client
 * eases and tilts by its own options, so the server cannot work it out: {@link SeamCrossing#shownEye} lay up to half a
 * block off at an edge, and a bucket filled the block next to the one in the crosshair. The client sends its eye with
 * each item use. The server still makes its own ray, reach and collision checks from it. Based on the item eye of
 * pull request #44 by Shilohr.
 */
public final class ItemAim {
	/** How far, in blocks at scale 1, the sent eye can lie from the vanilla eye. */
	private static final double MAX_OFFSET = 2.0;

	/** The eye of the camera, from the local player. The server does not load client classes. */
	public interface Source {
		Vec3 cubism$itemEye();
	}

	private record Sent(int sequence, Vec3 offset) {
	}

	private static final Map<Player, Sent> SENT = new WeakHashMap<>();
	private static final ThreadLocal<@Nullable Vec3> ACTIVE = new ThreadLocal<>();

	private ItemAim() {
	}

	public static Vec3 eye(Player player, Vec3 vanillaEye) {
		Vec3 active = ACTIVE.get();
		if (active != null) {
			return active;
		}
		return player instanceof Source source ? source.cubism$itemEye() : SeamCrossing.shownEye(player, vanillaEye);
	}

	/** The eye of the camera for the item use {@code sequence}, as an offset from the feet. */
	public static void receive(Player player, int sequence, Vec3 offset) {
		SENT.put(player, new Sent(sequence, offset));
	}

	/** Does the item use {@code sequence} from the eye that the client sent for it, if it sent one that is near the body. */
	public static <T> T use(Player player, int sequence, Supplier<T> action) {
		Sent sent = SENT.remove(player);
		Vec3 vanillaEye = player.getEyePosition();
		if (sent == null || sent.sequence() != sequence
			|| !Double.isFinite(sent.offset().lengthSqr()) || sent.offset().distanceTo(vanillaEye.subtract(player.position())) > MAX_OFFSET * player.getScale()) {
			return action.get();
		}
		ACTIVE.set(SeamCrossing.clearEye(player, vanillaEye, player.position().add(sent.offset())));
		try {
			return action.get();
		} finally {
			ACTIVE.remove();
		}
	}
}
