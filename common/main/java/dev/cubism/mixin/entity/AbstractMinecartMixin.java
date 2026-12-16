package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SeamCrossing;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** A cart on its way across an edge moves along the gap there in place of the minecart physics (SeamCrossing.guideAcross). */
@Mixin(AbstractMinecart.class)
public abstract class AbstractMinecartMixin {
	/** Less than this part of a tick left on arrival is not worth a run of the physics, which scales the speed by its inverse. */
	@Unique private static final double MIN_REST = 0.25;

	@WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;tick()V"))
	private void cubism$guideAcross(MinecartBehavior behavior, Operation<Void> original) {
		AbstractMinecart self = (AbstractMinecart) (Object) this;
		double rest = self.level().isClientSide() ? -1.0 : SeamCrossing.guideAcross(self);
		if (rest < 0.0) {
			original.call(behavior);
		} else if (rest >= MIN_REST) {
			// The rest of the tick goes along the rail at the part of the speed that is left, which then comes back.
			self.setDeltaMovement(self.getDeltaMovement().scale(rest));
			original.call(behavior);
			self.setDeltaMovement(self.getDeltaMovement().scale(1.0 / rest));
		}
	}
}
