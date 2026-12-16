package dev.cubism.client.compat.voxy.mixin;

import java.util.function.LongConsumer;
import me.cortex.voxy.client.core.rendering.RenderDistanceTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = RenderDistanceTracker.class, remap = false)
public interface VoxyRenderDistanceTrackerAccessor {
	@Accessor("addTopLevelNode")
	LongConsumer cubism$add();

	@Accessor("removeTopLevelNode")
	LongConsumer cubism$remove();

	@Accessor("processRate")
	int cubism$processRate();

	@Accessor("minSec")
	int cubism$minSec();

	@Accessor("maxSec")
	int cubism$maxSec();

	@Accessor("renderDistance")
	int cubism$renderDistance();
}
