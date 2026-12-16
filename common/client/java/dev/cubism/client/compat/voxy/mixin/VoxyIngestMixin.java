package dev.cubism.client.compat.voxy.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.client.compat.voxy.VoxyFaces;
import me.cortex.voxy.common.voxelization.ILightingSupplier;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Voxy sees the real blocks past the wedge of a face, before it builds the levels of detail. */
@Mixin(value = VoxelIngestService.class, remap = false)
public abstract class VoxyIngestMixin {
	@WrapOperation(
		method = "processJob",
		at = @At(
			value = "INVOKE",
			target = "Lme/cortex/voxy/common/voxelization/WorldConversionFactory;convert(Lme/cortex/voxy/common/voxelization/VoxelizedSection;Lme/cortex/voxy/common/world/other/Mapper;Lnet/minecraft/world/level/chunk/PalettedContainer;Lnet/minecraft/world/level/chunk/PalettedContainerRO;Lme/cortex/voxy/common/voxelization/ILightingSupplier;)Lme/cortex/voxy/common/voxelization/VoxelizedSection;"
		)
	)
	@SuppressWarnings("rawtypes")
	private VoxelizedSection cubism$fillPastWedge(VoxelizedSection section, Mapper mapper, PalettedContainer blocks,
		PalettedContainerRO biomes, ILightingSupplier light, Operation<VoxelizedSection> original) {
		return VoxyFaces.fillPastWedge(original.call(section, mapper, blocks, biomes, light), mapper);
	}

	@WrapOperation(method = "processJob", at = @At(value = "INVOKE", target = "Lme/cortex/voxy/common/voxelization/VoxelizedSection;zero()Lme/cortex/voxy/common/voxelization/VoxelizedSection;"))
	private VoxelizedSection cubism$fillZero(VoxelizedSection section, Operation<VoxelizedSection> original) {
		return VoxyFaces.fillZero(original.call(section));
	}

	/** A section that {@link VoxyFaces#fillPastWedge} could not fill keeps what Voxy stored before, see there. */
	@WrapOperation(
		method = "processJob",
		at = @At(
			value = "INVOKE",
			target = "Lme/cortex/voxy/common/voxelization/WorldVoxilizedSectionMipper;mipSection(Lme/cortex/voxy/common/voxelization/VoxelizedSection;Lme/cortex/voxy/common/world/other/Mapper;)V"
		)
	)
	private void cubism$skipMip(VoxelizedSection section, Mapper mapper, Operation<Void> original) {
		if (!VoxyFaces.willSkipStore()) {
			original.call(section, mapper);
		}
	}

	@WrapOperation(
		method = "processJob",
		at = @At(
			value = "INVOKE",
			target = "Lme/cortex/voxy/common/world/WorldUpdater;insertUpdate(Lme/cortex/voxy/common/world/WorldEngine;Lme/cortex/voxy/common/voxelization/VoxelizedSection;)V"
		)
	)
	private void cubism$skipStore(WorldEngine world, VoxelizedSection section, Operation<Void> original) {
		if (!VoxyFaces.skipStore()) {
			original.call(world, section);
			VoxyFaces.refillAcrossSeam(world, section);
		}
	}
}
