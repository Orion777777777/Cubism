package dev.cubism.compat;

import java.util.List;
import java.util.Set;
import dev.cubism.platform.Platform;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.objectweb.asm.tree.ClassNode;


/**
 * Applies the mixins of one integration only when its mod is loaded, as their targets do not exist otherwise. The mixin
 * config of each integration has the package {@code dev.cubism.[client.]compat.<mod id>.mixin}, and the id comes from it.
 * A package name cannot hold a hyphen, so an underscore in it stands for an underscore or a hyphen in the id.
 */
public final class CompatMixinPlugin implements IMixinConfigPlugin {
	private boolean modLoaded;

	@Override
	public void onLoad(String mixinPackage) {
		String mod = mixinPackage.substring(0, mixinPackage.lastIndexOf('.'));
		String id = mod.substring(mod.lastIndexOf('.') + 1);
		this.modLoaded = Platform.INSTANCE.isModLoaded(id) || Platform.INSTANCE.isModLoaded(id.replace('_', '-'));
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return this.modLoaded;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
