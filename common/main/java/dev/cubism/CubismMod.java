package dev.cubism;

import dev.cubism.core.CoreBlocks;
import dev.cubism.core.CoreCavern;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.gravity.GravityLock;
import dev.cubism.loot.ExtraItemSources;
import dev.cubism.network.CubeNetworking;
import dev.cubism.seam.SeamCrossing;
import dev.cubism.seam.SeamLight;
import dev.cubism.seam.SeamTrackingView;
import dev.cubism.worldgen.CubePregen;
import dev.cubism.worldgen.structure.LegLanding;
import dev.cubism.debug.StructureAudit;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;


public class CubismMod {
	public static final String MOD_ID = "cubism";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static final ResourceKey<WorldPreset> CUBE_PRESET = ResourceKey.create(
		Registries.WORLD_PRESET,
		Identifier.fromNamespaceAndPath(MOD_ID, "cube")
	);

	public static final ResourceKey<DimensionType> CUBE_OVERWORLD_TYPE = ResourceKey.create(
		Registries.DIMENSION_TYPE,
		Identifier.fromNamespaceAndPath(MOD_ID, "cube_overworld")
	);

	/** The type of a cube overworld whose column reaches down to {@code minY}, see {@link CubePlanetMath#columnMinY}. */
	public static ResourceKey<DimensionType> cubeOverworldType(int minY) {
		return minY == CubePlanetMath.COLUMN_MIN_Y
			? CUBE_OVERWORLD_TYPE
			: ResourceKey.create(Registries.DIMENSION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "cube_overworld_" + -minY));
	}

	public static boolean isCubeOverworld(Holder<DimensionType> type) {
		return type.unwrapKey().filter(key -> key.identifier().getNamespace().equals(MOD_ID) && key.identifier().getPath().startsWith("cube_overworld")).isPresent();
	}

	/** Noise settings that make a vanilla noise generator store the cube as six face regions joined by seams. */
	public static final ResourceKey<NoiseGeneratorSettings> SEAM_SETTINGS = ResourceKey.create(
		Registries.NOISE_SETTINGS,
		Identifier.fromNamespaceAndPath(MOD_ID, "seam")
	);

	/** The vanilla Nether on the faces of a small core, see {@code SeamLayout#nether}. */
	public static final ResourceKey<NoiseGeneratorSettings> NETHER_SEAM_SETTINGS = ResourceKey.create(
		Registries.NOISE_SETTINGS,
		Identifier.fromNamespaceAndPath(MOD_ID, "seam_nether")
	);

	/** Keeps seam chunks loaded. It expires unless {@link SeamTrackingView#refreshTickets} runs again within its timeout. */
	public static final TicketType SEAM_TICKET = new TicketType(3L * SeamTrackingView.REFRESH_TICKS, TicketType.FLAG_LOADING);
	/** Runs entities and block ticks in the seam chunks within simulation distance, refreshed like {@link #SEAM_TICKET}. */
	public static final TicketType SEAM_SIMULATION_TICKET = new TicketType(
		3L * SeamTrackingView.REFRESH_TICKS, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION
	);

	/** Added to every biome. The feature acts only in the overworld and Nether of a cube world. */
	public static final ResourceKey<PlacedFeature> CORE_CAVERN = ResourceKey.create(
		Registries.PLACED_FEATURE,
		Identifier.fromNamespaceAndPath(MOD_ID, "core_cavern")
	);

	/**
	 * The registries that the mod adds to, in the order that their entries must go in: an item needs its block and a potion
	 * its effect. NeoForge accepts an entry only in the register event of its registry, so each loader calls
	 * {@link #register} once for each of them.
	 */
	public static final List<ResourceKey<? extends Registry<?>>> REGISTRIES = List.of(
		BuiltInRegistries.TICKET_TYPE.key(), BuiltInRegistries.FEATURE_TYPE.key(), BuiltInRegistries.LOOT_CONDITION_TYPE.key(), BuiltInRegistries.BLOCK.key(),
		BuiltInRegistries.MOB_EFFECT.key(), BuiltInRegistries.POTION.key(), BuiltInRegistries.ITEM.key()
	);

	public static void register(ResourceKey<? extends Registry<?>> registry) {
		if (registry.equals(BuiltInRegistries.TICKET_TYPE.key())) {
			Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "seam"), SEAM_TICKET);
			Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "seam_simulation"), SEAM_SIMULATION_TICKET);
			Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "pregen"), CubePregen.TICKET);
		} else if (registry.equals(BuiltInRegistries.FEATURE_TYPE.key())) {
			Registry.register(BuiltInRegistries.FEATURE_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "core_cavern"), CoreCavern.CODEC);
		} else if (registry.equals(BuiltInRegistries.LOOT_CONDITION_TYPE.key())) {
			ExtraItemSources.register();
		} else if (registry.equals(BuiltInRegistries.BLOCK.key())) {
			CoreBlocks.registerBlocks();
		} else if (registry.equals(BuiltInRegistries.MOB_EFFECT.key())) {
			GravityLock.registerEffects();
		} else if (registry.equals(BuiltInRegistries.POTION.key())) {
			GravityLock.registerPotions();
		} else if (registry.equals(BuiltInRegistries.ITEM.key())) {
			CoreBlocks.registerItems();
			GravityLock.registerItems();
		}
	}

	/** An item that the creative inventory shows after another one of a vanilla tab. */
	public record TabEntry(ResourceKey<CreativeModeTab> tab, Item after, Item item) {}

	public static List<TabEntry> tabEntries() {
		return List.of(
			new TabEntry(CreativeModeTabs.NATURAL_BLOCKS, Items.BUDDING_AMETHYST, CoreBlocks.BUDDING_BEDROCK_ITEM),
			new TabEntry(CreativeModeTabs.COMBAT, Items.TURTLE_HELMET, GravityLock.HEAVY_BOOTS),
			new TabEntry(CreativeModeTabs.INGREDIENTS, Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, GravityLock.HEAVY_UPGRADE_TEMPLATE)
		);
	}

	public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
		if (StructureAudit.ENABLED) {
			dispatcher.register(
				Commands.literal("cubeaudit").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.executes(command -> StructureAudit.print(command.getSource()))
					.then(Commands.literal("reset").executes(command -> {
						StructureAudit.reset();
						return 1;
					})));
		}
	}

	public static void onChunkLoad(ServerLevel level, LevelChunk chunk) {
		SeamLight.onChunkLoad(level, chunk);
		LegLanding.onChunkLoad(level, chunk.getPos());
	}

	public static void onLevelTickEnd(ServerLevel level) {
		CubeNetworking.sendMovingBlocks(level);
		SeamCrossing.tick(level);
		if (level.getGameTime() % SeamTrackingView.REFRESH_TICKS == 0) {
			SeamTrackingView.refreshTickets(level);
		}
	}
}
