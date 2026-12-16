package dev.cubism.client.render;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import dev.cubism.client.SeamClient;
import dev.cubism.worldgen.PlanetMap;
import dev.cubism.cube.SeamLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/**
 * The cube from space as a coarse mesh, for where the levels of detail draw nothing and for a game without them. The
 * heights and colors come from the server ({@link PlanetMap}). The columns stand on the flat faces where the blocks
 * stand, and the faces meet at the diagonals as the blocks do.
 */
public final class PlanetView {
	/**
	 * In the sky pass, drawn after the sun and the moon. The columns of one face stand in front of another near an edge,
	 * so the mesh tests and writes depth, in a thin band at the far end of the range, behind all terrain.
	 */
	static final RenderPipeline PIPELINE = RenderPipelines.register(planet(GpuFormat.RGBA8_UNORM, ""));
	/**
	 * Drawn after the mesh, over the same triangles, to put back the depth of open sky. Voxy, the clouds and shader packs
	 * read that depth to find the sky, and the planet is sky to them.
	 */
	static final RenderPipeline CLEAR_DEPTH = RenderPipelines.register(clearDepth(GpuFormat.RGBA8_UNORM, ""));
	/** The pipelines for the color buffer of a shader pack, which has the format that the pack asks for. */
	private static final Map<GpuFormat, RenderPipeline[]> PACK_PIPELINES = new HashMap<>();

