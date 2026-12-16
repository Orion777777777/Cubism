package dev.cubism.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamInteraction;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Vanilla cloud layers, one per face, that fold over the edges of the cube. Each layer stops at the wedge of its face.
 * The camera face and its four neighbors draw, each turned into the frame of the camera face like the chunks of the
 * seam.
 *
 * <p>As in vanilla, one pattern of cells pans across the sky and never changes shape. It runs like a belt around the X
 * axis of the cube: cut the cloud shell with a plane of constant X, and on the faces UP, SOUTH, DOWN and NORTH the cut
 * is a square loop that the clouds slide along. The pattern is the belt unrolled: its rows go along X, and its columns
 * go along the loop, which wraps. The belt lines up across its four edges. EAST continues the pattern of UP over their
 * edge, and WEST continues DOWN, so the two move in opposite directions. Each lines up with the belt on that one edge
 * only. On every face the cell grid slides with the pattern, as vanilla slides its grid.
 *
 * <p>All state is used on the render thread only.
 */
public final class CubeClouds {
	public record Placement(int face, Matrix4f rotation, Vector3f cameraInFace) {}

	private static final int CELL = 12;
	/** Cells per side of the grid of a layer. A face at the cloud height is about 54 cells wide. */
	private static final int SIZE = 64;
	/** Vanilla clouds move this many blocks per tick. */
	private static final double SPEED = 0.03;
	/** The part of the pattern that is cloud. */
	private static final double COVERAGE = 0.27;
	private static final long PATTERN_SEED = 0x636C6F7564L;
	/** The faces turn into each other about the center of the local block (0, 0, 0), not about its corner. */
	private static final double CENTER = 0.5;
	/** Thickness of a cloud in fancy mode, as in vanilla. */
	private static final float THICKNESS = 4.0F;
	private static final float ALPHA = 0.8F;
	private static final float SHADE_TOP = 1.0F;
	private static final float SHADE_BOTTOM = 0.7F;
	private static final float SHADE_X = 0.9F;
	private static final float SHADE_Z = 0.8F;
	private static final ResourceLocation WHITE_TEXTURE = ResourceLocation.fromNamespaceAndPath("cubism", "clouds_white");

	private static final FaceLayer[] LAYERS = new FaceLayer[SeamLayout.FACES.length];
	private static final List<FaceLayer> SHOWN = new ArrayList<>();
	private static @Nullable DynamicTexture whiteTexture;

	/** The cloud cells of the unrolled belt: rows along X from {@link #firstRow}, columns along the loop. */
	private static boolean @Nullable [][] pattern;
	private static int firstRow;

	private CubeClouds() {}

	/** True while the cube draws its own layers in place of the one layer of vanilla. */
	public static boolean active() {
		return !SHOWN.isEmpty();
	}

	public static @Nullable Placement placement(int face) {
		FaceLayer layer = LAYERS[face];
		return layer == null ? null : layer.placement;
	}

	/**
	 * Prepares the layers for the frame. Returns false outside the cube, where the vanilla layer draws.
	 *
	 * @param color     the cloud color, {@code level.getCloudColor(partialTicks)}
	 * @param bottomY   the height of the underside of the clouds, {@code level.effects().getCloudHeight()}
	 * @param gameTime  {@code level.getGameTime()}
	 */
	public static boolean prepare(
			@Nullable SeamLayout layout, Vec3 color, CloudStatus status, float bottomY, Vec3 cameraPos, long gameTime, float partialTicks
	) {
		SHOWN.clear();
		if (layout == null) {
			return false;
		}
		// The loop at the cloud height must be a whole number of cells long, so that the pattern wraps on itself.
		// That needs a height in steps of 1.5 blocks over the center.
		double height = Math.round((bottomY - layout.centerY - CENTER) / 1.5) * 1.5;
		int loopCells = (int) Math.round(8.0 * height / CELL);
		// EAST and WEST continue the rows past the belt, as far as three times the height.
		int rows = 2 * Mth.ceil(3.0 * height / CELL) + 2;
		boolean[][] cells = pattern;
		if (cells == null || cells.length != rows || cells[0].length != loopCells) {
			cells = buildPattern(rows, loopCells);
			pattern = cells;
			firstRow = -rows / 2;
			for (FaceLayer layer : LAYERS) {
				if (layer != null) {
					layer.invalidate();
				}
			}
		}
		int cameraFace = layout.regionOfX(Mth.floor(cameraPos.x));
		long loopTicks = Math.round(8.0 * height / SPEED);
		double drift = (Math.floorMod(gameTime, loopTicks) + partialTicks) * SPEED;

		for (int face = 0; face < LAYERS.length; face++) {
			FaceLayer layer = LAYERS[face];
			if (layer == null) {
				layer = new FaceLayer(face);
				LAYERS[face] = layer;
			}
			layer.prepare(layout, cameraFace, cameraPos, height, drift, cells, color, status);
			SHOWN.add(layer);
		}
		return true;
	}

