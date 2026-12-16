package dev.cubism.client.mixin.render;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.cubism.client.CubeFlight;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Near an edge the model of the local player stands in its view frame (see {@code AvatarRendererMixin}), and the mount
 * under it stood upright in the face frame, so the rider leaned off a level horse. The mount turns into the same frame
 * about its feet, and {@link CubeFlight#seatShift} moves the rider and the camera with the saddle.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin {
	/** The view frame of each render state that shows the mount of the local player near an edge. Render thread only. */
	@Unique
	private static final Map<LivingEntityRenderState, Quaternionf> MOUNT = new WeakHashMap<>();

	@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V", at = @At("TAIL"))
	private void cubism$mountInViewFrame(LivingEntity entity, LivingEntityRenderState state, float partialTicks, CallbackInfo ci) {
		LocalPlayer player = Minecraft.getInstance().player;
		Quaternionf frame = player != null && player.getVehicle() == entity ? CubeFlight.viewFrame(player, partialTicks) : null;
		if (frame == null || CubeFlight.isIdentity(frame)) {
			MOUNT.remove(state);
			return;
		}
		MOUNT.put(state, frame);
		// The yaw of the body is taken in the frame, so that the mount faces the way its rider faces.
		state.bodyRot = CubeFlight.anglesIn(frame, state.bodyRot, 0.0F)[0];
	}

	@Inject(method = "setupRotations", at = @At("HEAD"))
	private void cubism$turnMount(LivingEntityRenderState state, PoseStack poseStack, float bodyRot, float entityScale, CallbackInfo ci) {
		Quaternionf frame = MOUNT.get(state);
		if (frame != null) {
			poseStack.rotateAround(frame, 0.0F, 0.0F, 0.0F);
		}
	}
}
