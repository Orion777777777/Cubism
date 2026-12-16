package dev.cubism.client.mixin.render;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Map;

@Mixin(SectionRenderDispatcher.RenderSection.class)
public interface RenderSectionAccessor {

	@Invoker("reset")
	void cubism$invokeReset();

	@Accessor("buffers")
	Map<RenderType, VertexBuffer> cubism$getBuffers();
}