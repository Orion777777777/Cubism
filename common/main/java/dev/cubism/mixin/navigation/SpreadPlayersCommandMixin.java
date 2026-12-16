package dev.cubism.mixin.navigation;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SpreadArea;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.commands.SpreadPlayersCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Collection;
import java.util.Set;

/** /spreadplayers over the surface of a cube, see {@link SpreadArea}. */
@Mixin(SpreadPlayersCommand.class)
public abstract class SpreadPlayersCommandMixin {
	@WrapMethod(method = "spreadPlayers")
	private static int cubism$spreadOverSurface(
		CommandSourceStack source, Vec2 center, float spreadDistance, float maxRange, int maxHeight, boolean respectTeams,
		Collection<? extends Entity> entities, Operation<Integer> original
	) {
		SpreadArea area = SpreadArea.of(source.getLevel(), center);
		if (area == null) {
			return original.call(source, center, spreadDistance, maxRange, maxHeight, respectTeams, entities);
		}
		return area.run(() -> original.call(source, center, spreadDistance, area.range(maxRange), maxHeight, respectTeams, entities));
	}

	@WrapOperation(
		method = "setPlayerPositions",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z")
	)
	private static boolean cubism$teleportOntoFace(
		Entity entity, ServerLevel level, double x, double y, double z, Set<Relative> relatives, float yRot, float xRot,
		boolean resetCamera, Operation<Boolean> original
	) {
		Vec3 column = SpreadArea.column(x, z);
		if (column != null) {
			x = column.x;
			z = column.z;
		}
		return original.call(entity, level, x, y, z, relatives, yRot, xRot, resetCamera);
	}
}
