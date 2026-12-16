package dev.cubism.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.iris.CubeShaderPatch;
import dev.cubism.client.compat.sodium.FaceLightBlend;
import dev.cubism.client.compat.sodium.SeamFaces;
import dev.cubism.cube.SeamLayout;
import java.util.function.BiConsumer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * The lightmap of vanilla is one texture for the frame, read at the local time under the camera. The faces of the cube
 * have different local times, so each face gets a lightmap of its own, read at the middle of the face, and it is bound
 * while the terrain and the levels of detail of that face draw. The terrain shader blends them at the diagonals, so a
 * face seen over an edge has its own light, such as day beyond the edge at night. Entities, block entities and
 * particles take the lightmap of their face from {@link #stacked}, see {@link #tag}.
 */
public final class FaceLightmaps {
	private static final int FACES = SeamLayout.FACES.length;
	private static final Lightmap[] MAPS = new Lightmap[FACES];
	private static final LightmapRenderState[] STATES = new LightmapRenderState[FACES];
	private static final EnvironmentAttributeProbe[] PROBES = new EnvironmentAttributeProbe[FACES];
	private static final boolean[] PENDING = new boolean[FACES];
	private static boolean ready, rendering, features;
	/** The weight of the face across an edge, from 0 to a half, in the 5 bits that sample_lightmap.glsl reads. */
	private static final int WEIGHT_STEPS = 31;
	/** The face whose lightmap draws, while {@link #rendering}. */
	private static int drawing;
	/** The lightmaps for the shaders of vanilla, 16 rows each, in the order of {@link #slot}. */
	private static @Nullable GpuTexture stacked;
	private static @Nullable GpuTextureView stackedView;
	/** The probe that the camera gives to the extractor of the lightmap while it reads a face. */
	private static @Nullable EnvironmentAttributeProbe override;

	private FaceLightmaps() {}

	public static @Nullable EnvironmentAttributeProbe probeOverride() {
		return override;
	}

	public static boolean extracting() {
		return override != null;
	}

	/** Called after the extractor filled the state of the camera. {@code fill} reads a state, with the probe that it gets from the camera. */
	public static void extract(ClientLevel level, LightmapRenderState camera, BiConsumer<LightmapRenderState, EnvironmentAttributeProbe> fill) {
		SeamLayout layout = SeamLayout.of(level);
		// A shader pack draws the terrain without the blend at the diagonals, so there a face would step to its own light
		// at the edge. The faces keep the light of the camera on the ground and turn to their own with the orbit.
		float own = SeamClient.IRIS && CubeShaderPatch.packInUse() ? CubeSky.orbit() : 1.0F;
		ready = false;
		if (layout == null || own <= 0.0F) {
			return;
		}
		for (int f = 0; f < FACES; f++) {
			if (PROBES[f] == null) {
				PROBES[f] = new EnvironmentAttributeProbe();
				STATES[f] = new LightmapRenderState();
			}
			// The middle of the top of the face: the surface there has the local time of the face.
			PROBES[f].tick(level, new Vec3(layout.offsetX(f) + 0.5, layout.centerY + layout.radius, 0.5));
			override = PROBES[f];
			try {
				fill.accept(STATES[f], PROBES[f]);
			} finally {
				override = null;
			}
			LightmapRenderState state = STATES[f];
			state.skyFactor = Mth.lerp(own, camera.skyFactor, state.skyFactor);
			state.skyLightColor = lerp(own, camera.skyLightColor, state.skyLightColor);
			state.ambientColor = lerp(own, camera.ambientColor, state.ambientColor);
			// Everything else of a face is the same as of the camera.
			state.blockFactor = camera.blockFactor;
			state.blockLightTint = camera.blockLightTint;
			state.brightness = camera.brightness;
			state.darknessEffectScale = camera.darknessEffectScale;
			state.nightVisionEffectIntensity = camera.nightVisionEffectIntensity;
			state.nightVisionColor = camera.nightVisionColor;
			state.bossOverlayWorldDarkening = camera.bossOverlayWorldDarkening;
			state.needsUpdate = true;
			PENDING[f] = true;
		}
		ready = true;
	}

	private static Vector3fc lerp(float t, Vector3fc from, Vector3fc to) {
		return new Vector3f(Mth.lerp(t, from.x(), to.x()), Mth.lerp(t, from.y(), to.y()), Mth.lerp(t, from.z(), to.z()));
	}

	/**
	 * Called after a lightmap drew: copies it into its rows of {@link #stacked}, and after the one of the camera draws
	 * the lightmaps of the faces.
	 */
	public static void rendered(GpuTexture texture) {
		if (!ready) {
			return;
		}
		var device = RenderSystem.getDevice();
		if (stacked == null) {
			stacked = device.createTexture("Cubism face lightmaps", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				GpuFormat.RGBA8_UNORM, Lightmap.TEXTURE_SIZE, Lightmap.TEXTURE_SIZE * slot(FACES, 0), 1, 1);
			stackedView = device.createTextureView(stacked);
		}
		// The copy needs GlCommandEncoderMixin under OpenGL, which vanilla otherwise draws to a wrong place at an offset.
		if (rendering) {
			copyFace(texture, drawing);
		} else {
			copy(texture, 0);
		}
		render();
	}

	/**
	 * The light of an entity, a block entity or a particle at {@code x y z}, with what the shaders of vanilla need to
	 * blend it in {@link #stacked} as the terrain blends toward the diagonals (see TerrainShaderPatch), in the bits that
	 * the light leaves free. Over the sky light: its face, and whether the nearer edge in x and in z is the one at -x or
	 * -z. Over the block light and the top of the sky light: the weights of the faces across those two edges, 5 bits
	 * each. A shader pack reads the light of its own, so there it stays as it is. A light that vanilla packs again loses
	 * all this and takes the light of the camera.
	 */
	public static int tag(int lightCoords, double x, double y, double z) {
		return tagging() ? tagTerrain(lightCoords, x, y, z) : lightCoords;
	}

	/**
	 * The light of a vertex of the vanilla terrain, tagged as in {@link #tag}. The mesh keeps it from frame to frame, and a
	 * lightmap with one row reads only the light bits, so it is tagged whether or not the lightmaps of the faces are ready.
	 */
	public static int tagTerrain(int lightCoords, double x, double y, double z) {
		SeamLayout layout = SeamClient.layout;
		int bx = Mth.floor(x), bz = Mth.floor(z);
		if (layout == null || !layout.inRegion(bx, bz)) {
			return lightCoords;
		}
		int face = layout.faceIndexAt(bx);
		double lx = x - layout.offsetX(face), ly = y - layout.centerY;
		int xSide = lx >= 0 ? 0 : 1, zSide = z >= 0 ? 0 : 1;
		int wx = weight(layout, face, xSide, ly - Math.abs(lx)), wz = weight(layout, face, 2 + zSide, ly - Math.abs(z));
		return lightCoords & 0x00FF00FF | face + 1 << 24 | xSide << 27 | zSide << 28
			| wx << 8 | (wz & 7) << 13 | (wz >> 3) << 29;
	}

	/** The weight of the face across a side at {@code height} over the diagonal: {@link #WEIGHT_STEPS} for a half. */
	private static int weight(SeamLayout layout, int face, int side, double height) {
		if (height >= FaceLightBlend.WIDTH || neighbor(layout, face, side) < 0) {
			return 0;
		}
		return (int) Math.round((1.0 - Mth.clamp(height / FaceLightBlend.WIDTH, 0.0, 1.0)) * WEIGHT_STEPS);
	}

	/** The rows of {@link #stacked} where the lightmap of a face goes: its own, and the side of each face it is across. */
	private static void copyFace(GpuTexture texture, int face) {
		SeamLayout layout = SeamClient.layout;
		copy(texture, slot(face, 0));
		if (layout == null) {
			return;
		}
		for (int other = 0; other < FACES; other++) {
			for (int side = 0; side < 4; side++) {
				if (neighbor(layout, other, side) == face) {
					copy(texture, slot(other, side + 1));
				}
			}
		}
	}

	/** Slot 0 is the lightmap of the camera; then for each face its own and the ones across +X, -X, +Z and -Z. */
	private static int slot(int face, int part) {
		return 1 + face * 5 + part;
	}

	private static void copy(GpuTexture texture, int slot) {
		int size = Lightmap.TEXTURE_SIZE;
		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(texture, stacked, 0, 0, slot * size, 0, 0, size, size);
	}

	private static boolean tagging() {
		return ready && stackedView != null && !(SeamClient.IRIS && CubeShaderPatch.packInUse());
	}

	/** Set while vanilla prepares the entities, block entities and particles of a frame, which then get {@link #stacked}. */
	public static void preparingFeatures(boolean preparing) {
		features = preparing;
	}

	/** Draws the lightmaps of the faces, right after the lightmap of the camera. */
	private static void render() {
		if (rendering || !ready) {
			return;
		}
		rendering = true;
		try {
			for (int f = 0; f < FACES; f++) {
				if (PENDING[f]) {
					if (MAPS[f] == null) {
						MAPS[f] = new Lightmap();
					}
					drawing = f;
					MAPS[f].render(STATES[f]);
					PENDING[f] = false;
				}
			}
		} finally {
			rendering = false;
		}
	}

	public static boolean ready() {
		return ready;
	}

	/**
	 * The lightmaps of the faces across the +X, -X, +Z and -Z edges of a face in its storage frame, for the terrain
	 * shader to blend toward near the diagonals. A face without a lightmap gets {@code fallback}.
	 */
	public static GpuTextureView[] neighbors(int face, GpuTextureView fallback) {
		GpuTextureView[] views = {fallback, fallback, fallback, fallback};
		SeamLayout layout = SeamClient.layout;
		if (layout == null || face < 0 || face >= FACES) {
			return views;
		}
		for (int side = 0; side < 4; side++) {
			int other = neighbor(layout, face, side);
			if (other >= 0 && MAPS[other] != null) {
				views[side] = MAPS[other].getTextureView();
			}
		}
		return views;
	}

	/** The face across the +X, -X, +Z or -Z edge of a face in its storage frame, or -1. */
	private static int neighbor(SeamLayout layout, int face, int side) {
		int[] m = layout.rotation(face);
		int sign = side % 2 == 0 ? 1 : -1, column = side < 2 ? 0 : 2;
		for (int other = 0; other < FACES; other++) {
			int[] n = layout.rotation(other);
			if (n[1] == sign * m[column] && n[4] == sign * m[3 + column] && n[7] == sign * m[6 + column]) {
				return other;
			}
		}
		return -1;
	}

	/** The lightmap of a face, or {@code fallback} where the face has none. */
	public static GpuTextureView of(int face, GpuTextureView fallback) {
		return !ready || SeamClient.layout == null || face < 0 || face >= FACES || MAPS[face] == null ? fallback : MAPS[face].getTextureView();
	}

	/**
	 * The lightmap of the folded face that draws now, where the one of the camera is asked for, or {@link #stacked} for the
	 * entities, block entities and particles. The face of the camera gets its lightmap where Sodium binds it for the
	 * terrain (see FaceLightBlend). Without Sodium the terrain is tagged too, so everything gets {@link #stacked}: a light
	 * without a tag reads the row of the camera.
	 */
	public static GpuTextureView view(GpuTextureView requested, GpuTextureView camera) {
		if (requested != camera) {
			return requested;
		}
		if (tagging() && (features || !SeamClient.SODIUM)) {
			return stackedView;
		}
		return SeamClient.SODIUM ? of(SeamFaces.working(), requested) : requested;
	}
}
