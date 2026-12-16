package dev.cubism.compat.chunky;

import dev.cubism.cube.SeamLayout;
import org.popcraft.chunky.platform.Border;
import org.popcraft.chunky.platform.util.Vector2;
import org.popcraft.chunky.shape.ShapeType;

/**
 * The border that Chunky reads for a cube level: the rectangle of the six face regions along +X in storage. Chunky
 * centers a selection on a chunk, so it also takes one row of chunks past the rectangle on two sides. These chunks touch
 * no face region and generate empty, see {@link SeamLayout#emptyChunk}.
 */
public record CubeBorder(SeamLayout layout) implements Border {
	@Override
	public Vector2 getCenter() {
		return Vector2.of(this.layout.offsetX(0) - this.layout.spacing / 2.0 + this.getRadiusX(), 0.0);
	}

	@Override
	public double getRadiusX() {
		return SeamLayout.FACES.length * this.layout.spacing / 2.0;
	}

	@Override
	public double getRadiusZ() {
		return this.layout.spacing / 2.0;
	}

	@Override
	public String getShape() {
		return ShapeType.RECTANGLE;
	}
}
