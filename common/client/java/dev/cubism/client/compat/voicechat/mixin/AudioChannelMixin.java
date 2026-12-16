package dev.cubism.client.compat.voicechat.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.cubism.client.SeamClient;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A voice of another face region plays where that region shows from the camera, as vanilla sounds do in
 * SoundEngineMixin. The stored position is hundreds of blocks away, which made the voice silent or come from the wrong side.
 */
@Mixin(targets = "de.maxhenkel.voicechat.voice.client.AudioChannel", remap = false)
public abstract class AudioChannelMixin {
	@ModifyExpressionValue(method = "writeToSpeaker", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getEyePosition()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 cubism$speaker(Vec3 position) {
		return cubism$heardAt(position);
	}

	@ModifyExpressionValue(method = "writeToSpeaker", at = @At(value = "INVOKE", target = "Lde/maxhenkel/voicechat/voice/common/LocationSoundPacket;getLocation()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 cubism$location(Vec3 position) {
		return cubism$heardAt(position);
	}

	@Unique
	private static Vec3 cubism$heardAt(Vec3 position) {
		int[] m = SeamClient.motionToCamera(position.x, position.z);
		return m == null ? position : SeamInteraction.move(m, position);
	}
}
