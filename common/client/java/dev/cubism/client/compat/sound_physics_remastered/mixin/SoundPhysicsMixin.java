package dev.cubism.client.compat.sound_physics_remastered.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.sonicether.soundphysics.SoundPhysics;
import dev.cubism.client.SeamClient;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Sound Physics traces a sound again from the stored position of its instance when the sound moves, and a voice
 * comes from the stored position of the speaker. A sound of another face region is traced where that region shows
 * from the camera, where the sound engine plays it. A position in the region of the camera stays.
 */
@Mixin(value = SoundPhysics.class, remap = false)
public abstract class SoundPhysicsMixin {
	@WrapMethod(method = "processSound(IDDDLnet/minecraft/sounds/SoundSource;Lnet/minecraft/resources/Identifier;F)Lnet/minecraft/world/phys/Vec3;")
	private static Vec3 cubism$traceWhereHeard(
		int source, double x, double y, double z, SoundSource category, Identifier sound, float directGainScale, Operation<Vec3> original
	) {
		int[] m = SeamClient.motionToCamera(x, z);
		if (m != null) {
			Vec3 heard = SeamInteraction.move(m, new Vec3(x, y, z));
			x = heard.x;
			y = heard.y;
			z = heard.z;
		}
		return original.call(source, x, y, z, category, sound, directGainScale);
	}
}
