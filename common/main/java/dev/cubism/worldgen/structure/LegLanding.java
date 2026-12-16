package dev.cubism.worldgen.structure;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.cubism.CubismMod;
import dev.cubism.cube.SeamLayout;
import dev.cubism.seam.SeamStates;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * A support leg of a structure, such as a pillar under a Nether fortress bridge, that stands past the edge of the ground
 * of its face, where the sea of the next face meets it. Straight down it meets the diagonal before any ground of its own
 * face. It goes on straight into the next face, as high above its ground as it stood past the edge, until it is a few
 * blocks past the edge of that ground. There it turns down that face like any leg.
 * <p>
 * A chunk can only write its own face, so the part on the next face is kept here until every chunk that it crosses is
 * loaded. It is then drawn in order and stops at the first solid block, which can be terrain or another leg.
 */
public final class LegLanding extends SavedData {
	private record Write(long pos, BlockState state) {
		static final Codec<Write> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.LONG.fieldOf("pos").forGetter(Write::pos),
			BlockState.CODEC.fieldOf("state").forGetter(Write::state)
		).apply(instance, Write::new));
	}

	private static final Codec<LegLanding> CODEC = Write.CODEC.listOf().listOf().xmap(LegLanding::new, data -> data.legs);
	private static final SavedDataType<LegLanding> TYPE = new SavedDataType<>(
		Identifier.fromNamespaceAndPath(CubismMod.MOD_ID, "leg_landing"), LegLanding::new, CODEC, null
	);

	/** How far past the edge of the ground of the next face a leg goes before it turns down. */
	private static final int BEAM = 3;

	/** The parts of legs on the next face, each in order from the edge. Read and changed on the server thread only. */
	private final List<List<Write>> legs = new ArrayList<>();
	/** The legs that cross each chunk. */
	private final Map<Long, List<List<Write>>> byChunk = new HashMap<>();

	private LegLanding() {
	}

	private LegLanding(List<List<Write>> legs) {
		legs.forEach(this::add);
	}

	private void add(List<Write> leg) {
		this.legs.add(leg);
		chunks(leg).forEach(chunk -> this.byChunk.computeIfAbsent(chunk, key -> new ArrayList<>()).add(leg));
	}

	private static Set<Long> chunks(List<Write> leg) {
		Set<Long> chunks = new HashSet<>();
		for (Write write : leg) {
			chunks.add(ChunkPos.pack(BlockPos.getX(write.pos()) >> 4, BlockPos.getZ(write.pos()) >> 4));
		}
		return chunks;
	}

	/**
	 * Draws a leg that {@code StructurePiece.fillColumnDown} would draw from {@code top}, when it stands past the edge of
	 * the ground. Returns false for any other leg, which vanilla draws. {@code piece} is the bounding box of the piece.
	 */
	public static boolean place(WorldGenLevel level, BlockState state, BlockPos top, BoundingBox box, BoundingBox piece) {
		ServerLevel server = level.getLevel();
		SeamLayout layout = SeamLayout.of(server);
		if (layout == null || !box.isInside(top) || !layout.insideWedge(top.getX(), top.getY(), top.getZ())) {
			return false;
		}
		int offset = layout.offsetX(layout.faceIndexAt(top.getX()));
		int lx = top.getX() - offset;
		int z = top.getZ();
		// The edge of the ground is where the seas of two faces meet. A leg nearer to the face meets the diagonal under the sea.
		int ground = server.getChunkSource().getGenerator().getSeaLevel() - layout.centerY;
		int past = Math.max(Math.abs(lx), Math.abs(z));
		// Past two edges there is no single next face to land on.
		if (past <= ground || Math.min(Math.abs(lx), Math.abs(z)) > ground) {
			return false;
		}
		BlockPos.MutableBlockPos pos = top.mutable();
		while (layout.insideWedge(pos.getX(), pos.getY(), pos.getZ())) {
			if (!replaceable(level.getBlockState(pos))) {
				return true;
			}
			level.setBlock(pos, state, Block.UPDATE_CLIENTS);
			pos.setY(pos.getY() - 1);
		}

		// The rest is in the storage frame of this face, outside its wedge. The block it stands for is on the next face.
		List<Write> leg = new ArrayList<>();
		boolean alongX = Math.abs(lx) >= Math.abs(z);
		int near = alongX
			? (lx > 0 ? piece.minX() - offset : offset - piece.maxX())
			: (z > 0 ? piece.minZ() : -piece.maxZ());
		// The columns of one pillar turn as nested corners, each one block farther than the column inside it, so the
		// pillar keeps its width on the next face. The innermost column past the edge sets how far they all go.
		int inner = Math.max(ground + 1, near);
		int turn = pos.getY() - (inner - ground) - BEAM - 2 * (past - inner);
		int face = -1;
		for (; pos.getY() >= turn; pos.setY(pos.getY() - 1)) {
			face = add(server, layout, leg, pos, state, face);
			if (face < 0) {
				// The leg met a third face before it could turn, so it ends here.
				break;
			}
		}
		pos.setY(turn);
		int stepX = alongX ? -Integer.signum(lx) : 0;
		int stepZ = alongX ? 0 : -Integer.signum(z);
		// A leg near the side edge of the face can stay out of the wedge all the way in, so the drop needs its own bound.
		// Near a corner it reaches a third face on its way down, where down the next face would run along the side of
		// that face until it met a wall, so it ends there.
		for (int i = 0; i < past && face >= 0; i++) {
			pos.move(stepX, 0, stepZ);
			if (layout.insideWedge(pos.getX(), pos.getY(), pos.getZ()) || add(server, layout, leg, pos, state, face) < 0) {
				break;
			}
		}
		if (!leg.isEmpty()) {
			server.getServer().execute(() -> {
				LegLanding data = server.getDataStorage().computeIfAbsent(TYPE);
				data.add(leg);
				data.setDirty();
				data.tryDraw(server, leg);
			});
		}
		return true;
	}

	/**
	 * Adds the block that {@code pos} stands for on another face, with the state turned to that face, and returns that
	 * face. Returns -1, and adds nothing, where the face is not {@code face}, unless {@code face} is -1.
	 */
	private static int add(ServerLevel server, SeamLayout layout, List<Write> leg, BlockPos pos, BlockState state, int face) {
		int[] owner = new int[3];
		if (!layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner) || owner[1] < server.getMinY() || owner[1] >= server.getMaxY()) {
			return -1;
		}
		int ownerFace = layout.faceIndexAt(owner[0]);
		if (face >= 0 && ownerFace != face) {
			return -1;
		}
		BlockState turned = SeamStates.turn(layout, state, layout.faceIndexAt(pos.getX()), ownerFace);
		leg.add(new Write(BlockPos.asLong(owner[0], owner[1], owner[2]), turned));
		return ownerFace;
	}

	private static boolean replaceable(BlockState state) {
		return state.isAir() || state.liquid();
	}

	/** Draws the legs that wait for a chunk, when it is loaded. */
	public static void onChunkLoad(ServerLevel level, ChunkPos chunk) {
		LegLanding data = level.getDataStorage().get(TYPE);
		if (data != null && data.byChunk.containsKey(chunk.pack())) {
			// The event comes before getChunkNow can see the chunk, and execute would run on this thread at once.
			level.getServer().schedule(level.getServer().wrapRunnable(() -> {
				List<List<Write>> waiting = data.byChunk.get(chunk.pack());
				if (waiting != null) {
					List.copyOf(waiting).forEach(leg -> data.tryDraw(level, leg));
				}
			}));
		}
	}

	/** Draws a leg up to the first solid block once all its chunks are loaded, and forgets it. */
	private void tryDraw(ServerLevel level, List<Write> leg) {
		Set<Long> chunks = chunks(leg);
		for (long chunk : chunks) {
			if (level.getChunkSource().getChunkNow(ChunkPos.getX(chunk), ChunkPos.getZ(chunk)) == null) {
				return;
			}
		}
		for (Write write : leg) {
			BlockPos pos = BlockPos.of(write.pos());
			if (!replaceable(level.getBlockState(pos))) {
				break;
			}
			level.setBlock(pos, write.state(), Block.UPDATE_CLIENTS);
		}
		this.legs.remove(leg);
		for (long chunk : chunks) {
			List<List<Write>> waiting = this.byChunk.get(chunk);
			waiting.remove(leg);
			if (waiting.isEmpty()) {
				this.byChunk.remove(chunk);
			}
		}
		this.setDirty();
	}
}
