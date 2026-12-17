package dev.cubism.client.compat.sodium;

import dev.cubism.client.compat.iris.IrisFaceUniforms;
import dev.cubism.client.compat.iris.IrisLink;
import dev.cubism.client.compat.voxy.VoxyFaces;

import dev.cubism.client.SeamClient;
import dev.cubism.client.compat.sodium.mixin.ViewportAccessor;
import dev.cubism.cube.SeamLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;

import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.SortBehavior;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.trigger.CameraMovement;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.caffeinemc.mods.sodium.client.render.viewport.frustum.Frustum;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import dev.cubism.client.render.SeamRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * One Sodium section manager per face region. Sodium draws the sections around one camera, and the face regions lie
 * far apart in storage. The manager of the face that holds the camera is Sodium's own. Every other manager draws
 * from the position that the camera would have in its face, with the fold that turns its face to the camera face.
 */
public final class SeamFaces {
	/** The faces and space, whose chunks are empty but hold the entities and blocks around a camera there. */
	private static final int FACES = SeamLayout.SPACE + 1;
	private static final RenderSectionManager[] managers = new RenderSectionManager[FACES];
	private static final Vector3d[] position = new Vector3d[FACES];
	private static final int[][] motion = new int[FACES][];
	private static final boolean[] drawn = new boolean[FACES];
	// Index 1 is the Iris shadow pass, which draws with another frustum and cull matrix than the main pass.
	private static final Vector3d[][] seen = new Vector3d[2][FACES];
	private static final Matrix4f[][] lastCull = new Matrix4f[2][FACES];
	private static final float[][] lastFog = new float[2][FACES];

	private static @Nullable ClientLevel level;
	private static int renderDistance;
	private static SortBehavior sortBehavior = SortBehavior.OFF;
	private static int primary = -1;
	/** The face whose manager runs or draws right now, or -1 while Sodium's own manager does. */
	private static int working = -1;
	/** Runs after the opaque terrain of every face is drawn. {@link VoxyFaces} draws there, so this class does not load Voxy. */
	public static @Nullable Runnable afterOpaque;

	private SeamFaces() {}

	public static void setWorking(int face) {
		working = face;
	}

	public static boolean active() {
		return primary >= 0;
	}

	public static int primary() {
		return primary;
	}

	public static void start(ClientLevel newLevel, int distance, SortBehavior sort, int face) {
		level = newLevel;
		renderDistance = distance;
		sortBehavior = sort;
		primary = face;
	}

	/** The face whose sections Sodium handles right now: a folded face inside {@link #drive} and {@link #draw}, else the camera face. */
	public static int currentFace() {
		return working >= 0 ? working : primary;
	}

	/** The folded face that draws now, or -1 outside {@link #drive} and {@link #draw}. */
	public static int working() {
		return working;
	}

	public static void setPrimary(int face) {
		primary = face;
	}

	public static int faceOfChunk(int chunkX) {
		SeamLayout layout = SeamClient.layout;
		return layout == null ? 0 : layout.regionOfX((chunkX << 4) + 8);
	}

	public static int faceOfCamera(Camera camera) {
		SeamLayout layout = SeamClient.layout;
		return layout == null ? 0 : layout.regionOfX((int) Math.floor(camera.getPosition().x));
	}

	public static RenderSectionManager manager(int face) {
		if (managers[face] == null) {
			if (level == null) {
				throw new IllegalStateException("ClientLevel is null");
			}

			try (CommandList commandList = RenderDevice.INSTANCE.createCommandList()) {
				managers[face] = new RenderSectionManager(
						level,
						renderDistance,
						commandList
				);

				commandList.flush();
			}
		}

		return managers[face];
	}

	public static @Nullable RenderSectionManager existing(int face) {
		return managers[face];
	}

	/**
	 * Destroys every manager but the one that Sodium destroys itself,
	 * and forgets all of them.
	 */
	public static void destroyAllBut(@Nullable RenderSectionManager keep) {
		for (int f = 0; f < FACES; f++) {
			if (managers[f] != null && managers[f] != keep) {
				managers[f].destroy();
			}

			managers[f] = null;
			drawn[f] = false;
			position[f] = null;

			for (int s = 0; s < 2; s++) {
				seen[s][f] = null;
				lastCull[s][f] = null;
			}
		}

		primary = -1;
		level = null;
	}

	/**
	 * Begins the Iris shadow scope.
	 */
	public static void beginShadowScope() {
		// TODO: Reimplement Iris shadow scope handling.
	}

	/**
	 * Ends the Iris shadow scope.
	 */
	public static void endShadowScope() {
		// TODO: Reimplement Iris shadow scope handling.
	}

	public static void forEachManager(Consumer<RenderSectionManager> action) {
		for (RenderSectionManager manager : managers) {
			if (manager != null) {
				action.accept(manager);
			}
		}
	}

	/** The camera as it would stand in face {@code face}: the inverse of the motion that carries the face to the camera face. */
	private static Vector3d foldedCamera(int[] m, Vec3 camera) {
		double cx = camera.x - m[9], cy = camera.y - m[10], cz = camera.z - m[11];
		return new Vector3d(
			m[0] * cx + m[3] * cy + m[6] * cz,
			m[1] * cx + m[4] * cy + m[7] * cz,
			m[2] * cx + m[5] * cy + m[8] * cz);
	}

