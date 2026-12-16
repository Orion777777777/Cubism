package dev.cubism.compat.server_replay.mixin;

import dev.cubism.seam.SeamTrackingView;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The first snapshot of a recording sends the square of chunks around the player, and the chunks of neighbor faces lie
 * outside it in storage. The replay showed only the face of the player until a change of dimension sent them again.
 */
@Mixin(targets = "net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder", remap = false)
public abstract class ReplayPlayerRecorderMixin {
	@Shadow
	public abstract ServerPlayer getPlayerOrThrow();

	@Inject(method = "forEachChunk", at = @At("HEAD"), cancellable = true)
	private void cubism$seamChunks(Consumer<ChunkPos> consumer, CallbackInfo ci) {
		if (this.getPlayerOrThrow().getChunkTrackingView() instanceof SeamTrackingView view) {
			view.forEach(consumer);
			ci.cancel();
		}
	}
}