	/**
	 * Draws the prepared layers. Call it in place of the rest of renderClouds. {@code poseStack} is the one vanilla
	 * receives, with the rotation of the camera.
	 */
	public static void render(PoseStack poseStack, Matrix4f projectionMatrix) {
		if (SHOWN.isEmpty()) {
			return;
		}
		ShaderInstance shader = GameRenderer.getPositionTexColorShader();
		if (shader == null) {
			return;
		}
		RenderSystem.disableCull();
		RenderSystem.enableBlend();
		RenderSystem.enableDepthTest();
		RenderSystem.blendFuncSeparate(
				GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
				GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA
		);
		RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
		RenderSystem.setShaderTexture(0, whiteTexture());
		FogRenderer.levelFogColor();
		for (FaceLayer layer : SHOWN) {
			layer.render(poseStack, projectionMatrix, shader);
		}
		RenderSystem.colorMask(true, true, true, true);
		RenderSystem.enableCull();
		RenderSystem.disableBlend();
		RenderSystem.defaultBlendFunc();
	}

	public static void close() {
		for (int face = 0; face < LAYERS.length; face++) {
			if (LAYERS[face] != null) {
				LAYERS[face].close();
				LAYERS[face] = null;
			}
		}
		if (whiteTexture != null) {
			Minecraft.getInstance().getTextureManager().release(WHITE_TEXTURE);
			whiteTexture = null;
		}
		SHOWN.clear();
	}

	/** An opaque white texture: the vanilla cloud shader multiplies its color by the color of the vertices. */
	private static ResourceLocation whiteTexture() {
		if (whiteTexture == null) {
			DynamicTexture texture = new DynamicTexture(1, 1, false);
			NativeImage image = texture.getPixels();
			if (image != null) {
				image.setPixelRGBA(0, 0, 0xFFFFFFFF);
			}
			texture.upload();
			Minecraft.getInstance().getTextureManager().register(WHITE_TEXTURE, texture);
			whiteTexture = texture;
		}
		return WHITE_TEXTURE;
	}

	/**
	 * The cloud layer of one face. It keeps the cells of its grid, which it recomputes only when the grid jumps by a
	 * cell, and rebuilds the geometry every frame, clipped to the square of its face, since the grid slides under that
	 * square.
	 */
	private static final class FaceLayer implements AutoCloseable {
		private final int face;
		/** The cells of the grid: (a, b) spans local X from 12a + shiftX and local Z from 12b + shiftZ. */
		private final boolean[] cloud = new boolean[SIZE * SIZE];
		/** What the cells show, to recompute them only when that changes. */
		private long cellsKey = Long.MIN_VALUE;
		private @Nullable VertexBuffer buffer;

		private @Nullable Placement placement;
		private Matrix4f rotation = new Matrix4f();
		private final Vector3f cameraInFace = new Vector3f();
		private float height;
		private double shiftX;
		private double shiftZ;
		private int firstX;
		private int firstZ;
		private boolean fancy;
		private float red;
		private float green;
		private float blue;

		private FaceLayer(int face) {
			this.face = face;
		}

		void invalidate() {
			cellsKey = Long.MIN_VALUE;
		}

		void prepare(
				SeamLayout layout, int cameraFace, Vec3 cameraPos, double height, double drift, boolean[][] cells, Vec3 color, CloudStatus status
		) {
			int[] toCamera = layout.motion(face, cameraFace);
			Vec3 camera = SeamInteraction.move(layout.motion(cameraFace, face), cameraPos);
			double localX = camera.x - layout.offsetX(face);
			double localZ = camera.z;
			int[] m = layout.rotation(face);
			// Each local axis runs along one pattern axis. The grid shifts so that its cell borders fall on the cell
			// borders of the pattern, which slide with the drift along the loop.
			double[] origin = patternAt(m, height, 0.0, 0.0);
			double[] alongX = patternAt(m, height, 1.0, 0.0);
			double[] alongZ = patternAt(m, height, 0.0, 1.0);
			shiftX = gridShift(origin, alongX, drift);
			shiftZ = gridShift(origin, alongZ, drift);
			firstX = Mth.floor((-height - CELL - shiftX) / CELL);
			firstZ = Mth.floor((-height - CELL - shiftZ) / CELL);
			long key = ((long) firstX << 32) ^ (firstZ & 0xFFFFFFFFL);
			if (key != cellsKey) {
				cellsKey = key;
				fillCells(m, height, drift, cells);
			}

			this.height = (float) height;
			this.fancy = status == CloudStatus.FANCY;
			this.red = (float) color.x;
			this.green = (float) color.y;
			this.blue = (float) color.z;
			this.rotation = new Matrix4f(
					toCamera[0], toCamera[3], toCamera[6], 0,
					toCamera[1], toCamera[4], toCamera[7], 0,
					toCamera[2], toCamera[5], toCamera[8], 0,
					0, 0, 0, 1
			);
			this.cameraInFace.set((float) (localX - CENTER), (float) (camera.y - layout.centerY - CENTER), (float) (localZ - CENTER));
			this.placement = new Placement(face, rotation, new Vector3f(cameraInFace));
		}

