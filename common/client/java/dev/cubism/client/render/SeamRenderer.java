package dev.cubism.client.render;

import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.cubism.client.debug.LoadTraceClient;
import dev.cubism.client.SeamClient;
import dev.cubism.client.mixin.render.LevelRendererAccessor;
import dev.cubism.seam.SeamInteraction;
import dev.cubism.cube.SeamLayout;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import dev.cubism.client.mixin.render.LevelExtractorAccessor;
import dev.cubism.client.mixin.render.RenderSectionAccessor;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Draws the chunks of neighbor faces that the server sends across seams. Each neighbor face G is drawn with the
 * rigid motion that maps the storage frame of G onto the storage frame of the camera face F, so G appears folded
 * over the shared cube edge. The vanilla view area only covers the square around the camera, so these sections
 * live here. They use the vanilla compile queue and the vanilla terrain draw code.
 */
public final class SeamRenderer {
	private static final int COMPILES_PER_FRAME = 16;

	private static final LongOpenHashSet chunks = new LongOpenHashSet();
	private static final LongOpenHashSet pendingChunks = new LongOpenHashSet();
	private static final Long2ObjectMap<SeamSection> sections = new Long2ObjectOpenHashMap<>();
	private static final LongLinkedOpenHashSet dirtySections = new LongLinkedOpenHashSet();
	/**
	 * Meshes that change owner when the camera crosses a seam, so the terrain shows while the new owner compiles.
	 * {@code handover} keeps seam meshes until the vanilla view area has a section at their position.
	 * {@code adopted} keeps vanilla meshes until their chunk arrives here as a seam chunk.
	 */
	private static final Long2ObjectMap<SeamSection> handover = new Long2ObjectOpenHashMap<>();
	private static final Long2ObjectMap<SeamSection> adopted = new Long2ObjectOpenHashMap<>();
	/** A kept mesh that finds no new owner in this many frames is released. */
	private static final int KEEP_FRAMES = 200;
	private static int frame;
	private static int lastCameraFace = -1;
	/**
	 * Vanilla sections that took a seam mesh, with the frame when they took it. Vanilla adds a section to its
	 * visible list a few frames after its chunk arrives, so the seam pass draws it until then.
	 */
	private static final Map<SectionRenderDispatcher.RenderSection, Integer> bridging = new IdentityHashMap<>();
	/**
	 * Vanilla sections that got a finished seam mesh for their own position. When the server moves the chunk center
	 * after a crossing, vanilla rebuilt every section of the new face at once, these too, and the frames around it
	 * stuttered. Their first rebuild is skipped. See {@link #keepsSeamMesh}.
	 */
	private static final Set<SectionRenderDispatcher.RenderSection> meshFromSeam = Collections.newSetFromMap(new IdentityHashMap<>());
	private static @Nullable SectionRenderDispatcher dispatcher;
	/** The seam draws of the current frame, one per neighbor face that has sections. */
	public static final List<SeamDraw> frameDraws = new ArrayList<>();

	/**
	 * The sections of one face, and the global uniforms with the camera in the frame of that face. The terrain shader
	 * measures the fog from the position before the model-view matrix, so the camera must be exact in the frame of the
	 * face, fraction included. With the camera of the camera face, the fog of a folded face moved by up to a block
	 * whenever the camera crossed one.
	 */
	public record SeamDraw(
			List<SectionRenderDispatcher.RenderSection> sections,
			double distance
	) {}

	/** What the frame gave the global uniforms, for the uniforms of each face. See {@link #keepGlobals}. */
	private record FrameGlobals(int width, int height, double glintAlpha, long gameTime, float partialTicks, int menuBlurRadius, boolean useRgss) {}
	private static @Nullable FrameGlobals frameGlobals;
	private static boolean writingFaceGlobals;

	/**
	 * The camera in the frame of each region this frame, null for a region not drawn. Translucent quads sort by the
	 * distance to the camera, and a section of another face sorted from the camera in storage drew its ice and water
	 * in the wrong order. Read by the compile threads. See {@link #sortCamera}.
	 */
	private static volatile Vec3[] sortCameras = new Vec3[SeamLayout.SPACE + 1];
	private static @Nullable BlockPos lastSortBlock;

	/** The motion into the camera frame of each seam block entity of the current frame. */
	private static final Map<BlockEntity, int[]> blockEntityMotions = new IdentityHashMap<>();
	/** The motion into the camera frame of each entity of another face region in the current frame. */
	private static final Map<Entity, int[]> entityMotions = new IdentityHashMap<>();

	private SeamRenderer() {}

	/**
	 * The section position each compiled mesh was made for. Weak keys, so a mesh leaves the map when it is released.
	 * Workers add entries while the render thread reads them.
	 */
	public static final Map<SectionRenderDispatcher.CompiledSection, Long> COMPILED_FOR =
			Collections.synchronizedMap(new WeakHashMap<>());

	public static void onChunkLoaded(ChunkPos pos) {
		if (SeamClient.SODIUM) {
			return;
		}

		chunks.add(pos.toLong());
		pendingChunks.add(pos.toLong());

		// The border faces of a neighbor chunk were built against a missing chunk.
		markChunkDirty(pos.x - 1, pos.z);
		markChunkDirty(pos.x + 1, pos.z);
		markChunkDirty(pos.x, pos.z - 1);
		markChunkDirty(pos.x, pos.z + 1);
	}

