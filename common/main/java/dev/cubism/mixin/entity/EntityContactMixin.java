package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.cubism.seam.SeamContact;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** The block under an entity past the wedge of its region is the block across the seam (see {@link SeamContact}). */
@Mixin(Entity.class)
public abstract class EntityContactMixin {
	@Shadow public abstract BlockPos getOnPosLegacy();

	@WrapOperation(
		method = {
			"getOnPos(F)Lnet/minecraft/core/BlockPos;", "move", "doCheckFallDamage", "applyMovementEmissionAndPlaySound",
			"applyEffectsFromBlocks(Ljava/util/List;)V", "getBlockStateOnLegacy", "getBlockStateOn", "spawnSprintParticle"
		},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$touchedAcrossSeam(Level level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.touched(level, pos, original.call(level, pos));
	}

	@WrapOperation(
		method = {"getBlockJumpFactor", "getBlockSpeedFactor"},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$actingAcrossSeam(Level level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.acting(level, pos, original.call(level, pos));
	}

	// NeoForge adds a position to this call, so it misses there and dev.cubism.neoforge.mixin.EntityMixin wraps it instead.
	@WrapOperation(method = "move", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;restituteMovementAfterCollisions(Lnet/minecraft/world/level/block/state/BlockState;ZZLnet/minecraft/world/phys/Vec3;)V"), require = 0)
	private void cubism$bounceAcrossSeam(Entity entity, BlockState state, boolean xCollision, boolean zCollision, Vec3 movement, Operation<Void> original) {
		original.call(entity, SeamContact.acting(entity.level(), this.getOnPosLegacy(), state), xCollision, zCollision, movement);
	}

	@WrapOperation(method = "checkFallDamage", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;fallOn(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;D)V"))
	private void cubism$fallOnAcrossSeam(Block block, Level level, BlockState state, BlockPos pos, Entity entity, double fallDistance, Operation<Void> original) {
		BlockState acting = SeamContact.acting(level, pos, state);
		original.call(acting.getBlock(), level, acting, SeamContact.real(level, pos), entity, fallDistance);
	}

	@WrapOperation(method = "applyEffectsFromBlocks(Ljava/util/List;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;stepOn(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/Entity;)V"))
	private void cubism$stepOnAcrossSeam(Block block, Level level, BlockPos pos, BlockState state, Entity entity, Operation<Void> original) {
		BlockState acting = SeamContact.acting(level, pos, state);
		original.call(acting.getBlock(), level, SeamContact.real(level, pos), acting, entity);
	}
}
