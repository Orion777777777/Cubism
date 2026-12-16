package dev.cubism.client;

import dev.cubism.client.debug.DebugLight;
import dev.cubism.client.debug.LoadTraceClient;
import dev.cubism.client.render.CubeSky;
import dev.cubism.client.render.SeamRenderer;
import dev.cubism.cube.SeamLayout;
import dev.cubism.debug.LoadTrace;
import dev.cubism.network.CubeNetworking;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.util.function.BiConsumer;

/** The client side of the mod, without the loader. Each loader calls these from its own events. */
public final class CubismClient {
	private CubismClient() {}

	public static void init() {
		LoadTrace.enabled |= ClientConfig.traceLoads;
		CubeSky.init();
	}

	/** The client commands. Each loader has its own command source, so {@code feedback} prints a line to it. */
	public static <S> void registerCommands(CommandDispatcher<S> dispatcher, BiConsumer<S, Component> feedback) {
		// Debug: writes a trace of the next seconds to logs/cubism-load-<time>.log, with the lines of DebugTrace.
		dispatcher.register(LiteralArgumentBuilder.<S>literal("cubetrace").then(RequiredArgumentBuilder.<S, Integer>argument("seconds", IntegerArgumentType.integer(1, 600)).executes(context -> {
			LoadTrace.enabled = true;
			LoadTraceClient.begin("/cubetrace");
			LoadTrace.endAfter(IntegerArgumentType.getInteger(context, "seconds") * 1000L);
			feedback.accept(context.getSource(), Component.literal("Tracing to logs/cubism-load-*.log"));
			return 1;
		})));
		if (ClientConfig.debugCommands) {
			dispatcher.register(LiteralArgumentBuilder.<S>literal("cubelight").executes(context -> DebugLight.print()));
			dispatcher.register(LiteralArgumentBuilder.<S>literal("cubevoxy").then(LiteralArgumentBuilder.<S>literal("hide").then(
				RequiredArgumentBuilder.<S, Integer>argument("mode", IntegerArgumentType.integer(0, 2)).executes(context -> {
					ClientConfig.voxyHide = IntegerArgumentType.getInteger(context, "mode");
					return 1;
				}))).then(LiteralArgumentBuilder.<S>literal("only").then(
				RequiredArgumentBuilder.<S, Integer>argument("face", IntegerArgumentType.integer(-1, 6)).executes(context -> {
					ClientConfig.voxyOnly = IntegerArgumentType.getInteger(context, "face");
					return 1;
				}))).then(LiteralArgumentBuilder.<S>literal("voxel").then(RequiredArgumentBuilder.<S, Integer>argument("x", IntegerArgumentType.integer())
				.then(RequiredArgumentBuilder.<S, Integer>argument("y", IntegerArgumentType.integer()).then(RequiredArgumentBuilder.<S, Integer>argument("z", IntegerArgumentType.integer())
				.executes(context -> {
					// Logged too, so that the lines can be read back from the log.
					for (String line : dev.cubism.client.compat.voxy.VoxyFaces.describe(IntegerArgumentType.getInteger(context, "x"),
						IntegerArgumentType.getInteger(context, "y"), IntegerArgumentType.getInteger(context, "z"))) {
						feedback.accept(context.getSource(), Component.literal(line));
						org.slf4j.LoggerFactory.getLogger("cubism").info("cubevoxy voxel {}", line);
					}
					return 1;
				}))))));
		}
	}

	/** The reason to leave a server whose payloads have another format, or null when they match. */
	public static @Nullable Component protocolMismatch(CubeNetworking.ProtocolPayload payload) {
		return payload.version() == CubeNetworking.PROTOCOL_VERSION ? null
			: Component.translatable("cubism.disconnect.protocol", payload.modVersion(), CubeNetworking.modVersion());
	}

	public static void onSeam(CubeNetworking.SeamPayload payload) {
		SeamClient.seam = payload;
		SeamLayout.setClient(payload.layouts());
		ClientLevel level = Minecraft.getInstance().level;
		SeamClient.layout = level == null ? null : SeamLayout.of(level);
	}

	public static void onPlanet(CubeNetworking.PlanetPayload payload) {
		Minecraft.getInstance().execute(() -> dev.cubism.client.render.PlanetView.load(payload.data()));
	}

	public static void onMovingBlock(CubeNetworking.MovingBlockPayload payload) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		BlockPos pos = payload.pos();
		// A move that the client ran itself already has its moving block. A new one would restart the animation.
		if (level.getBlockEntity(pos) instanceof PistonMovingBlockEntity own && own.getMovedState() == payload.movedState()
			&& own.getDirection() == payload.direction() && own.isExtending() == payload.extending()) {
			return;
		}
		// The payload comes before the block update of the same tick.
		level.setBlock(pos, payload.pistonState(), Block.UPDATE_CLIENTS);
		level.setBlockEntity(MovingPistonBlock.newMovingBlockEntity(
			pos, payload.pistonState(), payload.movedState(), payload.direction(), payload.extending(), payload.source()
		));
	}

	/** The seam chunks of the old level are of another cube, or of none. */
	public static void onLevelChange(ClientLevel level) {
		SeamRenderer.clear();
		SeamClient.layout = SeamLayout.of(level);
	}

	public static void onDisconnect() {
		LoadTrace.end("disconnected");
		onConnectionStart();
	}

	/**
	 * A vanilla world once opened with the cube of the world before it, so {@link #onDisconnect} alone is not enough. The
	 * start of a connection comes before the server can send the layout of a cube world.
	 */
	public static void onConnectionStart() {
		SeamClient.layout = null;
		SeamClient.seam = null;
		SeamLayout.setClient(null);
		SeamRenderer.clear();
		dev.cubism.client.render.PlanetView.clear();
	}

	/** Lets test scripts in a development run take a screenshot without a keypress: they create screenshot.request in the game directory. */
	public static void takeRequestedScreenshot(Minecraft client) {
		File request = new File(client.gameDirectory, "screenshot.request");
		if (request.delete()) {
			Screenshot.grab(
					client.gameDirectory,
					null,
					client.getMainRenderTarget(),
					client.gui.getChat()::addMessage
			);
		}
	}
}
