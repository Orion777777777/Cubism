package dev.cubism.compat;

import java.util.List;
import java.util.Set;
import dev.cubism.platform.Platform;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies the mixins of one integration only when its mod is loaded, as their targets do not exist otherwise. The mixin
 * config of each integration has the package {@code dev.cubism.[client.]compat.<mod id>.mixin}, and the id comes from it.
 * A package name cannot hold a hyphen, so an underscore in it stands for an underscore or a hyphen in the id.
 */
public final class CompatMixinPlugin implements IMixinConfigPlugin {
	private boolean modLoaded;
	private boolean irisLegacy;

	/** Iris 1.11 is still the one for Voxy, and some of the code that Cubism hooks into changed in 1.12. */
	public static boolean irisBefore112() {
		return Platform.INSTANCE.isModVersionBelow("iris", "1.12.0");
	}

	@Override
	public void onLoad(String mixinPackage) {
		String mod = mixinPackage.substring(0, mixinPackage.lastIndexOf('.'));
		String id = mod.substring(mod.lastIndexOf('.') + 1);
		this.modLoaded = Platform.INSTANCE.isModLoaded(id) || Platform.INSTANCE.isModLoaded(id.replace('_', '-'));
		this.irisLegacy = this.modLoaded && id.equals("iris") && irisBefore112();
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		// Iris 1.11 binds the loose uniforms in ExtendedShader and has no renderShadowPass. The mixins for it come from getMixins.
		if (this.irisLegacy && (mixinClassName.endsWith(".IrisShaderBindingsMixin") || mixinClassName.endsWith(".IrisShadowRendererMixin"))) {
			return false;
		}
		return this.modLoaded;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

	@Override
	public List<String> getMixins() {
		// Not in the JSON: Mixin loads every listed class before it asks shouldApplyMixin, and these target code that
		// only Iris 1.11 has.
		return this.irisLegacy ? List.of("IrisExtendedShaderMixin", "IrisShadowRenderer1117Mixin") : null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
