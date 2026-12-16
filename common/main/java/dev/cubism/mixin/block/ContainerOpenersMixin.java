package dev.cubism.mixin.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Every 5 ticks a chest counts the entities that have it open, in a box around its stored position. A player on
 * another face is stored in another region, so the count missed them: the lid stayed open and the count went wrong
 * for later opens. The search also looks across each seam.
 */
@Mixin(ContainerOpenersCounter.class)
public abstract class ContainerOpenersMixin {
	@WrapOperation(
		method = "getEntitiesWithContainerOpen",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;")
	)
	private List<Entity> cubism$playersOnOtherFaces(Level level, @Nullable Entity except, AABB box, Predicate<? super Entity> predicate, Operation<List<Entity>> original) {
		SeamLayout layout = SeamLayout.of(level);
		if (layout == null) {
			return original.call(level, except, box, predicate);
		}
		Vec3 center = box.getCenter();
		return SeamInteraction.acrossSeams(layout, center.x, center.z, box, shown -> original.call(level, except, shown, predicate));
	}
}
