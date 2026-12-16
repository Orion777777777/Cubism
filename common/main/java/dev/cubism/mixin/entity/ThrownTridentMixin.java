package dev.cubism.mixin.entity;

import dev.cubism.cube.SeamLayout;
import dev.cubism.cube.SeamPaths;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ThrownTrident.class)
public abstract class ThrownTridentMixin extends AbstractArrow {
	protected ThrownTridentMixin(EntityType<? extends AbstractArrow> type, Level level) {
		super(type, level);
	}

	/**
	 * A loyal trident steers to the stored eye of its owner. With the owner on another face, that is thousands of
	 * blocks away in storage, and the trident flew around the cube instead of back. It steers to the eye as it shows in
	 * the unfolded plane of its own face, as an eye of ender does. The eye turned into the frame of the face was below
	 * the edge, and the trident cut through the ground there instead of over it.
	 */
	@ModifyVariable(method = "tick", at = @At(value = "STORE", ordinal = 0))
	private Vec3 cubism$returnAcrossSeam(Vec3 toOwner) {
		SeamLayout layout = SeamLayout.of(this.level());
		if (layout == null) {
			return toOwner;
		}
		return SeamPaths.aim(layout, this.position(), this.position().add(toOwner)).subtract(this.position());
	}
}
