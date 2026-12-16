package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * With a shader pack, Iris draws DH's terrain and places each buffer from the position of the camera. A folded face
 * draws from the position the camera would have in that face, see {@link DhFaces}.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.compat.dh.DHCompatInternal", remap = false)
abstract class IrisDhCameraMixin {
	@ModifyExpressionValue(method = "renderTerrain", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;position()Lnet/minecraft/world/phys/Vec3;"), require = 0)
	private Vec3 cubism$foldedCamera(Vec3 camera) {
		return DhFaces.camera(camera);
	}
}
