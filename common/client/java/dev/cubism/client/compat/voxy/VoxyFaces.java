package dev.cubism.client.compat.voxy;

import dev.cubism.client.compat.sodium.SeamFaces;

import dev.cubism.client.SeamClient;
import dev.cubism.cube.SeamLayout;
import dev.cubism.time.CubeTime;
import dev.cubism.client.compat.voxy.mixin.VoxyRenderDistanceTrackerAccessor;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;
import me.cortex.voxy.client.core.IVoxyRenderSystemHolder;
import me.cortex.voxy.client.core.VoxyRenderSystem;
import me.cortex.voxy.client.core.rendering.RenderDistanceTracker;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.bounding.StreamedBoundStore;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.WorldUpdater;
import me.cortex.voxy.common.voxelization.WorldVoxilizedSectionMipper;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL45C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Voxy on the cube. Voxy draws from inside the chunk renderer of Sodium, so it draws once for every face that
 * {@link SeamFaces} draws, with the folded matrices and camera of that face. Each of these draws keeps to the region of
 * its face, and has its own viewport and its own set of the sections that Sodium draws there. Only load this class when
 * Voxy is present.
 */
public final class VoxyFaces {
	private static final Logger LOGGER = LoggerFactory.getLogger("cubism");
	private static final int FACES = SeamLayout.FACES.length;
	/** The faces and space: Sodium has a manager for the empty chunks of space too, and Voxy needs a store and a viewport for it. */
	private static final int REGIONS = FACES + 1;
	private static final Object[] VIEWPORT_KEYS = new Object[REGIONS];
	private static final StreamedBoundStore[] STORES = new StreamedBoundStore[REGIONS];
	private static @Nullable VoxyRenderSystem storesOf;
	private static int depthCopy, copyWidth, copyHeight, copyFormat;
	/** The depth of the frame after the terrain of each face, in the order that the faces drew it, see {@link #bindTerrainFace}. */
	private static final int[] SNAPSHOTS = new int[REGIONS];
	/** The place of the face that Voxy draws in the draws of the terrain, or -1. */
	private static int drawOrder = -1;
	private static final java.util.List<Deferred> DEFERRED = new java.util.ArrayList<>();
	private static final RenderDistanceTracker[] RINGS = new RenderDistanceTracker[REGIONS];
	/** How many rings hold each top level node of Voxy. */
	private static final Long2IntOpenHashMap RING_NODES = new Long2IntOpenHashMap();
	private static @Nullable RenderDistanceTracker ringsOf;
	private static boolean drawingDeferred, copied, laterFace, waterHeld, waterPass, firstWater;

	static {
		for (int f = 0; f < REGIONS; f++) {
			VIEWPORT_KEYS[f] = new Object();
		}
	}

	private VoxyFaces() {}

	public static boolean active() {
		return SeamClient.layout != null && SeamFaces.active();
	}

	public static Object viewportKey() {
		return VIEWPORT_KEYS[SeamFaces.currentFace()];
	}

	/** The sections that the Sodium manager of the current face draws, where Voxy draws none of its own. */
	public static StreamedBoundStore store(VoxyRenderSystem system) {
		return store(system, SeamFaces.currentFace());
	}

	public static StreamedBoundStore store(VoxyRenderSystem system, int face) {
		if (storesOf != system) {
			free();
			storesOf = system;
		}
		if (STORES[face] == null) {
			STORES[face] = new StreamedBoundStore();
		}
		return STORES[face];
	}

	public static void free() {
		for (int f = 0; f < REGIONS; f++) {
			if (STORES[f] != null) {
				STORES[f].free();
				STORES[f] = null;
			}
		}
		storesOf = null;
		freeDepthCopy();
	}