	/**
	 * Marks the sections across the seams of a chunk dirty, in every face that touches it.
	 * Those sections read the blocks of this chunk at their wedge boundary,
	 * and may have been built before it arrived.
	 */
	public static void markAcrossSeamsDirty(ChunkPos pos) {
		Minecraft minecraft = Minecraft.getInstance();
		SeamLayout layout = SeamClient.layout;
		ClientLevel level = minecraft.level;

		if (layout == null || level == null
				|| !layout.inRegion(pos.getMiddleBlockX(), pos.getMiddleBlockZ())) {
			return;
		}

		int offset = layout.offsetX(layout.regionOfX(pos.getMiddleBlockX()));
		int[] owner = new int[3];
		LongOpenHashSet targets = new LongOpenHashSet();

		for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
			for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
				// The first block under the wedge boundary of the column, which belongs to the neighbor face.
				int y = layout.centerY + Math.max(Math.abs(x - offset), Math.abs(z)) - 1;

				if (y >= level.getMinBuildHeight() && y <= level.getMaxBuildHeight()
						&& layout.ownerStorage(x, y, z, owner)) {
					targets.add(SectionPos.asLong(
							SectionPos.blockToSectionCoord(owner[0]),
							SectionPos.blockToSectionCoord(owner[1]),
							SectionPos.blockToSectionCoord(owner[2])
					));
				}
			}
		}

		LongIterator iterator = targets.iterator();
		while (iterator.hasNext()) {
			long node = iterator.nextLong();

			minecraft.levelRenderer.setSectionDirtyWithNeighbors(
					SectionPos.x(node),
					SectionPos.y(node),
					SectionPos.z(node)
			);
		}
	}

	private static boolean markingAcross;
	private static final int[][] NO_RANGES = new int[0][];
	private static final Long2ObjectMap<int[][]> acrossRanges = new Long2ObjectOpenHashMap<>();

	/**
	 * Marks the sections across the seam of a dirty section dirty too, because they mesh against its blocks and
	 * light. Only a section that its wedge boundary passes through has such sections. The part of the section
	 * outside its wedge, grown by one block, maps to a box in each owner face. That box can span three sections per
	 * axis, so every section in its range is marked. The diagonal planes cut the part outside the wedge, so its
	 * extent comes from all blocks on the surface of the grown section, not from the corners alone: a part that holds
	 * only one corner still reaches along the edges from it, into other sections of the owner face. The guard stops
	 * the marks from bouncing back across the seam.
	 */
	public static void markAcrossSeamDirty(int sectionX, int sectionY, int sectionZ, boolean playerChanged) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null || markingAcross) {
			return;
		}

		int[][] ranges = acrossRanges.computeIfAbsent(
				SectionPos.asLong(sectionX, sectionY, sectionZ),
				node -> rangesAcross(layout, sectionX, sectionY, sectionZ)
		);

		if (ranges.length == 0) {
			return;
		}

		markingAcross = true;
		try {
			LevelRendererAccessor renderer =
					(LevelRendererAccessor) Minecraft.getInstance().levelRenderer;

			for (int[] range : ranges) {
				if (range == null) {
					continue;
				}

				for (int x = range[0]; x <= range[3]; x++) {
					for (int y = range[1]; y <= range[4]; y++) {
						for (int z = range[2]; z <= range[5]; z++) {
							renderer.cubism$setSectionDirty(x, y, z, playerChanged);
						}
					}
				}
			}
		} finally {
			markingAcross = false;
		}
	}

	/** Per owner face, the min and max section coordinates on each axis, or no ranges for a section with none. */
	private static int[][] rangesAcross(SeamLayout layout, int sectionX, int sectionY, int sectionZ) {
		int minX = SectionPos.sectionToBlockCoord(sectionX) - 1;
		int minY = SectionPos.sectionToBlockCoord(sectionY) - 1;
		int minZ = SectionPos.sectionToBlockCoord(sectionZ) - 1;
		int[] owner = new int[3];
		int outsideCorners = 0;
		for (int corner = 0; corner < 8; corner++) {
			if (outside(layout, minX + ((corner & 1) != 0 ? 17 : 0), minY + ((corner & 2) != 0 ? 17 : 0), minZ + ((corner & 4) != 0 ? 17 : 0), owner)) {
				outsideCorners++;
			}
		}
		// The wedge and the box are convex, so with all corners inside the wedge the whole box is. With all corners
		// and the center outside, the whole section is outside its wedge and draws nothing.
		if (outsideCorners == 0 || outsideCorners == 8 && outside(layout, minX + 9, minY + 9, minZ + 9, owner)) {
			return NO_RANGES;
		}
		int[][] ranges = new int[SeamLayout.FACES.length][];
		for (int dx = 0; dx <= 17; dx++) {
			for (int dy = 0; dy <= 17; dy++) {
				boolean side = dx == 0 || dx == 17 || dy == 0 || dy == 17;
				for (int dz = 0; dz <= 17; dz += side ? 1 : 17) {
					if (!outside(layout, minX + dx, minY + dy, minZ + dz, owner)) {
						continue;
					}
					int face = layout.regionOfX(owner[0]);
					int[] range = ranges[face];
					if (range == null) {
						range = ranges[face] = new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
					}
					for (int axis = 0; axis < 3; axis++) {
						int section = SectionPos.blockToSectionCoord(owner[axis]);
						range[axis] = Math.min(range[axis], section);
						range[axis + 3] = Math.max(range[axis + 3], section);
					}
				}
			}
		}
		return ranges;
	}

	/** True when a storage position is outside its wedge, with the position of the real block in {@code owner}. */
	private static boolean outside(SeamLayout layout, int x, int y, int z, int[] owner) {
		return layout.ownerStorage(x, y, z, owner) && (owner[0] != x || owner[1] != y || owner[2] != z);
	}

	public static void onChunkUnloaded(ChunkPos pos) {
		LoadTraceClient.count("seamChunk.unloaded");

		if (SeamClient.SODIUM) {
			return;
		}

		chunks.remove(pos.toLong());
		pendingChunks.remove(pos.toLong());

		for (long node : sectionNodes(pos.x, pos.z)) {
			SeamSection section = sections.remove(node);
			if (section != null) {
				section.reset();
				dirtySections.remove(node);
			}
		}
	}

	/**
	 * The section positions of a chunk column. A crossing moves thousands of chunks at once, so a chunk looks up its
	 * sections by position, not by a scan of all sections.
	 */
	private static long[] sectionNodes(int chunkX, int chunkZ) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return new long[0];
		}

		long[] nodes = new long[level.getSectionsCount()];
		for (int i = 0; i < nodes.length; i++) {
			nodes[i] = SectionPos.asLong(chunkX, level.getMinSection() + i, chunkZ);
		}
		return nodes;
	}

	/**
	 * The chunk is now in the vanilla view area. Its seam meshes show there until vanilla compiles its own.
	 */
	public static void onChunkMovedToVanilla(ChunkPos pos) {
		if (SeamClient.SODIUM) {
			return;
		}

		long chunkKey = ChunkPos.asLong(pos.x, pos.z);
		chunks.remove(chunkKey);
		pendingChunks.remove(chunkKey);

		ViewArea viewArea = ((LevelRendererAccessor) Minecraft.getInstance().levelRenderer)
				.cubism$getViewArea();

		for (long node : sectionNodes(pos.x, pos.z)) {
			SeamSection section = sections.remove(node);
			if (section == null) {
				continue;
			}

			dirtySections.remove(node);

			SectionRenderDispatcher.RenderSection target = null;

			if (viewArea != null) {
				for (SectionRenderDispatcher.RenderSection candidate : viewArea.sections) {
					if (candidate.getOrigin().equals(section.storageOrigin)) {
						target = candidate;
						break;
					}
				}
			}

			SectionRenderDispatcher.CompiledSection compiled = section.getCompiled();

			if (compiled == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {
				LoadTraceClient.count("toVanilla.noMesh");
				section.reset();
			} else if (target != null
					&& SectionPos.asLong(
					SectionPos.blockToSectionCoord(target.getOrigin().getX()),
					SectionPos.blockToSectionCoord(target.getOrigin().getY()),
					SectionPos.blockToSectionCoord(target.getOrigin().getZ())
			) == node
					&& target.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {

				LoadTraceClient.count("toVanilla.meshMoved");

				moveMesh(section, target);
				bridging.put(target, frame);
				meshFromSeam.add(target);
				section.reset();

			} else {
				LoadTraceClient.count("toVanilla.meshKept");
				keep(handover, node, section);
			}
		}
	}

	/**
	 * The chunk left the vanilla view area for the seam store. With a large view distance, many vanilla sections keep
	 * their position across a crossing, so their meshes stay for the seam renderer here, not in {@link #onVanillaSectionMoving}.
	 */
	public static void onChunkMovedToSeam(ChunkPos pos) {
		if (SeamClient.SODIUM) {
			return;
		}

		Minecraft minecraft = Minecraft.getInstance();
		LevelRenderer levelRenderer = minecraft.levelRenderer;
		ViewArea viewArea =
				((LevelRendererAccessor) levelRenderer).cubism$getViewArea();

		if (viewArea == null) {
			return;
		}

		SectionRenderDispatcher current =
				minecraft.levelRenderer.getSectionRenderDispatcher();

		if (current == null) {
			return;
		}

		for (SectionRenderDispatcher.RenderSection section : viewArea.sections) {
			BlockPos origin = section.getOrigin();

			int sectionX = SectionPos.blockToSectionCoord(origin.getX());
			int sectionY = SectionPos.blockToSectionCoord(origin.getY());
			int sectionZ = SectionPos.blockToSectionCoord(origin.getZ());

			// On ne conserve que les sections de la colonne du chunk concerné.
			if (sectionX != pos.x || sectionZ != pos.z) {
				continue;
			}

			long node = SectionPos.asLong(sectionX, sectionY, sectionZ);

			if (section.getCompiled()
					!= SectionRenderDispatcher.CompiledSection.UNCOMPILED
					&& !sections.containsKey(node)) {

				SeamSection holder = new SeamSection(current, node);

				LoadTraceClient.count("toSeam.meshAdopted");
				moveMesh(section, holder);
				keep(adopted, node, holder);
			}
		}
	}

	/**
	 * When the two faces are next to each other in storage, the view squares before and after a crossing overlap.
	 * Vanilla sections of the old face in the overlap do not move, and vanilla stops drawing them at once, but their
	 * chunks reach the seam store only when the server moves the chunk center a few frames later. Their meshes go to
	 * the seam renderer now, so that the old face does not disappear for those frames.
	 */
	private static void adoptOtherFaceSections(@Nullable ViewArea viewArea, SeamLayout layout, int cameraFace) {
		if (viewArea == null) {
			return;
		}
		SectionPos center = SectionPos.of(
				Minecraft.getInstance().gameRenderer.getMainCamera().getBlockPosition()
		);

		int radius = viewArea.getViewDistance();
		for (int x = center.x() - radius; x <= center.x() + radius; x++) {
			if (layout.regionOfX(SectionPos.sectionToBlockCoord(x)) == cameraFace) {
				continue;
			}
			for (int z = center.z() - radius; z <= center.z() + radius; z++) {
				onChunkMovedToSeam(new ChunkPos(x, z));
			}
		}
	}

	/**
	 * Called before a vanilla section moves to {@code newNode}. When the section leaves the face region of its new
	 * position, or its face is no longer the camera face, its chunk is about to become a seam chunk, so the mesh stays
	 * for the seam renderer.
	 */
	public static void onVanillaSectionMoving(
			SectionRenderDispatcher.RenderSection section,
			long newNode
	) {
		meshFromSeam.remove(section);

		SeamLayout layout = SeamClient.layout;

		if (layout == null
				|| section instanceof SeamSection
				|| section.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {
			return;
		}

		// In 1.21.1, RenderSection no longer exposes getSectionNode().
		// Its origin is a block position, so convert it back to section coordinates.
		BlockPos origin = section.getOrigin();

		long oldNode = SectionPos.asLong(
				SectionPos.blockToSectionCoord(origin.getX()),
				SectionPos.blockToSectionCoord(origin.getY()),
				SectionPos.blockToSectionCoord(origin.getZ())
		);

		int oldFace = layout.regionOfX(
				SectionPos.sectionToBlockCoord(SectionPos.x(oldNode))
		);

		int newFace = layout.regionOfX(
				SectionPos.sectionToBlockCoord(SectionPos.x(newNode))
		);

		int cameraFace = layout.regionOfX(
				Minecraft.getInstance()
						.gameRenderer
						.getMainCamera()
						.getBlockPosition()
						.getX()
		);

		if (oldFace == newFace && oldFace == cameraFace) {
			return;
		}

		SeamSection seam = sections.get(oldNode);

		if (seam != null) {
			if (seam.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {
				moveMesh(section, seam);
			}
			return;
		}

		LoadTraceClient.count("vanillaMoving.meshAdopted");

		SeamSection holder = new SeamSection(
				Minecraft.getInstance()
						.levelRenderer
						.getSectionRenderDispatcher(),
				oldNode
		);

		moveMesh(section, holder);
		keep(adopted, oldNode, holder);
	}

	public static void onVanillaSectionMoved(SectionRenderDispatcher.RenderSection section) {
		if (section instanceof SeamSection || handover.isEmpty()) {
			return;
		}

		long node = SectionPos.asLong(section.getOrigin());
		SeamSection kept = handover.remove(node);

		if (kept != null) {
			if (section.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {
				LoadTraceClient.count("vanillaMoved.handoverUsed");
				moveMesh(kept, section);
				bridging.put(section, frame);
				meshFromSeam.add(section);
			}

			kept.reset();
		}
	}

	/** True once for a section with a mesh from the seam renderer, which then needs no rebuild for its new position. */
	public static boolean keepsSeamMesh(SectionRenderDispatcher.RenderSection section) {
		return !meshFromSeam.isEmpty() && meshFromSeam.remove(section);
	}

	/** Moves the mesh with its GPU buffers, which the dispatcher keys by mesh. The target shows it at once, with no fade-in. */
	private static void moveMesh(
			SectionRenderDispatcher.RenderSection from,
			SectionRenderDispatcher.RenderSection to
	) {
		// Transfère les données compilées.
		SectionRenderDispatcher.CompiledSection compiled =
				from.compiled.getAndSet(SectionRenderDispatcher.CompiledSection.UNCOMPILED);

		to.compiled.set(compiled);

		// Transfère les buffers GPU.
		Map<RenderType, VertexBuffer> fromBuffers =
				((RenderSectionAccessor) from).cubism$getBuffers();

		Map<RenderType, VertexBuffer> toBuffers =
				((RenderSectionAccessor) to).cubism$getBuffers();

		toBuffers.putAll(fromBuffers);
		fromBuffers.clear();
	}

	private static void keep(Long2ObjectMap<SeamSection> store, long node, SeamSection section) {
		section.keptSince = frame;
		SeamSection previous = store.put(node, section);
		if (previous != null && previous != section) {
			previous.reset();
		}
	}

	private static void releaseKept(boolean all) {
		for (Long2ObjectMap<SeamSection> store : List.of(handover, adopted)) {
			var iterator = store.values().iterator();
			while (iterator.hasNext()) {
				SeamSection section = iterator.next();
				if (all || frame - section.keptSince > KEEP_FRAMES) {
					LoadTraceClient.count(all ? "released.all" : "released.timeout");
					section.reset();
					iterator.remove();
				}
			}
		}
	}

	public static void markDirty(int sectionX, int sectionY, int sectionZ, boolean urgent) {
		if (SeamClient.SODIUM) {
			return;
		}
		long node = SectionPos.asLong(sectionX, sectionY, sectionZ);
		if (sections.containsKey(node)) {
			// While chunks load, light updates keep hundreds of sections in the queue. A changed block would wait
			// behind them, so its section goes first.
			if (urgent) {
				dirtySections.addAndMoveToFirst(node);
			} else {
				dirtySections.add(node);
			}
		} else if (chunks.contains(ChunkPos.asLong(sectionX, sectionZ))) {
			// A block placed in an empty section gives the section its first geometry.
			pendingChunks.add(ChunkPos.asLong(sectionX, sectionZ));
		}
	}

	private static void markChunkDirty(int chunkX, int chunkZ) {
		if (chunks.contains(ChunkPos.asLong(chunkX, chunkZ))) {
			for (long node : sectionNodes(chunkX, chunkZ)) {
				if (sections.containsKey(node)) {
					dirtySections.add(node);
				}
			}
		}
	}

	public static void reset() {
		for (SeamSection section : sections.values()) {
			section.reset();
		}
		sections.clear();
		dirtySections.clear();
		releaseKept(true);
		bridging.clear();
		meshFromSeam.clear();
		pendingChunks.clear();
		pendingChunks.addAll(chunks);
		frameDraws.clear();
		dispatcher = null;
	}

	/** Forgets all chunks. Called when the client leaves the level. */
	public static void clear() {
		reset();
		acrossRanges.clear();
		chunks.clear();
		pendingChunks.clear();
	}

	/**
	 * Compiles waiting sections, then builds one draw per neighbor face with {@code prepare}: the vanilla method
	 * that turns {@code LevelRenderer.visibleSections} into a draw for a model-view matrix. Sections that show
	 * outside {@code frustum}, which is in the frame of the camera face, are not drawn.
	 */
	public static void prepareFrame(
			LevelRenderer levelRenderer,
			Matrix4fc modelView,
			BlockPos cameraBlock,
			Vec3 cameraPos,
			Frustum frustum,
			Preparer prepare
	) {
		frameDraws.clear();

		SeamLayout layout = SeamClient.layout;
		ClientLevel level = Minecraft.getInstance().level;
		SectionRenderDispatcher current = levelRenderer.getSectionRenderDispatcher();

		if (layout == null || level == null || current == null) {
			return;
		}

		if (current != dispatcher) {
			reset();
			dispatcher = current;
		}

		frame++;
		releaseKept(false);
		createPendingSections(level, current);
		compileDirtySections(level);

		int cameraFace = layout.regionOfX(cameraBlock.getX());

		if (cameraFace != lastCameraFace) {
			lastCameraFace = cameraFace;

			ViewArea viewArea = ((LevelRendererAccessor) levelRenderer)
					.cubism$getViewArea();

			adoptOtherFaceSections(viewArea, layout, cameraFace);
		}

		if (sections.isEmpty() && adopted.isEmpty() && bridging.isEmpty()) {
			sortCameras = new Vec3[SeamLayout.SPACE + 1];
			return;
		}

		ObjectArrayList<SectionRenderDispatcher.RenderSection> visible =
				((LevelRendererAccessor) levelRenderer).cubism$getVisibleSections();

		List<SectionRenderDispatcher.RenderSection> vanillaVisible =
				new ArrayList<>(visible);

		if (!bridging.isEmpty()) {
			for (SectionRenderDispatcher.RenderSection section : vanillaVisible) {
				bridging.remove(section);
			}

			bridging.entrySet().removeIf(entry ->
					frame - entry.getValue() > KEEP_FRAMES
							|| layout.regionOfX(entry.getKey().getOrigin().getX()) != cameraFace
			);
		}

		Vec3[] cameras = new Vec3[SeamLayout.SPACE + 1];

		// TODO : remap this dumb behavior to the genuine behavior of 26.3 versions that's a placeholder because i'm lazy
		boolean sorted = true;

		boolean resort = sorted && !cameraBlock.equals(lastSortBlock);
		lastSortBlock = cameraBlock;

		try {
			for (int face = 0; face < SeamLayout.FACES.length; face++) {
				int[] shown = layout.motion(face, cameraFace);

				if ((shown[4] == -1
						&& !SeamClient.seesOpposite(
						layout,
						cameraPos,
						Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0
				))
						|| SeamClient.faceHidden(layout, cameraPos, face)) {
					continue;
				}

				visible.clear();

				FaceTransform transform = FaceTransform.of(
						layout,
						cameraFace,
						face,
						cameraBlock,
						cameraPos
				);

				cameras[face] = transform.camera;

				if (face == cameraFace) {
					visible.addAll(bridging.keySet());
				}

				for (Long2ObjectMap<SeamSection> store : List.of(sections, adopted)) {
					for (SeamSection section : store.values()) {
						if (layout.regionOfX(section.storageOrigin.getX()) != face) {
							continue;
						}

						AABB box = shownBox(shown, section.storageOrigin);

						if (frustum.isVisible(box)
								&& (store == adopted
								|| face == cameraFace
								|| !groundMissing(level, layout, cameraFace, box))) {

							visible.add(section);

							if (resort) {
								resortIfTurned(section, transform.camera, cameraBlock, current);
							}
						}
					}
				}

				if (sorted && visible.size() > 1) {
					Vec3 camera = transform.camera;

					visible.sort(Comparator.comparingDouble(section -> {
						BlockPos origin = section.getOrigin();

						return Mth.lengthSquared(
								origin.getX() + 8.0 - camera.x,
								origin.getY() + 8.0 - camera.y,
								origin.getZ() + 8.0 - camera.z
						);
					}));
				}

				if (!visible.isEmpty()) {
					Vec3 camera = transform.camera;

					double distance = Math.sqrt(Mth.lengthSquared(
							camera.x - layout.offsetX(face),
							camera.y - layout.centerY - layout.radius,
							camera.z
					));

					frameDraws.add(new SeamDraw(
							prepare.prepare(
									new Matrix4f(modelView).mul(transform.rotation)
							),
							distance
					));
				}
			}

			frameDraws.sort(
					Comparator.comparingDouble(SeamDraw::distance).reversed()
			);

		} finally {
			sortCameras = cameras;
			visible.clear();
			visible.addAll(vanillaVisible);
		}
	}

	/**
	 * Vanilla resorts only the sections in its own view area, so the seam sections follow its rule here, after the
	 * camera moved to another block: resort when the camera is level with the section on an axis, when it is near, or
	 * when it went to another side of it.
	 */
	private static void resortIfTurned(
			SectionRenderDispatcher.RenderSection section,
			Vec3 camera,
			BlockPos cameraBlock,
			SectionRenderDispatcher dispatcher
	) {
		BlockPos origin = section.getOrigin();

		boolean near = origin.offset(8, 8, 8)
				.closerToCenterThan(camera, 32);

		boolean axisAligned = section.isAxisAlignedWith(
				cameraBlock.getX(),
				cameraBlock.getY(),
				cameraBlock.getZ()
		);

		if (axisAligned || near) {
			section.resortTransparency(RenderType.translucent(), dispatcher);
		}
	}

	/** The camera that the translucent quads of a section sort by: the camera in the frame of its face. */
	public static Vec3 sortCamera(Vec3 camera, long sectionNode) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null) {
			return camera;
		}
		Vec3 inFace = sortCameras[layout.regionOfX(SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode)))];
		return inFace != null ? inFace : camera;
	}

	/**
	 * Vanilla draws its sections at their storage position, which is right only in the camera face. After a crossing,
	 * the chunks of the old face stay in the vanilla store until the server moves the chunk center. A block or light
	 * update in those frames compiles their sections again, and vanilla drew them floating in the new face.
	 */
	public static void hideOtherFacesFromVanilla(LevelRenderer levelRenderer, Vec3 cameraPos) {
		SeamLayout layout = SeamClient.layout;
		if (layout != null) {
			int cameraFace = layout.regionOfX(Mth.floor(cameraPos.x));

			ObjectArrayList<SectionRenderDispatcher.RenderSection> visible =
					((LevelRendererAccessor) levelRenderer).cubism$getVisibleSections();

			visible.removeIf(
				section -> layout.regionOfX(SectionPos.sectionToBlockCoord(SectionPos.x(section.getOrigin().getX()))) != cameraFace
			);
		}
	}

	/**
	 * True when a section of a neighbor face shows in a chunk column of the camera face that the server sends but the
	 * client does not have yet. The neighbor terrain shows below the ground of the camera face near a seam, and while
	 * that ground loads, it showed through the hole, or floated with nothing around it.
	 */
	private static boolean groundMissing(ClientLevel level, SeamLayout layout, int cameraFace, AABB box) {
		// The view radius of the player on the server is its requested render distance, capped by the server. One
		// chunk less leaves out the edge of the square, where the chunks may never come.
		int radius = Math.clamp(Minecraft.getInstance().options.renderDistance().get(), 2, Math.max(2, SeamClient.serverViewRadius)) - 1;
		int minX = SectionPos.blockToSectionCoord(Mth.floor(box.minX + 0.5));
		int maxX = SectionPos.blockToSectionCoord(Mth.floor(box.maxX - 0.5));
		int minZ = SectionPos.blockToSectionCoord(Mth.floor(box.minZ + 0.5));
		int maxZ = SectionPos.blockToSectionCoord(Mth.floor(box.maxZ - 0.5));
		for (int x = minX; x <= maxX; x++) {
			if (layout.regionOfX(SectionPos.sectionToBlockCoord(x, 8)) != cameraFace) {
				continue;
			}
			for (int z = minZ; z <= maxZ; z++) {
				if (ChunkTrackingView.isInViewDistance(SeamClient.viewCenterX, SeamClient.viewCenterZ, radius, x, z)
					&& level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) == null) {
					return true;
				}
			}
		}
		return false;
	}

	/** The box of a section where it shows in the camera face, for the motion {@code m} into that face. */
	private static AABB shownBox(int[] m, BlockPos origin) {
		Vec3 min = Vec3.atLowerCornerOf(origin);
		return new AABB(SeamInteraction.move(m, min), SeamInteraction.move(m, min.add(16.0, 16.0, 16.0)));
	}

	/**
	 * Adds the block entities of seam sections, such as chests and signs, which vanilla draws apart from the
	 * terrain. Vanilla culls a block entity by its distance to the dispatcher camera, so the dispatcher gets the
	 * camera in the frame of each face for its block entities. The kept and bridged meshes of a crossing bring their
	 * block entities too, or banners and signs vanish while the terrain around them shows. So do the seam and handover
	 * sections of the camera face: vanilla extracts before it moves its view area to the camera, so in the first frame
	 * after a crossing it has no sections of the new face, and its chests and signs blinked out.
	 */
	public static void extractBlockEntities(BlockEntityRenderDispatcher dispatcher, Vec3 cameraPos, float partialTicks, List<BlockEntityRenderState> out) {
		if (SeamClient.SODIUM) {
			return;
		}
		blockEntityMotions.clear();
		SeamLayout layout = SeamClient.layout;
		if (layout == null || sections.isEmpty() && adopted.isEmpty() && bridging.isEmpty()) {
			return;
		}
		int cameraFace = layout.regionOfX(Mth.floor(cameraPos.x));
		for (SectionRenderDispatcher.RenderSection section : bridging.keySet()) {
			for (BlockEntity blockEntity : section.getSectionMesh().getRenderableBlockEntities()) {
				BlockEntityRenderState state = dispatcher.tryExtractRenderState(blockEntity, partialTicks, null, false);
				if (state != null) {
					out.add(state);
				}
			}
		}
		try {
			for (int face = 0; face < SeamLayout.FACES.length; face++) {
				int[] toCamera = face == cameraFace ? null : layout.motion(face, cameraFace);
				dispatcher.prepare(toCamera == null ? cameraPos : SeamInteraction.move(layout.motion(cameraFace, face), cameraPos));
				for (Long2ObjectMap<SeamSection> store : toCamera == null ? List.of(sections, adopted, handover) : List.of(sections, adopted)) {
					for (SeamSection section : store.values()) {
						if (layout.regionOfX(section.storageOrigin.getX()) != face) {
							continue;
						}
						for (BlockEntity blockEntity : section.getSectionMesh().getRenderableBlockEntities()) {
							BlockEntityRenderState state = dispatcher.tryExtractRenderState(blockEntity, partialTicks, null, false);
							if (state != null) {
								out.add(state);
								if (toCamera != null) {
									blockEntityMotions.put(state, toCamera);
								}
							}
						}
					}
				}
			}
		} finally {
			dispatcher.prepare(cameraPos);
		}
	}

	/**
	 * Adds the entities of other face regions, such as item frames and mobs that the server sends across seams.
	 * Vanilla culls them, because the frustum and the distance check use the stored position. Here the distance
	 * check uses the camera moved into the frame of the entity, and the frustum is skipped.
	 */
	public static void extractEntities(ClientLevel level, EntityRenderDispatcher dispatcher, Vec3 cameraPos, DeltaTracker deltaTracker, List<EntityRenderState> out) {
		entityMotions.clear();
		SeamLayout layout = SeamClient.layout;
		int cameraFace = layout == null ? -1 : SeamInteraction.regionFace(layout, cameraPos.x, cameraPos.z);
		if (cameraFace < 0) {
			return;
		}
		for (Entity entity : level.entitiesForRendering()) {
			int face = SeamInteraction.regionFace(layout, entity.getX(), entity.getZ());
			if (face < 0 || face == cameraFace || SeamClient.faceHidden(layout, cameraPos, face)) {
				continue;
			}
			// The renderer lerps from the old position. A new entity has it at the origin until it ticks, so vanilla sets
			// it on the first frame. A torn one is snapped too, as the frame between would draw it out in the sky.
			if (entity.tickCount == 0 || torn(entity)) {
				entity.xOld = entity.getX();
				entity.yOld = entity.getY();
				entity.zOld = entity.getZ();
			}
			Vec3 camera = SeamInteraction.move(layout.motion(cameraFace, face), cameraPos);
			if (entity.shouldRender(camera.x, camera.y, camera.z)) {
				// As in vanilla, a frozen entity stays at its position. The running partial tick moved it back and forth
				// between its last two positions while a replay was paused.
				EntityRenderState state = dispatcher.extractEntity(entity, deltaTracker.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity)));
				out.add(state);
				if (SeamClient.ENTITY_CULLING) {
					dev.cubism.client.compat.entityculling.EntityCullingLink.shown(entity);
				}
				entityMotions.put(state, layout.motion(face, cameraFace));
			}
		}
	}

	/**
	 * An entity whose last-frame position is far from its position, as after a crossing that its old position did not
	 * follow, such as two crossings at a corner. The frame between the two would draw it somewhere on the line between
	 * two faces, which is out in the sky. Vanilla snaps moves this long, so such an entity only waits for its next tick.
	 */
	/** True when a seam, adopted or handover section holds a mesh for the section of a position. */
	public static boolean hasSeamMesh(BlockPos pos) {
		long node = SectionPos.asLong(pos);
		for (Long2ObjectMap<SeamSection> store : List.of(sections, adopted, handover)) {
			SeamSection section = store.get(node);
			if (section != null && section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED) {
				return true;
			}
		}
		return false;
	}

	public static boolean torn(Entity entity) {
		// The renderer lerps from xOld. Vanilla sets it for a new entity only after this check.
		double dx = entity.getX() - entity.xOld;
		double dy = entity.getY() - entity.yOld;
		double dz = entity.getZ() - entity.zOld;
		return entity.tickCount > 0 && dx * dx + dy * dy + dz * dz > TORN_DISTANCE * TORN_DISTANCE;
	}

	private static final double TORN_DISTANCE = 64.0;

	/**
	 * Runs an extraction of the block entities of other faces past the view check of Entity Culling, which tests their
	 * stored position, far to the side of the camera.
	 */
	public static void extractPastCulling(Runnable extract) {
		if (SeamClient.ENTITY_CULLING) {
			dev.cubism.client.compat.entityculling.EntityCullingLink.withoutFrustum(extract);
		} else {
			extract.run();
		}
	}

	/** True for an entity that {@link #extractEntities} draws instead of vanilla. */
	public static boolean inOtherRegion(Entity entity, double cameraX, double cameraZ) {
		return inOtherRegion(entity.getX(), entity.getZ(), cameraX, cameraZ);
	}

	public static boolean inOtherRegion(double x, double z, double cameraX, double cameraZ) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null) {
			return false;
		}
		int cameraFace = SeamInteraction.regionFace(layout, cameraX, cameraZ);
		int face = SeamInteraction.regionFace(layout, x, z);
		return cameraFace >= 0 && face >= 0 && face != cameraFace;
	}

	public static int @Nullable [] entityMotion(EntityRenderState state) {
		return entityMotions.get(state);
	}

	/**
	 * Moves the pose from the frame of another face to the camera frame. With {@code faceShading}, the normals keep
	 * the frame of their own face, because the seam terrain keeps the shading that its own face gives it.
	 */
	public static Quaternionf motionRotation(int[] m) {
		return new Quaternionf().setFromNormalized(new Matrix3f(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]));
	}

	public static void applyMotion(PoseStack poseStack, int[] m, Vec3 camera, boolean faceShading) {
		poseStack.translate(m[9] - camera.x, m[10] - camera.y, m[11] - camera.z);
		Quaternionf rotation = motionRotation(m);
		poseStack.rotate(rotation);
		if (faceShading) {
			poseStack.last().normal().rotate(rotation.conjugate());
		}
	}

	/**
	 * Lights an entity or block entity whose middle is at the storage position by the up there, as terrain is lit, see
	 * {@link CubeShade}: on the flat part of a face by the up of the face, over an edge by the up of the rounded surface,
	 * with the same curve. A minecart over an edge leans half way between the two faces, and with the up of its face its
	 * shade changed at once when it crossed into the other region.
	 *
	 * <p>The level lights turn with the up that the camera shows, see {@link SeamClient#lightFrame}, which the held item
	 * needs, so this turn is cancelled. Right after the camera crossed a seam, that up is still the up of the old face,
	 * and the entities of the new face were lit from the side until the turn eased out.
	 */
	public static void keepOwnLight(PoseStack poseStack, double x, double y, double z) {
		SeamLayout layout = SeamClient.layout;
		if (layout == null) {
			return;
		}
		Vec3 gravity = layout.gravity.airGravity(x, y, z, layout.edgeRounding());
		int region = SeamInteraction.regionFace(layout, x, z);
		if (gravity != null && region >= 0 && region != SeamLayout.SPACE) {
			Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z).normalize();
			Quaternionf lights = new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), up).mul(lightTwist(layout, region, up));
			poseStack.last().normal().rotateLocal(lights.conjugate());
		}
		poseStack.last().normal().rotateLocal(SeamClient.lightFrame);
	}

	/**
	 * A turn about the up for the lights of entities and held items, for a frame of {@code region} whose up is
	 * {@code up}. The frames of two faces share the up on a diagonal, but differ by a turn about it of 0, 90 or 180
	 * degrees, as they come from other storage axes. The lights lean to the side, so at a crossing they came from
	 * another side at once and the held item went lighter or darker. Each face turns its lights by half that difference
	 * times the tilt toward the edge over 45 degrees. The tilt on one side is 90 degrees less the tilt on the other, so
	 * the lights of the two faces agree over the whole turn, and over the flat part of a face they are the lights of vanilla.
	 */
	public static Quaternionf lightTwist(@Nullable SeamLayout layout, int region, Vector3f up) {
		if (layout == null || region < 0 || region == SeamLayout.SPACE) {
			return new Quaternionf();
		}
		float tiltX = (float) Math.atan2(up.x, up.y);
		float tiltZ = (float) Math.atan2(up.z, up.y);
		float twist = edgeTwist(layout, region, new Vector3f(Math.signum(tiltX), 0.0F, 0.0F)) * Math.abs(tiltX)
			+ edgeTwist(layout, region, new Vector3f(0.0F, 0.0F, Math.signum(tiltZ))) * Math.abs(tiltZ);
		return new Quaternionf().rotationY(-twist / Mth.HALF_PI);
	}

	/**
	 * The turn about the up between the view frames of a region and of the face across its edge {@code edge} (a storage
	 * direction), on the diagonal. Of a 180 degree turn either sign is right, so it comes from the face of the lower
	 * index and the other face takes the negative: the two sides must turn half of it each in opposite ways.
	 */
	private static float edgeTwist(SeamLayout layout, int region, Vector3f edge) {
		if (edge.lengthSquared() == 0.0F) {
			return 0.0F;
		}
		int[] r = layout.rotation(region);
		Direction across = Direction.getApproximateNearest(
			r[0] * edge.x + r[1] * edge.y + r[2] * edge.z, r[3] * edge.x + r[4] * edge.y + r[5] * edge.z, r[6] * edge.x + r[7] * edge.y + r[8] * edge.z);
		int other = SeamLayout.indexOf(across);
		if (other < region) {
			// The edge seen from the other face points where the up of this face goes.
			Vector3f back = motionRotation(layout.motion(region, other)).transform(new Vector3f(0.0F, 1.0F, 0.0F));
			return -edgeTwist(layout, other, region, back);
		}
		return edgeTwist(layout, region, other, edge);
	}

	private static float edgeTwist(SeamLayout layout, int region, int other, Vector3f edge) {
		Quaternionf motion = motionRotation(layout.motion(region, other));
		Vector3f up = new Vector3f(edge).add(0.0F, 1.0F, 0.0F).normalize();
		Quaternionf here = new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), up);
		Quaternionf there = new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), motion.transform(new Vector3f(up)));
		Vector3f side = there.conjugate().mul(motion).mul(here).transform(new Vector3f(1.0F, 0.0F, 0.0F));
		return (float) Math.atan2(-side.z, side.x);
	}

	/** Remembers the motion into the camera frame for a block entity state that Sodium extracted from a seam section. */
	public static void setBlockEntityMotion(BlockEntity blockEntity, int[] motion) {
		blockEntityMotions.put(blockEntity, motion);
	}

	public static void clearBlockEntityMotions() {
		blockEntityMotions.clear();
	}

	/** The motion into the camera frame for a block entity state of a seam section, or null for a vanilla state. */
	public static int @Nullable [] blockEntityMotion(BlockEntity blockEntity) {
		return blockEntityMotions.get(blockEntity);
	}

	private static void createPendingSections(ClientLevel level, SectionRenderDispatcher current) {
		LongIterator iterator = pendingChunks.iterator();
		while (iterator.hasNext()) {
			long chunkKey = iterator.nextLong();
			iterator.remove();
			LevelChunk chunk = level.getChunkSource().getChunk(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey), false);
			if (chunk == null) {
				continue;
			}
			LevelChunkSection[] chunkSections = chunk.getSections();
			for (int index = 0; index < chunkSections.length; index++) {
				if (chunkSections[index].hasOnlyAir()) {
					continue;
				}
				long node = SectionPos.asLong(ChunkPos.getX(chunkKey), chunk.getSectionYFromSectionIndex(index), ChunkPos.getZ(chunkKey));
				if (!sections.containsKey(node)) {
					SeamSection kept = adopted.remove(node);
					LoadTraceClient.count(kept != null ? "seamSection.adoptedUsed" : "seamSection.new");
					sections.put(node, kept != null ? kept : new SeamSection(current, node));
				}
				dirtySections.add(node);
			}
		}
	}

	private static void compileDirtySections(ClientLevel level) {
		RenderRegionCache cache = new RenderRegionCache();
		for (int i = 0; i < COMPILES_PER_FRAME && !dirtySections.isEmpty(); i++) {
			long node = dirtySections.removeFirstLong();
			SeamSection section = sections.get(node);
			if (section != null) {
				LoadTraceClient.count("compile.seam");
				section.compileAsync(cache.createRegion(level, node));
			}
		}
	}

	@FunctionalInterface
	public interface Preparer {
		List<SectionRenderDispatcher.RenderSection> prepare(Matrix4fc modelView);
	}

	/** A section of a neighbor face. It draws at its storage position, against the camera in the frame of its face. */
	private static final class SeamSection extends SectionRenderDispatcher.RenderSection {
		final BlockPos storageOrigin;
		int keptSince;

		SeamSection(SectionRenderDispatcher dispatcher, long node) {
			dispatcher.super(
					0,
					SectionPos.of(node).minBlockX(),
					SectionPos.of(node).minBlockY(),
					SectionPos.of(node).minBlockZ()
			);

			this.storageOrigin = SectionPos.of(node).origin();
		}

		public void reset() {
			((RenderSectionAccessor) (Object) this).cubism$invokeReset();
		}
	}

	/** Called as the frame writes the global uniforms. The uniforms of the faces are written after it, and not kept. */
	public static void keepGlobals(int width, int height, double glintAlpha, long gameTime, float partialTicks, int menuBlurRadius, boolean useRgss) {
		if (!writingFaceGlobals) {
			frameGlobals = new FrameGlobals(width, height, glintAlpha, gameTime, partialTicks, menuBlurRadius, useRgss);
		}
	}

	/** The global uniforms of the frame with the camera at {@code camera} in the frame of a face. */
	private static GpuBuffer globalsFor(int face, Vec3 camera) {
		FrameGlobals frame = frameGlobals;
		GpuBuffer vanilla = RenderSystem.getGlobalSettingsUniform();
		if (faceGlobals[face] == null) {
			faceGlobals[face] = new GlobalSettingsUniform();
		}
		// The update also makes its buffer the global one, which the rest of the frame must not see.
		writingFaceGlobals = true;
		try {
			faceGlobals[face].update(frame.width(), frame.height(), frame.glintAlpha(), frame.gameTime(), frame.partialTicks(), frame.menuBlurRadius(), camera, frame.useRgss());
			return RenderSystem.getGlobalSettingsUniform();
		} finally {
			writingFaceGlobals = false;
			RenderSystem.setGlobalSettingsUniform(vanilla);
		}
	}

	/**
	 * The motion {@code s_F = R s_G + t} from the storage frame of face G to the storage frame of face F, from
	 * {@link SeamLayout#motion}: {@code camera} is the camera in the frame of G, and {@code rotation} turns positions
	 * relative to it into the frame of F. The integer part is subtracted before the fraction, as vanilla does, so the
	 * camera stays exact at any distance from the origin.
	 */
	private record FaceTransform(Vec3 camera, Matrix4f rotation) {
		static FaceTransform of(SeamLayout layout, int faceF, int faceG, BlockPos cameraBlock, Vec3 cameraPos) {
			int[] r = layout.motion(faceG, faceF);
			int[] relative = {cameraBlock.getX() - r[9], cameraBlock.getY() - r[10], cameraBlock.getZ() - r[11]};
			double[] fraction = {cameraPos.x - cameraBlock.getX(), cameraPos.y - cameraBlock.getY(), cameraPos.z - cameraBlock.getZ()};
			int[] whole = new int[3];
			double[] part = new double[3];
			for (int j = 0; j < 3; j++) {
				for (int i = 0; i < 3; i++) {
					whole[j] += r[i * 3 + j] * relative[i];
					part[j] += r[i * 3 + j] * fraction[i];
				}
			}
			Matrix4f rotation = new Matrix4f(
				r[0], r[3], r[6], 0,
				r[1], r[4], r[7], 0,
				r[2], r[5], r[8], 0,
				0, 0, 0, 1
			);
			return new FaceTransform(new Vec3(whole[0] + part[0], whole[1] + part[1], whole[2] + part[2]), rotation);
		}
	}
}
