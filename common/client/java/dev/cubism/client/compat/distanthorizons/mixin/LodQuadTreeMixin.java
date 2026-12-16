package dev.cubism.client.compat.distanthorizons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.render.QuadTree.LodQuadTree;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.distanthorizons.DhFaces;
import dev.cubism.compat.distanthorizons.DhCube;
import dev.cubism.cube.SeamLayout;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.jspecify.annotations.Nullable;

/**
 * DH loads its LODs in a square about the player in storage and picks their detail by the distance in storage. On the
 * cube the face across an edge can lie thousands of blocks away in storage, so the tree holds the whole row of faces
 * when it is wide enough, and the detail follows the distance on the cube.
 */
@Mixin(value = LodQuadTree.class, remap = false)
abstract class LodQuadTreeMixin {
	@Shadow
	@Final
	public int blockRenderDistanceDiameter;

	@WrapOperation(method = "calcExpectedDetailLevel(Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos2D;JIID)B",
		at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos2D;dist(II)D"))
	private double cubism$cubeDistance(DhBlockPos2D pos, int x, int z, Operation<Double> original) {
		SeamLayout layout = SeamClient.layout;
		double distance = layout == null ? Double.NaN : DhFaces.distance(layout, x, z);
		return Double.isNaN(distance) ? original.call(pos, x, z) : distance;
	}

	/**
	 * DH splits a section while it is coarser than its distance asks for, and throws when a child of a split section asks
	 * for coarser detail than the child has. In storage a child is never nearer than its parent, but on the cube it can
	 * be: the tree then stopped updating at the first such section, and the faces stopped filling in. Such a child now
	 * stays at its own detail. DH counts the detail it calculates from block detail, and section detail levels from
	 * SECTION_BLOCK_DETAIL_LEVEL above that.
	 */
	@WrapOperation(method = "recursivelyUpdateRenderSectionNode", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/render/QuadTree/LodQuadTree;calcExpectedDetailLevel(Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos2D;J)B"))
	private byte cubism$noCoarserThanSection(LodQuadTree tree, DhBlockPos2D pos, long section, Operation<Byte> original) {
		byte detail = original.call(tree, pos, section);
		return SeamClient.layout == null ? detail : (byte) Math.min(detail, DhSectionPos.getDetailLevel(section) - DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL);
	}

	/**
	 * DH loads the queued sections, and asks for the missing ones to be generated, nearest the tree center first, with a
	 * cap on the requests in flight. The center sits in the middle of the row of faces, so the faces at the ends of the
	 * row, UP and NORTH, waited behind all the others however near they were. Both sorts take the distance on the cube
	 * from the camera, held for the whole sort.
	 */
	@Unique
	private static final ThreadLocal<double @Nullable []> SORT_CAMERA = new ThreadLocal<>();

	@Inject(method = {"loadQueuedSections", "startQueuedRetrievalTasks"}, at = @At("HEAD"))
	private void cubism$holdCamera(CallbackInfo ci) {
		SORT_CAMERA.set(SeamClient.layout == null ? null : DhFaces.camera());
	}

	@Inject(method = {"loadQueuedSections", "startQueuedRetrievalTasks"}, at = @At("RETURN"))
	private void cubism$releaseCamera(CallbackInfo ci) {
		SORT_CAMERA.remove();
	}

	@WrapOperation(method = "lambda$loadQueuedSections$0", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/pos/DhSectionPos;getChebyshevSignedBlockDistance(JLcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos2D;)I"))
	private int cubism$cubeOrder(long section, DhBlockPos2D center, Operation<Integer> original) {
		double distance = cubeDistance(section);
		return Double.isNaN(distance) ? original.call(section, center) : (int) distance;
	}

	@WrapOperation(method = "lambda$startQueuedRetrievalTasks$0", at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/pos/DhSectionPos;getManhattanBlockDistance(JLcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos2D;)I"))
	private static int cubism$cubeRetrievalOrder(long section, DhBlockPos2D center, Operation<Integer> original) {
		double distance = cubeDistance(section);
		return Double.isNaN(distance) ? original.call(section, center) : (int) distance;
	}

	@Unique
	private static double cubeDistance(long section) {
		double[] camera = SORT_CAMERA.get();
		SeamLayout layout = SeamClient.layout;
		return camera == null || layout == null ? Double.NaN
			: DhCube.distance(layout, camera[0], camera[1], camera[2], DhSectionPos.getCenterBlockPosX(section), DhSectionPos.getCenterBlockPosZ(section));
	}

	@ModifyVariable(method = "tryTick", at = @At("HEAD"), argsOnly = true)
	private DhBlockPos2D cubism$centerOnFaces(DhBlockPos2D pos) {
		SeamLayout layout = SeamClient.layout;
		return layout == null ? pos : DhFaces.treeCenter(layout, pos, this.blockRenderDistanceDiameter);
	}
}
