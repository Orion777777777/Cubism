package dev.cubism.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The blocks of a flat cube, by depth under the surface: one block of {@code surface}, then {@code top} down to the
 * deepslate depth of the layers, then {@code lower} down to the bedrock core. Air in a band leaves it hollow.
 */
public record FlatLayers(Block surface, Block top, Block lower) {
	public static final FlatLayers DEFAULT = new FlatLayers(Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.STONE);

	public static final Codec<FlatLayers> CODEC = RecordCodecBuilder.create(i -> i.group(
		BuiltInRegistries.BLOCK.byNameCodec().fieldOf("surface").forGetter(FlatLayers::surface),
		BuiltInRegistries.BLOCK.byNameCodec().fieldOf("top").forGetter(FlatLayers::top),
		BuiltInRegistries.BLOCK.byNameCodec().fieldOf("lower").forGetter(FlatLayers::lower)
	).apply(i, FlatLayers::new));

	/** The block of a band: 0 for the surface, 1 for the top band, 2 for the lower band. */
	public Block band(int band) {
		return band == 0 ? this.surface : band == 1 ? this.top : this.lower;
	}

	public FlatLayers withBand(int band, Block block) {
		return new FlatLayers(band == 0 ? block : this.surface, band == 1 ? block : this.top, band == 2 ? block : this.lower);
	}

	/** The block at a depth under the surface, where the block of depth 1 is the top block. */
	public BlockState at(double depth, int topDepth, int coreDepth) {
		Block block;
		if (depth <= 0.0) {
			block = Blocks.AIR;
		} else if (depth <= 1.0) {
			block = this.surface;
		} else if (depth <= topDepth) {
			block = this.top;
		} else if (depth <= coreDepth) {
			block = this.lower;
		} else {
			block = Blocks.BEDROCK;
		}
		return block.defaultBlockState();
	}
}
