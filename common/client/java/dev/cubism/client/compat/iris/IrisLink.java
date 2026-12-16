package dev.cubism.client.compat.iris;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.cubism.compat.CompatMixinPlugin;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.irisshaders.iris.mixinterface.ShadowRenderListAccess;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import org.jspecify.annotations.Nullable;

/**
 * Iris swaps the render lists and the uniform buffer of the manager that Sodium holds into a shadow set while it renders
 * shadows. The managers of the other faces need the same swap, or the shadow pass would overwrite their lists.
 * Only load this class when Iris is present.
 */
public final class IrisLink {
	private IrisLink() {}

	private static final boolean LEGACY = CompatMixinPlugin.irisBefore112();

	/**
	 * The color buffer that the sky program of the pack writes, or null when no pack draws the world. Iris 1.12 draws a
	 * pipeline in the world only with a program of the pack, which can neither place nor shade the planet, so the planet
	 * draws into this buffer in a pass of its own with its own program. Iris 1.11 draws the planet with its own program.
	 */
	public static @Nullable GpuTextureView skyColor() {
		return LEGACY ? null : IrisSkyColor.get();
	}

	/** Iris 1.11 keeps the program of the mod for a pipeline that it has no program for, so the planet draws in the sky pass. */
	public static boolean planetInOwnPass() {
		return !LEGACY;
	}

	public static boolean shadowsActive() {
		return ShadowRenderingState.areShadowsCurrentlyBeingRendered();
	}

	/** Both calls of Iris do nothing when the manager is already in the wanted state. */
	public static void setShadowScope(RenderSectionManager[] managers, UniformBufferManager[] uniforms, boolean shadow) {
		for (int f = 0; f < managers.length; f++) {
			if (managers[f] == null) {
				continue;
			}
			ShadowRenderListAccess lists = (ShadowRenderListAccess) managers[f];
			ShadowRenderListAccess buffer = (ShadowRenderListAccess) uniforms[f];
			if (shadow) {
				lists.iris$beginShadowRenderListScope();
				buffer.iris$beginShadowRenderListScope();
			} else {
				lists.iris$endShadowRenderListScope();
				buffer.iris$endShadowRenderListScope();
			}
		}
	}
}