	/**
	 * The wedge of the current face for the shaders of Voxy, relative to the corner of the 32 block section of the camera
	 * that the quads of Voxy are placed from: the center block of the cube in x, y and z, half the width of the face
	 * region, and then the least height above the distance from the center in x and in z that a block needs to belong to
	 * the face, and the radius that the shade turns over at an edge. Each face is stored upright, so its wedge is where
	 * the height above the center is at least the distance from the center in x and in z. A block on the diagonal belongs
	 * to one of the two faces, as {@link SeamLayout#ownerFace} decides, so the shader keeps whole blocks as the meshers of
	 * Sodium do.
	 */
	public static float[] region(Viewport<?> viewport) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null || !SeamFaces.active()) {
			// With the center far below, every block is inside the wedge and the region.
			return new float[] {0.0F, -1.0E9F, 0.0F, 1.0E9F, 0.0F, 0.0F, 0.0F, 0.0F};
		}
		int face = SeamFaces.currentFace();
		int baseX = viewport.section.x << 5, baseY = viewport.section.y << 5, baseZ = viewport.section.z << 5;
		int normal = cubeAxisRank(layout, face, 0, 1, 0);
		return new float[] {
			layout.offsetX(face) - baseX, layout.centerY - baseY, -baseZ, layout.spacing / 2.0F,
			normal > cubeAxisRank(layout, face, 1, 0, 0) ? 0.0F : 1.0F, normal > cubeAxisRank(layout, face, 0, 0, 1) ? 0.0F : 1.0F,
			Math.max(layout.edgeRounding(), CubeTime.EDGE_BLEND), 0.0F
		};
	}

	/** Where the axis of the cube that a storage axis of the face turns to stands when faces tie: Y over X over Z. */
	private static int cubeAxisRank(SeamLayout layout, int face, int x, int y, int z) {
		int[] cube = new int[3];
		layout.toCube(face, layout.offsetX(face) + x, layout.centerY + y, z, cube);
		return cube[1] != layout.centerY ? 2 : cube[0] != 0 ? 1 : 0;
	}

	/** Adds the wedge of the face to the scene block of the shaders of Voxy, and drops the fragments of blocks outside it. */
	public static String patchShader(String path, String source) {
		if (source == null) {
			return null;
		}
		if (path.endsWith("lod/gl46/bindings.glsl")) {
			return replaceOnce(path, source, "    vec3 cameraSubPos;\n};", "    vec3 cameraSubPos;\n    vec4 cubismRegion;\n    vec4 cubismTies;\n};");
		}
		if (path.endsWith("lod/quad_util.glsl")) {
			String pos = "    vec4 pos = MVP * vec4(point, 1.0f);";
			// The fragment shader reads the light, blended toward the faces across the edges, from the id in the top bits.
			source = replaceOnce(path, source, "    vec4 tinting = getLighting(lighting);", "    vec4 tinting = vec4(1.0, 1.0, 1.0, getLighting(lighting).w);");
			// Bit 12 tells the fragment shader that the quad has the shade of its direction, which it turns over an edge.
			source = replaceOnce(path, source, "    attributes.z = addin|(face<<8);", "    attributes.z = addin|(face<<8)|(uint(isShaded)<<12)|(lighting<<16);");
			source = replaceOnce(path, source, "vec4 getQuadCornerPos(", "vec3 cubismCorner;\n\nvec4 getQuadCornerPos(");
			return replaceOnce(path, source, pos, "    cubismCorner = point;\n" + pos);
		}
		if (path.endsWith("post/blit_texture_depth_cutout.frag")) {
			// Near an edge the water of a face lies over the ground of the next face, which the face clips away, so the
			// water blends over nothing and its colour comes out multiplied by its alpha. The copy into the frame blends
			// with the alpha again, and the water over the other face showed darker. Ground under water gives alpha 1.
			return replaceOnce(path, source, "    if (colour.a == 0.0) {\n        discard;\n    }", """
				    if (colour.a == 0.0) {
				        discard;
				    }
				    colour.rgb /= colour.a;""");
		}
		if (path.endsWith("post/setup_stencil_depth.frag")) {
			source = replaceOnce(path, source, "in vec2 UV;", """
				layout(binding = 1) uniform sampler2D cubismBefore;
				layout(binding = 2) uniform sampler2D cubismAfter;
				layout(location = 2) uniform int cubismFaces;

				in vec2 UV;""");
			return replaceOnce(path, source, "        discard;\n    }\n}", """
				        discard;
				    }
				    if (cubismFaces != 0) {
				        ivec2 cubismTexel = ivec2(UV*scaleFactor*vec2(textureSize(depthTex, 0)));
				        float cubismAfterDepth = texelFetch(cubismAfter, cubismTexel, 0).r;
				        if (texelFetch(depthTex, cubismTexel, 0).r != cubismAfterDepth
				            || cubismFaces == 1 && texelFetch(cubismBefore, cubismTexel, 0).r == cubismAfterDepth) {
				            discard;
				        }
				    }
				}""");
		}
		if (path.endsWith("lod/gl46/quads3.vert")) {
			source = replaceOnce(path, source, "void main() {", "layout(location = 6) out vec3 cubismPoint;\n\nvoid main() {");
			return replaceOnce(path, source, "    #ifndef USE_NV_BARRY\n    uv = getCornerUV", "    cubismPoint = cubismCorner;\n\n    #ifndef USE_NV_BARRY\n    uv = getCornerUV");
		}
		if (path.endsWith("lod/gl46/quads.frag")) {
			source = replaceOnce(path, source, "#import <voxy:lod/lighting.glsl>", "#import <voxy:lod/lighting.glsl>\n" + LIGHT_BLEND);
			source = replaceOnce(path, source, "    return (colour * uint2vec4RGBA(interData.y)) +", "    vec4 cubismTint = uint2vec4RGBA(interData.y);\n    cubismTint.rgb *= cubismLight(interData.w >> 16).rgb;\n    if (((interData.w >> 12) & 1u) == 1u) {\n        cubismTint.rgb *= cubismShade(getFace());\n    }\n    return (colour * cubismTint) +");
			// The block of a fragment lies just behind its face, against the direction that the face points to.
			return replaceOnce(path, source, "    if (any(notEqual(clamp(tile,", """
				    {
				        uint cubismFace = getFace();
				        vec3 cubismNormal = vec3(0);
				        float cubismSign = (cubismFace & 1u) == 1u ? 1.0 : -1.0;
				        if ((cubismFace >> 1) == 0u) cubismNormal.y = cubismSign;
				        else if ((cubismFace >> 1) == 1u) cubismNormal.z = cubismSign;
				        else cubismNormal.x = cubismSign;
				        ivec3 cubismBlock = ivec3(floor(cubismPoint - cubismNormal * 0.01 - cubismRegion.xyz));
				        int cubismHalf = int(cubismRegion.w);
				        if (cubismBlock.y - abs(cubismBlock.x) < int(cubismTies.x)
				            || cubismBlock.y - abs(cubismBlock.z) < int(cubismTies.y)
				            || cubismBlock.x < -cubismHalf || cubismBlock.x >= cubismHalf) {
				            discard;
				            return;
				        }
				    }

				    if (any(notEqual(clamp(tile,""");
		}
		return source;
	}

	/**
	 * The light of a fragment: the lightmap of the face blended toward the faces across its edges, half at the diagonal and
	 * none 32 blocks from it, as in the terrain shader of Sodium. The position in the frame of the face is the position of
	 * the fragment minus the region. Voxy shades each face of a level of detail with the vanilla shade of its direction,
	 * so the shade over an edge is turned here as {@link dev.cubism.client.render.CubeShade} turns it for the terrain.
	 */
	private static final String LIGHT_BLEND = """
		layout(location = 6) in vec3 cubismPoint;
		layout(binding = 10) uniform sampler2D cubismLight0;
		layout(binding = 11) uniform sampler2D cubismLight1;
		layout(binding = 12) uniform sampler2D cubismLight2;
		layout(binding = 13) uniform sampler2D cubismLight3;
		layout(binding = 14) uniform sampler2D cubismLight4;

		vec4 cubismLight(uint id) {
		    vec2 uv = getLightmapUv(id);
		    vec4 own = textureLod(cubismLight0, uv, 0);
		    vec3 local = cubismPoint - cubismRegion.xyz;
		    vec4 weights = 0.5 * (1.0 - clamp(vec4(local.y - local.x, local.y + local.x, local.y - local.z, local.y + local.z) / 32.0, 0.0, 1.0));
		    float total = weights.x + weights.y + weights.z + weights.w;
		    if (total <= 0.0) {
		        return own;
		    }
		    vec4 other = textureLod(cubismLight1, uv, 0) * weights.x + textureLod(cubismLight2, uv, 0) * weights.y
		        + textureLod(cubismLight3, uv, 0) * weights.z + textureLod(cubismLight4, uv, 0) * weights.w;
		    // The face keeps the weight that the nearest edge leaves it, a third at a corner, as in the terrain shader of Sodium.
		    float ownWeight = 1.0 - max(max(weights.x, weights.y), max(weights.z, weights.w));
		    return (own * ownWeight + other) / (ownWeight + total);
		}

		float cubismPower(float value) {
		    return value * value * sqrt(value);
		}

		// The half size of the box that the level through a point is rounded about, as CubeGravity.levelCore gives it.
		float cubismLevelCore(vec3 a, float radius) {
		    float top = max(a.x, max(a.y, a.z));
		    if (radius <= 0.0) {
		        return top - 1.0e-6;
		    }
		    float mid = max(min(a.x, a.y), min(max(a.x, a.y), a.z));
		    if (mid <= top - radius) {
		        return top - radius;
		    }
		    float limit = cubismPower(radius);
		    if (cubismPower(a.x) + cubismPower(a.y) + cubismPower(a.z) <= limit) {
		        return 0.0;
		    }
		    float low = max(0.0, top - radius);
		    float high = top;
		    for (int i = 0; i < 20; i++) {
		        float middle = (low + high) * 0.5;
		        vec3 d = max(a - middle, 0.0);
		        if (cubismPower(d.x) + cubismPower(d.y) + cubismPower(d.z) > limit) {
		            low = middle;
		        } else {
		            high = middle;
		        }
		    }
		    return (low + high) * 0.5;
		}

		// The shade of a direction in the frame turned by the rotation (axis k, cosine c, sine s) from the face to the surface.
		float cubismTurned(vec3 v, vec3 k, float c, float s, float sideX, float sideZ) {
		    vec3 n = v * c + cross(k, v) * s + k * dot(k, v) * (1.0 - c);
		    float above = max(n.y, 0.0);
		    float below = max(-n.y, 0.0);
		    return above * above * UP_FACE_TINT + below * below * DOWN_FACE_TINT + n.x * n.x * sideX + n.z * n.z * sideZ;
		}

		// The up of the rounded surface at the fragment, in the frame of the face, as CubeShade turns it.
		vec3 cubismUp() {
		    vec3 local = cubismPoint - cubismRegion.xyz - 0.5;
		    float core = cubismLevelCore(abs(local), cubismTies.z);
		    vec3 d = local - clamp(local, -core, core);
		    vec3 w = d * sqrt(abs(d));
		    return dot(w, w) < 1.0e-12 ? vec3(0.0, 1.0, 0.0) : normalize(w);
		}

		// The shade of a face over an edge, as CubeShade gives it, over the shade of vanilla that Voxy gave the face.
		float cubismShade(uint face) {
		    vec3 up = cubismUp();
		    float s = length(up.xz);
		    if (s < 1.0e-4) {
		        return 1.0;
		    }
		    vec3 k = vec3(-up.z, 0.0, up.x) / s;
		    float c = up.y;
		    float tilt = clamp(acos(clamp(up.y, -1.0, 1.0)) / 1.5707964 * 2.0, 0.0, 1.0);
		    float side = (X_AXIS_FACE_TINT + Z_AXIS_FACE_TINT) * 0.5;
		    float sideX = mix(X_AXIS_FACE_TINT, side, tilt);
		    float sideZ = mix(Z_AXIS_FACE_TINT, side, tilt);
		    float top = max(max(max(cubismTurned(vec3(1, 0, 0), k, c, s, sideX, sideZ), cubismTurned(vec3(-1, 0, 0), k, c, s, sideX, sideZ)),
		        max(cubismTurned(vec3(0, 1, 0), k, c, s, sideX, sideZ), cubismTurned(vec3(0, -1, 0), k, c, s, sideX, sideZ))),
		        max(cubismTurned(vec3(0, 0, 1), k, c, s, sideX, sideZ), cubismTurned(vec3(0, 0, -1), k, c, s, sideX, sideZ)));
		    vec3 normal = vec3(0);
		    float facing = (face & 1u) == 1u ? 1.0 : -1.0;
		    float vanilla;
		    if ((face >> 1) == 0u) {
		        normal.y = facing;
		        vanilla = facing > 0.0 ? UP_FACE_TINT : DOWN_FACE_TINT;
		    } else if ((face >> 1) == 1u) {
		        normal.z = facing;
		        vanilla = Z_AXIS_FACE_TINT;
		    } else {
		        normal.x = facing;
		        vanilla = X_AXIS_FACE_TINT;
		    }
		    return cubismTurned(normal, k, c, s, sideX, sideZ) * UP_FACE_TINT / top / vanilla;
		}
		""";

	/** First texture unit that {@link #bindLightBlend} fills: the face, then the faces across +X, -X, +Z and -Z. Must match the bindings above. */
	private static final int LIGHT_UNIT = 10;

	/** Binds the lightmaps that the patched fragment shader blends, after Voxy bound the one of the face. */
	public static void bindLightBlend(int sampler) {
		var own = Minecraft.getInstance().gameRenderer.levelLightmap();
		// Under a shader pack on the ground the lightmaps of the faces are not drawn, and they keep the light of the last time there.
		var views = dev.cubism.client.render.FaceLightmaps.ready()
			? dev.cubism.client.render.FaceLightmaps.neighbors(SeamFaces.currentFace(), own)
			: new com.mojang.renderpearl.api.textures.GpuTextureView[] {own, own, own, own};
		bindUnit(LIGHT_UNIT, own, sampler);
		for (int side = 0; side < 4; side++) {
			bindUnit(LIGHT_UNIT + 1 + side, views[side], sampler);
		}
	}

	private static void bindUnit(int unit, com.mojang.renderpearl.api.textures.GpuTextureView view, int sampler) {
		GL45C.glBindSampler(unit, sampler);
		GL45C.glBindTextureUnit(unit, ((com.mojang.renderpearl.backend.opengl.GlTexture) view.texture()).glId());
	}

	private static String replaceOnce(String path, String source, String find, String replacement) {
		String text = source.replace("\r\n", "\n");
		if (!text.contains(find)) {
			LOGGER.warn("Cubism could not patch the Voxy shader {}: the faces of the cube will overlap", path);
			return source;
		}
		return text.replace(find, replacement);
	}

	/**
	 * The depth texture that Voxy marks the pixels with terrain from, where it draws no levels of detail. Voxy writes the
	 * depth of its levels of detail into the depth of the frame after each draw, so a later face would take the levels of
	 * detail of an earlier face for terrain and leave holes where it is in front of them. Each face reads a copy of the
	 * depth from before the first draw of Voxy in the frame, after the opaque terrain of every face, see {@link #defer}. The depth that Voxy
	 * writes is depth tested, so the nearer face still wins where the levels of detail of two faces overlap.
	 */
	public static int terrainDepth(int sourceDepthTexture) {
		if (!active()) {
			return sourceDepthTexture;
		}
		if (!copied) {
			copied = true;
			depthCopy = copyDepth(sourceDepthTexture, depthCopy);
		}
		return depthCopy == 0 ? sourceDepthTexture : depthCopy;
	}

	/** Copies a depth texture into {@code target}, which is made again when the size or format of the depth changes. */
	private static int copyDepth(int source, int target) {
		int width = GL45C.glGetTextureLevelParameteri(source, 0, GL45C.GL_TEXTURE_WIDTH);
		int height = GL45C.glGetTextureLevelParameteri(source, 0, GL45C.GL_TEXTURE_HEIGHT);
		int format = GL45C.glGetTextureLevelParameteri(source, 0, GL45C.GL_TEXTURE_INTERNAL_FORMAT);
		if (width != copyWidth || height != copyHeight || format != copyFormat) {
			freeDepthCopy();
			copyWidth = width;
			copyHeight = height;
			copyFormat = format;
			target = 0;
		}
		if (target == 0) {
			target = GL45C.glCreateTextures(GL45C.GL_TEXTURE_2D);
			GL45C.glTextureStorage2D(target, 1, format, width, height);
			GL45C.glTextureParameteri(target, GL45C.GL_TEXTURE_MIN_FILTER, GL45C.GL_NEAREST);
			GL45C.glTextureParameteri(target, GL45C.GL_TEXTURE_MAG_FILTER, GL45C.GL_NEAREST);
		}
		GL45C.glCopyImageSubData(source, GL45C.GL_TEXTURE_2D, 0, 0, 0, 0, target, GL45C.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
		return target;
	}

	/**
	 * Voxy draws no levels of detail where the frame has terrain, at any distance. Around the cube, the chunks of another
	 * face can stand behind the levels of detail of the face that Voxy draws, and they showed through them. The setup
	 * marks only the terrain of the face that Voxy draws: the pixels that the draw of its terrain changed, see
	 * {@link #defer}, and that no later face changed. Over the terrain of the other faces the levels of detail draw, and
	 * the depth test of the final copy into the frame keeps the nearer of the two. The patched setup shader reads the depth
	 * from before and after the terrain of the face.
	 */
	public static void bindTerrainFace(boolean ownFaceOnly) {
		int order = drawOrder;
		boolean on = ownFaceOnly && active() && order >= 0 && order < SNAPSHOTS.length && SNAPSHOTS[order] != 0;
		if (on) {
			GL45C.glBindTextureUnit(1, order > 0 ? SNAPSHOTS[order - 1] : SNAPSHOTS[order]);
			GL45C.glBindTextureUnit(2, SNAPSHOTS[order]);
			GL45C.glBindSampler(1, 0);
			GL45C.glBindSampler(2, 0);
		}
		// The first face has no depth before it: everything it marks is its own, unless a later face changed it.
		GL45C.glUniform1i(2, !on ? 0 : order == 0 ? 2 : 1);
	}

	/**
	 * Voxy draws at the end of the cutout pass of each face, and the camera face draws first. A face that draws later
	 * was not in the depth that {@link #terrainDepth} copied, so Voxy drew its levels of detail over the blocks of that
	 * face. All draws of Voxy wait until the opaque terrain of every face is drawn. Returns true when the draw waits.
	 */
	public static boolean defer(VoxyRenderSystem system, Viewport<?> viewport, int depth, int color) {
		if (!active() || drawingDeferred) {
			return false;
		}
		if (viewport == null) {
			// The shadow pass of a shader pack has no viewport, and Voxy draws nothing then. In the list it would count as the first face.
			return true;
		}
		SeamFaces.afterOpaque = () -> drawDeferred(system);
		int order = DEFERRED.size();
		DEFERRED.add(new Deferred(SeamFaces.currentFace(), viewport, depth, color, order));
		if (order < SNAPSHOTS.length) {
			SNAPSHOTS[order] = copyDepth(depth, SNAPSHOTS[order]);
		}
		return true;
	}

	/**
	 * From space the faces overlap in the view. Each face draws its levels of detail without the depth of the faces
	 * before it, so the face that draws last shows on top, and a far face drawn after the near one showed through it.
	 * The faces draw from the farthest to the nearest: the faces that turn away from the camera first, the camera
	 * face last. Each face draws without the depth of the others, so a face that drew after the camera face covered the
	 * ground of its levels of detail where they meet the loaded chunks.
	 */
	private static void sortFarToNear() {
		SeamLayout layout = SeamClient.layout;
		if (layout == null || DEFERRED.size() < 2) {
			return;
		}
		Vec3 camera = Minecraft.getInstance().gameRenderer.mainCamera().position();
		int region = layout.regionAt(Mth.floor(camera.x), Mth.floor(camera.z));
		// A camera outside every region (a teleport past the cube in the Nether, see #97) has no cube position to sort by.
		if (region < 0) {
			return;
		}
		Vec3 c = layout.cubeOffset(region, camera.x, camera.y, camera.z);
		DEFERRED.sort(java.util.Comparator.comparingDouble(draw -> {
			if (draw.face >= SeamLayout.FACES.length) {
				return Double.NEGATIVE_INFINITY;
			}
			Vec3 down = layout.faceDown(draw.face);
			return -(down.x * c.x + down.y * c.y + down.z * c.z);
		}));
	}

	private static void drawDeferred(VoxyRenderSystem system) {
		drawingDeferred = true;
		flushReingest(system);
		copied = false;
		sortFarToNear();
		try {
			laterFace = false;
			int only = dev.cubism.client.ClientConfig.voxyOnly;
			DEFERRED.removeIf(draw -> only >= 0 && draw.face != only);
			for (Deferred draw : DEFERRED) {
				SeamFaces.setWorking(draw.face);
				drawOrder = draw.order;
				system.renderOpaque(draw.viewport, draw.depth, draw.color);
				laterFace = true;
			}
			if (waterHeld) {
				waterPass = true;
				firstWater = true;
				for (Deferred draw : DEFERRED) {
					SeamFaces.setWorking(draw.face);
					drawOrder = draw.order;
					system.renderOpaque(draw.viewport, draw.depth, draw.color);
					firstWater = false;
				}
			}
		} finally {
			laterFace = false;
			drawOrder = -1;
			waterHeld = false;
			waterPass = false;
			SeamFaces.setWorking(-1);
			DEFERRED.clear();
			drawingDeferred = false;
		}
	}

	/**
	 * Voxy draws the list of a viewport that it built in the frame before, then updates its geometry and builds the list
	 * again. The first face of the frame updates the geometry, so the list that a later face built in the frame before
	 * can point at geometry that changed, and drew jumbled levels of detail in the sky for a frame while chunks loaded.
	 * A later face does not update the geometry, and draws its list only after it builds it again.
	 */
	public static boolean laterFace() {
		return laterFace;
	}

	/**
	 * With a shader pack, the pack draws the water of the levels of detail over the colour of the land behind it, and
	 * finds the water later where its depth in the translucent depth of Voxy is nearer than the depth of the land. Voxy
	 * copies its opaque depth over the translucent depth before each translucent pass. When each face drew its water right
	 * after its land, a later face drew its land over the water of an earlier face, and the copy cleared the depth of
	 * that water, so the land across an edge showed as if under water. The faces draw the land of all faces first, and
	 * then the water of all faces in a second pass. Returns true in the first pass, where the water waits.
	 */
	public static boolean holdWater(Object pipeline) {
		if (!drawingDeferred || waterPass || !(pipeline instanceof me.cortex.voxy.client.core.IrisVoxyRenderPipeline)) {
			return false;
		}
		waterHeld = true;
		return true;
	}

	/** The second pass of {@link #holdWater}, which draws only the water. */
	public static boolean waterPass() {
		return waterPass;
	}

	/** The first face of the second pass, which copies the opaque depth of all faces over the translucent depth. */
	public static boolean firstWater() {
		return firstWater;
	}

	/** {@code order} is the place of the face in the draws of the terrain, and of its depth in {@link #SNAPSHOTS}. */
	private record Deferred(int face, Viewport<?> viewport, int depth, int color, int order) {}

	private static void freeDepthCopy() {
		if (depthCopy != 0) {
			GL45C.glDeleteTextures(depthCopy);
			depthCopy = 0;
		}
		for (int i = 0; i < SNAPSHOTS.length; i++) {
			if (SNAPSHOTS[i] != 0) {
				GL45C.glDeleteTextures(SNAPSHOTS[i]);
				SNAPSHOTS[i] = 0;
			}
		}
	}

	/**
	 * The ring of top level nodes that Voxy loads for the current face. Voxy loads one ring about the camera, in storage,
	 * but the faces lie along +X in storage, and from an edge the camera of the next face is a whole face region away.
	 * A ring on the middle of the row reached every face only on small cubes. Each face gets its own ring about its own
	 * camera, and the rings share the nodes of Voxy: a node loads with the first ring that holds it and unloads with
	 * the last. Returns null outside a cube.
	 */
	public static @Nullable RenderDistanceTracker ring(RenderDistanceTracker main) {
		if (!active()) {
			return null;
		}
		VoxyRenderDistanceTrackerAccessor source = (VoxyRenderDistanceTrackerAccessor) main;
		if (ringsOf != main) {
			java.util.Arrays.fill(RINGS, null);
			RING_NODES.clear();
			ringsOf = main;
		}
		int face = SeamFaces.currentFace();
		if (RINGS[face] == null) {
			LongConsumer add = source.cubism$add(), remove = source.cubism$remove();
			RINGS[face] = new RenderDistanceTracker(source.cubism$processRate(), source.cubism$minSec(), source.cubism$maxSec(), node -> {
				if (RING_NODES.addTo(node, 1) == 0) {
					add.accept(node);
				}
			}, node -> {
				int held = RING_NODES.get(node);
				if (held > 1) {
					RING_NODES.put(node, held - 1);
				} else if (held == 1) {
					RING_NODES.remove(node);
					remove.accept(node);
				}
			});
		}
		RINGS[face].setRenderDistance(source.cubism$renderDistance());
		return RINGS[face];
	}

	private static final ThreadLocal<Boolean> SKIP_STORE = ThreadLocal.withInitial(() -> false);

	/** Chunks across a seam to store again, see {@link #flushReingest}. Used on the render thread only. */
	private static final LongOpenHashSet REINGEST = new LongOpenHashSet();
	/** Voxy jobs in its queue above which the chunks of {@link #REINGEST} wait. */
	private static final int REINGEST_QUEUE_LIMIT = 4096;
	/**
	 * The chunks that Sodium counts as ready, with their light. {@link #fillPastWedge} runs on Voxy threads and asked the
	 * light engine of the client instead, whose sets are not safe to read while the render thread changes them (#98).
	 */
	private static final Set<Long> READY = ConcurrentHashMap.newKeySet();
	private static @Nullable ClientLevel readyLevel;

	/** Whether the section that {@link #fillPastWedge} saw last on this thread is not to be stored. */
	public static boolean willSkipStore() {
		return SKIP_STORE.get();
	}

	/** Whether the section that {@link #fillPastWedge} saw last on this thread is left as Voxy stored it before, and clears that. */
	public static boolean skipStore() {
		boolean skip = SKIP_STORE.get();
		SKIP_STORE.set(false);
		return skip;
	}

	/**
	 * Fills the voxels of a section that are past the wedge of its face with the water of the face that owns them, else
	 * with the blocks of the face mirrored across the diagonal, or, where the mirror is not loaded, with the real blocks
	 * of the owner. Without the owner loaded, a section that Voxy stored before is not stored again, see {@link #skipStore}. The region of a face
	 * holds only air past its wedge, so Voxy would draw the cut faces of the ground along the diagonal. The draw of the
	 * face clips these voxels away.
	 * This runs on a Voxy thread and reads the client level, as the meshers of Sodium do from their threads.
	 */
	public static VoxelizedSection fillPastWedge(VoxelizedSection section, Mapper mapper) {
		SeamLayout layout = SeamClient.layout;
		ClientLevel level = Minecraft.getInstance().level;
		if (layout == null || level == null) {
			return section;
		}
		int bx = section.x << 4, by = section.y << 4, bz = section.z << 4;
		if (insideWedge(layout, section.x, section.y, section.z)) {
			return section;
		}
		LayerLightEventListener sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
		LayerLightEventListener block = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
		long[] data = section.section;
		int[] owner = new int[3];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(), beside = new BlockPos.MutableBlockPos();
		int nonAir = 0;
		int ox = layout.inRegion(bx + 8, bz + 8) ? layout.offsetX(layout.faceIndexAt(bx + 8)) : 0;
		int stored = -1;
		try (Stored voxy = new Stored()) {
			for (int i = 0; i < 4096; i++) {
				int x = bx + (i & 15), y = by + (i >> 8 & 15), z = bz + (i >> 4 & 15);
				if (layout.insideWedge(x, y, z)) {
					if (!Mapper.isAir(data[i])) {
						nonAir++;
					}
					continue;
				}
				// Voxy stores a chunk again as Sodium unloads it, when the next face is often gone already. A fill without it
				// was a guess that differed from pass to pass and overwrote a good one: seams and steps came and went along the
				// diagonal. The section is stored again by reingestAcrossSeam when the next face loads. A section that Voxy has
				// no blocks for yet takes the guess: left out, it showed as a hole, and the voxel beside it as dark.
				// The owner also needs its light: a voxel filled before it arrived took light 0, and the faces of this face that
				// look into it were black until the chunk was stored again.
				boolean owned = layout.ownerStorage(x, y, z, owner);
				boolean known = owned && loaded(level, owner[0] >> 4, owner[2] >> 4) && READY.contains(ChunkPos.pack(owner[0] >> 4, owner[2] >> 4));
				// Without the owner on the client, Voxy often holds it already: Voxygen stores chunks that the client never
				// loads. The mirror guessed solid where the next face is lower at the diagonal, that face left out its side
				// beside it, and the sky showed through a hole along the seam.
				boolean fromVoxy = !known && owned && voxy.read(owner[0], owner[1], owner[2]);
				int lit = fromVoxy ? Mapper.getLightId(voxy.voxel) : -1;
				if (!known && !fromVoxy) {
					if (stored < 0) {
						stored = storedBefore(section.x, section.y, section.z) ? 1 : 0;
					}
					if (stored == 1) {
						SKIP_STORE.set(true);
						return section;
					}
				}
				// Where the real block across the seam is water, the sides of the ground of this face next to it show, and Voxy
				// draws a side only next to an open voxel. With the mirror, a side next to the sea of the next face was hidden
				// and left a gap along the diagonal. Air is not taken: the sky of the next face starts at the top layer of the
				// sea of this face, and the sides of that layer showed in steps along the diagonal.
				BlockState state = known ? level.getBlockState(pos.set(owner[0], owner[1], owner[2]))
					: fromVoxy && !Mapper.isAir(voxy.voxel) ? mapper.getBlockStateFromBlockId(Mapper.getBlockId(voxy.voxel)) : Blocks.AIR.defaultBlockState();
				if (!known) {
					pos.set(x, y, z);
				}
				if (!state.isSolidRender() && !state.getFluidState().isEmpty()) {
					data[i] = voxel(mapper, lit, sky, block, pos, state.getFluidState().createLegacyBlock(), data[i]);
					nonAir++;
					continue;
				}
				// The block under the owner can be the block on the diagonal, which belongs to this face, so the owner is air
				// over the sea of this face. Voxy drew the sides of the water under the surface in steps along the diagonal. A
				// voxel beside water of the wedge with water over it takes that water, as SeamStates.fluidBeside does for Sodium.
				// The top layer keeps its side: that is the rim of the sea across the edge.
				if (state.isAir()) {
					long near = 0;
					for (int d = 0; d < 4 && near == 0; d++) {
						int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
						if (layout.insideWedge(nx, y, nz) && fluidAt(level, mapper, data, bx, by, bz, nx, y, nz) && fluidAt(level, mapper, data, bx, by, bz, nx, y + 1, nz)) {
							near = nx - bx >= 0 && nx - bx < 16 && nz - bz >= 0 && nz - bz < 16 ? data[(y - by) << 8 | (nz - bz) << 4 | (nx - bx)]
								: voxel(mapper, sky, block, beside.set(nx, y, nz), level.getFluidState(beside).createLegacyBlock(), data[i]);
						}
					}
					if (near != 0) {
						data[i] = near;
						nonAir++;
						continue;
					}
				}
				// Where the real block across the seam is open, the side of the wedge beside it shows. The mirror of the ground
				// of this face was solid wherever this face rises at the diagonal, and Voxy left out that side: a slit along the
				// edge. A block that is not a full cube keeps the orientation of its own face, so it is air here.
				if ((known || fromVoxy) && !state.isSolidRender()) {
					data[i] = voxel(mapper, lit, sky, block, pos, Blocks.AIR.defaultBlockState(), data[i]);
					continue;
				}
				// The mirror of the voxel across the diagonal, in the wedge of the same face. The coarse levels of Voxy merge
				// voxels on both sides of the diagonal, and the clip keeps a merged voxel on the face side. With the real blocks
				// across the seam, the sea floor of the next face showed over the water of this face along the seam.
				int lx = x - ox, ly = y - layout.centerY;
				boolean alongX = Math.abs(lx) >= Math.abs(z);
				int mx = alongX ? ox + (lx >= 0 ? ly : -ly) : x;
				int mz = alongX ? z : (z >= 0 ? ly : -ly);
				int my = layout.centerY + (alongX ? Math.abs(lx) : Math.abs(z));
				if (mx - bx >= 0 && mx - bx < 16 && my - by >= 0 && my - by < 16 && mz - bz >= 0 && mz - bz < 16 && layout.insideWedge(mx, my, mz)) {
					data[i] = data[(my - by) << 8 | (mz - bz) << 4 | (mx - bx)];
				} else {
					boolean mirrored = loaded(level, mx >> 4, mz >> 4) && layout.insideWedge(mx, my, mz);
					if (mirrored) {
						state = level.getBlockState(pos.set(mx, my, mz));
					}
					if (!state.isSolidRender() && state.getFluidState().isEmpty()) {
						// A block that is not a full cube keeps the orientation of its own face, which is turned here.
						state = Blocks.AIR.defaultBlockState();
					}
					data[i] = voxel(mapper, sky, block, pos, state, data[i]);
					// Without the owner and the mirror, pos is the voxel's own place, where the client has no sky light past the
					// wedge. That air took light 0, and the ground beside it showed a black face until the section was stored
					// again. The open voxels along the diagonal are mostly under the sky.
					if (!known && !fromVoxy && !mirrored) {
						data[i] = Mapper.withLight(data[i], 15);
					}
				}
				if (!Mapper.isAir(data[i])) {
					nonAir++;
				}
			}
		}
		section.lvl0NonAirCount = nonAir;
		return section;
	}

	/** Whether chunk section {@code sx sy sz} lies all inside the wedge of its face. The wedge is convex, so its corners tell. */
	private static boolean insideWedge(SeamLayout layout, int sx, int sy, int sz) {
		for (int c = 0; c < 8; c++) {
			if (!layout.insideWedge((sx << 4) + (c & 1) * 15, (sy << 4) + (c >> 1 & 1) * 15, (sz << 4) + (c >> 2) * 15)) {
				return false;
			}
		}
		return true;
	}

	/** Reads the level 0 voxels that Voxy holds, for a fill whose owner the client does not have. Holds one section at a time. */
	private static final class Stored implements AutoCloseable {
		private final @Nullable WorldEngine engine;
		private @Nullable WorldSection held;
		private long heldKey = Long.MIN_VALUE;
		private final Long2ByteOpenHashMap filled = new Long2ByteOpenHashMap();
		/** The voxel that the last {@link #read} found. */
		long voxel;

		Stored() {
			VoxyRenderSystem system = IVoxyRenderSystemHolder.getNullable();
			this.engine = system == null ? null : system.getEngine();
			this.filled.defaultReturnValue((byte) -1);
		}

		/** Whether Voxy holds the chunk section of {@code x y z}, and so {@link #voxel} for {@code x y z}. */
		boolean read(int x, int y, int z) {
			if (this.engine == null) {
				return false;
			}
			long key = SectionPos.asLong(x >> 5, y >> 5, z >> 5);
			if (key != this.heldKey) {
				this.close();
				this.held = this.engine.acquireIfExists(0, x >> 5, y >> 5, z >> 5);
				this.heldKey = key;
			}
			if (this.held == null) {
				return false;
			}
			long[] data = this.held._unsafeGetRawDataArray();
			long sub = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
			byte has = this.filled.get(sub);
			if (has < 0) {
				has = 0;
				for (int i = 0; i < 4096 && has == 0; i++) {
					// Voxy stores open air with its light, so only a section it never stored, or one without light, is all 0.
					if (data[WorldSection.getIndex((x & 16) + (i & 15), (y & 16) + (i >> 8), (z & 16) + (i >> 4 & 15))] != 0) {
						has = 1;
					}
				}
				this.filled.put(sub, has);
			}
			if (has == 0) {
				return false;
			}
			this.voxel = data[WorldSection.getIndex(x & 31, y & 31, z & 31)];
			return true;
		}

		@Override
		public void close() {
			if (this.held != null) {
				this.held.release();
				this.held = null;
			}
			this.heldKey = Long.MIN_VALUE;
		}
	}

	/**
	 * Fills past the wedge a section that Voxy stored as 0 because it held only air and no light. Without a light layer
	 * the sky is full there, but Voxy stored light 0, and the fill never ran: the ground beside it showed black faces.
	 */
	public static VoxelizedSection fillZero(VoxelizedSection section) {
		SeamLayout layout = SeamClient.layout;
		VoxyRenderSystem system = IVoxyRenderSystemHolder.getNullable();
		if (layout == null || system == null || insideWedge(layout, section.x, section.y, section.z)) {
			return section;
		}
		Mapper mapper = system.getEngine().getMapper();
		java.util.Arrays.fill(section.section, 0, 4096, Mapper.airWithLight(15));
		fillPastWedge(section, mapper);
		if (!willSkipStore()) {
			WorldVoxilizedSectionMipper.mipSection(section, mapper);
		}
		return section;
	}

	private static final ThreadLocal<VoxelizedSection> REFILL = ThreadLocal.withInitial(VoxelizedSection::createEmpty);

	/**
	 * Fills again the voxels past the wedge of the sections of other faces whose owners lie in {@code section}, which Voxy
	 * just stored. Filled before it, they took a guess, and nothing stored them again while the client never loaded them.
	 */
	public static void refillAcrossSeam(WorldEngine world, VoxelizedSection section) {
		SeamLayout layout = SeamClient.layout;
		int x0 = section.x << 4, y0 = section.y << 4, z0 = section.z << 4;
		if (layout == null || !layout.inRegion(x0 + 8, z0 + 8)) {
			return;
		}
		int face = layout.faceIndexAt(x0 + 8);
		LongOpenHashSet sections = new LongOpenHashSet();
		int[] cube = new int[3], other = new int[3];
		for (int c = 0; c < 8; c++) {
			layout.toCube(face, x0 + (c & 1) * 15, y0 + (c >> 1 & 1) * 15, z0 + (c >> 2) * 15, cube);
			for (int g = 0; g < FACES; g++) {
				if (g == face) {
					continue;
				}
				layout.toStorage(g, cube[0], cube[1], cube[2], other);
				int dx = Math.abs(other[0] - layout.offsetX(g)), dy = other[1] - layout.centerY, dz = Math.abs(other[2]);
				if (layout.inRegion(other[0], other[2]) && layout.faceIndexAt(other[0]) == g && dy >= Math.max(dx, dz) - 32) {
					sections.add(SectionPos.asLong(other[0] >> 4, other[1] >> 4, other[2] >> 4));
				}
			}
		}
		Mapper mapper = world.getMapper();
		for (long key : sections) {
			int sx = SectionPos.x(key), sy = SectionPos.y(key), sz = SectionPos.z(key);
			if (insideWedge(layout, sx, sy, sz)) {
				continue;
			}
			WorldSection stored = world.acquireIfExists(0, sx >> 1, sy >> 1, sz >> 1);
			if (stored == null) {
				continue;
			}
			VoxelizedSection refill = REFILL.get().setPosition(sx, sy, sz);
			boolean any = false;
			try {
				long[] data = stored._unsafeGetRawDataArray();
				int ax = (sx & 1) << 4, ay = (sy & 1) << 4, az = (sz & 1) << 4;
				for (int i = 0; i < 4096; i++) {
					refill.section[i] = data[WorldSection.getIndex(ax + (i & 15), ay + (i >> 8), az + (i >> 4 & 15))];
					any |= !Mapper.isAir(refill.section[i]);
				}
			} finally {
				stored.release();
			}
			// A section that Voxy never stored has nothing to fill again.
			if (!any) {
				continue;
			}
			fillPastWedge(refill, mapper);
			if (!skipStore()) {
				WorldVoxilizedSectionMipper.mipSection(refill, mapper);
				WorldUpdater.insertUpdate(world, refill);
			}
		}
	}

	/**
	 * Whether the client holds chunk {@code x z}. ClientLevel.hasChunk is true for every chunk, so a fill read the far
	 * chunks that Voxygen stores as known, and the next face across them as air: the sea showed in steps along the diagonal.
	 */
	private static boolean loaded(ClientLevel level, int x, int z) {
		return level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null;
	}

	/** Whether {@code x y z} holds a fluid, read from the section where it lies in it, else from the client. */
	private static boolean fluidAt(ClientLevel level, Mapper mapper, long[] data, int bx, int by, int bz, int x, int y, int z) {
		if (x - bx >= 0 && x - bx < 16 && y - by >= 0 && y - by < 16 && z - bz >= 0 && z - bz < 16) {
			long voxel = data[(y - by) << 8 | (z - bz) << 4 | (x - bx)];
			return !Mapper.isAir(voxel) && !mapper.getBlockStateFromBlockId(Mapper.getBlockId(voxel)).getFluidState().isEmpty();
		}
		return loaded(level, x >> 4, z >> 4) && !level.getFluidState(new BlockPos(x, y, z)).isEmpty();
	}

	/** Whether Voxy holds blocks for chunk section {@code x y z} already, from an earlier visit or session. */
	public static boolean storedBefore(int x, int y, int z) {
		VoxyRenderSystem system = IVoxyRenderSystemHolder.getNullable();
		WorldSection stored = system == null ? null : system.getEngine().acquireIfExists(0, x >> 1, y >> 1, z >> 1);
		if (stored == null) {
			return false;
		}
		try {
			long[] data = stored._unsafeGetRawDataArray();
			int sx = (x & 1) << 4, sy = (y & 1) << 4, sz = (z & 1) << 4;
			for (int i = 0; i < 4096; i++) {
				if (!Mapper.isAir(data[WorldSection.getIndex(sx + (i & 15), sy + (i >> 8), sz + (i >> 4 & 15))])) {
					return true;
				}
			}
			return false;
		} finally {
			stored.release();
		}
	}

	/**
	 * Debug, for {@code /cubevoxy voxel}: the voxel that Voxy holds at {@code x y z} and at the six beside it, with what
	 * the client has there and, past the wedge, the owner that {@link #fillPastWedge} reads.
	 */
	public static java.util.List<String> describe(int x, int y, int z) {
		java.util.List<String> lines = new java.util.ArrayList<>();
		VoxyRenderSystem system = IVoxyRenderSystemHolder.getNullable();
		SeamLayout layout = SeamClient.layout;
		ClientLevel level = Minecraft.getInstance().level;
		if (system == null || layout == null || level == null) {
			lines.add("No Voxy, cube or level");
			return lines;
		}
		Mapper mapper = system.getEngine().getMapper();
		int[] owner = new int[3];
		for (int d = -1; d < 6; d++) {
			Direction direction = d < 0 ? null : Direction.from3DDataValue(d);
			int px = x + (direction == null ? 0 : direction.getStepX()), py = y + (direction == null ? 0 : direction.getStepY());
			int pz = z + (direction == null ? 0 : direction.getStepZ());
			StringBuilder line = new StringBuilder((direction == null ? "here" : direction.getSerializedName()) + " " + px + " " + py + " " + pz + ": ");
			WorldSection section = system.getEngine().acquireIfExists(0, px >> 5, py >> 5, pz >> 5);
			if (section == null) {
				line.append("voxy none");
			} else {
				try {
					long voxel = section._unsafeGetRawDataArray()[WorldSection.getIndex(px & 31, py & 31, pz & 31)];
					int light = Mapper.getLightId(voxel);
					String block = Mapper.isAir(voxel) ? "air" : mapper.getBlockStateFromBlockId(Mapper.getBlockId(voxel)).getBlock().getDescriptionId();
					line.append("voxy ").append(block).append(" sky ").append(light & 15).append(" block ").append(light >> 4 & 15);
				} finally {
					section.release();
				}
			}
			BlockPos pos = new BlockPos(px, py, pz);
			if (loaded(level, px >> 4, pz >> 4)) {
				line.append(" | client ").append(level.getBlockState(pos).getBlock().getDescriptionId())
					.append(" sky ").append(level.getBrightness(LightLayer.SKY, pos)).append(" block ").append(level.getBrightness(LightLayer.BLOCK, pos));
			} else {
				line.append(" | client not loaded");
			}
			if (!layout.insideWedge(px, py, pz)) {
				line.append(" | past wedge");
				if (layout.ownerStorage(px, py, pz, owner)) {
					BlockPos at = new BlockPos(owner[0], owner[1], owner[2]);
					line.append(", owner ").append(owner[0]).append(' ').append(owner[1]).append(' ').append(owner[2]);
					if (loaded(level, owner[0] >> 4, owner[2] >> 4)) {
						line.append(' ').append(level.getBlockState(at).getBlock().getDescriptionId())
							.append(" sky ").append(level.getBrightness(LightLayer.SKY, at))
							.append(" light on ").append(level.getLightEngine().lightOnInColumn(SectionPos.getZeroNode(owner[0] >> 4, owner[2] >> 4)));
					} else {
						line.append(" not loaded");
					}
				}
			}
			lines.add(line.toString());
		}
		return lines;
	}

	/** The voxel of {@code state}, with light {@code lit} if it is not negative, else the light at {@code pos}. */
	private static long voxel(Mapper mapper, int lit, LayerLightEventListener sky, LayerLightEventListener block, BlockPos pos, BlockState state, long biomeOf) {
		return lit < 0 ? voxel(mapper, sky, block, pos, state, biomeOf) : Mapper.composeMappingId((byte) lit, mapper.getIdForBlockState(state), Mapper.getBiomeId(biomeOf));
	}

	/** The voxel of {@code state} at {@code pos}, with its light and the biome of {@code biomeOf}. */
	private static long voxel(Mapper mapper, LayerLightEventListener sky, LayerLightEventListener block, BlockPos pos, BlockState state, long biomeOf) {
		int light = Math.min(15, sky.getLightValue(pos)) | Math.min(15, block.getLightValue(pos)) << 4;
		return Mapper.composeMappingId((byte) light, mapper.getIdForBlockState(state), Mapper.getBiomeId(biomeOf));
	}

	/**
	 * Has Voxy store again the chunks of other faces whose voxels past their wedge are filled from the chunk that just
	 * loaded, see {@link #fillPastWedge}. Those voxels lie within a section of the diagonal of their own face.
	 */
	public static void reingestAcrossSeam(ClientLevel level, int chunkX, int chunkZ) {
		SeamLayout layout = SeamClient.layout;
		int x0 = chunkX << 4, z0 = chunkZ << 4;
		if (layout == null || !layout.inRegion(x0 + 8, z0 + 8)) {
			return;
		}
		int face = layout.faceIndexAt(x0 + 8);
		LongOpenHashSet chunks = new LongOpenHashSet();
		int[] cube = new int[3], other = new int[3];
		for (int y = level.getMinY(); y <= level.getMaxY(); y += 16) {
			for (int c = 0; c < 8; c++) {
				layout.toCube(face, x0 + (c & 1) * 15, y + (c >> 1 & 1) * 15, z0 + (c >> 2) * 15, cube);
				for (int g = 0; g < FACES; g++) {
					if (g == face) {
						continue;
					}
					layout.toStorage(g, cube[0], cube[1], cube[2], other);
					int dx = Math.abs(other[0] - layout.offsetX(g)), dy = other[1] - layout.centerY, dz = Math.abs(other[2]);
					if (layout.inRegion(other[0], other[2]) && layout.faceIndexAt(other[0]) == g && dy >= Math.max(dx, dz) - 32) {
						chunks.add(ChunkPos.pack(other[0] >> 4, other[2] >> 4));
					}
				}
			}
		}
		REINGEST.addAll(chunks);
	}

	/**
	 * Stores the chunks that {@link #reingestAcrossSeam} collected, each once. Voxy keeps every chunk it is given in its
	 * queue, also one it holds already. Stored at once on each load, the chunks along a seam were queued again for every
	 * neighbor that loaded, and a rebuild of the renderer queued them all at once: the queue held millions of sections
	 * and filled the heap (#98). While Voxy is busy the chunks wait here, where each one is held once.
	 */
	private static void flushReingest(VoxyRenderSystem system) {
		ClientLevel level = Minecraft.getInstance().level;
		if (REINGEST.isEmpty() || level == null || system.getEngine().instanceIn.getIngestService().getTaskCount() > REINGEST_QUEUE_LIMIT) {
			return;
		}
		// A chunk counts as ready in Sodium once it and its neighbors have their blocks and their light. Stored before its
		// light arrived, a chunk across the seam was dark and stayed dark until a block in it changed. Voxy stores it
		// itself when it is ready.
		LongCollection ready = ChunkTrackerHolder.get(level).getReadyChunks();
		for (long key : REINGEST) {
			LevelChunk chunk = ready.contains(key) ? level.getChunkSource().getChunk(ChunkPos.getX(key), ChunkPos.getZ(key), ChunkStatus.FULL, false) : null;
			if (chunk != null) {
				VoxelIngestService.tryAutoIngestChunk(chunk);
			}
		}
		REINGEST.clear();
	}

	/** Records a chunk that Sodium counts as ready, for {@link #fillPastWedge} on the Voxy threads. */
	public static void chunkReady(ClientLevel level, int x, int z) {
		if (level != readyLevel) {
			READY.clear();
			REINGEST.clear();
			readyLevel = level;
		}
		READY.add(ChunkPos.pack(x, z));
	}

	public static void chunkGone(int x, int z) {
		READY.remove(ChunkPos.pack(x, z));
	}
}
