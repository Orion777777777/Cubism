package dev.cubism.compat.voicechat.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Simple Voice Chat hears a player within range of the speaker. A player on another face is stored hundreds of blocks
 * away, so the range check uses the listener moved into the region of the speaker, as vanilla sounds do.
 */
@Mixin(targets = "de.maxhenkel.voicechat.voice.server.ServerPlayerManager", remap = false)
public abstract class ServerPlayerManagerMixin {
	@ModifyExpressionValue(method = "getPlayersInRangeInternal", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;position()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 cubism$listener(Vec3 listener, @Local(argsOnly = true) ServerLevel level, @Local(argsOnly = true) Vec3 speaker) {
		return cubism$intoRegion(listener, level, speaker);
	}

	@ModifyExpressionValue(method = "getPlayersInRangeDirect", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;position()Lnet/minecraft/world/phys/Vec3;"))
	private static Vec3 cubism$listenerDirect(Vec3 listener, @Local(argsOnly = true) ServerLevel level, @Local(argsOnly = true) Vec3 speaker) {
		return cubism$intoRegion(listener, level, speaker);
	}

	@Unique
	private static Vec3 cubism$intoRegion(Vec3 listener, ServerLevel level, Vec3 speaker) {
		SeamLayout layout = SeamLayout.of(level);
		return layout == null ? listener : SeamInteraction.intoRegionOf(layout, listener, speaker.x, speaker.z);
	}
}
