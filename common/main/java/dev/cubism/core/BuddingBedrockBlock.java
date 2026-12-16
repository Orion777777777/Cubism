package dev.cubism.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BuddingAmethystBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HeavyCoreBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

/**
 * Bedrock that grows heavy cores into the air, still water, stone or netherrack next to it, as budding amethyst grows buds. The core of
 * a small cube lies in water-filled caves, where only air left it without heavy cores.
 */
public class BuddingBedrockBlock extends Block {
	/** A random tick tries to grow with this chance, in one of the six directions. */
	public static final int GROWTH_CHANCE = 40;

	public BuddingBedrockBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
		if (random.nextInt(GROWTH_CHANCE) != 0) {
			return;
		}
		BlockPos target = pos.relative(Direction.values()[random.nextInt(6)]);
		BlockState there = level.getBlockState(target);
		if (canGrowInto(there)) {
			level.setBlockAndUpdate(target, grown(there));
		}
	}

	/**
	 * Stone too, so that a budding block sealed in the rock around a small core does not wait for a player to open it. In
	 * the Nether that rock is netherrack, and the open space near the floor is mostly lava.
	 */
	public static boolean canGrowInto(BlockState state) {
		return BuddingAmethystBlock.canClusterGrowAtState(state) || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER);
	}

	/** A heavy core in place of air, still water or stone, waterlogged in water. */
	public static BlockState grown(BlockState replaced) {
		return Blocks.HEAVY_CORE.defaultBlockState().setValue(HeavyCoreBlock.WATERLOGGED, replaced.getFluidState().is(Fluids.WATER));
	}
}