		private void fillCells(int[] m, double height, double drift, boolean[][] cells) {
			for (int b = firstZ; b < firstZ + SIZE; b++) {
				for (int a = firstX; a < firstX + SIZE; a++) {
					double[] center = patternAt(m, height, a * CELL + CELL / 2.0 + shiftX, b * CELL + CELL / 2.0 + shiftZ);
					cloud[index(a, b)] = cell(cells, Mth.floor(center[0] / CELL), Mth.floor((center[1] - drift) / CELL));
				}
			}
		}

		void render(PoseStack poseStack, Matrix4f projectionMatrix, ShaderInstance shader) {
			MeshData mesh = buildMesh();
			if (mesh == null) {
				return;
			}
			if (buffer == null) {
				buffer = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
			}
			buffer.bind();
			buffer.upload(mesh);
			// Face frame -> frame of the camera face -> view frame, with the camera at the origin.
			Matrix4f modelView = new Matrix4f(poseStack.last().pose())
					.mul(rotation)
					.translate(-cameraInFace.x, -cameraInFace.y, -cameraInFace.z);
			// As in vanilla, fancy mode first fills the depth alone, so that the inside of a cloud is not seen.
			for (int pass = fancy ? 0 : 1; pass < 2; pass++) {
				RenderSystem.colorMask(pass == 1, pass == 1, pass == 1, pass == 1);
				buffer.drawWithShader(modelView, projectionMatrix, shader);
			}
			VertexBuffer.unbind();
		}

		/**
		 * The geometry of the cells, in the frame of the face measured from the center of the local block, clipped to
		 * the square of the face, whose half-width is the height. Only the faces visible from outside are emitted.
		 */
		private @Nullable MeshData buildMesh() {
			BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL);
			float limit = height;
			float top = height + THICKNESS;
			for (int b = firstZ; b < firstZ + SIZE; b++) {
				float z0 = (float) (b * CELL + shiftZ - CENTER);
				float z1 = z0 + CELL;
				float cz0 = Math.max(z0, -limit);
				float cz1 = Math.min(z1, limit);
				if (cz0 >= cz1) {
					continue;
				}
				for (int a = firstX; a < firstX + SIZE; a++) {
					if (!cloud[index(a, b)]) {
						continue;
					}
					float x0 = (float) (a * CELL + shiftX - CENTER);
					float x1 = x0 + CELL;
					float cx0 = Math.max(x0, -limit);
					float cx1 = Math.min(x1, limit);
					if (cx0 >= cx1) {
						continue;
					}
					horizontal(builder, cx0, cx1, cz0, cz1, height, SHADE_BOTTOM, -1.0F);
					if (!fancy) {
						continue;
					}
					horizontal(builder, cx0, cx1, cz0, cz1, top, SHADE_TOP, 1.0F);
					if (!cloud[index(a - 1, b)] && x0 >= -limit) {
						wallX(builder, x0, cz0, cz1, height, top, -1.0F);
					}
					if (!cloud[index(a + 1, b)] && x1 <= limit) {
						wallX(builder, x1, cz0, cz1, height, top, 1.0F);
					}
					if (!cloud[index(a, b - 1)] && z0 >= -limit) {
						wallZ(builder, z0, cx0, cx1, height, top, -1.0F);
					}
					if (!cloud[index(a, b + 1)] && z1 <= limit) {
						wallZ(builder, z1, cx0, cx1, height, top, 1.0F);
					}
				}
			}
			return builder.build();
		}

		private void horizontal(BufferBuilder builder, float x0, float x1, float z0, float z1, float y, float shade, float normalY) {
			vertex(builder, x0, y, z0, shade, 0.0F, normalY, 0.0F);
			vertex(builder, x0, y, z1, shade, 0.0F, normalY, 0.0F);
			vertex(builder, x1, y, z1, shade, 0.0F, normalY, 0.0F);
			vertex(builder, x1, y, z0, shade, 0.0F, normalY, 0.0F);
		}

