package dev.cubism.client.mixin.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import dev.cubism.client.SectionLightAccess;
import dev.cubism.client.render.FaceLightmaps;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * The vanilla terrain reads its light from the lightmaps of the faces, as the entities do. The tag goes in as the vertex
 * is written: the block model lighter adds the light emission before that, and it keeps only the light bits.
 */
@Mixin(BufferBuilder.class)
public abstract class BufferBuilderMixin implements SectionLightAccess {
	@Unique private @Nullable BlockPos cubism$sectionOrigin;

	@Override
	public void cubism$setSectionOrigin(@Nullable BlockPos origin) {
		this.cubism$sectionOrigin = origin;
	}

	@ModifyVariable(method = "addVertex(FFFIFFIIFFF)V", at = @At("HEAD"), argsOnly = true, ordinal = 2)
	private int cubism$tagFaceLight(
		int lightCoords, float x, float y, float z, int color, float u, float v, int overlayCoords, int originalLight, float nx, float ny, float nz
	) {
		BlockPos origin = this.cubism$sectionOrigin;
		return origin == null ? lightCoords : FaceLightmaps.tagTerrain(lightCoords, origin.getX() + x, origin.getY() + y, origin.getZ() + z);
	}
}