	private static RenderPipeline planet(GpuFormat format, String suffix) {
		return RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("cubism", "pipeline/planet" + suffix))
			.withVertexShader(Identifier.fromNamespaceAndPath("cubism", "core/planet"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("cubism", "core/planet"))
			.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT), format, ColorTargetState.WRITE_ALL))
			.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
			.build();
	}

	private static RenderPipeline clearDepth(GpuFormat format, String suffix) {
		return RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("cubism", "pipeline/planet_clear_depth" + suffix))
			.withVertexShader(Identifier.fromNamespaceAndPath("cubism", "core/planet"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("cubism", "core/planet"))
			.withShaderDefine("CLEAR_DEPTH")
			.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withColorTargetState(new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_NONE))
			.withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, true))
			.build();
	}

	/** The mesh pipeline and the depth pipeline for a color buffer of this format. */
	static RenderPipeline[] pipelines(GpuFormat format) {
		if (format == GpuFormat.RGBA8_UNORM) {
			return new RenderPipeline[] {PIPELINE, CLEAR_DEPTH};
		}
		return PACK_PIPELINES.computeIfAbsent(format, f -> {
			String suffix = "_" + f.name().toLowerCase(Locale.ROOT);
			return new RenderPipeline[] {planet(f, suffix), clearDepth(f, suffix)};
		});
	}

	/** Blocks that each column top sits under the lowest of its nodes. */
	private static final int SINK = 6;

	/**
	 * The columns for a shader pack, bound by the pack properties (see IrisShaderPackMixin). The mesh writes no depth, so the
	 * clouds of the pack find where a ray meets it here. Face k of the cube frame (+X, -X, +Y, -Y, +Z, -Z) is the block of
	 * 64 by 64 texels from x = 64k. Its texels run along the two other axes in order, from -radius to +radius. Red and
	 * green hold the top of the column over the top of the face plus {@link #TEXTURE_OFFSET}, low byte first, and blue is
	 * 255 over a cold biome. Row 64 holds the edge rounding of the mesh at x 0 and the highest top at x 1, in the same
	 * two bytes.
	 */
	public static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("cubism", "dynamic/planet");
	private static final int TEXTURE_OFFSET = 1024;
	private static @Nullable DynamicTexture texture;

	private static byte @Nullable [] data;
	private static @Nullable GpuBuffer mesh;
	private static int vertices;
	private static @Nullable SeamLayout builtFor;

	private PlanetView() {}

	public static void load(byte[] bytes) {
		close();
		data = bytes;
	}

	public static void close() {
		if (mesh != null) {
			if (!mesh.isClosed()) {
				mesh.close();
			}
			mesh = null;
		}
		builtFor = null;
		vertices = 0;
	}

	public static void clear() {
		close();
		data = null;
	}

	/** The mesh buffer, built when the data or the layout is new. Null while the server has not sent the map. */
	static @Nullable GpuBuffer mesh() {
		prepare();
		return mesh != null && !mesh.isClosed() ? mesh : null;
	}

	/** Builds the mesh and the texture when the data or the layout is new. */
	static void prepare() {
		SeamLayout layout = SeamClient.layout;
		if (data == null || layout == null || (mesh != null && !mesh.isClosed() && builtFor == layout)) {
			return;
		}
		close();
		build(layout, data);
		builtFor = layout;
	}

	static int vertices() {
		return vertices;
	}

	/**
	 * Cells are columns: a flat top at one height, and a wall on each side where the next cell is lower. The terrain of a
	 * face goes on past its edge up to the diagonal, so the columns are cut by the four diagonal planes of the face, as
	 * the blocks of the world are, and each face shows the cut where it stands higher than the next face.
	 */
	private static void build(SeamLayout layout, byte[] bytes) {
		double[] bounds = PlanetMap.bounds(layout);
		int cells = bounds.length - 1;
		int faces = SeamLayout.FACES.length;
		if (bytes.length != faces * cells * cells * PlanetMap.BYTES_PER_CELL) {
			LoggerFactory.getLogger("cubism").warn("Planet map has {} bytes, expected {}", bytes.length, faces * cells * cells * PlanetMap.BYTES_PER_CELL);
			// A map of another version of the mod. Without it, this ran again each frame.
			data = null;
			return;
		}
		ByteBuffer in = ByteBuffer.wrap(bytes);
		int[][] height = new int[faces][cells * cells];
		int[][] color = new int[faces][cells * cells];
		boolean[][] cold = new boolean[faces][cells * cells];
		for (int face = 0; face < faces; face++) {
			for (int n = 0; n < cells * cells; n++) {
				height[face][n] = in.getShort();
				color[face][n] = 0xFF000000 | (in.get() & 0xFF) << 16 | (in.get() & 0xFF) << 8 | (in.get() & 0xFF);
				cold[face][n] = in.get() != 0;
			}
		}
		int radius = layout.radius;
		int[][] top = new int[faces][cells * cells];
		int lowest = Integer.MAX_VALUE;
		for (int face = 0; face < faces; face++) {
			for (int i = 0; i < cells; i++) {
				for (int j = 0; j < cells; j++) {
					// Under the real ground, so that where the terrain draws it covers the mesh, and the mesh shows only
					// where no terrain draws: the lowest of the cell and of the cells beside it that stand on this face.
					int low = height[face][i * cells + j];
					for (int d = 0; d < 4; d++) {
						int ni = i + (d == 0 ? 1 : d == 1 ? -1 : 0);
						int nj = j + (d == 2 ? 1 : d == 3 ? -1 : 0);
						if (ni >= 0 && ni < cells && nj >= 0 && nj < cells && onFace(bounds, ni, nj, height[face][ni * cells + nj], radius)) {
							low = Math.min(low, height[face][ni * cells + nj]);
						}
					}
					top[face][i * cells + j] = low - SINK;
					if (onFace(bounds, i, j, height[face][i * cells + j], radius)) {
						lowest = Math.min(lowest, low - SINK);
					}
				}
			}
		}
		fillTexture(layout, top, cold, cells, PlanetMap.extraCells(layout));
		// The cuts reach down to the lowest column. Deeper, the planet is solid and no cut shows.
		double bottom = radius + lowest - 1;
		try (ByteBufferBuilder buffer = new ByteBufferBuilder(1 << 20)) {
			BufferBuilder builder = new BufferBuilder(buffer, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			int total = 0;
			for (int face = 0; face < faces; face++) {
				int[] m = layout.rotation(face);
				for (int i = 0; i < cells; i++) {
					for (int j = 0; j < cells; j++) {
						double y = radius + top[face][i * cells + j];
						int c = color[face][i * cells + j];
						double u0 = bounds[i], u1 = bounds[i + 1], v0 = bounds[j], v1 = bounds[j + 1];
						double lo = Math.max(u0, bottom), hi = Math.min(u1, y);
						if (lo < hi) {
							total += polygon(builder, m, c, 1, -1, 0, new double[] {lo, lo, v0}, new double[] {hi, hi, v0}, new double[] {hi, hi, v1}, new double[] {lo, lo, v1});
						}
						lo = Math.max(-u1, bottom);
						hi = Math.min(-u0, y);
						if (lo < hi) {
							total += polygon(builder, m, c, -1, -1, 0, new double[] {-lo, lo, v0}, new double[] {-hi, hi, v0}, new double[] {-hi, hi, v1}, new double[] {-lo, lo, v1});
						}
						lo = Math.max(v0, bottom);
						hi = Math.min(v1, y);
						if (lo < hi) {
							total += polygon(builder, m, c, 0, -1, 1, new double[] {u0, lo, lo}, new double[] {u1, lo, lo}, new double[] {u1, hi, hi}, new double[] {u0, hi, hi});
						}
						lo = Math.max(-v1, bottom);
						hi = Math.min(-v0, y);
						if (lo < hi) {
							total += polygon(builder, m, c, 0, -1, -1, new double[] {u0, lo, -lo}, new double[] {u1, lo, -lo}, new double[] {u1, hi, -hi}, new double[] {u0, hi, -hi});
						}
					}
				}
				for (int i = 0; i < cells; i++) {
					for (int j = 0; j < cells; j++) {
						int t = top[face][i * cells + j];
						double y = radius + t;
						int c = color[face][i * cells + j];
						double u0 = bounds[i], u1 = bounds[i + 1], v0 = bounds[j], v1 = bounds[j + 1];
						total += polygon(builder, m, c, 0, 1, 0, new double[] {u0, y, v0}, new double[] {u0, y, v1}, new double[] {u1, y, v1}, new double[] {u1, y, v0});
						if (i + 1 < cells && top[face][(i + 1) * cells + j] < t) {
							double low = radius + top[face][(i + 1) * cells + j];
							total += polygon(builder, m, c, 1, 0, 0, new double[] {u1, low, v0}, new double[] {u1, y, v0}, new double[] {u1, y, v1}, new double[] {u1, low, v1});
						}
						if (i > 0 && top[face][(i - 1) * cells + j] < t) {
							double low = radius + top[face][(i - 1) * cells + j];
							total += polygon(builder, m, c, -1, 0, 0, new double[] {u0, low, v0}, new double[] {u0, y, v0}, new double[] {u0, y, v1}, new double[] {u0, low, v1});
						}
						if (j + 1 < cells && top[face][i * cells + j + 1] < t) {
							double low = radius + top[face][i * cells + j + 1];
							total += polygon(builder, m, c, 0, 0, 1, new double[] {u0, low, v1}, new double[] {u0, y, v1}, new double[] {u1, y, v1}, new double[] {u1, low, v1});
						}
						if (j > 0 && top[face][i * cells + j - 1] < t) {
							double low = radius + top[face][i * cells + j - 1];
							total += polygon(builder, m, c, 0, 0, -1, new double[] {u0, low, v0}, new double[] {u0, y, v0}, new double[] {u1, y, v0}, new double[] {u1, low, v0});
						}
					}
				}
			}
			try (MeshData data = builder.buildOrThrow()) {
				mesh = RenderSystem.getDevice().createBuffer(() -> "Cube planet", 32, data.vertexBuffer());
				vertices = total;
			}
		}
	}

	/** Whether the column of a cell stands on its face: its top is inside the diagonals of the face. */
	private static boolean onFace(double[] bounds, int i, int j, int height, int radius) {
		double u = (bounds[i] + bounds[i + 1]) / 2.0;
		double v = (bounds[j] + bounds[j + 1]) / 2.0;
		return Math.max(Math.abs(u), Math.abs(v)) <= radius + height;
	}

	/**
	 * A polygon in the frame of a face (u, height from the cube center, v), cut to the part on the face, where
	 * {@code |u|} and {@code |v|} are at most the height, as the diagonals cut the blocks. It is wound to face
	 * {@code (nu, ny, nv)}, the outside, so that culling keeps it toward the camera.
	 */
	private static int polygon(BufferBuilder builder, int[] m, int color, double nu, double ny, double nv, double[]... corners) {
		List<double[]> points = new ArrayList<>(List.of(corners));
		for (int plane = 0; plane < 4 && points.size() >= 3; plane++) {
			points = clip(points, plane < 2 ? 0 : 2, plane % 2 == 0 ? 1.0 : -1.0);
		}
		if (points.size() < 3) {
			return 0;
		}
		double su = 0.0, sy = 0.0, sv = 0.0;
		for (int k = 0; k < points.size(); k++) {
			double[] a = points.get(k);
			double[] b = points.get((k + 1) % points.size());
			su += (a[1] - b[1]) * (a[2] + b[2]);
			sy += (a[2] - b[2]) * (a[0] + b[0]);
			sv += (a[0] - b[0]) * (a[1] + b[1]);
		}
		if (su * nu + sy * ny + sv * nv < 0.0) {
			Collections.reverse(points);
		}
		int count = 0;
		for (int k = 1; k + 1 < points.size(); k++) {
			count += emit(builder, m, color, points.get(0), points.get(k), points.get(k + 1));
		}
		return count;
	}

	/** The part of a convex polygon where the height is at least {@code sign} times the coordinate {@code axis}. */
	private static List<double[]> clip(List<double[]> points, int axis, double sign) {
		List<double[]> out = new ArrayList<>(points.size() + 1);
		for (int k = 0; k < points.size(); k++) {
			double[] a = points.get(k);
			double[] b = points.get((k + 1) % points.size());
			double fa = a[1] - sign * a[axis];
			double fb = b[1] - sign * b[axis];
			if (fa >= 0.0) {
				out.add(a);
			}
			if ((fa < 0.0) != (fb < 0.0)) {
				double t = fa / (fa - fb);
				out.add(new double[] {a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), a[2] + t * (b[2] - a[2])});
			}
		}
		return out;
	}

	/** From the cells of the face only, without the cells past its edges. */
	private static void fillTexture(SeamLayout layout, int[][] top, boolean[][] cellCold, int grid, int extra) {
		int cells = PlanetMap.CELLS;
		DynamicTexture target = texture;
		if (target == null) {
			target = new DynamicTexture(() -> "Cube planet columns", cells * SeamLayout.FACES.length, cells + 1, false);
			Minecraft.getInstance().getTextureManager().register(TEXTURE, target);
			texture = target;
		}
		int radius = layout.radius;
		int highest = Integer.MIN_VALUE;
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			int[] m = layout.rotation(face);
			for (int i = 0; i < cells; i++) {
				double u = -radius + 2.0 * radius * (i + 0.5) / cells;
				for (int j = 0; j < cells; j++) {
					double v = -radius + 2.0 * radius * (j + 0.5) / cells;
					double[] c = {m[0] * u + m[1] * radius + m[2] * v, m[3] * u + m[4] * radius + m[5] * v, m[6] * u + m[7] * radius + m[8] * v};
					int axis = Math.abs(c[0]) >= Math.abs(c[1]) && Math.abs(c[0]) >= Math.abs(c[2]) ? 0 : Math.abs(c[1]) >= Math.abs(c[2]) ? 1 : 2;
					int x = (axis * 2 + (c[axis] < 0.0 ? 1 : 0)) * cells + texel(c[axis == 0 ? 1 : 0], radius);
					int y = texel(c[axis == 2 ? 1 : 2], radius);
					int cell = (i + extra) * grid + j + extra;
					int height = top[face][cell];
					highest = Math.max(highest, height);
					target.getPixels().setPixel(x, y, packed(height, cellCold[face][cell]));
				}
			}
		}
		target.getPixels().setPixel(0, cells, packed(layout.edgeRounding(), false));
		target.getPixels().setPixel(1, cells, packed(highest, false));
		target.upload();
	}

	private static int texel(double along, int radius) {
		return Mth.clamp((int) Math.floor((along + radius) / (2.0 * radius) * PlanetMap.CELLS), 0, PlanetMap.CELLS - 1);
	}

	private static int packed(int value, boolean cold) {
		int stored = Mth.clamp(value + TEXTURE_OFFSET, 0, 0xFFFF);
		return 0xFF000000 | (stored & 0xFF) << 16 | (stored >> 8) << 8 | (cold ? 0xFF : 0);
	}

	private static int emit(BufferBuilder builder, int[] m, int color, double[]... points) {
		for (double[] p : points) {
			builder.addVertex((float) (m[0] * p[0] + m[1] * p[1] + m[2] * p[2]), (float) (m[3] * p[0] + m[4] * p[1] + m[5] * p[2]),
				(float) (m[6] * p[0] + m[7] * p[1] + m[8] * p[2])).setColor(color);
		}
		return points.length;
	}
}
