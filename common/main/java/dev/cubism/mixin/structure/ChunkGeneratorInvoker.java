package dev.cubism.mixin.structure;

import com.mojang.datafixers.util.Pair;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkGenerator.class)
public interface ChunkGeneratorInvoker {
	/** The structure that a placement chunk generates, as the search of /locate checks each chunk. */
	@Invoker("getStructureGeneratingAt")
	static @Nullable Pair<BlockPos, Holder<Structure>> cubism$structureGeneratingAt(
		Set<Holder<Structure>> structures, LevelReader level, StructureManager structureManager, boolean createReference,
		StructurePlacement placement, ChunkPos chunk
	) {
		throw new AssertionError();
	}
}
