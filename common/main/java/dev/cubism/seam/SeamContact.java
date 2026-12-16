package dev.cubism.seam;

import dev.cubism.CubismMod;
import dev.cubism.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * The block an entity stands on past the wedge of its region. The region holds cleared air there, and collision
 * reads the block of the face that owns the position (BlockCollisionsMixin). Without these reads, the sounds,
 * particles and block effects of the entity read the air: no step sound and no slime bounce on the client, and on
 * the server only the blocks that turn whole.
 *
 * <p>Two neighbor faces are turned 90 degrees, so an entity on a block across the seam always stands on one of its
 * sides. A block in {@link #ANY_FACE} acts the same on every face, and its side is a floor. Any other block gives
 * its sound and look but no effect: vanilla acts through its top only, so the side of a bed does not bounce and
 * farmland is not trampled from the side. The owner block is read as it is, not turned, so the client and the server
 * agree, and a block that cannot turn still has its sound.
 */
public final class SeamContact {
	public static final TagKey<Block> ANY_FACE = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(CubismMod.MOD_ID, "acts_on_any_face"));

	private SeamContact() {}

	/** The block that an entity touches at a position, for its sound and look. */
	public static BlockState touched(Level level, BlockPos pos, BlockState read) {
		BlockState real = across(level, pos);
		return real == null ? read : real;
	}

	/** The block that acts on an entity at a position. Across the seam, a block outside {@link #ANY_FACE} acts as stone. */
	public static BlockState acting(Level level, BlockPos pos, BlockState read) {
		BlockState real = across(level, pos);
		return real == null ? read : real.is(ANY_FACE) ? real : Blocks.STONE.defaultBlockState();
	}

	/**
	 * Dust that reads its neighbor across a seam: dust there is the dust of the face that owns the position, and any
	 * other block stays as read. Dust cannot turn 90 degrees, so its turned state is air, and lines of dust on two
	 * faces did not join. Only dust is taken raw: the facing of a repeater is in the frame of its own face.
	 */
	public static BlockState wire(BlockGetter getter, BlockPos pos, BlockState read) {
		BlockState real = getter instanceof Level level ? across(level, pos) : null;
		return real != null && real.is(Blocks.REDSTONE_WIRE) ? real : read;
	}

	/** Where block logic acts for a position: the owner position across the seam, else the position itself. */
	public static BlockPos real(Level level, BlockPos pos) {
		BlockPos owner = loadedOwner(level, pos);
		return owner == null ? pos : owner;
	}

	private static @Nullable BlockState across(Level level, BlockPos pos) {
		BlockPos owner = loadedOwner(level, pos);
		return owner == null ? null : level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(owner.getX()), SectionPos.blockToSectionCoord(owner.getZ())).getBlockState(owner);
	}

	/** A direction at a position past the wedge, turned into the frame of its owner position. */
	public static Direction turned(Level level, BlockPos pos, BlockPos owner, Direction direction) {
		return SeamInteraction.rotate(SeamLayout.of(level).motionBetween(pos.getX(), owner.getX()), direction);
	}

	/** The owner of a position past the wedge, or null in the wedge and while the chunk of the owner is not loaded. */
	public static @Nullable BlockPos loadedOwner(Level level, BlockPos pos) {
		SeamLayout layout = SeamLayout.of(level);
		BlockPos owner = layout == null ? null : SeamInteraction.loadedOwner(level, layout, pos);
		return owner == pos ? null : owner;
	}
}
