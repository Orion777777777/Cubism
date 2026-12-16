package dev.cubism.mixin.block;

import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.GameEventDispatcher;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A game event reaches the listeners in the sections around its stored position, and a sculk sensor on the next face
 * is stored in another region. Near a seam, the event is posted again in each neighbor face region, where it shows
 * across the seam. A listener far from the seam there gets nothing, as its region holds only cleared air near it.
 */
@Mixin(ServerLevel.class)
public abstract class GameEventMixin {
	@Shadow @Final private GameEventDispatcher gameEventDispatcher;

	@Inject(method = "gameEvent(Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V", at = @At("TAIL"))
	private void cubism$acrossSeams(Holder<GameEvent> gameEvent, Vec3 position, GameEvent.Context context, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of((ServerLevel) (Object) this);
		int face = layout == null ? -1 : layout.regionAt(Mth.floor(position.x), Mth.floor(position.z));
		if (face < 0 || face == SeamLayout.SPACE) {
			return;
		}
		int reach = gameEvent.value().notificationRadius() + 1;
		if (layout.pastWedge(face, position.x, position.y, position.z) < -reach) {
			return;
		}
		for (int other = 0; other < SeamLayout.FACES.length; other++) {
			if (!layout.sharesSeam(face, other)) {
				continue;
			}
			Vec3 shown = SeamInteraction.move(layout.motion(face, other), position);
			if (layout.pastWedge(other, shown.x, shown.y, shown.z) <= reach) {
				this.gameEventDispatcher.post(gameEvent, shown, context);
			}
		}
	}
}
