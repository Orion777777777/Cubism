package dev.cubism.mixin.network;

import dev.cubism.network.CubeNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The client needs the shape of the cube wherever it gets a level, see {@link CubeNetworking#sendSeam}. */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
	@Inject(method = "sendLevelInfo", at = @At("TAIL"))
	private void cubism$sendSeam(ServerPlayer player, ServerLevel level, CallbackInfo ci) {
		CubeNetworking.sendSeam(player, level.getServer());
	}
}
