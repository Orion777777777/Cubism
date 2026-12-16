package dev.cubism.client.mixin.render;

import dev.cubism.client.SeamClient;
import dev.cubism.client.SeamParticle;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Queue;

/**
 * A particle of another face region, such as from a block broken across a seam, starts where that region shows from
 * the camera. Particles that follow an entity, such as an item that a player picks up, still take the stored position
 * of the entity. The particles are kept in the frame of the camera region, so when the camera moves to another region,
 * all of them move with it. Otherwise smoke that lives for a long time, as from a campfire, stays in the frame of the old
 * region and shows in the sky.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
	@Shadow @Final private Map<ParticleRenderType, ParticleGroup<?>> particles;
	@Shadow @Final private Queue<Particle> particlesToAdd;

	@Unique private int cubism$cameraFace = -1;

	@Inject(method = "tick", at = @At("HEAD"))
	private void cubism$followCameraRegion(CallbackInfo ci) {
		SeamLayout layout = SeamClient.layout;
		Vec3 camera = Minecraft.getInstance().gameRenderer.mainCamera().position();
		int face = layout == null || !layout.inRegion(Mth.floor(camera.x), Mth.floor(camera.z)) ? -1 : layout.faceIndexAt(Mth.floor(camera.x));
		int old = this.cubism$cameraFace;
		this.cubism$cameraFace = face;
		if (face == old || face == -1 || old == -1) {
			return;
		}
		for (ParticleGroup<?> group : this.particles.values()) {
			((ParticleGroupAccessor) group).cubism$particles().forEach(ParticleEngineMixin::cubism$toCamera);
		}
		this.particlesToAdd.forEach(ParticleEngineMixin::cubism$toCamera);
	}

	@Unique
	private static void cubism$toCamera(Particle particle) {
		SeamParticle seamParticle = (SeamParticle) particle;
		int[] m = SeamClient.motionToCamera(seamParticle.cubism$x(), seamParticle.cubism$z());
		if (m != null) {
			seamParticle.cubism$move(m);
		}
	}

	@Inject(method = "add", at = @At("HEAD"))
	private void cubism$showAcrossSeam(Particle particle, CallbackInfo ci) {
		SeamParticle seamParticle = (SeamParticle) particle;
		int[] m = SeamClient.motionToCamera(seamParticle.cubism$x(), seamParticle.cubism$z());
		if (m != null) {
			seamParticle.cubism$move(m);
		}
	}
}
