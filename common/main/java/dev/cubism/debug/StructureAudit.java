package dev.cubism.debug;

import dev.cubism.worldgen.structure.SeamFold;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import dev.cubism.platform.Platform;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Debug, {@code /cubeaudit}: how well the structures of this session fit the cube. For each structure it counts the
 * starts that generate and the starts that the fit checks drop, and for each piece the block writes that the wedge
 * keeps and refuses. A folded copy on the next face counts toward its source piece, so a cut block is one that no face
 * draws. Pieces are known by structure, name and box, so two starts with the same piece in the same place count as one.
 * Collects only in a development environment.
 */
public final class StructureAudit {
	public static final boolean ENABLED = Platform.INSTANCE.isDevelopmentEnvironment();

	/** Pieces by structure, name and box. A folded copy of a piece adds to the entry of its source. */
	private static final Map<String, Piece> PIECES = new ConcurrentHashMap<>();
	private static final Map<StructurePiece, Copy> COPIES = Collections.synchronizedMap(new WeakHashMap<>());
	private static final Map<String, AtomicInteger> STARTS = new ConcurrentHashMap<>();
	private static final Map<String, AtomicInteger> DROPPED = new ConcurrentHashMap<>();
	private static final ThreadLocal<@Nullable Drawing> CURRENT = new ThreadLocal<>();
	/** The chunks where each start drew each piece, by structure, name, box and clip. */
	private static final Map<String, Visits> VISITS = new ConcurrentHashMap<>();
	private static final ThreadLocal<@Nullable BoundingBox> CLIP = new ThreadLocal<>();

	private StructureAudit() {
	}

	private record Visits(String structure, String name, BoundingBox box, BoundingBox clip, LongOpenHashSet chunks) {
	}

	/** The clip of the start that draws on this thread, set around its placeInChunk. */
	public static void clip(@Nullable BoundingBox clip) {
		if (clip == null) {
			CLIP.remove();
		} else {
			CLIP.set(clip);
		}
	}

	/** A start draws a piece in a chunk, or skips it as a room. Vanilla only asks a piece that meets the chunk. */
	public static void visit(String structure, StructurePiece piece, ChunkPos chunk) {
		BoundingBox clip = CLIP.get();
		if (clip == null) {
			return;
		}
		// Some pieces set their height the first time they draw, so only the horizontal box names the piece.
		BoundingBox box = piece.getBoundingBox();
		String key = structure + "|" + name(piece) + "|" + box.minX() + "," + box.minZ() + "," + box.maxX() + "," + box.maxZ() + "|" + clip;
		Visits visits = VISITS.computeIfAbsent(key, k -> new Visits(structure, name(piece), piece.getBoundingBox(), clip, new LongOpenHashSet()));
		synchronized (visits) {
			visits.chunks().add(chunk.pack());
		}
	}

	private record Copy(StructurePiece source, SeamFold.Fold fold) {
	}

	private record Drawing(Piece piece, SeamFold.@Nullable Fold fold) {
	}

	/**
	 * The writes of one piece, by position in the frame of its source. A block that one face refuses and the copy on the
	 * next face draws is in both sets, and only a block in {@code refused} alone is lost.
	 */
	private static final class Piece {
		final String structure;
		final String name;
		final BoundingBox box;
		boolean skipped;
		final LongOpenHashSet accepted = new LongOpenHashSet();
		final LongOpenHashSet refused = new LongOpenHashSet();

		Piece(String structure, String name, BoundingBox box) {
			this.structure = structure;
			this.name = name;
			this.box = box;
		}
	}

	public static void copied(StructurePiece copy, StructurePiece source, SeamFold.Fold fold) {
		COPIES.put(copy, new Copy(source, fold));
	}

	public static void begin(String structure, StructurePiece piece) {
		Copy copy = COPIES.get(piece);
		StructurePiece source = copy == null ? piece : copy.source();
		String key = structure + "|" + name(source) + "|" + source.getBoundingBox();
		CURRENT.set(new Drawing(PIECES.computeIfAbsent(key, k -> new Piece(structure, name(source), source.getBoundingBox())), copy == null ? null : copy.fold()));
	}

	/** A room that a face does not draw because it is not wholly in that wedge. */
	public static void skipped(String structure, StructurePiece piece) {
		begin(structure, piece);
		Drawing drawing = CURRENT.get();
		synchronized (drawing.piece()) {
			drawing.piece().skipped = true;
		}
		end();
	}

	public static void end() {
		CURRENT.remove();
	}

	/** A block write of the piece that is drawing on this thread, if any. */
	public static void write(BlockPos pos, boolean accepted) {
		Drawing drawing = CURRENT.get();
		if (drawing != null) {
			long at = (drawing.fold() == null ? pos : drawing.fold().inverse(pos)).asLong();
			Piece piece = drawing.piece();
			synchronized (piece) {
				(accepted ? piece.accepted : piece.refused).add(at);
			}
		}
	}

	public static void start(String structure, boolean dropped) {
		(dropped ? DROPPED : STARTS).computeIfAbsent(structure, key -> new AtomicInteger()).incrementAndGet();
	}

	public static void reset() {
		PIECES.clear();
		COPIES.clear();
		VISITS.clear();
		STARTS.clear();
		DROPPED.clear();
	}

	private static String name(StructurePiece piece) {
		if (piece instanceof PoolElementStructurePiece pool && pool.getElement() instanceof SinglePoolElement single) {
			return single.getTemplateLocation().toString();
		}
		return String.valueOf(BuiltInRegistries.STRUCTURE_PIECE.getKey(piece.getType()));
	}