		private void wallX(BufferBuilder builder, float x, float z0, float z1, float y0, float y1, float normalX) {
			vertex(builder, x, y0, z0, SHADE_X, normalX, 0.0F, 0.0F);
			vertex(builder, x, y0, z1, SHADE_X, normalX, 0.0F, 0.0F);
			vertex(builder, x, y1, z1, SHADE_X, normalX, 0.0F, 0.0F);
			vertex(builder, x, y1, z0, SHADE_X, normalX, 0.0F, 0.0F);
		}

		private void wallZ(BufferBuilder builder, float z, float x0, float x1, float y0, float y1, float normalZ) {
			vertex(builder, x0, y0, z, SHADE_Z, 0.0F, 0.0F, normalZ);
			vertex(builder, x1, y0, z, SHADE_Z, 0.0F, 0.0F, normalZ);
			vertex(builder, x1, y1, z, SHADE_Z, 0.0F, 0.0F, normalZ);
			vertex(builder, x0, y1, z, SHADE_Z, 0.0F, 0.0F, normalZ);
		}

		private void vertex(BufferBuilder builder, float x, float y, float z, float shade, float nx, float ny, float nz) {
			builder.addVertex(x, y, z).setUv(0.5F, 0.5F).setColor(red * shade, green * shade, blue * shade, ALPHA).setNormal(nx, ny, nz);
		}

		@Override
		public void close() {
			if (buffer != null) {
				buffer.close();
				buffer = null;
			}
			invalidate();
		}
	}

	/**
	 * The pattern position of a point of the cloud layer of a face, from its local X and Z: the row coordinate, then
	 * the distance along the loop. On the belt the row coordinate is cube X, and the loop distance is zero at the center
	 * of UP and grows by twice the height per face, in the direction of X cross the face normal. A cap continues the
	 * rows of its belt face past their shared edge, with the same loop distance.
	 */
	private static double[] patternAt(int[] m, double height, double localX, double localZ) {
		double x = localX - CENTER;
		double z = localZ - CENTER;
		double cubeX = m[0] * x + m[1] * height + m[2] * z;
		double cubeY = m[3] * x + m[4] * height + m[5] * z;
		double cubeZ = m[6] * x + m[7] * height + m[8] * z;
		if (m[1] == 1) {
			return new double[] {2.0 * height - cubeY, cubeZ};
		}
		if (m[1] == -1) {
			return new double[] {-2.0 * height - cubeY, 4.0 * height - cubeZ};
		}
		double loopCenter = m[4] == 1 ? 0.0 : m[7] == 1 ? 2.0 * height : m[4] == -1 ? 4.0 * height : 6.0 * height;
		return new double[] {cubeX, loopCenter - m[7] * cubeY + m[4] * cubeZ};
	}

	/** The shift of the grid along one local axis, which runs along either the rows or the loop of the pattern. */
	private static double gridShift(double[] origin, double[] step, double drift) {
		double loop = step[1] - origin[1];
		return loop != 0.0 ? loop * (drift - origin[1]) : -(step[0] - origin[0]) * origin[0];
	}

	private static boolean cell(boolean[][] cells, int row, int column) {
		int i = row - firstRow;
		return i >= 0 && i < cells.length && cells[i][Math.floorMod(column, cells[i].length)];
	}

	private static int index(int x, int z) {
		return Math.floorMod(x, SIZE) + Math.floorMod(z, SIZE) * SIZE;
	}

	/**
	 * Clumps of short bars, longer along the loop than across it, like the clouds of the vanilla texture, which are
	 * longer along their motion.
	 */
	private static boolean[][] buildPattern(int rows, int columns) {
		RandomSource random = RandomSource.create(PATTERN_SEED);
		boolean[][] cells = new boolean[rows][columns];
		int filled = 0;
		int target = (int) (COVERAGE * rows * columns);
		while (filled < target) {
			int centerRow = random.nextInt(rows);
			int centerColumn = random.nextInt(columns);
			double spreadRow = 0.7 + random.nextDouble() * 1.5;
			double spreadColumn = spreadRow * (1.8 + random.nextDouble() * 0.8);
			int bars = 4 + random.nextInt(13);
			for (int bar = 0; bar < bars; bar++) {
				int row0 = (int) Math.round(centerRow + random.nextGaussian() * spreadRow);
				int column0 = (int) Math.round(centerColumn + random.nextGaussian() * spreadColumn);
				int thickness = 2 + random.nextInt(2);
				int length = 3 + random.nextInt(5);
				for (int row = row0; row < row0 + thickness; row++) {
					if (row < 0 || row >= rows) {
						continue;
					}
					for (int column = column0 - length / 2; column < column0 - length / 2 + length; column++) {
						int wrapped = Math.floorMod(column, columns);
						if (!cells[row][wrapped]) {
							cells[row][wrapped] = true;
							filled++;
						}
					}
				}
			}
		}
		return cells;
	}
}