package dev.cubism.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.math.OctahedralGroup;
import dev.cubism.seam.SeamInteraction;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Outside its wedge, a face region holds only cleared air, so an entity near the diagonal would lose its floor
 * before it crosses to the next face. Collision there reads the block from the face that owns the position. So does
 * collision in the space region, where an entity on high terrain near an edge moves.
 *
 * <p>The collision shape comes from the owner position and turns with the face motion, so a slab on the next face
 * is a side slab here, as the seam rendering shows it.
 */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsMixin {
	@Shadow @Final private CollisionGetter collisionGetter;

	@Unique private @Nullable SeamLayout layout;
	@Unique private boolean layoutResolved;
	@Unique private final int[] owner = new int[3];
	/** The rotation from the owner face into this region for the last block read across the seam, else null. */
	@Unique private @Nullable OctahedralGroup ownerRotation;

	@WrapOperation(
		method = "computeNext",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/BlockGetter;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState cubism$collideAcrossSeam(BlockGetter chunk, BlockPos pos, Operation<BlockState> original) {
		if (!this.layoutResolved) {
			this.layout = this.collisionGetter instanceof Level level && !SeamInteraction.SMOKE_COLLISION.get() ? SeamLayout.of(level) : null;
			this.layoutResolved = true;
		}
		SeamLayout layout = this.layout;
		this.ownerRotation = null;
		if (layout == null || layout.insideWedge(pos.getX(), pos.getY(), pos.getZ())) {
			return original.call(chunk, pos);
		}
		int region;
		if (layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), this.owner)) {
			region = layout.faceIndexAt(pos.getX());
		} else if (layout.spaceOwnerStorage(pos.getX(), pos.getY(), pos.getZ(), this.owner)) {
			// Blocks placed in space stay in the space chunks. Where there is none, the terrain of the face is solid.
			BlockState placed = original.call(chunk, pos);
			if (!placed.isAir()) {
				return placed;
			}
			region = SeamLayout.SPACE;
		} else {
			return original.call(chunk, pos);
		}
		// The layout is set only for a Level. Its getChunkForCollisions waits on the server thread until a chunk that
		// still generates is done: a mob spawn check near a seam stopped the server for seconds after the player joined.
		BlockGetter ownerChunk = ((Level) this.collisionGetter).getChunkSource().getChunkNow(
			SectionPos.blockToSectionCoord(this.owner[0]), SectionPos.blockToSectionCoord(this.owner[2])
		);
		if (ownerChunk == null) {
			return original.call(chunk, pos);
		}
		this.ownerRotation = layout.blockRotation(layout.faceIndexAt(this.owner[0]), region);
		return ownerChunk.getBlockState(new BlockPos(this.owner[0], this.owner[1], this.owner[2]));
	}

	@WrapOperation(
		method = "computeNext",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/CollisionContext;getCollisionShape(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;")
	)
	private VoxelShape cubism$ownerShape(
		CollisionContext context, BlockState state, CollisionGetter getter, BlockPos pos, Operation<VoxelShape> original
	) {
		if (this.ownerRotation == null) {
			return original.call(context, state, getter, pos);
		}
		VoxelShape shape = original.call(context, state, getter, new BlockPos(this.owner[0], this.owner[1], this.owner[2]));
		return shape == Shapes.block() || shape.isEmpty() ? shape : Shapes.rotate(shape, this.ownerRotation);
	}
}
