package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** DH loads its Blaze3D shaders through the shader manager of Minecraft. */
@Mixin(ShaderManager.class)
abstract class DhShaderManagerMixin {
	@WrapOperation(method = "loadShader", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/resources/Resource;readAllAsString()Ljava/lang/String;"))
	private static String cubism$patchDhTerrain(Resource resource, Operation<String> original, @Local(argsOnly = true) Identifier location) {
		return DhFaces.patchShader(location, original.call(resource));
	}
}
