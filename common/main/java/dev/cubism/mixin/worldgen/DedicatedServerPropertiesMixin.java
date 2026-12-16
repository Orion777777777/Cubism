package dev.cubism.mixin.worldgen;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import dev.cubism.CubismMod;
import dev.cubism.worldgen.CubeSettings;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

/**
 * Vanilla reads generator-settings only for the flat preset. For the cube preset, its keys replace those of the preset's
 * own settings, so a server can set only the ones it changes.
 */
@Mixin(targets = "net.minecraft.server.dedicated.DedicatedServerProperties$WorldDimensionData")
public abstract class DedicatedServerPropertiesMixin {
	@Unique
	private static final Logger cubism$LOGGER = LoggerFactory.getLogger("cubism");

	@Shadow
	@Final
	private JsonObject generatorSettings;

	@ModifyReturnValue(method = "create", at = @At("RETURN"))
	private WorldDimensions cubism$cubeSettings(WorldDimensions dimensions, HolderLookup.Provider registries, @Local Holder<WorldPreset> worldPreset) {
		if (!worldPreset.is(CubismMod.CUBE_PRESET) || this.generatorSettings.isEmpty()
			|| !(dimensions.overworld() instanceof NoiseBasedChunkGenerator noise)) {
			return dimensions;
		}
		JsonObject merged = CubeSettings.CODEC.encodeStart(JsonOps.INSTANCE, CubeSettings.of(noise)).getOrThrow().getAsJsonObject();
		for (Map.Entry<String, JsonElement> entry : this.generatorSettings.entrySet()) {
			merged.add(entry.getKey(), entry.getValue());
		}
		DataResult<CubeSettings> parsed = CubeSettings.CODEC.parse(JsonOps.INSTANCE, merged);
		if (parsed.isError()) {
			cubism$LOGGER.error("Ignoring generator-settings: {}", parsed.error().orElseThrow().message());
			return dimensions;
		}
		CubeSettings settings = parsed.getOrThrow();
		NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(noise.getBiomeSource(), noise.generatorSettings());
		((CubeSettings.Holder) (Object) generator).cubism$setSettings(settings);
		Holder<DimensionType> type = dimensions.get(LevelStem.OVERWORLD).orElseThrow().type();
		// A core deeper than the default column needs the dimension type with a deeper column.
		if (CubismMod.isCubeOverworld(type)) {
			type = registries.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(CubismMod.cubeOverworldType(settings.columnMinY()));
		}
		return new WorldDimensions(WorldDimensions.withOverworld(dimensions.dimensions(), type, generator));
	}
}
