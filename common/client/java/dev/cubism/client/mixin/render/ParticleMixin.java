package dev.cubism.client.mixin.render;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.client.SeamParticle;
import dev.cubism.client.render.FaceLightmaps;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.client.particle.CampfireSmokeParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Particle.class)
public abstract class ParticleMixin implements SeamParticle {
	@Shadow protected double xo;
	@Shadow protected double yo;
	@Shadow protected double zo;
	@Shadow protected double x;
	@Shadow protected double y;
	@Shadow protected double z;
	@Shadow protected double xd;
	@Shadow protected double yd;
	@Shadow protected double zd;

	@Shadow public abstract void setPos(double x, double y, double z);

	@WrapOperation(
		method = "move",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;collideBoundingBox(Lnet/minecraft/world/phys/shapes/CollisionContext;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;")
	)
	private Vec3 cubism$smokeInOwnRegion(
		CollisionContext context, Vec3 movement, AABB box, Level level, List<AABB> colliders, Operation<Vec3> original
	) {
		if (!((Object) this instanceof CampfireSmokeParticle)) {
			return original.call(context, movement, box, level, colliders);
		}
		SeamInteraction.SMOKE_COLLISION.set(Boolean.TRUE);
		try {
			return original.call(context, movement, box, level, colliders);
		} finally {
			SeamInteraction.SMOKE_COLLISION.set(Boolean.FALSE);
		}
	}

	@ModifyReturnValue(method = "getLightCoords", at = @At("RETURN"))
	private int cubism$faceLight(int lightCoords) {
		return FaceLightmaps.tag(lightCoords, this.x, this.y, this.z);
	}

	@Override
	public double cubism$x() {
		return this.x;
	}

	@Override
	public double cubism$z() {
		return this.z;
	}

	@Override
	public void cubism$move(int[] motion) {
		Vec3 position = SeamInteraction.move(motion, new Vec3(this.x, this.y, this.z));
		Vec3 old = SeamInteraction.move(motion, new Vec3(this.xo, this.yo, this.zo));
		Vec3 velocity = SeamInteraction.rotate(motion, new Vec3(this.xd, this.yd, this.zd));
		this.setPos(position.x, position.y, position.z);
		this.xo = old.x;
		this.yo = old.y;
		this.zo = old.z;
		this.xd = velocity.x;
		this.yd = velocity.y;
		this.zd = velocity.z;
	}
}
