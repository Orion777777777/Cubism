package dev.cubism.client.compat.distanthorizons;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.iris.IrisFaceUniforms;
import dev.cubism.client.compat.sodium.FaceLightBlend;
import dev.cubism.client.render.FaceLightmaps;
import dev.cubism.compat.distanthorizons.DhCube;
import dev.cubism.cube.SeamLayout;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import java.util.ArrayList;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;
import java.util.function.Consumer;
import org.joml.Matrix4f;

/**
 * Distant Horizons on the cube. DH draws its LODs where they lie in storage, where the face regions sit side by side.
 * Like the folded faces of Sodium, the LODs of each face draw from the position that the camera would have in that
 * face, with the turn that carries the face to the camera face. A LOD section can be wider than the gap between two
 * faces, so a face draws every section that reaches into its region, and the terrain shader drops what lies outside it.
 * Only load this class when DH is present.
 */
public final class DhFaces {
	private static final Logger LOGGER = LoggerFactory.getLogger("cubism");
	private static final int FACES = SeamLayout.FACES.length;
	private static final float FAR = 1.0E30F;
	/** The region of the face that draws, in storage X and Z relative to the camera in that face: min X, max X, min Z, max Z. */
	private static final float[] REGION = {-FAR, FAR, -FAR, FAR};
	/**
	 * The folded camera relative to the center of the face that draws, and the width of the light blend at its edges, as
	 * in TerrainShaderPatch. The width is 0 outside the faces, which turns the blend off.
	 */
	private static final float[] BLEND = new float[4];
	/** The camera of the last frame, in storage, for the thread that picks the detail of the LODs. */
	private static volatile double cameraX = Double.NaN, cameraY, cameraZ;
	/** The face that draws now, or -1. */
	private static int face = -1;
	/** The camera as it stands in the face that draws now, for the terrain of Iris. */
	private static @Nullable Vec3 foldedCamera;

	private DhFaces() {
	}

	/** Draws the buffers once per face, each face with its own camera and matrix. */
	public static void draw(SeamLayout layout, RenderParam param, IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> buffers,
			Consumer<IDhApiReadOnlyList<IDhApiTerrainBufferContainer>> drawFace) {
		List<List<IDhApiTerrainBufferContainer>> byFace = new ArrayList<>(FACES);
		for (int f = 0; f < FACES; f++) {
			byFace.add(new ArrayList<>());
		}
		for (int i = 0; i < buffers.size(); i++) {
			IDhApiTerrainBufferContainer buffer = buffers.get(i);
			int minX = buffer.getMinCornerBlockPos().x;
			int maxX = minX + (1 << buffer.getDetailLevel());
			for (int f = 0; f < FACES; f++) {
				int regionMin = layout.offsetX(f) - layout.spacing / 2;
				if (minX < regionMin + layout.spacing && maxX > regionMin) {
					byFace.get(f).add(buffer);
				}
			}
		}
		DhVec3d camera = param.exactCameraPosition;
		cameraY = camera.y;
		cameraZ = camera.z;
		cameraX = camera.x;
		DhApiMat4f matrix = param.dhMvmProjMatrix;
		DhApiMat4f original = new DhApiMat4f(matrix);
		Matrix4f base = toJoml(original);
		int primary = layout.regionOfX((int) Math.floor(camera.x));
		boolean iris = SeamClient.IRIS;
		try {
			for (int f = 0; f < FACES; f++) {
				List<IDhApiTerrainBufferContainer> list = byFace.get(f);
				if (list.isEmpty()) {
					continue;
				}
				int[] m = layout.motion(f, primary);
				// The camera as it stands in face f: the inverse of the motion that carries the face to the camera face.
				double cx = camera.x - m[9], cy = camera.y - m[10], cz = camera.z - m[11];
				DhVec3d folded = new DhVec3d(
					m[0] * cx + m[3] * cy + m[6] * cz,
					m[1] * cx + m[4] * cy + m[7] * cz,
					m[2] * cx + m[5] * cy + m[8] * cz);
				param.exactCameraPosition = folded;
				int half = layout.spacing / 2;
				REGION[0] = (float) (layout.offsetX(f) - half - folded.x);
				REGION[1] = (float) (layout.offsetX(f) + half - folded.x);
				REGION[2] = (float) (-half - folded.z);
				REGION[3] = (float) (half - folded.z);
				BLEND[0] = (float) (folded.x - layout.offsetX(f));
				BLEND[1] = (float) (folded.y - layout.centerY);
				BLEND[2] = (float) folded.z;
				BLEND[3] = FaceLightmaps.ready() ? FaceLightBlend.WIDTH : 0.0F;
				Matrix4f turn = new Matrix4f(m[0], m[3], m[6], 0, m[1], m[4], m[7], 0, m[2], m[5], m[8], 0, 0, 0, 0, 1);
				fromJoml(new Matrix4f(base).mul(turn), matrix);
				face = f;
				foldedCamera = new Vec3(folded.x, folded.y, folded.z);
				if (iris) {
					// The terrain programs of a shader pack take the frame from the pack uniforms, as the folded faces of Sodium do.
					IrisFaceUniforms.beginFace(m);
				}
				drawFace.accept(new IDhApiReadOnlyList<>() {
					@Override
					public IDhApiTerrainBufferContainer get(int index) {
						return list.get(index);
					}

					@Override
					public int size() {
						return list.size();
					}
				});
			}
		} finally {
			if (iris) {
				IrisFaceUniforms.endFaces();
			}
			face = -1;
			foldedCamera = null;
			REGION[0] = REGION[2] = -FAR;
			REGION[1] = REGION[3] = FAR;
			BLEND[3] = 0.0F;
			param.exactCameraPosition = camera;
			fromJoml(toJoml(original), matrix);
		}
	}

