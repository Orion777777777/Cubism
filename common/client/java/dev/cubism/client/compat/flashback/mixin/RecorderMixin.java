package dev.cubism.client.compat.flashback.mixin;

import com.moulberry.flashback.io.AsyncReplaySaver;
import com.moulberry.flashback.record.Recorder;
import dev.cubism.client.SeamChunkCacheAccess;
import dev.cubism.client.SeamClient;
import dev.cubism.network.CubeNetworking;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A Flashback snapshot rebuilds the join from the state of the client, and the shape of the cube is not part of it.
 * A recording started after the join, and each snapshot after the first, would play back as six wedges in a row. The
 * shape goes right after the login packet, before the chunks, as on a real join: the client chunk cache needs the
 * layout to keep the chunks of the other faces.
 */
@Mixin(Recorder.class)
public abstract class RecorderMixin {
	@Shadow
	@Final
	private AsyncReplaySaver asyncReplaySaver;

	@Shadow
	private StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> gamePacketCodec;

	@Inject(method = "writeSnapshot", at = @At(value = "INVOKE", target = "Lcom/moulberry/flashback/record/Recorder;writeCreateLocalPlayer()V"))
	private void cubism$writeSeam(boolean asActualSnapshot, CallbackInfo ci) {
		CubeNetworking.SeamPayload seam = SeamClient.seam;
		if (seam != null) {
			this.asyncReplaySaver.writeGamePackets(this.gamePacketCodec, List.of(new ClientboundCustomPayloadPacket(seam)));
		}
	}

	/**
	 * The snapshot reads the chunks of the vanilla storage, and the chunks of neighbor faces are kept outside it. A
	 * recording started after they loaded would hold only the face of the player.
	 */
	@Inject(method = "writeChunkDataSnapshot", at = @At("TAIL"))
	private void cubism$writeSeamChunks(AtomicReferenceArray<LevelChunk> chunksList, ClientChunkCache cache, ClientLevel level,
		LocalPlayer player, List<Packet<? super ClientGamePacketListener>> gamePackets, CallbackInfo ci) {
		for (LevelChunk chunk : ((SeamChunkCacheAccess) cache).cubism$seamChunks()) {
			gamePackets.add(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
		}
	}
}
