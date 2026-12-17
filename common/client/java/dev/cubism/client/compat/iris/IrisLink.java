package dev.cubism.client.compat.iris;

import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.irisshaders.iris.shadows.ShadowRenderingState;

public final class IrisLink {
	private IrisLink() {}

	public static boolean shadowsActive() {
		return ShadowRenderingState.areShadowsCurrentlyBeingRendered();
	}
}