	/**
	 * The distance on the cube from the camera to the LOD column {@code x z}: the column, at the surface of its face, turned
	 * into the camera face. NaN before the first frame and outside the faces.
	 */
	public static double distance(SeamLayout layout, int x, int z) {
		double camX = cameraX;
		return Double.isNaN(camX) ? Double.NaN : DhCube.distance(layout, camX, cameraY, cameraZ, x, z);
	}

	/** The camera of the last frame, to hold one position through a sort. Null before the first frame. */
	public static double @Nullable [] camera() {
		double camX = cameraX;
		return Double.isNaN(camX) ? null : new double[] {camX, cameraY, cameraZ};
	}

	/**
	 * The center of the LOD tree: the middle of the row of faces when the tree is wide enough to hold the row or the camera
	 * is in space, which lies far from the row in storage, else {@code pos}.
	 */
	public static DhBlockPos2D treeCenter(SeamLayout layout, DhBlockPos2D pos, int diameter) {
		int first = layout.offsetX(0), last = layout.offsetX(FACES - 1);
		boolean wide = diameter >= last - first + layout.spacing;
		return wide || layout.regionOfX(pos.x) == SeamLayout.SPACE ? new DhBlockPos2D((first + last) / 2, 0) : pos;
	}

	public static int face() {
		return face;
	}

	/** The camera position for the face that draws now, or {@code camera} outside the faces. */
	public static Vec3 camera(Vec3 camera) {
		Vec3 folded = foldedCamera;
		return folded == null ? camera : folded;
	}

	public static float[] region() {
		return REGION;
	}

	public static float[] blend() {
		return BLEND;
	}

