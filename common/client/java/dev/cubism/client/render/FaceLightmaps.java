package dev.cubism.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import dev.cubism.client.mixin.render.LightTextureAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.iris.CubeShaderPatch;
import dev.cubism.client.compat.sodium.FaceLightBlend;
import dev.cubism.client.compat.sodium.SeamFaces;
import dev.cubism.cube.SeamLayout;
import java.util.function.BiConsumer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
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

	// One lightmap per face
	private static final DynamicTexture[] MAPS = new DynamicTexture[FACES];

	private static final ResourceLocation[] MAP_LOCATIONS =
			new ResourceLocation[FACES];

	// per face state
	private static final FaceLightmapState[] STATES = new FaceLightmapState[FACES];

	// each face's environment data
	private static final FaceEnvironment[] PROBES = new FaceEnvironment[FACES];

	private static final boolean[] PENDING = new boolean[FACES];

	private static boolean ready, rendering, features;

	/**
	 * The weight of the face across an edge, from 0 to a half,
	 * in the 5 bits that sample_lightmap.glsl reads.
	 */
	private static final int WEIGHT_STEPS = 31;

	/**
	 * The face whose lightmap draws, while rendering.
	 */
	private static int drawing;

	/**
	 * The lightmaps for the shaders of vanilla, 16 rows each,
	 * in the order of slot.
	 */
	private static @Nullable DynamicTexture stacked;

	/**
	 * The environment probe that the camera gives to the
	 * extractor of the lightmap while it reads a face.
	 */
	private static @Nullable FaceEnvironment override;

	/**
	 * Location of the texture of the LightMap
	 */
	private static @Nullable ResourceLocation stackedLocation;

	private FaceLightmaps() {}

	public static @Nullable FaceEnvironment probeOverride() {
		return override;
	}

	public static boolean extracting() {
		return override != null;
	}

	private static final class FaceLightmapState {

		public float skyFactor;
		public float blockFactor;

		public Vector3f skyLightColor = new Vector3f();
		public Vector3f ambientColor = new Vector3f();
		public Vector3f blockLightTint = new Vector3f();

		public float brightness;
		public float darknessEffectScale;
		public float nightVisionEffectIntensity;

		public Vector3f nightVisionColor = new Vector3f();

		public float bossOverlayWorldDarkening;

		public boolean needsUpdate;

	}

	private static final class FaceEnvironment {

		public double x;
		public double y;
		public double z;

		public long dayTime;

		public float rainLevel;
		public float thunderLevel;

		public Vec3 skyColor = Vec3.ZERO;

		public void tick(ClientLevel level, Vec3 position) {
			this.x = position.x;
			this.y = position.y;
			this.z = position.z;

			this.dayTime = level.getDayTime();

			this.rainLevel = level.getRainLevel(1.0F);
			this.thunderLevel = level.getThunderLevel(1.0F);

			this.skyColor = level.getSkyColor(position, 1.0F);
		}
	}

	// MAP_LOCATIONS and MAP initializer
	private static void initializeFaceTexture(int face) {
		if (MAPS[face] != null) {
			return;
		}

		DynamicTexture texture = new DynamicTexture(
				LIGHTMAP_SIZE,
				LIGHTMAP_SIZE,
				true
		);

		ResourceLocation location = Minecraft.getInstance()
				.getTextureManager()
				.register("cubism_face_lightmap_" + face, texture);

		MAPS[face] = texture;
		MAP_LOCATIONS[face] = location;
	}

	private static void initializeStackedTexture() {
		if (stacked != null) {
			return;
		}

		stacked = new DynamicTexture(
				LIGHTMAP_SIZE,
				LIGHTMAP_SIZE * slot(FACES, 0),
				true
		);

		stackedLocation = Minecraft.getInstance()
				.getTextureManager()
				.register("cubism_face_lightmaps", stacked);
	}

	/**
	 * Called after the extractor filled the state of the camera.
	 * Each face gets its own environment and lightmap state.
	 */
	public static void extract(
			ClientLevel level,
			FaceLightmapState camera,
			BiConsumer<FaceLightmapState, FaceEnvironment> fill
	) {
		SeamLayout layout = SeamLayout.of(level);

		// A shader pack draws the terrain without the blend at the diagonals.
		// The faces keep the light of the camera on the ground and turn to their own with the orbit.
		float own = SeamClient.IRIS && CubeShaderPatch.packInUse()
				? CubeSky.orbit()
				: 1.0F;

		ready = false;

		if (layout == null || own <= 0.0F) {
			return;
		}

		for (int f = 0; f < FACES; f++) {

			if (PROBES[f] == null) {
				PROBES[f] = new FaceEnvironment();
				STATES[f] = new FaceLightmapState();
			}

			// The middle of the top of the face.
			Vec3 position = new Vec3(
					layout.offsetX(f) + 0.5,
					layout.centerY + layout.radius,
					0.5
			);

			PROBES[f].tick(level, position);

			override = PROBES[f];

			try {
				fill.accept(STATES[f], PROBES[f]);
			} finally {
				override = null;
			}

			FaceLightmapState state = STATES[f];

			// Blend the sky factor with the camera.
			state.skyFactor = Mth.lerp(
					own,
					camera.skyFactor,
					state.skyFactor
			);

			// Blend sky and ambient colors.
			state.skyLightColor = lerp(
					own,
					camera.skyLightColor,
					state.skyLightColor
			);

			state.ambientColor = lerp(
					own,
					camera.ambientColor,
					state.ambientColor
			);

			// Everything else is copied from the camera.
			state.blockFactor = camera.blockFactor;
			state.blockLightTint = new Vector3f(camera.blockLightTint);

			state.brightness = camera.brightness;
			state.darknessEffectScale = camera.darknessEffectScale;
			state.nightVisionEffectIntensity = camera.nightVisionEffectIntensity;

			state.nightVisionColor = new Vector3f(camera.nightVisionColor);

			state.bossOverlayWorldDarkening = camera.bossOverlayWorldDarkening;

			state.needsUpdate = true;

			PENDING[f] = true;
		}

		ready = true;
	}

	private static Vector3f lerp(
			float t,
			Vector3f from,
			Vector3f to
	) {
		return new Vector3f(
				Mth.lerp(t, from.x(), to.x()),
				Mth.lerp(t, from.y(), to.y()),
				Mth.lerp(t, from.z(), to.z())
		);
	}

	/**
	 * Called after a lightmap drew: copies it into its rows of {@link #stacked}, and after the one of the camera draws
	 * the lightmaps of the faces.
	 */
	private static final int LIGHTMAP_SIZE = 16;

	public static void rendered(NativeImage texture) {
		if (!ready) {
			return;
		}

		if (stacked == null) {
			stacked = new DynamicTexture(
					LIGHTMAP_SIZE,
					LIGHTMAP_SIZE * slot(FACES, 0),
					true
			);

			stackedLocation = Minecraft.getInstance()
					.getTextureManager()
					.register("cubism_face_lightmaps", stacked);
		}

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
	 * the light leaves free. Over the skylight: its face, and whether the nearer edge in x and in z is the one at -x or
	 * -z. Over the block light and the top of the skylight: the weights of the faces across those two edges, 5 bits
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
	private static void copyFace(NativeImage texture, int face) {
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

	private static void copy(NativeImage texture, int slot) {
		if (stacked == null) {
			return;
		}

		NativeImage destination = stacked.getPixels();

		if (texture.getWidth() != LIGHTMAP_SIZE
				|| texture.getHeight() != LIGHTMAP_SIZE) {
			throw new IllegalArgumentException(
					"Invalid lightmap dimensions: "
							+ texture.getWidth() + "x" + texture.getHeight()
			);
		}

		int[] pixels = texture.getPixelsRGBA();

		int offsetY = slot * LIGHTMAP_SIZE;

		for (int y = 0; y < LIGHTMAP_SIZE; y++) {
			for (int x = 0; x < LIGHTMAP_SIZE; x++) {
				int color = pixels[y * LIGHTMAP_SIZE + x];

				destination.setPixelRGBA(
						x,
						offsetY + y,
						color
				);
			}
		}
	}

	private static boolean tagging() {
		return ready
				&& stacked != null
				&& stackedLocation != null
				&& !(SeamClient.IRIS && CubeShaderPatch.packInUse());
	}

	/**
	 * Set while vanilla prepares the entities, block entities
	 * and particles of a frame.
	 */
	public static void preparingFeatures(boolean preparing) {
		features = preparing;
	}

	/** Draws the lightmaps of the faces, right after the lightmap of the camera. */
	private static void render() {

		float partialTicks = Minecraft.getInstance()
				.getTimer()
				.getGameTimeDeltaPartialTick(false);

		if (rendering || !ready) {
			return;
		}

		rendering = true;

		try {
			initializeStackedTexture();

			for (int f = 0; f < FACES; f++) {
				if (!PENDING[f]) {
					continue;
				}

				initializeFaceTexture(f);

				DynamicTexture texture = MAPS[f];
				NativeImage pixels = texture.getPixels();

				// Generate the lightmap from the face state.
				generateLightmap(pixels, STATES[f], partialTicks);

				// Upload the face texture.
				texture.upload();

				// Copy this face and its neighboring slots.
				copyFace(pixels, f);

				PENDING[f] = false;
			}

			// Upload all the lightmaps together.
			stacked.upload();

		} finally {
			rendering = false;
		}
	}

	private static float getDarknessGamma(
			LivingEntity entity,
			float partialTicks
	) {
		MobEffectInstance effect = entity.getEffect(MobEffects.DARKNESS);

		return effect != null
				? effect.getBlendFactor(entity, partialTicks)
				: 0.0F;
	}

	private static float calculateDarknessScale(
			LivingEntity entity,
			float gamma,
			float partialTicks
	) {
		float factor = 0.45F * gamma;

		return Math.max(
				0.0F,
				Mth.cos(
						((float) entity.tickCount - partialTicks)
								* (float) Math.PI * 0.025F
				) * factor
		);
	}

	private static float notGamma(float value) {
		float inverse = 1.0F - value;
		return 1.0F - inverse * inverse * inverse * inverse;
	}

	private static void clampColor(Vector3f color) {
		color.set(
				Mth.clamp(color.x(), 0.0F, 1.0F),
				Mth.clamp(color.y(), 0.0F, 1.0F),
				Mth.clamp(color.z(), 0.0F, 1.0F)
		);
	}

	private static void generateLightmap(
			NativeImage pixels,
			FaceLightmapState state,
			float partialTicks
	) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		LocalPlayer player = minecraft.player;

		if (level == null || player == null) {
			return;
		}

		LightTexture lightTexture = minecraft.gameRenderer.lightTexture();
		float skyDarken = level.getSkyDarken(1.0F);

		float skyBrightness;
		if (level.getSkyFlashTime() > 0) {
			skyBrightness = 1.0F;
		} else {
			skyBrightness = skyDarken * 0.95F + 0.05F;
		}

		float darknessEffectScale =
				((Double) minecraft.options.darknessEffectScale().get()).floatValue();

		float darknessGamma =
				getDarknessGamma(player, partialTicks) * darknessEffectScale;

		float darkness =
				calculateDarknessScale(player, darknessGamma, partialTicks)
						* darknessEffectScale;

		float waterVision = player.getWaterVision();
		float nightVision;

		if (player.hasEffect(MobEffects.NIGHT_VISION)) {
			nightVision = GameRenderer.getNightVisionScale(player, partialTicks);
		} else if (waterVision > 0.0F && player.hasEffect(MobEffects.CONDUIT_POWER)) {
			nightVision = waterVision;
		} else {
			nightVision = 0.0F;
		}

		Vector3f skyColor = new Vector3f(skyDarken, skyDarken, 1.0F)
				.lerp(new Vector3f(1.0F, 1.0F, 1.0F), 0.35F);

		float blockFlicker =
				((LightTextureAccessor) lightTexture)
						.cubism$getBlockLightRedFlicker() + 1.5F;

		Vector3f color = new Vector3f();

		boolean forceBright = level.effects().forceBrightLightmap();
		float darkenWorld = minecraft.gameRenderer.getDarkenWorldAmount(partialTicks);
		float gamma = ((Double) minecraft.options.gamma().get()).floatValue();

		for (int sky = 0; sky < 16; sky++) {
			for (int block = 0; block < 16; block++) {
				float skyLight =
						LightTexture.getBrightness(level.dimensionType(), sky)
								* skyBrightness;

				float blockLight =
						LightTexture.getBrightness(level.dimensionType(), block)
								* blockFlicker;

				float green = blockLight
						* ((blockLight * 0.6F + 0.4F) * 0.6F + 0.4F);

				float blue = blockLight
						* (blockLight * blockLight * 0.6F + 0.4F);

				color.set(blockLight, green, blue);

				if (forceBright) {
					color.lerp(new Vector3f(0.99F, 1.12F, 1.0F), 0.25F);
					clampColor(color);
				} else {
					Vector3f skyContribution = new Vector3f(skyColor).mul(skyLight);
					color.add(skyContribution);
					color.lerp(new Vector3f(0.75F, 0.75F, 0.75F), 0.04F);

					if (darkenWorld > 0.0F) {
						Vector3f darkColor = new Vector3f(color)
								.mul(0.7F, 0.6F, 0.6F);

						color.lerp(darkColor, darkenWorld);
					}
				}

				if (nightVision > 0.0F) {
					float max = Math.max(color.x(), Math.max(color.y(), color.z()));

					if (max < 1.0F) {
						Vector3f brightColor = new Vector3f(color).mul(1.0F / max);
						color.lerp(brightColor, nightVision);
					}
				}

				if (!forceBright) {
					if (darkness > 0.0F) {
						color.add(-darkness, -darkness, -darkness);
					}

					clampColor(color);
				}

				Vector3f gammaColor = new Vector3f(
						notGamma(color.x()),
						notGamma(color.y()),
						notGamma(color.z())
				);

				color.lerp(gammaColor, Math.max(0.0F, gamma - darknessGamma));
				color.lerp(new Vector3f(0.75F, 0.75F, 0.75F), 0.04F);
				clampColor(color);

				color.mul(255.0F);

				int red = (int) color.x();
				int greenChannel = (int) color.y();
				int blueChannel = (int) color.z();

				pixels.setPixelRGBA(
						block,
						sky,
						-16777216
								| blueChannel << 16
								| greenChannel << 8
								| red
				);
			}
		}
	}

	public static boolean ready() {
		return ready;
	}

	/**
	 * The lightmaps of the faces across the +X, -X, +Z and -Z edges of a face in its storage frame, for the terrain
	 * shader to blend toward near the diagonals. A face without a lightmap gets {@code fallback}.
	 */
	/**
	 * The lightmaps of the faces across the +X, -X, +Z and -Z edges
	 * of a face in its storage frame.
	 */
	public static ResourceLocation[] neighbors(int face, ResourceLocation fallback) {
		ResourceLocation[] views = {
				fallback, fallback, fallback, fallback
		};

		SeamLayout layout = SeamClient.layout;

		if (layout == null || face < 0 || face >= FACES) {
			return views;
		}

		for (int side = 0; side < 4; side++) {
			int other = neighbor(layout, face, side);

			if (other >= 0) {
				initializeFaceTexture(other);
				views[side] = MAP_LOCATIONS[other];
			}
		}

		return views;
	}

	/**
	 * The face across the +X, -X, +Z or -Z edge
	 * of a face in its storage frame, or -1.
	 */
	private static int neighbor(SeamLayout layout, int face, int side) {
		int[] m = layout.rotation(face);

		int sign = side % 2 == 0 ? 1 : -1;
		int column = side < 2 ? 0 : 2;

		for (int other = 0; other < FACES; other++) {
			int[] n = layout.rotation(other);

			if (n[1] == sign * m[column]
					&& n[4] == sign * m[3 + column]
					&& n[7] == sign * m[6 + column]) {
				return other;
			}
		}

		return -1;
	}

	/**
	 * The lightmap of a face, or fallback where the face has none.
	 */
	public static ResourceLocation of(int face, ResourceLocation fallback) {
		if (!ready
				|| SeamClient.layout == null
				|| face < 0
				|| face >= FACES) {
			return fallback;
		}

		initializeFaceTexture(face);
		return MAP_LOCATIONS[face];
	}

	/**
	 * The lightmap of the folded face that draws now, where the one of the camera is asked for, or {@link #stacked} for the
	 * entities, block entities and particles. The face of the camera gets its lightmap where Sodium binds it for the
	 * terrain (see FaceLightBlend). Without Sodium the terrain is tagged too, so everything gets {@link #stacked}: a light
	 * without a tag reads the row of the camera.
	 */
	/**
	 * The lightmap of the folded face that draws now,
	 * or the stacked lightmap for entities, block entities and particles.
	 */
	public static ResourceLocation view(
			ResourceLocation requested,
			ResourceLocation camera
	) {
		if (!requested.equals(camera)) {
			return requested;
		}

		if (tagging() && (features || !SeamClient.SODIUM)) {
			return stackedLocation;
		}

		return SeamClient.SODIUM
				? of(SeamFaces.working(), requested)
				: requested;
	}
}
