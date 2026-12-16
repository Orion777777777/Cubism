package dev.cubism.client.mixin.gui;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.client.gui.CustomizeCubismScreen;
import dev.cubism.CubismMod;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.Optional;

@Mixin(WorldCreationUiState.class)
public abstract class PresetEditorMixin {
	@Shadow public abstract WorldCreationContext getSettings();

	@Inject(method = "getPresetEditor", at = @At("HEAD"), cancellable = true)
	private void cubism$getCubePresetEditor(CallbackInfoReturnable<PresetEditor> cir) {
		WorldCreationContext ctx = this.getSettings();
		if (ctx != null) {
			Optional<LevelStem> overworld = ctx.selectedDimensions().get(LevelStem.OVERWORLD);
			if (overworld.isPresent() && overworld.get().generator() instanceof NoiseBasedChunkGenerator generator
				&& generator.generatorSettings().is(CubismMod.SEAM_SETTINGS)) {
				cir.setReturnValue(CustomizeCubismScreen::new);
			}
		}
	}

	/**
	 * Re-Create keeps the saved dimensions only for a world type with an editor in the vanilla list. The cube has its
	 * editor from the method above, so without this the cube settings of the old world went back to the defaults.
	 */
	@WrapOperation(method = "updatePresetLists", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object cubism$cubeIsCustomizable(Map<?, ?> editors, Object key, Operation<Object> original) {
		if (key instanceof Optional<?> preset && preset.isPresent() && CubismMod.CUBE_PRESET.equals(preset.get())) {
			return (PresetEditor) CustomizeCubismScreen::new;
		}
		return original.call(editors, key);
	}
}