	/**
	 * Clips the terrain of DH to the region of the face that draws. The vertex shader passes the storage X and Z of each
	 * vertex relative to the camera, before the curvature of DH bends them, and the fragment shader drops the pixels
	 * outside the region. Outside the cube the region holds everything.
	 */
	public static String patchShader(Identifier location, String source) {
		if (source == null || !location.getNamespace().equals("distanthorizons")) {
			return source;
		}
		String path = location.getPath();
		if (path.equals("shaders/terrain/blaze/vert.vsh")) {
			source = replaceOnce(path, source, "    mat4 uCombinedMatrix;\n};", "    mat4 uCombinedMatrix;\n    vec4 cubismRegion;\n    vec4 cubismBlend;\n};");
			source = replaceOnce(path, source, "uniform sampler2D uLightMap;",
				"uniform sampler2D uLightMap;\nuniform sampler2D cubismLightTex1;\nuniform sampler2D cubismLightTex2;\nuniform sampler2D cubismLightTex3;\nuniform sampler2D cubismLightTex4;");
			// The light of the face blends into the lightmaps of the four faces across its edges, as the terrain of Sodium does, see TerrainShaderPatch.
			source = replaceOnce(path, source, "    vertexColor = vec4(texture(uLightMap, vec2(skyLight, blockLight)).xyz, 1.0);", """
				    vec2 cubismLightCoord = vec2(skyLight, blockLight);
				    vec4 cubismLight = texture(uLightMap, cubismLightCoord);
				    if (cubismBlend.w > 0.0)
				    {
				        vec4 cubismWeights = 0.5 * (1.0 - clamp(vec4(
				            cubismLocal.y - cubismLocal.x, cubismLocal.y + cubismLocal.x,
				            cubismLocal.y - cubismLocal.z, cubismLocal.y + cubismLocal.z) / cubismBlend.w, 0.0, 1.0));
				        float cubismTotal = cubismWeights.x + cubismWeights.y + cubismWeights.z + cubismWeights.w;
				        if (cubismTotal > 0.0)
				        {
				            vec4 cubismOther = texture(cubismLightTex1, cubismLightCoord) * cubismWeights.x
				                + texture(cubismLightTex2, cubismLightCoord) * cubismWeights.y
				                + texture(cubismLightTex3, cubismLightCoord) * cubismWeights.z
				                + texture(cubismLightTex4, cubismLightCoord) * cubismWeights.w;
				            float cubismOwn = 1.0 - max(max(cubismWeights.x, cubismWeights.y), max(cubismWeights.z, cubismWeights.w));
				            cubismLight = (cubismLight * cubismOwn + cubismOther) / (cubismOwn + cubismTotal);
				        }
				    }
				    vertexColor = vec4(cubismLight.xyz, 1.0);""");
			source = replaceOnce(path, source, "layout(location = 8) flat out uint vUsesModelUv;",
				"layout(location = 8) flat out uint vUsesModelUv;\nlayout(location = 9) flat out vec4 vCubismRegion;\nlayout(location = 10) out vec2 vCubismXZ;");
			return replaceOnce(path, source, "    // apply the earth curvature if needed",
				"    vCubismRegion = cubismRegion;\n    vCubismXZ = vertexWorldPos.xz;\n    vec3 cubismLocal = cubismBlend.xyz + vertexWorldPos;\n\n    // apply the earth curvature if needed");
		}
		if (path.equals("shaders/terrain/blaze/frag.fsh")) {
			source = replaceOnce(path, source, "layout(location = 8) flat in uint vUsesModelUv;",
				"layout(location = 8) flat in uint vUsesModelUv;\nlayout(location = 9) flat in vec4 vCubismRegion;\nlayout(location = 10) in vec2 vCubismXZ;");
			return replaceOnce(path, source, "void main()\n{", """
				void main()
				{
				    if (vCubismXZ.x < vCubismRegion.x || vCubismXZ.x >= vCubismRegion.y || vCubismXZ.y < vCubismRegion.z || vCubismXZ.y >= vCubismRegion.w)
				    {
				        discard;
				    }""");
		}
		if (path.equals("shaders/fade/blaze/vanilla_fade.fsh")) {
			source = replaceOnce(path, source, "    bool uDepthIsZeroToPositiveOne;\n};", "    bool uDepthIsZeroToPositiveOne;\n    float cubismCube;\n};");
			// The fade takes every vanilla pixel far off as terrain at the end of the render distance and paints the LOD
			// behind it over it. On the cube the clouds of the next faces hang below the horizon, in front of the folded
			// LODs of those faces, so they were painted over. A vanilla pixel far in front of the LOD behind it stays.
			return replaceOnce(path, source, "    else if (isGround)\n    {", """
				    else if (isGround && cubismCube > 0.5 && length(dhVertexWorldPos) > 1.25 * length(calcViewPosition(mcFragmentDepth, uMcInvMvmProj)) + 32.0)
				    {
				        fragColor = vec4(combinedMcDhColor.rgb, 0.0);
				    }
				    else if (isGround)
				    {""");
		}
		return source;
	}

	private static String replaceOnce(String path, String source, String target, String replacement) {
		String text = source.replace("\r\n", "\n");
		int at = text.indexOf(target);
		if (at < 0 || text.indexOf(target, at + 1) >= 0) {
			LOGGER.warn("Cubism could not patch the Distant Horizons shader {}: the faces may draw over each other", path);
			return source;
		}
		return text.substring(0, at) + replacement + text.substring(at + target.length());
	}

	/** DH names the fields of its matrix by row, then column. */
	private static Matrix4f toJoml(DhApiMat4f d) {
		return new Matrix4f(
			d.m00, d.m10, d.m20, d.m30,
			d.m01, d.m11, d.m21, d.m31,
			d.m02, d.m12, d.m22, d.m32,
			d.m03, d.m13, d.m23, d.m33);
	}

	private static void fromJoml(Matrix4f j, DhApiMat4f d) {
		d.m00 = j.m00(); d.m01 = j.m10(); d.m02 = j.m20(); d.m03 = j.m30();
		d.m10 = j.m01(); d.m11 = j.m11(); d.m12 = j.m21(); d.m13 = j.m31();
		d.m20 = j.m02(); d.m21 = j.m12(); d.m22 = j.m22(); d.m23 = j.m32();
		d.m30 = j.m03(); d.m31 = j.m13(); d.m32 = j.m23(); d.m33 = j.m33();
	}
}