	/** The search distance of the render lists that a folded manager builds now, or 0 when no limit applies. */
	private static float searchDistance;

	public static void setSearchDistance(float distance) {
		// The Iris shadow pass draws the sections that cast shadows into view, past the cylinder of the camera.
		searchDistance = working >= 0 && !(SeamClient.IRIS && IrisLink.shadowsActive()) ? distance : 0.0F;
	}

	/**
	 * True when section {@code x y z} of the folded face lies outside the cylinder that Sodium draws about the camera in
	 * the camera face. The test is the one of Sodium's occlusion culler, on the offset turned into the camera frame: high
	 * above the ground, the ground of the camera face is past the cylinder while the ground of the next face, which lies
	 * to the side, is not.
	 */
	public static boolean outsideCameraCylinder(int x, int y, int z) {
		if (working < 0 || searchDistance <= 0.0F || motion[working] == null) {
			return false;
		}
		Vector3d p = position[working];
		int[] m = motion[working];
		double dx = nearestOffset(x, p.x), dy = nearestOffset(y, p.y), dz = nearestOffset(z, p.z);
		double ex = m[0] * dx + m[1] * dy + m[2] * dz;
		double ey = m[3] * dx + m[4] * dy + m[5] * dz;
		double ez = m[6] * dx + m[7] * dy + m[8] * dz;
		return ex * ex + ez * ez >= searchDistance * searchDistance || Math.abs(ey) >= searchDistance;
	}

	/** Like Sodium, from the camera to the nearest point of the section grown by one block on each side. */
	private static double nearestOffset(int section, double camera) {
		double low = (section << 4) - 1 - camera, high = (section << 4) + 17 - camera;
		return low > 0.0 ? low : high < 0.0 ? high : 0.0;
	}

	/** Runs the frame of Sodium for every face but the primary one, from the position that the camera has there. */
	public static void drive(
			Camera camera,
			Viewport viewport,
			boolean occlusion,
			boolean immediately,
			Matrix4f cullMatrix,
			int maxUpdates
	) {
		SeamLayout layout = SeamClient.layout;

		boolean shadow = SeamClient.IRIS && IrisLink.shadowsActive();
		int s = shadow ? 1 : 0;

		for (int f = 0; f < FACES; f++) {
			drawn[f] = false;

			RenderSectionManager manager =
					layout != null && SeamClient.VOXY && f != primary
							? manager(f)
							: managers[f];

			if (layout == null || manager == null || f == primary) {
				continue;
			}

			int[] m = layout.motion(f, primary);

			Vec3 cameraPosition = camera.getPosition();

			if (m[4] == -1
					&& !SeamClient.seesOpposite(
					layout, cameraPosition, renderDistance * 16.0
			)
					|| SeamClient.faceHidden(layout, cameraPosition, f)) {
				continue;
			}

			Vector3d p = foldedCamera(m, cameraPosition);

			double reach = (f == SeamLayout.SPACE
					? SeamLayout.SPACE_HALF
					: layout.spacing / 2.0) + renderDistance * 16.0;

			if (!(SeamClient.VOXY
					&& SeamClient.faceFarView(layout, cameraPosition))
					&& (Math.abs(p.x - layout.offsetX(f)) > reach
					|| Math.abs(p.z) > reach)) {
				continue;
			}

			working = f;

			Frustum frustum = new FoldedFrustum(
					((ViewportAccessor) (Object) viewport).cubism$frustum(),
					m
			);

			Viewport folded = new Viewport(frustum, p);

			Vector3d last = seen[s][f];
			boolean moved = last == null || !last.equals(p);

			if (moved && last != null) {
				manager.processGFNIMovement(new CameraMovement(last, p));
			}

			seen[s][f] = p;
			position[f] = p;
			motion[f] = m;

			// Met à jour la position de caméra connue par Sodium.
			manager.updateCameraState(p, camera);

			/*
			 * TODO : fournir le bon état spectator.
			 * Sodium 0.6.13 utilise ce paramètre pour son culling.
			 */
			boolean spectator = false;

			// Construit les listes de rendu visibles.
			manager.update(camera, folded, spectator);

			// Planifie les tâches de construction des chunks.
			manager.updateChunks(immediately);

			// Récupère les résultats des constructions.
			manager.uploadChunks();

			// Met à jour les régions et le cache.
			manager.cleanupAndFlip();

			manager.tickVisibleRenders();

			drawn[f] = true;
		}

		working = -1;
	}

	private static ChunkRenderMatrices folded(ChunkRenderMatrices matrices, int[] m) {
		Matrix4f turn = new Matrix4f(m[0], m[3], m[6], 0, m[1], m[4], m[7], 0, m[2], m[5], m[8], 0, 0, 0, 0, 1);
		return new ChunkRenderMatrices(matrices.projection(), new Matrix4f(matrices.modelView()).mul(turn));
	}

