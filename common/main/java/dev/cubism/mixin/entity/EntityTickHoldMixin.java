package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;

/**
 * An entity near a seam can stand on a block of the next face. When the player joins, its chunk can tick before the
 * chunk across the seam loads, and that block has no collision yet: a chicken fell into the space past the wedge and
 * suffocated in the ground of the next face once it loaded. As vanilla does not tick an entity next to a chunk that
 * is not loaded, the entity waits until it is loaded. Players move on their own and keep ticking. An entity without
 * physics, such as a returning trident, touches no block. Held, it stayed where it was while the client moved it on.
 */
@Mixin(ServerLevel.class)
public abstract class EntityTickHoldMixin {
	@WrapMethod(method = "tickNonPassenger")
	private void cubism$holdNearMissingSeam(Entity entity, Operation<Void> original) {
		SeamLayout layout = entity instanceof Player || entity.noPhysics ? null : SeamLayout.of((ServerLevel) (Object) this);
		if (layout == null || !SeamInteraction.ownerMissing((ServerLevel) (Object) this, layout, entity.getBoundingBox().inflate(1.0))) {
			original.call(entity);
		}
	}
}
