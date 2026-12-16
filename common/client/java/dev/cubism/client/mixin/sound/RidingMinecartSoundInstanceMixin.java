package dev.cubism.client.mixin.sound;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.client.CrossingCarts;
import net.minecraft.client.resources.sounds.RidingMinecartSoundInstance;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** The riding sound of a cart keeps on over the gap at an edge, see {@link CrossingCarts#overGap}. */
@Mixin(RidingMinecartSoundInstance.class)
public abstract class RidingMinecartSoundInstanceMixin {
	@Shadow @Final private AbstractMinecart minecart;

	@WrapOperation(method = "shoudlPlaySound", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;isOnRails()Z"))
	private boolean cubism$onRailOverGap(AbstractMinecart cart, Operation<Boolean> original) {
		return original.call(cart) || CrossingCarts.overGap(cart);
	}

	@WrapOperation(method = "getEntitySpeed", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;horizontalDistance()D"))
	private double cubism$speedOverGap(Vec3 movement, Operation<Double> original) {
		return CrossingCarts.overGap(this.minecart) ? movement.length() : original.call(movement);
	}
}
