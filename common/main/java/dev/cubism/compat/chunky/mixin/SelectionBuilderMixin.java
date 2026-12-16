package dev.cubism.compat.chunky.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.cubism.compat.chunky.CubeBorder;
import org.popcraft.chunky.Chunky;
import org.popcraft.chunky.Selection;
import org.popcraft.chunky.platform.World;
import org.popcraft.chunky.shape.ShapeType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A selection in a cube level starts as the whole cube, so that {@code /chunky start} generates every face. The
 * default selection of Chunky, a square of radius 500 around storage 0, 0, holds only the middle of the first face.
 */
@Mixin(value = Selection.Builder.class, remap = false)
public abstract class SelectionBuilderMixin {
	@Shadow
	private World world;
	@Shadow
	private double centerX;
	@Shadow
	private double centerZ;
	@Shadow
	private double radiusX;
	@Shadow
	private double radiusZ;
	@Shadow
	private String shape;

	@Shadow
	public abstract Selection.Builder worldborder();

	@Inject(method = "<init>", at = @At("TAIL"))
	private void cubism$wholeCube(Chunky chunky, World world, CallbackInfo ci) {
		if (world.getWorldBorder() instanceof CubeBorder) {
			this.worldborder();
		}
	}

	/** Chunky keeps the shape on {@code worldborder}, and its own border is a square. The cube border is a rectangle. */
	@Inject(method = "worldborder", at = @At("RETURN"))
	private void cubism$cubeShape(CallbackInfoReturnable<Selection.Builder> cir) {
		if (this.world.getWorldBorder() instanceof CubeBorder border) {
			this.shape = border.getShape();
		}
	}

	/** A selection that the player did not change follows a new world: to its whole cube, if it is a cube level. */
	@WrapMethod(method = "world")
	private Selection.Builder cubism$followWorld(World next, Operation<Selection.Builder> original) {
		boolean unchanged = this.isDefault() || this.isWholeCube();
		Selection.Builder builder = original.call(next);
		if (unchanged && next.getWorldBorder() instanceof CubeBorder) {
			this.worldborder();
		}
		return builder;
	}

	private boolean isDefault() {
		return this.centerX == Selection.DEFAULT_CENTER_X && this.centerZ == Selection.DEFAULT_CENTER_Z && this.radiusX == Selection.DEFAULT_RADIUS
			&& this.radiusZ == Selection.DEFAULT_RADIUS && ShapeType.SQUARE.equals(this.shape);
	}

	private boolean isWholeCube() {
		return this.world.getWorldBorder() instanceof CubeBorder border && this.centerX == border.getCenter().getX()
			&& this.centerZ == border.getCenter().getZ() && this.radiusX == border.getRadiusX() && this.radiusZ == border.getRadiusZ()
			&& border.getShape().equals(this.shape);
	}
}