	/**
	 * One block per structure: starts, dropped starts, drawn pieces, cut pieces (some blocks kept and some refused),
	 * lost pieces (all refused), refused blocks, and the pieces cut most often. Then the count of each piece drawn whole.
	 */
	public static List<String> report(@Nullable SeamLayout layout) {
		List<String> lost = new ArrayList<>();
		Map<String, Integer> whole = new TreeMap<>();
		Map<String, int[]> totals = new TreeMap<>();
		Map<String, Map<String, Integer>> cutNames = new TreeMap<>();
		for (Piece piece : new ArrayList<>(PIECES.values())) {
			int[] total = totals.computeIfAbsent(piece.structure, key -> new int[5]);
			int accepted;
			int refused = 0;
			synchronized (piece) {
				accepted = piece.accepted.size();
				for (long at : piece.refused) {
					if (!piece.accepted.contains(at)) {
						refused++;
					}
				}
			}
			total[0]++;
			if (accepted > 0 && refused == 0) {
				whole.merge(piece.structure + " " + piece.name, 1, Integer::sum);
			}
			if (accepted == 0 && refused == 0 && piece.skipped) {
				total[4]++;
				lost.add("  " + piece.structure + " " + piece.name + ": room drawn by no face, box " + piece.box);
			}
			if (refused > 0) {
				total[accepted > 0 ? 1 : 2]++;
				total[3] += refused;
				if (layout != null && lost.size() < 400) {
					BoundingBox box = piece.box;
					int face = layout.faceIndexAt(box.getCenter().getX());
					int x = box.getCenter().getX() - layout.offsetX(face);
					lost.add(String.format(Locale.ROOT, "  %s %s: face %d, center x %d z %d, depth %d..%d, R %d, refused %d of %d",
						piece.structure, piece.name, face, x, box.getCenter().getZ(), layout.surfaceY - box.maxY(), layout.surfaceY - box.minY(),
						layout.radius, refused, refused + accepted));
				}
				cutNames.computeIfAbsent(piece.structure, key -> new TreeMap<>()).merge(piece.name, 1, Integer::sum);
			}
		}
		STARTS.keySet().forEach(key -> totals.computeIfAbsent(key, k -> new int[5]));
		DROPPED.keySet().forEach(key -> totals.computeIfAbsent(key, k -> new int[5]));
		List<String> lines = new ArrayList<>();
		for (Map.Entry<String, int[]> entry : totals.entrySet()) {
			String structure = entry.getKey();
			int[] total = entry.getValue();
			lines.add(String.format(Locale.ROOT, "%s: starts %d, dropped %d, pieces %d, cut %d, lost %d, rooms drawn by no face %d, refused blocks %d",
				structure, count(STARTS, structure), count(DROPPED, structure), total[0], total[1], total[2], total[4], total[3]));
			Map<String, Integer> names = cutNames.get(structure);
			if (names != null) {
				names.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())).limit(5)
					.forEach(name -> lines.add("    " + name.getValue() + "x " + name.getKey()));
			}
		}
		Map<String, Integer> missed = new TreeMap<>();
		List<String> missedLines = new ArrayList<>();
		for (Visits visits : new ArrayList<>(VISITS.values())) {
			if (layout == null) {
				break;
			}
			int minX = Math.max(visits.box().minX(), visits.clip().minX());
			int maxX = Math.min(visits.box().maxX(), visits.clip().maxX());
			int minZ = Math.max(visits.box().minZ(), visits.clip().minZ());
			int maxZ = Math.min(visits.box().maxZ(), visits.clip().maxZ());
			List<String> chunks = new ArrayList<>();
			synchronized (visits) {
				for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
					for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
						if (!visits.chunks().contains(ChunkPos.pack(cx, cz)) && layout.inRegion(cx * 16 + 8, cz * 16 + 8)) {
							chunks.add(cx + "," + cz);
						}
					}
				}
			}
			if (!chunks.isEmpty()) {
				missed.merge(visits.structure(), 1, Integer::sum);
				if (missedLines.size() < 200) {
					missedLines.add("  " + visits.structure() + " " + visits.name() + " box " + visits.box() + " clip " + visits.clip()
						+ " drawn in " + visits.chunks().size() + " chunks, not in " + chunks);
				}
			}
		}
		lines.add("");
		lines.add("Pieces that a chunk inside the clip did not draw: " + missed);
		lines.addAll(missedLines);
		lines.add("");
		lines.add("Pieces drawn whole:");
		whole.forEach((name, count) -> lines.add("  " + count + "x " + name));
		lines.add("");
		lines.add("Cut pieces, first 400:");
		lines.addAll(lost);
		return lines;
	}

	/** Writes the report to {@code debug/structure-audit.txt} and sends its structure lines to the source. */
	public static int print(CommandSourceStack source) {
		List<String> lines = report(SeamLayout.of(source.getServer().overworld()));
		Path file = Platform.INSTANCE.gameDir().resolve("debug").resolve("structure-audit.txt");
		try {
			Files.createDirectories(file.getParent());
			Files.write(file, lines, StandardCharsets.UTF_8);
		} catch (IOException e) {
			source.sendFailure(Component.literal("Could not write " + file + ": " + e.getMessage()));
		}
		lines.stream().filter(line -> line.contains(": starts ") || line.startsWith("Pieces that")).forEach(line -> source.sendSystemMessage(Component.literal(line)));
		return lines.size();
	}

	private static int count(Map<String, AtomicInteger> counts, String key) {
		AtomicInteger count = counts.get(key);
		return count == null ? 0 : count.get();
	}
}
