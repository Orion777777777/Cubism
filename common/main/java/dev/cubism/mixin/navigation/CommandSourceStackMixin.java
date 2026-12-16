package dev.cubism.mixin.navigation;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.cubism.cube.SeamLayout;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.Map;
import java.util.function.Supplier;

/**
 * The answer of a command that names a position prints it in cube coordinates, to match the commands that take them
 * (see {@link WorldCoordinatesMixin}). The vanilla messages are built without the level, so they are turned here, by key.
 */
@Mixin(CommandSourceStack.class)
public abstract class CommandSourceStackMixin {
	/** Message key to the index of the first of three position arguments and whether they are block (int) or exact (text) numbers. */
	private static final Map<String, Integer> POSITION_AT = Map.of(
		"commands.teleport.success.location.single", 1,
		"commands.teleport.success.location.multiple", 1,
		"commands.spawnpoint.success.single", 0,
		"commands.spawnpoint.success.multiple", 0,
		"commands.setworldspawn.success", 0,
		"commands.setblock.success", 0
	);

	@Shadow
	public abstract net.minecraft.server.level.ServerLevel getLevel();

	@Shadow
	public abstract Vec3 getPosition();

	// The field, since the client command source of NeoForge throws from getLevel. It passes no level here.
	@Shadow
	@Final
	private net.minecraft.server.level.ServerLevel level;

	/**
	 * {@code execute in} keeps the position, scaled as a vanilla portal scales it: 8 to 1. Storage positions of two cubes do
	 * not line up that way, so the position landed on another face or off the cube. It maps as a portal of the cube maps.
	 */
	@ModifyReturnValue(method = "withLevel", at = @At("RETURN"))
	private CommandSourceStack cubism$positionInCube(CommandSourceStack moved) {
		net.minecraft.server.level.ServerLevel from = this.getLevel();
		if (moved == (Object) this || from == null) {
			return moved;
		}
		SeamLayout fromLayout = SeamLayout.of(from);
		SeamLayout toLayout = SeamLayout.of(moved.getLevel());
		if (fromLayout == null || toLayout == null) {
			return moved;
		}
		Vec3 position = this.getPosition();
		return moved.withPosition(toLayout.portalPosition(fromLayout, position.x, position.y, position.z));
	}

	@ModifyVariable(method = "sendSuccess", at = @At("HEAD"), argsOnly = true)
	private Supplier<Component> cubism$cubeCoordinates(Supplier<Component> supplier) {
		// The console source has no level while the server starts, when mods such as LuckPerms already send messages (#72).
		SeamLayout layout = this.level == null ? null : SeamLayout.of(this.level);
		if (layout == null) {
			return supplier;
		}
		return () -> {
			Component message = supplier.get();
			if (!(message.getContents() instanceof TranslatableContents contents) || !POSITION_AT.containsKey(contents.getKey())) {
				return message;
			}
			int at = POSITION_AT.get(contents.getKey());
			Object[] args = contents.getArgs().clone();
			Vec3 cube;
			boolean block = args[at] instanceof Integer;
			if (block) {
				int[] out = new int[3];
				int x = (Integer) args[at];
				int z = (Integer) args[at + 2];
				if (!layout.inRegion(x, z)) {
					return message;
				}
				layout.toCube(layout.faceIndexAt(x), x, (Integer) args[at + 1], z, out);
				cube = new Vec3(out[0], out[1] - layout.centerY, out[2]);
			} else {
				Vec3 storage = new Vec3(Double.parseDouble((String) args[at]), Double.parseDouble((String) args[at + 1]), Double.parseDouble((String) args[at + 2]));
				cube = layout.storageToCube(storage);
				if (cube == null) {
					return message;
				}
			}
			for (int i = 0; i < 3; i++) {
				double value = i == 0 ? cube.x : i == 1 ? cube.y : cube.z;
				args[at + i] = block ? (Object) (int) value : String.format(java.util.Locale.ROOT, "%f", value);
			}
			return Component.translatable(contents.getKey(), args).withStyle(message.getStyle());
		};
	}
}
