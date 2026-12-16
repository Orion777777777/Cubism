package dev.cubism.client.compat.flashback.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.moulberry.flashback.playback.ReplayServer;
import dev.cubism.client.compat.flashback.ReplayCube;
import dev.cubism.network.CubeNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The replay server reads the shape of the cube from the recording, and passes the payload on to the viewer as it is. */
@Mixin(ReplayServer.class)
public abstract class ReplayServerMixin {
	@ModifyExpressionValue(
		method = "handleGamePacket",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;payload()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;")
	)
	private CustomPacketPayload cubism$readSeam(CustomPacketPayload payload) {
		if (payload instanceof CubeNetworking.SeamPayload seam) {
			ReplayCube.apply((ReplayServer) (Object) this, seam);
		}
		return payload;
	}
}
