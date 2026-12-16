package dev.cubism.client.mixin.sky;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.cubism.client.SeamClient;
import dev.cubism.client.render.CubeSky;
import dev.cubism.client.compat.iris.CubeShaderPatch;
import dev.cubism.client.compat.iris.IrisLink;
import dev.cubism.time.CubeTime;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.Camera;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.MoonPhase;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3fc;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import java.util.Optional;
import java.util.OptionalDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Places the sun, moon and stars where the one sun of the cube stands in the sky of the camera face. Vanilla turns them
 * about one fixed axis; on the cube the axis is tilted and differs per face. Sky colors come from the local time.
 */
@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {
	/** The sky frame in the camera face, from the last extract. Null when the level is not the cube. Render thread only. */
	@Unique
	private static @Nullable Matrix3f cubism$celestial;

	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void cubism$extractCelestial(ClientLevel level, float partialTicks, Camera camera, SkyRenderState state, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of(level);
		cubism$celestial = null;
		CubeSky.setCelestial(null);
		if (layout == null || state.skybox != DimensionType.Skybox.OVERWORLD) {
			return;
		}
		level.dimensionType().defaultClock().ifPresent(clock -> {
			ClockInstance instance = level.clockManager().getInstance(clock);
			double ticks = instance.totalTicks() + (instance.isPaused() ? 0.0F : partialTicks * instance.rate());
			cubism$celestial = CubeTime.celestial(layout, layout.regionOfX(Mth.floor(camera.position().x)), ticks);
			CubeSky.setCelestial(cubism$celestial);
			net.minecraft.world.entity.Entity body = camera.entity();
			CubeSky.extract(level, camera.position(), body == null ? camera.position() : dev.cubism.client.CubeFlight.timeFocus(body, partialTicks), ticks);
			// The air already covers the sky below the horizon.
			state.shouldRenderDarkDisc = false;
		});
	}

	@Shadow
	@Final
	private RenderTarget renderTarget;

	@Shadow
	private void renderStars(RenderPass renderPass, float starBrightness, PoseStack poseStack) {}
	
	@Inject(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFog(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
			shift = At.Shift.AFTER
		)
	)
	private void cubism$renderAirOffscreen(GpuBufferSlice fog, SkyRenderState state, CallbackInfo ci) {
		if (cubism$celestial == null || !CubeSky.active() || state.skybox != DimensionType.Skybox.OVERWORLD || SeamClient.IRIS && CubeShaderPatch.packInUse()) {
			CubeSky.clearOffscreenAir();
			return;
		}
		CubeSky.renderAirOffscreen(this.renderTarget.width, this.renderTarget.height);
	}

	@Inject(method = "close", at = @At("TAIL"))
	private void cubism$closeAirOffscreen(CallbackInfo ci) {
		CubeSky.closeOffscreenAir();
	}

	/** In place of the flat sky color of vanilla: space, then the stars, then the air over them. */
	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;renderSkyDisc(Lcom/mojang/renderpearl/api/commands/RenderPass;Lorg/joml/Vector3fc;)V"))
	private void cubism$renderAir(SkyRenderer renderer, RenderPass renderPass, Vector3fc skyColor, Operation<Void> original) {
		Matrix3f celestial = cubism$celestial;
		// A shader pack draws its own sky, and Iris has no program for the pipelines of the cube sky.
		if (celestial == null || !CubeSky.active() || SeamClient.IRIS && CubeShaderPatch.packInUse()) {
			original.call(renderer, renderPass, skyColor);
			return;
		}
		CubeSky.renderSpace(renderPass);
		PoseStack poseStack = new PoseStack();
		poseStack.rotate(new Quaternionf().setFromNormalized(celestial));
		this.renderStars(renderPass, CubeSky.starMax(), poseStack);
		CubeSky.renderAir(renderPass);
	}

	/**
	 * The planet draws after the sun and the moon, so that it hides them when they are behind it. It also draws with a
	 * shader pack, after the sky pass on Iris 1.12 and in it on Iris 1.11, and the mesh writes no depth, so the pack keeps
	 * it as the color of the sky.
	 */
	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;renderSunMoonAndStars(Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/blaze3d/vertex/PoseStack;FFFLnet/minecraft/world/level/MoonPhase;FF)V"))
	private void cubism$planetOverSun(
		SkyRenderer renderer, RenderPass renderPass, PoseStack poseStack, float sunAngle, float moonAngle, float starAngle, MoonPhase moonPhase,
		float rainBrightness, float starBrightness, Operation<Void> original
	) {
		original.call(renderer, renderPass, poseStack, sunAngle, moonAngle, starAngle, moonPhase, rainBrightness, starBrightness);
		if (cubism$celestial != null && CubeSky.active() && !(SeamClient.IRIS && CubeShaderPatch.packInUse() && IrisLink.planetInOwnPass())) {
			CubeSky.renderPlanet(renderPass, this.renderTarget.getColorTexture().getFormat());
		}
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void cubism$planetWithPack(CallbackInfo ci) {
		if (cubism$celestial == null || !CubeSky.active() || !SeamClient.IRIS || !CubeShaderPatch.packInUse()) {
			return;
		}
		GpuTextureView color = IrisLink.skyColor();
		if (color == null) {
			return;
		}
		GpuTextureView depth = this.renderTarget.getDepthTextureView();
		try (RenderPass renderPass = RenderSystem.getDevice()
				.createCommandEncoder()
				.createRenderPass(() -> "Cube planet", color, Optional.empty(), depth, OptionalDouble.empty())) {
			RenderSystem.bindDefaultUniforms(renderPass);
			CubeSky.renderPlanet(renderPass, color.texture().getFormat());
		}
	}

	@WrapOperation(method = "renderSunMoonAndStars", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;renderStars(Lcom/mojang/renderpearl/api/commands/RenderPass;FLcom/mojang/blaze3d/vertex/PoseStack;)V"))
	private void cubism$skipLateStars(SkyRenderer renderer, RenderPass renderPass, float starBrightness, PoseStack poseStack, Operation<Void> original) {
		if (cubism$celestial == null || !CubeSky.active()) {
			original.call(renderer, renderPass, starBrightness, poseStack);
		}
	}

	/** Vanilla never shows the moon on a full day sky. On the cube it can stand high in the day, so it fades. */
	@ModifyArg(method = "renderSunMoonAndStars", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;renderMoon(Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/world/level/MoonPhase;FLcom/mojang/blaze3d/vertex/PoseStack;)V"), index = 2)
	private float cubism$fadeMoon(float rainBrightness) {
		return cubism$celestial == null || !CubeSky.active() ? rainBrightness : rainBrightness * CubeSky.moonBrightness();
	}

	@WrapOperation(method = "renderSunMoonAndStars", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotateDegrees(Lcom/mojang/math/Axis;F)V"))
	private void cubism$skipVanillaTurn(PoseStack poseStack, Axis axis, float degrees, Operation<Void> original) {
		if (cubism$celestial == null) {
			original.call(poseStack, axis, degrees);
		}
	}

	@WrapOperation(
		method = "renderSunMoonAndStars",
		at = {
			@At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotate(Lcom/mojang/math/Axis;F)V", ordinal = 0),
			@At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotate(Lcom/mojang/math/Axis;F)V", ordinal = 2)
		}
	)
	private void cubism$sunAndStars(PoseStack poseStack, Axis axis, float angle, Operation<Void> original) {
		if (cubism$celestial == null) {
			original.call(poseStack, axis, angle);
		} else {
			poseStack.rotate(new Quaternionf().setFromNormalized(cubism$celestial));
		}
	}

	@WrapOperation(
		method = "renderSunMoonAndStars",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotate(Lcom/mojang/math/Axis;F)V", ordinal = 1)
	)
	private void cubism$moon(PoseStack poseStack, Axis axis, float angle, Operation<Void> original) {
		if (cubism$celestial == null) {
			original.call(poseStack, axis, angle);
		} else {
			poseStack.rotate(new Quaternionf().setFromNormalized(cubism$celestial));
			poseStack.rotate(Axis.XP, Mth.PI);
		}
	}

	/**
	 * Vanilla draws the glow of sunrise and sunset as a fan on the horizon of the camera face, which jumps to the next
	 * face at a crossing. The air of {@link CubeSky} draws the glow over each part of the air.
	 */
	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;renderSunriseAndSunset(Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/blaze3d/vertex/PoseStack;FLorg/joml/Vector4fc;)V"))
	private void cubism$skipGlowFan(SkyRenderer renderer, RenderPass renderPass, PoseStack poseStack, float sunAngle, Vector4fc color, Operation<Void> original) {
		if (cubism$celestial == null || !CubeSky.active()) {
			original.call(renderer, renderPass, poseStack, sunAngle, color);
		}
	}
}