	private enum FaceRenderGroup {
		OPAQUE,
		TRANSLUCENT
	}

	public static void draw(
			FaceRenderGroup group,
			ChunkRenderMatrices matrices
	) {
		boolean faceUniforms = SeamClient.IRIS;

		int[] faces = group == FaceRenderGroup.TRANSLUCENT
				? farthestFirst()
				: ALL_FACES;

		try {
			for (int f : faces) {
				if (!drawn[f]) {
					continue;
				}

				if (faceUniforms) {
					IrisFaceUniforms.beginFace(motion[f]);
				}

				working = f;

				ChunkRenderMatrices turned = folded(matrices, motion[f]);
				Vector3d p = position[f];

				RenderSectionManager manager = managers[f];

				if (manager == null) {
					continue;
				}

				if (group == FaceRenderGroup.OPAQUE) {
					manager.renderLayer(
							turned,
							DefaultTerrainRenderPasses.SOLID,
							p.x, p.y, p.z
					);

					manager.renderLayer(
							turned,
							DefaultTerrainRenderPasses.CUTOUT,
							p.x, p.y, p.z
					);

				} else if (group == FaceRenderGroup.TRANSLUCENT) {
					manager.renderLayer(
							turned,
							DefaultTerrainRenderPasses.TRANSLUCENT,
							p.x, p.y, p.z
					);
				}
			}
		} finally {
			working = -1;

			if (faceUniforms) {
				IrisFaceUniforms.endFaces();
			}
		}

		if (group == FaceRenderGroup.OPAQUE && afterOpaque != null) {
			afterOpaque.run();
		}
	}

	private static final int[] ALL_FACES = java.util.stream.IntStream.range(0, FACES).toArray();

	/**
	 * The drawn faces, the face farthest from the camera first. Water writes depth, so water drawn first hides the water
	 * of a farther face behind it.
	 */
	private static int[] farthestFirst() {
		SeamLayout layout = SeamClient.layout;
		double[] distance = new double[FACES];
		for (int f = 0; f < FACES; f++) {
			if (drawn[f] && layout != null && f != SeamLayout.SPACE) {
				Vector3d p = position[f];
				distance[f] = Vector3d.length(p.x - layout.offsetX(f), p.y - layout.centerY - layout.radius, p.z);
			}
		}
		int[] order = new int[FACES];
		for (int f = 0; f < FACES; f++) {
			int i = f;
			for (; i > 0 && distance[order[i - 1]] < distance[f]; i--) {
				order[i] = order[i - 1];
			}
			order[i] = f;
		}
		return order;
	}

	private static void drawPass(
			RenderSectionManager manager,
			ChunkRenderMatrices matrices,
			TerrainRenderPass pass,
			Vector3d p
	) {
		manager.renderLayer(
				matrices,
				pass,
				p.x,
				p.y,
				p.z
		);
	}

	/**
	 * Adds the block entities of the faces that were drawn this frame. Each state remembers the motion that carries its
	 * face to the camera face, and the dispatcher computes its camera distance in the frame of its face.
	 */
	public static void extractBlockEntities(Camera camera, float tickDelta, LevelRenderState levelRenderState) {
		BlockEntityRenderDispatcher dispatcher = Minecraft.getInstance().getBlockEntityRenderDispatcher();
		try {
			for (int f = 0; f < FACES; f++) {
				if (!drawn[f]) {
					continue;
				}
				Vector3d p = position[f];
				dispatcher.prepare(new Vec3(p.x, p.y, p.z));
				RenderSectionManager manager = managers[f];
				var lists = manager.getRenderLists().iterator(false);
				while (lists.hasNext()) {
					ChunkRenderList renderList = lists.next();
					RenderRegion region = renderList.getRegion();
					ByteIterator ids = renderList.sectionsWithEntitiesIterator();
					while (ids != null && ids.hasNext()) {
						BlockEntity[] blockEntities = region.getCulledBlockEntities(ids.nextByteAsInt());
						if (blockEntities != null) {
							for (BlockEntity blockEntity : blockEntities) {
								addBlockEntity(dispatcher, blockEntity, tickDelta, false, motion[f], levelRenderState);
							}
						}
					}
				}
				for (RenderSection section : manager.getSectionsWithGlobalEntities()) {
					BlockEntity[] blockEntities = section.getRegion().getGlobalBlockEntities(section.getSectionIndex());
					if (blockEntities != null) {
						for (BlockEntity blockEntity : blockEntities) {
							addBlockEntity(dispatcher, blockEntity, tickDelta, true, motion[f], levelRenderState);
						}
					}
				}
			}
		} finally {
			dispatcher.prepare(camera.position());
		}
	}

	private static void addBlockEntity(BlockEntityRenderDispatcher dispatcher, BlockEntity blockEntity, float tickDelta, boolean global,
		int[] toCamera, LevelRenderState levelRenderState) {
		BlockEntityRenderState state = dispatcher.tryExtractRenderState(blockEntity, tickDelta, null, global);
		if (state != null) {
			levelRenderState.blockEntityRenderStates.add(state);
			SeamRenderer.setBlockEntityMotion(state, toCamera);
		}
	}
}
