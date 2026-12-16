package dev.cubism.client.gui;

import dev.cubism.worldgen.FlatLayers;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.cubism.CubismMod;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;
import dev.cubism.worldgen.CubeBiomeMap;
import dev.cubism.worldgen.CubeClimate;
import dev.cubism.worldgen.CubeSettings;
import dev.cubism.worldgen.structure.CubeStructureMap;
import dev.cubism.worldgen.structure.StructureVerifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Customizes a new cube world, laid out like the Superflat screen. The middle shows the biomes of the seed on a cube
 * that turns. The left list has every biome and the right list every structure: the seed has the white ones and lacks
 * the gray ones. A search tries random seeds until one has everything that is checked. A preset checks a set of
 * biomes and structures and starts a search. Done writes the seed and the {@link CubeSettings} into the world.
 */
public class CustomizeCubismScreen extends Screen {
	private static final Logger LOGGER = LogUtils.getLogger();
	/** Cells along each face edge for the preview, and for the quick test of each seed in a search. */
	private static final int PREVIEW_CELLS = 64;
	private static final int SEARCH_CELLS = 24;
	private static final int GAP = 4;
	private static final int PATTERN_WIDTH = 82;
	private static final int ARROW_WIDTH = 14;
	private static final int SEARCH_WIDTH = 52;
	/** Searches pick seeds below this, so that they fit in the seed box: at most 7 digits. */
	private static final int SEARCH_SEED_BOUND = 10_000_000;
	private static final int HISTORY_SIZE = 50;
	/** A search leaves two cores to the game, and no more than 8 threads work on it. */
	private static final int SEARCH_THREADS = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 2));
	/** A rate shows after this many seeds, before that it is noise. */
	private static final int MIN_RATE_SAMPLES = 20;
	/**
	 * An item holds a search back after this many seeds had all the other items and none had this one. A wrong red only
	 * lasts until a seed has everything, and then the search ends.
	 */
	private static final int MIN_BLOCK_SAMPLES = 10;
	/** A typed seed loads after this many ticks without a key. */
	private static final int TYPING_PAUSE_TICKS = 20;
	/** How long a new map waits for its structures. A slower scan, as with the structures of many mods, shows the map first. */
	private static final long MAP_WAIT_MILLIS = 1000;
	private static final float SIDE_SHARE = 0.32F;
	private static final Identifier COMPASS_ICON = Identifier.withDefaultNamespace("textures/item/compass_16.png");
	private static final Identifier PICKAXE_ICON = Identifier.withDefaultNamespace("textures/item/iron_pickaxe.png");
	private static final Identifier FLAT_PICKAXE_ICON = Identifier.withDefaultNamespace("textures/item/golden_pickaxe.png");
	private static final Identifier LIST_BACKGROUND = Identifier.withDefaultNamespace("textures/gui/menu_list_background.png");

	static final List<Preset> PRESETS = List.of(
		Preset.of("none", Items.BARRIER, List.of(), List.of()),
		Preset.faces("six_realms", Items.GRASS_BLOCK, CubeSettings.ClimateMode.EVEN, Map.of(
			Direction.UP, List.of("plains", "sunflower_plains", "meadow"),
			Direction.DOWN, List.of("dark_forest", "pale_garden"),
			Direction.NORTH, List.of("snowy_plains", "ice_spikes", "frozen_peaks"),
			Direction.SOUTH, List.of("desert", "badlands"),
			Direction.EAST, List.of("jungle", "bamboo_jungle"),
			Direction.WEST, List.of("cherry_grove", "flower_forest")
		)),
		Preset.faces("fire_and_ice", Items.MAGMA_BLOCK, CubeSettings.ClimateMode.EVEN, Map.of(
			Direction.UP, List.of("desert", "badlands", "savanna"),
			Direction.NORTH, List.of("desert", "badlands", "savanna"),
			Direction.EAST, List.of("desert", "badlands", "savanna"),
			Direction.DOWN, List.of("snowy_plains", "ice_spikes", "snowy_taiga"),
			Direction.SOUTH, List.of("snowy_plains", "ice_spikes", "snowy_taiga"),
			Direction.WEST, List.of("snowy_plains", "ice_spikes", "snowy_taiga")
		)),
		Preset.land("ocean_world", Items.TROPICAL_FISH, CubeSettings.MIN_CLIMATE_SHIFT),
		Preset.land("archipelago", Items.OAK_BOAT, -60),
		Preset.faces("polar_planet", Items.BLUE_ICE, CubeSettings.ClimateMode.POLES, Map.of()),
		Preset.of("wonderland", Items.CHERRY_SAPLING, List.of("cherry_grove", "flower_forest", "sunflower_plains", "meadow"), List.of()),
		Preset.of("mushroom_island", Items.RED_MUSHROOM_BLOCK, List.of("mushroom_fields"), List.of()),
		Preset.of("haunted_woods", Items.PALE_OAK_SAPLING, List.of("dark_forest", "pale_garden", "swamp"), List.of()),
		Preset.of("giant_trees", Items.SPRUCE_LOG, List.of("old_growth_pine_taiga", "old_growth_spruce_taiga", "old_growth_birch_forest", "bamboo_jungle"), List.of()),
		Preset.planet("desert_planet", Items.SAND, 60, -50, List.of("desert")),
		Preset.planet("frozen_planet", Items.PACKED_ICE, -70, 0, List.of("snowy_plains", "snowy_taiga", "ice_spikes", "frozen_peaks")),
		Preset.planet("jungle_planet", Items.JUNGLE_SAPLING, 40, 70, List.of("jungle", "bamboo_jungle", "sparse_jungle")),
		Preset.planet("swamp_planet", Items.LILY_PAD, 0, 80, List.of("swamp", "mangrove_swamp")),
		Preset.planet("badlands_planet", Items.RED_SAND, 70, -40, List.of("badlands", "eroded_badlands", "wooded_badlands")),
		Preset.planet("savanna_planet", Items.ACACIA_SAPLING, 40, -20, List.of("savanna", "savanna_plateau", "windswept_savanna")),
		Preset.of("mountains", Items.STONE, List.of("jagged_peaks", "stony_peaks", "snowy_slopes", "windswept_hills", "grove"), List.of()),
		Preset.of("caves", Items.POINTED_DRIPSTONE, List.of("lush_caves", "dripstone_caves", "deep_dark", "sulfur_caves"), List.of()),
		Preset.of("every_climate", Items.COMPASS, List.of("desert", "jungle", "snowy_plains", "savanna", "taiga"), List.of()),
		Preset.of("structure_hunter", Items.BELL, List.of(), List.of("villages", "pillager_outposts", "woodland_mansions", "ocean_monuments", "ancient_cities")),
		Preset.of("temple_tour", Items.CHISELED_SANDSTONE, List.of(), List.of("desert_pyramids", "jungle_temples", "igloos", "swamp_huts")),
		Preset.of("treasure_hunter", Items.CHEST, List.of(), List.of("buried_treasures", "shipwrecks", "ocean_ruins", "trail_ruins", "ruined_portals"))
	);

	private final CreateWorldScreen parent;
	private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, 33, 64);
	private final HolderGetter<NormalNoise> noises;
	private final HolderLookup<StructureSet> structureSets;
	private final NoiseGeneratorSettings noiseSettings;
	private final Holder<NoiseGeneratorSettings> noiseSettingsHolder;
	private final RegistryAccess registries;
	private final LevelHeightAccessor heights;
	/** The templates for the generator check, made when the first check needs them. */
	private @Nullable StructureTemplateManager templates;
	private final WorldDataConfiguration packs;
	private final MultiNoiseBiomeSource biomeSource;
	private final List<Holder<StructureSet>> structureCandidates;
	private final Set<Holder<Biome>> requiredBiomes = new HashSet<>();
	private final Set<ResourceKey<StructureSet>> requiredStructures = new HashSet<>();
	/** Each sampling or search gets the next number. A task stops when the number moves on. */
	private final AtomicInteger task = new AtomicInteger();
	/** The seeds that the screen showed, oldest first, as the player typed them. {@link #historyAt} is the one that shows now. */
	private final List<String> history = new ArrayList<>();
	private int historyAt;

	private CubeSettings settings;
	private long seed;
	private String seedText;
	private int searchWidth = SEARCH_WIDTH;
	private Button climateButton;
	private ClimateSlider temperatureSlider;
	private ClimateSlider humiditySlider;
	private ClimateSlider landSlider;
	private Button terrainButton;
	private final BandButton[] bandButtons = new BandButton[3];
	/** The face whose biomes the list edits, or null. */
	private @Nullable Direction editedFace;
	private final Set<Holder<Biome>> editedBiomes = new HashSet<>();
	private Set<Holder<Biome>> caveBiomes = Set.of();
	private IconToggle compass;
	private IconToggle layers;
	private AbstractSliderButton sizeSlider;
	private boolean searching;
	/** The biome that the cube highlights, which the player picked with its mark in the list. */
	private @Nullable Holder<Biome> highlighted;
	/** The structure whose places the cube shows as pins, which the player picked with its mark in the list. */
	private @Nullable ResourceKey<StructureSet> pinned;
	private @Nullable Found pinnedFound;
	private List<Vector3f> pins = List.of();
	/** The counts of the latest search. The lists show its rates until the checked items change. */
	private volatile @Nullable SearchStats stats;
	private @Nullable Found found;
	/** The seed and settings of {@link #found}. */
	private long foundSeed;
	private @Nullable CubeSettings foundSettings;

	private CubePreviewWidget preview;
	private EditBox seedBox;
	private Button searchButton;
	private Button backButton;
	private Button forwardButton;
	private FilterList<Holder<Biome>> biomeList;
	private FilterList<ResourceKey<StructureSet>> structureList;
	private boolean settingSeedText;
	/** True while a typed seed waits for the pause to end. */
	private boolean typedPending;
	private int typingPause;

	/** What a sampling of a seed found. */
	private static final class Found {
		final CubeBiomeMap map;
		final Set<Holder<Biome>> biomes;
		/** Null until the structure scan ends. A slow scan shows the map before it. */
		volatile @Nullable Set<ResourceKey<StructureSet>> structures;
		/** The task that scans the structures. When the task number moves on first, the structures never come. */
		final int task;
		/** The places of each structure that the player pinned on this seed. A list grows while its scan runs. */
		final Map<ResourceKey<StructureSet>, List<Vector3f>> pins = new ConcurrentHashMap<>();

		Found(CubeBiomeMap map, Set<Holder<Biome>> biomes, int task) {
			this.map = map;
			this.biomes = biomes;
			this.task = task;
		}
	}

	public CustomizeCubismScreen(CreateWorldScreen parent, WorldCreationContext context) {
		super(Component.translatable("cubism.customize.title"));
		this.parent = parent;
		this.settings = CubeSettings.of(context.selectedDimensions().overworld());
		NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) context.selectedDimensions().overworld();
		this.noises = context.worldgenLoadContext().lookupOrThrow(Registries.NOISE);
		this.structureSets = context.worldgenLoadContext().lookupOrThrow(Registries.STRUCTURE_SET);
		this.noiseSettingsHolder = generator.generatorSettings();
		this.noiseSettings = this.noiseSettingsHolder.value();
		this.registries = context.worldgenRegistries().compositeAccess();
		this.packs = context.dataConfiguration();
		DimensionType dimension = context.selectedDimensions().get(LevelStem.OVERWORLD).orElseThrow().type().value();
		this.heights = LevelHeightAccessor.create(dimension.minY(), dimension.height());
		this.biomeSource = (MultiNoiseBiomeSource) generator.getBiomeSource();
		this.structureCandidates = CubeStructureMap.candidates(this.structureSets, this.biomeSource);
		// An empty seed field gives the world the random seed that the options already hold.
		String text = parent.getUiState().getSeed();
		// A seed that fits the box, so that the player can read and type it. The random seed of the options does not.
		this.seed = text.isBlank() ? ThreadLocalRandom.current().nextInt(SEARCH_SEED_BOUND) : context.options().seed();
		this.seedText = text.isBlank() ? Long.toString(this.seed) : text;
	}

	@Override
	protected void init() {
		this.layout.addTitleHeader(this.title, this.font);

		this.biomeList = this.addRenderableWidget(new FilterList<>(
			this.minecraft, this.biomeSource.possibleBiomes(), this.requiredBiomes, BiomeColors::name, BiomeColors::color, this::clearRates
		));
		this.structureList = this.addRenderableWidget(new FilterList<>(
			this.minecraft, this.structureCandidates.stream().flatMap(set -> set.unwrapKey().stream()).toList(), this.requiredStructures,
			CustomizeCubismScreen::structureName, null, this::clearRates
		));
		this.structureList.setIds(key -> Component.literal(key.identifier().toString()));
		this.structureList.addFixed(BuiltinStructureSets.STRONGHOLDS);
		this.biomeList.setMarkAction(this::highlight);
		this.structureList.setMarkAction(this::pin);
		this.preview = this.addRenderableWidget(new CubePreviewWidget());
		this.compass = this.addRenderableWidget(new IconToggle(COMPASS_ICON, "cubism.customize.compass", true, this.preview::setShowDirections));
		this.preview.addOverlay(this.compass);
		this.layers = this.addRenderableWidget(new IconToggle(PICKAXE_ICON, "cubism.customize.layers", false, cutaway -> {
			this.preview.setCutaway(cutaway);
			this.refreshClimateButton();
		}));
		this.preview.addOverlay(this.layers);
		this.preview.setLayerListener((deepslate, core) -> {
			this.settings = this.settings.withLayerDepths(deepslate, core);
			this.showFound();
		});
		this.caveBiomes = CubeClimate.caveBiomes(((CubeClimate.Source) this.biomeSource).cubism$parameters());
		this.climateButton = this.addRenderableWidget(Button.builder(Component.empty(), button -> {
			CubeSettings.ClimateMode[] modes = CubeSettings.ClimateMode.values();
			this.settings = this.settings.withClimate(modes[(this.settings.climate().ordinal() + 1) % modes.length]);
			this.refresh();
		}).build());
		this.temperatureSlider = this.addRenderableWidget(new ClimateSlider("cubism.customize.temperature.short", shift -> {
			this.settings = this.settings.withTemperature(shift);
			this.refresh();
		}));
		this.humiditySlider = this.addRenderableWidget(new ClimateSlider("cubism.customize.humidity.short", shift -> {
			this.settings = this.settings.withHumidity(shift);
			this.refresh();
		}));
		this.landSlider = this.addRenderableWidget(new ClimateSlider("cubism.customize.land.short", land -> {
			this.settings = this.settings.withLand(land);
			this.refresh();
		}));
		this.terrainButton = this.addRenderableWidget(Button.builder(Component.empty(), button -> {
			this.settings = this.settings.withFlat(this.settings.flat().isPresent() ? Optional.empty() : Optional.of(FlatLayers.DEFAULT));
			this.refresh();
		}).build());
		for (int i = 0; i < this.bandButtons.length; i++) {
			int band = i;
			Component name = Component.translatable("cubism.customize.flat.band." + band);
			this.bandButtons[i] = this.addRenderableWidget(new BandButton(name, () -> {
				FlatLayers flat = this.settings.flat().orElse(FlatLayers.DEFAULT);
				this.minecraft.gui.setScreen(new BlockPickerScreen(this, Component.translatable("cubism.customize.flat.pick", name), flat.band(band), block -> {
					this.settings = this.settings.withFlat(Optional.of(flat.withBand(band, block)));
				}));
			}));
		}
		this.preview.setFaceListener(this::editFace);
		this.preview.setFaceMarks(this::faceColors);
		this.sizeSlider = this.addRenderableWidget(this.sizeSlider());
		this.seedBox = this.addRenderableWidget(new EditBox(this.font, 100, 20, Component.translatable("selectWorld.enterSeed")) {
			@Override
			public void setFocused(boolean focused) {
				super.setFocused(focused);
				if (!focused) {
					CustomizeCubismScreen.this.loadTypedSeed();
					CustomizeCubismScreen.this.remember(CustomizeCubismScreen.this.seedText);
				}
			}
		});
		this.seedBox.setMaxLength(64);
		this.seedBox.setValue(this.seedText);
		this.seedBox.setResponder(this::onSeedTyped);
		this.backButton = this.addRenderableWidget(Button.builder(Component.literal("<"), button -> this.step(-1))
			.tooltip(Tooltip.create(Component.translatable("cubism.customize.history.back")))
			.build());
		this.forwardButton = this.addRenderableWidget(Button.builder(Component.literal(">"), button -> this.step(1))
			.tooltip(Tooltip.create(Component.translatable("cubism.customize.history.forward")))
			.build());
		if (this.history.isEmpty()) {
			this.history.add(this.seedText);
		}
		this.searchButton = this.addRenderableWidget(Button.builder(Component.empty(), button -> this.toggleSearch()).build());

		LinearLayout footer = this.layout.addToFooter(LinearLayout.vertical().spacing(4));
		footer.defaultCellSetting().alignVerticallyMiddle();
		LinearLayout topButtons = footer.addChild(LinearLayout.horizontal().spacing(8));
		LinearLayout bottomButtons = footer.addChild(LinearLayout.horizontal().spacing(8));
		topButtons.addChild(Button.builder(Component.translatable("cubism.customize.settings"), button ->
			this.minecraft.gui.setScreen(new CubeSettingsScreen(this, this.settings, this.seedText.isBlank() ? Long.toString(this.seed) : this.seedText,
				settings -> this.settings = settings))
		).build());
		topButtons.addChild(Button.builder(Component.translatable("cubism.customize.presets"), button ->
			this.minecraft.gui.setScreen(new PresetScreen(this, PRESETS, this.currentPreset(), this::usePreset))
		).build());
		bottomButtons.addChild(Button.builder(CommonComponents.GUI_DONE, button -> {
			this.applySettings();
			this.onClose();
		}).build());
		bottomButtons.addChild(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose()).build());
		this.layout.visitWidgets(this::addRenderableWidget);
		this.repositionElements();
		// The box scrolls to the cursor when the text is set. Start at the left now that the box has its width.
		this.seedBox.moveCursorToStart(false);

		this.refresh();
	}

	@Override
	public void added() {
		// Back from the Cube Settings or Presets screen. The first time, init comes after this and refreshes.
		if (this.preview != null) {
			this.refresh();
		}
	}

	/** Samples the seed again if the map is out of date, or if its structure scan was stopped before it ended. */
	private void refresh() {
		this.refreshClimateButton();
		this.showFound();
		if (!this.searching && (this.found == null || this.found.structures == null && this.found.task != this.task.get() || this.foundSeed != this.seed || !sameMap(this.settings, this.foundSettings))) {
			this.sample();
		}
		this.refreshSearchButton();
		this.refreshHistoryButtons();
	}

	@Override
	protected void repositionElements() {
		this.layout.arrangeElements();
		int top = this.layout.getHeaderHeight();
		int height = this.layout.getContentHeight();
		int side = Math.round(this.width * SIDE_SHARE);
		int middle = this.width - 2 * side;
		this.biomeList.updateSizeAndPosition(side, height, 0, top);
		this.structureList.updateSizeAndPosition(side, height, this.width - side, top);

		int left = side + GAP;
		int inner = middle - 2 * GAP;
		int seedRow = top + height - GAP - 20;
		int sizeRow = seedRow - 4 - 20;
		int climateRow = sizeRow - 4 - 20;
		int previewSize = Math.max(0, Math.min(inner, climateRow - GAP - (top + GAP)));
		this.preview.setRectangle(previewSize, previewSize, left + (inner - previewSize) / 2, top + GAP);
		this.compass.setPosition(this.preview.getX() + 2, this.preview.getY() + 2);
		this.layers.setPosition(this.preview.getX() + previewSize - 22, this.preview.getY() + 2);
		int slider = (inner - 2 * 4) / 3;
		this.temperatureSlider.setRectangle(slider, 20, left, climateRow);
		this.humiditySlider.setRectangle(slider, 20, left + slider + 4, climateRow);
		this.landSlider.setRectangle(inner - 2 * (slider + 4), 20, left + 2 * (slider + 4), climateRow);
		int terrain = PATTERN_WIDTH / 2;
		this.terrainButton.setRectangle(terrain, 20, left, climateRow);
		int band = (inner - terrain - 4 - 2 * 4) / 3;
		for (int i = 0; i < this.bandButtons.length; i++) {
			int x = left + terrain + 4 + i * (band + 4);
			this.bandButtons[i].setRectangle(i == 2 ? left + inner - x : band, 20, x, climateRow);
		}
		this.climateButton.setRectangle(PATTERN_WIDTH, 20, left, sizeRow);
		this.sizeSlider.setRectangle(inner - PATTERN_WIDTH - 4, 20, left + PATTERN_WIDTH + 4, sizeRow);
		this.backButton.setRectangle(ARROW_WIDTH, 20, left, seedRow);
		this.forwardButton.setRectangle(ARROW_WIDTH, 20, left + ARROW_WIDTH + 2, seedRow);
		int seedLeft = left + 2 * ARROW_WIDTH + 2 + GAP;
		this.searchButton.setRectangle(this.searchWidth, 20, left + inner - this.searchWidth, seedRow);
		this.seedBox.setRectangle(left + inner - this.searchWidth - GAP - seedLeft, 20, seedLeft, seedRow);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		super.extractBackground(graphics, mouseX, mouseY, a);
		// The lists draw their own background and separators. This is the same for the middle column.
		int side = Math.round(this.width * SIDE_SHARE);
		int top = this.layout.getHeaderHeight();
		int height = this.layout.getContentHeight();
		int middle = this.width - 2 * side;
		graphics.blit(RenderPipelines.GUI_TEXTURED, LIST_BACKGROUND, side, top, (float) side, (float) top, middle, height, 32, 32);
		graphics.blit(RenderPipelines.GUI_TEXTURED, Screen.HEADER_SEPARATOR, side, top - 2, 0.0F, 0.0F, middle, 2, 32, 2);
		graphics.blit(RenderPipelines.GUI_TEXTURED, Screen.FOOTER_SEPARATOR, side, top + height, 0.0F, 0.0F, middle, 2, 32, 2);
	}

	@Override
	public void tick() {
		if (this.typedPending && --this.typingPause <= 0) {
			this.loadTypedSeed();
		}
		if (this.searching) {
			this.refreshSearchButton();
		}
	}

	private void onSeedTyped(String text) {
		if (this.settingSeedText) {
			return;
		}
		this.seedText = text;
		this.task.incrementAndGet();
		this.searching = false;
		this.typedPending = true;
		this.typingPause = TYPING_PAUSE_TICKS;
		this.refreshSearchButton();
	}

	/** Loads the seed that the player typed, now instead of after the pause. */
	private void loadTypedSeed() {
		if (!this.typedPending) {
			return;
		}
		this.typedPending = false;
		this.seed = WorldOptions.parseSeed(this.seedText).orElseGet(WorldOptions::randomSeed);
		this.remember(this.seedText.isBlank() ? Long.toString(this.seed) : this.seedText);
		this.sample();
	}

	/** The filters and the climate on the screen, as a preset without a name. */
	private Preset currentPreset() {
		Set<Identifier> biomes = new HashSet<>();
		this.requiredBiomes.forEach(biome -> biome.unwrapKey().ifPresent(key -> biomes.add(key.identifier())));
		Set<Identifier> structures = new HashSet<>();
		this.requiredStructures.forEach(key -> structures.add(key.identifier()));
		return new Preset(
			Component.empty(), Preset.SAVED_ICON, biomes, structures, this.settings.temperature(), this.settings.humidity(), this.settings.land(), this.settings.climate(), this.settings.faceBiomes()
		);
	}

	private void usePreset(Preset preset) {
		// A preset replaces the whole climate: what it does not set goes back to the default.
		this.settings = this.settings.withTemperature(preset.temperature).withHumidity(preset.humidity).withLand(preset.land)
			.withClimate(preset.climate).withFaceBiomes(preset.faceBiomes);
		this.editFace(null);
		this.requiredBiomes.clear();
		for (Holder<Biome> biome : this.biomeSource.possibleBiomes()) {
			if (biome.unwrapKey().map(key -> preset.biomes.contains(key.identifier())).orElse(false)) {
				this.requiredBiomes.add(biome);
			}
		}
		this.requiredStructures.clear();
		for (Holder<StructureSet> set : this.structureCandidates) {
			set.unwrapKey().filter(key -> preset.structures.contains(key.identifier())).ifPresent(this.requiredStructures::add);
		}
		if (!this.requiredBiomes.isEmpty() || !this.requiredStructures.isEmpty()) {
			this.startSearch();
		} else {
			this.refresh();
		}
	}

	/** Makes the seed the newest entry of the history, and drops the entries after the one that shows. */
	private void remember(String text) {
		if (text.isBlank() || this.historyAt < this.history.size() && this.history.get(this.historyAt).equals(text)) {
			return;
		}
		while (this.history.size() > this.historyAt + 1) {
			this.history.removeLast();
		}
		this.history.add(text);
		if (this.history.size() > HISTORY_SIZE) {
			this.history.removeFirst();
		}
		this.historyAt = this.history.size() - 1;
		this.refreshHistoryButtons();
	}

	private void step(int direction) {
		this.typedPending = false;
		this.remember(this.seedText);
		this.historyAt = Mth.clamp(this.historyAt + direction, 0, this.history.size() - 1);
		this.task.incrementAndGet();
		this.searching = false;
		this.seedText = this.history.get(this.historyAt);
		this.seed = WorldOptions.parseSeed(this.seedText).orElseGet(WorldOptions::randomSeed);
		this.settingSeedText = true;
		this.seedBox.setValue(this.seedText);
		this.seedBox.moveCursorToStart(false);
		this.settingSeedText = false;
		this.sample();
		this.refreshSearchButton();
		this.refreshHistoryButtons();
	}

	private void refreshHistoryButtons() {
		this.backButton.active = this.historyAt > 0;
		this.forwardButton.active = this.historyAt < this.history.size() - 1;
	}

	private void toggleSearch() {
		if (this.searching) {
			this.task.incrementAndGet();
			this.searching = false;
			this.settleOnBest();
			this.refreshSearchButton();
		} else {
			this.startSearch();
		}
	}

	/**
	 * Tries random seeds on several threads until one has everything that is required. With nothing required, the first
	 * seed it tries is the one. The search also keeps the seed that has the most of the required items: Stop leaves the
	 * screen on that seed.
	 */
	private void startSearch() {
		this.typedPending = false;
		this.remember(this.seedText);
		int id = this.task.incrementAndGet();
		BooleanSupplier stop = () -> this.task.get() != id;
		Set<Holder<Biome>> wantedBiomes = Set.copyOf(this.requiredBiomes);
		Set<ResourceKey<StructureSet>> wantedStructures = this.structuresOff() ? Set.of() : Set.copyOf(this.requiredStructures);
		CubeSettings settings = this.settings;
		SearchStats stats = SearchStats.of(wantedBiomes, wantedStructures);
		this.stats = stats;
		this.biomeList.setRates(stats::biomeRate, stats::biomeBlocks);
		this.structureList.setRates(this.structuresOff() ? null : stats::structureRate, stats::structureBlocks);
		this.searching = true;
		this.refreshSearchButton();
		BooleanSupplier halt = () -> stop.getAsBoolean() || stats.finished().get();
		for (int i = 0; i < SEARCH_THREADS; i++) {
			run(() -> this.searchSeeds(stats, wantedBiomes, wantedStructures, settings, stop, halt));
		}
	}

	/** One thread of a search. {@code stop} ends the search, {@code halt} also ends it when another thread found the seed. */
	private void searchSeeds(
		SearchStats stats, Set<Holder<Biome>> wantedBiomes, Set<ResourceKey<StructureSet>> wantedStructures, CubeSettings settings,
		BooleanSupplier stop, BooleanSupplier halt
	) {
		Random random = ThreadLocalRandom.current();
		while (!halt.getAsBoolean()) {
			long seed = random.nextInt(SEARCH_SEED_BOUND);
			CubeBiomeMap.Sampler sampler = this.sampler(settings, seed);
			CubeBiomeMap quick = sampler.sample(SEARCH_CELLS, wantedBiomes.isEmpty() ? null : wantedBiomes, halt);
			if (quick == null) {
				return;
			}
			stats.tried().incrementAndGet();
			Set<Holder<Biome>> missingBiomes = new HashSet<>(wantedBiomes);
			missingBiomes.removeAll(quick.present);
			SearchStats.count(stats.biomeCounts(), wantedBiomes, missingBiomes);
			int score = wantedBiomes.size() - missingBiomes.size();
			// The structures cost much more than the biomes. A seed that cannot beat the best so far is not worth them.
			// The generator decides if a structure generates, so the hits and the score count only what it makes.
			StructureVerifier verifier = null;
			if (!wantedStructures.isEmpty() && score + wantedStructures.size() > stats.best().get().score()) {
				verifier = this.verifier(settings, seed);
				Set<ResourceKey<StructureSet>> structures = this.structures(sampler, settings, wantedStructures, verifier, quick, halt);
				stats.structuresChecked().incrementAndGet();
				Set<ResourceKey<StructureSet>> missingStructures = new HashSet<>(wantedStructures);
				missingStructures.removeAll(structures);
				// A seed with all the biomes always gets this check, so only those seeds can tell if a structure holds the search back.
				SearchStats.count(stats.structureCounts(), wantedStructures, missingBiomes.isEmpty() ? missingStructures : null);
				score += structures.size();
			}
			if (score < stats.total()) {
				stats.offer(score, seed);
				continue;
			}
			if (!stats.finished().compareAndSet(false, true)) {
				return;
			}
			CubeBiomeMap full = sampler.sample(PREVIEW_CELLS, null, stop);
			if (full == null) {
				return;
			}
			// Both maps are samples of the same world, so a biome in either one is in the world.
			Set<Holder<Biome>> biomes = new HashSet<>(full.present);
			biomes.addAll(quick.present);
			Found result = new Found(full, biomes, this.task.get());
			this.scanAndShow(result, sampler, settings, verifier != null ? verifier : this.verifier(settings, seed), stop, () -> {
				this.searching = false;
				this.showSeed(seed);
				this.setFound(result, seed, settings);
				this.refreshSearchButton();
			});
			return;
		}
	}

	/** Puts a seed in the seed box and the history. The caller samples it. */
	private void showSeed(long seed) {
		this.seed = seed;
		this.seedText = Long.toString(seed);
		this.settingSeedText = true;
		this.seedBox.setValue(this.seedText);
		this.seedBox.moveCursorToStart(false);
		this.settingSeedText = false;
		this.remember(this.seedText);
	}

	/** After Stop: the screen shows the seed with the most required items that the search saw, if it had any. */
	private void settleOnBest() {
		SearchStats stats = this.stats;
		SearchStats.Best best = stats == null ? null : stats.best().get();
		if (best != null && best.score() > 0) {
			this.showSeed(best.seed());
			this.sample();
		} else {
			// The search may have cut off the sampling of the shown seed.
			this.refresh();
		}
	}

	private void clearRates() {
		this.stats = null;
		this.biomeList.setRates(null, item -> false);
		this.structureList.setRates(null, item -> false);
	}

	/** Samples the shown seed for the preview. The screen keeps showing the last map, its counts and its marks until the new ones come. */
	private void sample() {
		int id = this.task.incrementAndGet();
		BooleanSupplier stop = () -> this.task.get() != id;
		long seed = this.seed;
		CubeSettings settings = this.settings;
		this.showFound();
		run(() -> {
			CubeBiomeMap.Sampler sampler = this.sampler(settings, seed);
			CubeBiomeMap map = sampler.sample(PREVIEW_CELLS, null, stop);
			if (map != null) {
				Found result = new Found(map, map.present, id);
				this.scanAndShow(result, sampler, settings, this.verifier(settings, seed), stop, () -> this.setFound(result, seed, settings));
			}
		});
	}

	/**
	 * Scans the structures of a map, then runs {@code show} on the render thread. A scan that takes longer than
	 * {@link #MAP_WAIT_MILLIS} runs {@code show} first, and the structures come when the scan ends.
	 */
	private void scanAndShow(
		Found found, CubeBiomeMap.Sampler sampler, CubeSettings settings, @Nullable StructureVerifier verifier, BooleanSupplier stop, Runnable show
	) {
		CompletableFuture.delayedExecutor(MAP_WAIT_MILLIS, TimeUnit.MILLISECONDS, this.minecraft).execute(() -> {
			if (!stop.getAsBoolean() && found.structures == null) {
				show.run();
			}
		});
		Set<ResourceKey<StructureSet>> structures;
		try {
			structures = this.structures(sampler, settings, null, verifier, found.map, stop);
		} catch (RuntimeException | OutOfMemoryError e) {
			LOGGER.error("The structure scan failed", e);
			structures = Set.of();
		}
		// A stopped scan found only part of the structures. The screen scans again when it refreshes.
		if (stop.getAsBoolean()) {
			return;
		}
		found.structures = structures;
		this.minecraft.execute(() -> {
			if (stop.getAsBoolean()) {
				return;
			}
			if (this.found == found) {
				this.showFound();
			} else {
				show.run();
			}
		});
	}

	private Set<ResourceKey<StructureSet>> structures(
		CubeBiomeMap.Sampler sampler, CubeSettings settings, @Nullable Set<ResourceKey<StructureSet>> wanted, @Nullable StructureVerifier verifier,
		CubeBiomeMap map, BooleanSupplier stop
	) {
		return CubeStructureMap.find(sampler, settings, this.structureSets, this.biomeSource, this.structureCandidates, wanted, verifier, map, stop);
	}

	/** The generator check for a seed, or null when the templates of structures cannot load: the map then shows where structures can start. */
	private @Nullable StructureVerifier verifier(CubeSettings settings, long seed) {
		try {
			synchronized (this) {
				if (this.templates == null) {
					this.templates = StructureVerifier.templates(this.registries, this.packs);
				}
			}
			return new StructureVerifier(
				this.registries, this.noiseSettingsHolder, this.noises, this.biomeSource, this.structureSets, settings, seed, this.templates, this.heights
			);
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Cannot set up the generator check for structures", e);
			return null;
		}
	}

	private CubeBiomeMap.Sampler sampler(CubeSettings settings, long seed) {
		return new CubeBiomeMap.Sampler(this.noises, this.noiseSettings, this.biomeSource, settings, seed);
	}

	private static void run(Runnable work) {
		Thread thread = new Thread(work, "Cubism preview");
		thread.setDaemon(true);
		thread.start();
	}

	private void setFound(Found found, long seed, CubeSettings settings) {
		this.found = found;
		this.foundSeed = seed;
		this.foundSettings = settings;
		this.showFound();
	}

	/** A click on the mark of a biome highlights it on the cube, and a second click ends that. */
	private void highlight(Holder<Biome> biome) {
		this.highlighted = this.highlighted == biome ? null : biome;
		this.preview.pause();
		this.showFound();
	}

	/** A click on the mark of a structure pins its places on the cube, and a second click ends that. */
	private void pin(ResourceKey<StructureSet> key) {
		if (this.pinned == key || this.found == null) {
			this.pinned = null;
			this.pins = List.of();
		} else {
			this.pinned = key;
			this.loadPins();
		}
		this.showFound();
	}

	/**
	 * Finds the places of the pinned structure on the shown seed. The cube shows each pin when its place is found. The
	 * places stay with the seed, so that a second click shows them without a new scan.
	 */
	private void loadPins() {
		ResourceKey<StructureSet> key = this.pinned;
		Found found = this.found;
		this.pinnedFound = found;
		List<Vector3f> known = found.pins.get(key);
		if (known != null) {
			this.pins = List.copyOf(known);
			return;
		}
		List<Vector3f> points = new CopyOnWriteArrayList<>();
		found.pins.put(key, points);
		this.pins = List.of();
		CubeSettings settings = this.foundSettings;
		long seed = this.foundSeed;
		int id = this.task.get();
		BooleanSupplier stop = () -> this.task.get() != id;
		run(() -> {
			if (key == BuiltinStructureSets.STRONGHOLDS) {
				points.addAll(CubeStructureMap.strongholdPositions(settings, seed));
				this.showPins(points, key, found, stop);
			} else {
				Holder<StructureSet> set = this.structureCandidates.stream().filter(candidate -> candidate.is(key)).findFirst().orElseThrow();
				CubeStructureMap.positions(this.sampler(settings, seed), settings, this.structureSets, this.biomeSource, set, this.verifier(settings, seed), stop,
					point -> {
						points.add(point);
						this.showPins(points, key, found, stop);
					});
			}
			// A stopped scan has only part of the places, so the next click scans again.
			if (stop.getAsBoolean()) {
				found.pins.remove(key, points);
			}
		});
	}

	private void showPins(List<Vector3f> points, ResourceKey<StructureSet> key, Found found, BooleanSupplier stop) {
		this.minecraft.execute(() -> {
			if (!stop.getAsBoolean() && this.pinned == key && this.pinnedFound == found) {
				this.pins = List.copyOf(points);
				this.showFound();
			}
		});
	}

	/**
	 * A slider over the sizes on offer. A new size also takes the pre-generation that suits it, as the old size button of
	 * the Cube Settings screen did.
	 */
	/** The sizes on offer, closer together at the small end, where a few chunks change a cube more. */
	private static final int[] SIZES = {7, 12, 24, 32, 48, 80, 128, 256, 512, 4096, 62500};
	private static final String[] SIZE_NAMES = {
		"pocket_edition", "dwarf_planet", "tiny", "small", "medium", "large", "huge", "giant", "colossal", "absurd", "basically_infinite"
	};

	/** The sizes on offer, and the size of the world if a world preset gave it another one. */
	private static List<Integer> sizes(int current) {
		List<Integer> sizes = new ArrayList<>();
		for (int size : SIZES) {
			sizes.add(size);
		}
		if (!sizes.contains(current)) {
			sizes.add(current);
			sizes.sort(null);
		}
		return sizes;
	}

	private static Component sizeName(int diameter) {
		for (int i = 0; i < SIZES.length; i++) {
			if (SIZES[i] == diameter) {
				return Component.translatable("cubism.customize.size." + SIZE_NAMES[i]);
			}
		}
		return Component.translatable("cubism.customize.size.custom", diameter);
	}

	/** A whole small cube generates in moments. A larger cube loads like a vanilla world unless the player picks pre-generation. */
	private static CubeSettings.Pregen defaultPregen(int diameter) {
		return diameter <= 32 ? CubeSettings.Pregen.WHOLE_CUBE : CubeSettings.Pregen.OFF;
	}

	private AbstractSliderButton sizeSlider() {
		List<Integer> sizes = sizes(this.settings.diameterChunks());
		int last = sizes.size() - 1;
		int start = sizes.indexOf(this.settings.diameterChunks());
		return new AbstractSliderButton(0, 0, 100, 20, Component.empty(), (double) start / last) {
			{
				this.updateMessage();
			}

			private int diameter() {
				return sizes.get(Mth.clamp((int) Math.round(this.value * last), 0, last));
			}

			@Override
			protected void updateMessage() {
				int diameter = this.diameter();
				this.setMessage(Component.translatable("cubism.customize.size.slider", sizeName(diameter), diameter * 16));
			}

			@Override
			protected void applyValue() {
				int diameter = this.diameter();
				if (diameter != CustomizeCubismScreen.this.settings.diameterChunks()) {
					CubeSettings settings = CustomizeCubismScreen.this.settings;
					CubeSettings sized = settings.withDiameterChunks(diameter).withPregen(defaultPregen(diameter));
					// Layers at the defaults of the old size move to the defaults of the new size.
					if (Arrays.equals(settings.layerDepths(), CubeSettings.defaultLayerDepths(settings.diameterChunks()))) {
						int[] depths = CubeSettings.defaultLayerDepths(diameter);
						sized = sized.withLayerDepths(depths[0], depths[1]);
					}
					CustomizeCubismScreen.this.settings = sized;
					CustomizeCubismScreen.this.refresh();
				}
			}
		};
	}

	/** Whether two settings give the same map. The layers and the blocks of a flat cube change nothing in the biome map. */
	private static boolean sameMap(CubeSettings a, @Nullable CubeSettings b) {
		return b != null && mapKey(a).equals(mapKey(b));
	}

	/** The settings with what does not change the map made the same. A flat cube does change it, but not its blocks. */
	private static CubeSettings mapKey(CubeSettings settings) {
		return settings.withLayerDepths(1, 2).withFlat(settings.flat().map(flat -> FlatLayers.DEFAULT));
	}

	/** Whether Generate Structures is off in the world options. The structure list then has no effect. */
	private boolean structuresOff() {
		return !this.parent.getUiState().isGenerateStructures();
	}

	private void showFound() {
		Found found = this.found;
		if (this.structuresOff()) {
			this.pinned = null;
			this.pins = List.of();
		}
		// The picked structure and biome stay picked when the seed changes, and the cube shows their places on the new seed.
		if (this.pinned != null && found != null && found != this.pinnedFound) {
			this.loadPins();
		}
		this.preview.setPins(this.pins);
		this.structureList.setHighlighted(this.pinned);
		this.preview.setHighlighted(this.highlighted);
		this.biomeList.setHighlighted(this.highlighted);
		this.preview.setMap(found == null ? null : found.map);
		this.preview.setPlaceholder(Component.translatable("cubism.customize.preview.loading"));
		this.preview.setLoading(!this.searching && (found == null || this.foundSeed != this.seed || !sameMap(this.settings, this.foundSettings)));
		int[] depths = this.settings.layerDepths();
		int[] defaultDepths = CubeSettings.defaultLayerDepths(this.settings.diameterChunks());
		this.preview.setLayers(CubePlanetMath.getRadiusBlocks(this.settings.diameterChunks()), defaultDepths[0], defaultDepths[1], depths[0], depths[1]);
		this.biomeList.setPresent(
			found == null ? null : this.editedFace != null ? found.map.presentOnFace.get(SeamLayout.indexOf(this.editedFace)) : found.biomes);
		Set<ResourceKey<StructureSet>> foundStructures = found == null ? null : found.structures;
		this.structureList.setPresent(foundStructures);
		int biomes = this.biomeSource.possibleBiomes().size();
		int structures = this.structureCandidates.size();
		this.biomeList.setTitle(this.editedFace != null
			? Component.translatable("cubism.customize.face.editing", Component.translatable("cubism.customize.face." + this.editedFace.getSerializedName()))
			: found == null
			? Component.translatable("cubism.customize.biomes")
			: Component.translatable("cubism.customize.biomes.count", this.biomeSource.possibleBiomes().stream().filter(found.biomes::contains).count(), biomes));
		this.structureList.setDisabled(this.structuresOff());
		this.structureList.setTitle(this.structuresOff()
			? Component.translatable("cubism.customize.structures.off")
			: foundStructures == null
			? Component.translatable(found == null ? "cubism.customize.structures" : "cubism.customize.structures.scanning")
			: Component.translatable("cubism.customize.structures.count", foundStructures.size() + 1, structures + 1));
	}

	/** The climate row shows the climate of the settings, which a preset can change. */
	private void refreshClimateButton() {
		this.climateButton.setMessage(Component.translatable("cubism.customize.climate.mode." + this.settings.climate().getSerializedName()));
		this.temperatureSlider.show(this.settings.temperature());
		this.humiditySlider.show(this.settings.humidity());
		this.landSlider.show(this.settings.land());
		this.preview.setSelectedFace(this.editedFace);
		// The layer view has the terrain row in place of the climate row: the climate does not change the layers.
		boolean layerView = this.layers.on();
		FlatLayers flat = this.settings.flat().orElse(null);
		this.temperatureSlider.visible = !layerView;
		this.humiditySlider.visible = !layerView;
		this.landSlider.visible = !layerView;
		// A flat cube has no sea for the land setting to move.
		this.landSlider.active = flat == null;
		this.terrainButton.visible = layerView;
		this.terrainButton.setMessage(Component.translatable(flat == null ? "cubism.customize.terrain.normal" : "cubism.customize.terrain.flat"));
		for (int i = 0; i < this.bandButtons.length; i++) {
			this.bandButtons[i].visible = layerView && flat != null;
			if (flat != null) {
				this.bandButtons[i].show(flat.band(i));
			}
		}
		this.preview.setFlat(flat);
		this.layers.setIcon(flat == null ? PICKAXE_ICON : FLAT_PICKAXE_ICON);
	}

	/** A slider for a climate shift, from {@link CubeSettings#MIN_CLIMATE_SHIFT} to {@link CubeSettings#MAX_CLIMATE_SHIFT}. */
	private static final class ClimateSlider extends AbstractSliderButton {
		private static final int RANGE = CubeSettings.MAX_CLIMATE_SHIFT - CubeSettings.MIN_CLIMATE_SHIFT;
		private final String key;
		private final IntConsumer onChange;
		private int current;

		ClimateSlider(String key, IntConsumer onChange) {
			super(0, 0, 100, 20, Component.empty(), 0.5);
			this.key = key;
			this.onChange = onChange;
			this.updateMessage();
		}

		/** Shows a shift without calling back, for a change that came from elsewhere. */
		void show(int shift) {
			this.current = shift;
			this.value = (double) (shift - CubeSettings.MIN_CLIMATE_SHIFT) / RANGE;
			this.updateMessage();
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.translatable(this.key, this.current == 0
				? Component.translatable("cubism.customize.climate.normal")
				: Component.literal(String.format(Locale.ROOT, "%+d%%", this.current))));
		}

		@Override
		protected void applyValue() {
			this.set(Math.round(CubeSettings.MIN_CLIMATE_SHIFT + (float) this.value * RANGE));
		}

		/** Vanilla moves the handle a pixel per arrow key, which skips values when the range is wider than the slider. */
		@Override
		public boolean keyPressed(KeyEvent event) {
			if (this.canChangeValue && (event.isLeft() || event.isRight())) {
				int shift = Math.clamp(this.current + (event.isLeft() ? -1 : 1), CubeSettings.MIN_CLIMATE_SHIFT, CubeSettings.MAX_CLIMATE_SHIFT);
				this.set(shift);
				this.show(shift);
				return true;
			}
			return super.keyPressed(event);
		}

		/** A right click puts the shift back to normal, as a right click on a layer puts the layer back. */
		@Override
		public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
			if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT && this.active && this.isMouseOver(event.x(), event.y())) {
				Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.6F, 0.2F));
				this.set(0);
				this.show(0);
				return true;
			}
			return super.mouseClicked(event, doubleClick);
		}

		private void set(int shift) {
			if (shift != this.current) {
				this.current = shift;
				this.onChange.accept(shift);
			}
		}
	}

	/** The colors of the biomes of a face, for the marks under its label. A face of every biome has none. */
	private int[] faceColors(Direction face) {
		return this.settings.faceBiomes().getOrDefault(face, List.of()).stream()
			.flatMap(key -> this.biomeSource.possibleBiomes().stream().filter(biome -> biome.is(key)))
			.mapToInt(BiomeColors::color).toArray();
	}

	/**
	 * Lets the biome list edit the biomes of a face, or go back to the search filters with null. Cave biomes are gray,
	 * since a face set changes only the surface.
	 */
	private void editFace(@Nullable Direction face) {
		this.editedFace = face;
		this.editedBiomes.clear();
		if (face == null) {
			this.biomeList.edit(null, biome -> true, () -> {});
		} else {
			List<ResourceKey<Biome>> keys = this.settings.faceBiomes().getOrDefault(face, List.of());
			this.biomeSource.possibleBiomes().stream().filter(biome -> biome.unwrapKey().filter(keys::contains).isPresent()).forEach(this.editedBiomes::add);
			this.biomeList.edit(this.editedBiomes, biome -> !this.caveBiomes.contains(biome), this::storeFaceBiomes);
		}
		this.refreshClimateButton();
		this.showFound();
	}

	private void storeFaceBiomes() {
		Map<Direction, List<ResourceKey<Biome>>> faces = new EnumMap<>(Direction.class);
		faces.putAll(this.settings.faceBiomes());
		List<ResourceKey<Biome>> keys = this.editedBiomes.stream().flatMap(biome -> biome.unwrapKey().stream())
			.sorted(Comparator.comparing(key -> key.identifier().toString())).toList();
		if (keys.isEmpty()) {
			faces.remove(this.editedFace);
		} else {
			faces.put(this.editedFace, keys);
		}
		this.settings = this.settings.withFaceBiomes(faces);
		this.refresh();
	}

	private void refreshSearchButton() {
		SearchStats stats = this.stats;
		Component label;
		if (!this.searching || stats == null) {
			label = Component.translatable("cubism.customize.search");
		} else if (stats.total() > 1) {
			label = Component.translatable("cubism.customize.search.progress", Math.max(0, stats.best().get().score()), stats.total(), stats.tried().get());
		} else {
			label = Component.translatable("cubism.customize.search.stop", stats.tried().get());
		}
		this.searchButton.setMessage(label);
		// The button grows with the count that it shows, and the seed box gives way.
		int width = Mth.clamp(this.font.width(label) + 12, SEARCH_WIDTH, this.searchMaxWidth());
		if (width != this.searchWidth) {
			this.searchWidth = width;
			this.repositionElements();
		}
	}

	/** The widest the search button gets: the seed box keeps room for 7 digits. */
	private int searchMaxWidth() {
		int middle = this.width - 2 * Math.round(this.width * SIDE_SHARE);
		return Math.max(SEARCH_WIDTH, middle - 2 * GAP - 2 * ARROW_WIDTH - 2 - 2 * GAP - this.font.width("0000000") - 10);
	}

	private static Component structureName(ResourceKey<StructureSet> key) {
		String translationKey = "cubism.customize.structure." + key.identifier().getPath();
		if (Language.getInstance().has(translationKey)) {
			return Component.translatable(translationKey);
		}
		StringBuilder name = new StringBuilder();
		for (String word : key.identifier().getPath().split("_")) {
			name.append(name.isEmpty() ? "" : " ").append(word.substring(0, 1).toUpperCase(Locale.ROOT)).append(word.substring(1));
		}
		return Component.literal(name.toString());
	}

	private void applySettings() {
		this.parent.getUiState().setSeed(this.seedText.isBlank() ? Long.toString(this.seed) : this.seedText);
		CubeSettings settings = this.settings;
		this.parent.getUiState().updateDimensions((registryAccess, dimensions) -> {
			ChunkGenerator old = dimensions.overworld();
			if (!(old instanceof NoiseBasedChunkGenerator noise)) {
				return dimensions;
			}
			NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(noise.getBiomeSource(), noise.generatorSettings());
			((CubeSettings.Holder) (Object) generator).cubism$setSettings(settings);
			Holder<DimensionType> type = dimensions.get(LevelStem.OVERWORLD).orElseThrow().type();
			// A core deeper than the default column needs the dimension type with a deeper column.
			if (CubismMod.isCubeOverworld(type)) {
				type = registryAccess.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(CubismMod.cubeOverworldType(settings.columnMinY()));
			}
			return new WorldDimensions(WorldDimensions.withOverworld(dimensions.dimensions(), type, generator));
		});
	}

	@Override
	public void removed() {
		// Stops a search or sampling that runs. The screen samples again when it comes back.
		this.task.incrementAndGet();
		this.searching = false;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	/**
	 * The counts of one search, which its threads update. Rates are the share of the tried seeds that had the item. An item
	 * holds the search back when many seeds had all the other required items and none of them had this one. The rate
	 * alone cannot show two items that rarely come together, such as a cold and a warm biome on a small cube.
	 */
	private record SearchStats(
		int total, Map<Holder<Biome>, Count> biomeCounts, Map<ResourceKey<StructureSet>, Count> structureCounts,
		AtomicInteger tried, AtomicInteger structuresChecked, AtomicReference<Best> best, AtomicBoolean finished
	) {
		/** The most required items that one seed had. Score -1 is no seed yet. */
		record Best(int score, long seed) {
		}

		/** Seeds that had this item, seeds that had all the other required items, and of those, the seeds that had this one too. */
		record Count(AtomicInteger seen, AtomicInteger others, AtomicInteger hits) {
			Count() {
				this(new AtomicInteger(), new AtomicInteger(), new AtomicInteger());
			}
		}

		static SearchStats of(Set<Holder<Biome>> biomes, Set<ResourceKey<StructureSet>> structures) {
			Map<Holder<Biome>, Count> biomeCounts = new ConcurrentHashMap<>();
			biomes.forEach(biome -> biomeCounts.put(biome, new Count()));
			Map<ResourceKey<StructureSet>, Count> structureCounts = new ConcurrentHashMap<>();
			structures.forEach(key -> structureCounts.put(key, new Count()));
			return new SearchStats(biomes.size() + structures.size(), biomeCounts, structureCounts, new AtomicInteger(), new AtomicInteger(),
				new AtomicReference<>(new Best(-1, 0L)), new AtomicBoolean());
		}

		/**
		 * Counts one seed. With none missing, every item had all the others. With one missing, only that one had all the
		 * others. Null for {@code missing} counts only the items the seed had.
		 */
		static <T> void count(Map<T, Count> counts, Set<T> wanted, @Nullable Set<T> missing) {
			wanted.forEach(item -> {
				if (missing == null || !missing.contains(item)) {
					counts.get(item).seen().incrementAndGet();
				}
			});
			if (missing == null) {
				return;
			}
			if (missing.isEmpty()) {
				counts.values().forEach(count -> {
					count.others().incrementAndGet();
					count.hits().incrementAndGet();
				});
			} else if (missing.size() == 1) {
				counts.get(missing.iterator().next()).others().incrementAndGet();
			}
		}

		void offer(int score, long seed) {
			this.best.accumulateAndGet(new Best(score, seed), (old, now) -> now.score() > old.score() ? now : old);
		}

		double biomeRate(Holder<Biome> biome) {
			return rate(this.biomeCounts.get(biome), this.tried.get());
		}

		double structureRate(ResourceKey<StructureSet> key) {
			return rate(this.structureCounts.get(key), this.structuresChecked.get());
		}

		boolean biomeBlocks(Holder<Biome> biome) {
			return blocks(this.biomeCounts.get(biome));
		}

		boolean structureBlocks(ResourceKey<StructureSet> key) {
			return blocks(this.structureCounts.get(key));
		}

		private static double rate(@Nullable Count count, int seeds) {
			return count == null || seeds < MIN_RATE_SAMPLES ? -1.0 : (double) count.seen().get() / seeds;
		}

		private static boolean blocks(@Nullable Count count) {
			return count != null && count.others().get() >= MIN_BLOCK_SAMPLES && count.hits().get() == 0;
		}
	}

	/**
	 * A set of required biomes and structures, and a climate: the shifts, the pattern and the biomes of each face. A
	 * preset that the player saves has the name that the player gave it.
	 */
	record Preset(
		Component name, Item icon, Set<Identifier> biomes, Set<Identifier> structures, int temperature, int humidity, int land,
		CubeSettings.ClimateMode climate, Map<Direction, List<ResourceKey<Biome>>> faceBiomes
	) {
		static final Item SAVED_ICON = Items.FILLED_MAP;

		/** A saved preset, and the share code of the Presets screen. */
		static final Codec<Preset> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.STRING.optionalFieldOf("name", "").forGetter(preset -> preset.name.getString()),
			Identifier.CODEC.listOf().optionalFieldOf("biomes", List.of()).forGetter(preset -> List.copyOf(preset.biomes)),
			Identifier.CODEC.listOf().optionalFieldOf("structures", List.of()).forGetter(preset -> List.copyOf(preset.structures)),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("temperature", 0).forGetter(Preset::temperature),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("humidity", 0).forGetter(Preset::humidity),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("land", 0).forGetter(Preset::land),
			CubeSettings.ClimateMode.CODEC.optionalFieldOf("climate", CubeSettings.ClimateMode.EVEN).forGetter(Preset::climate),
			CubeSettings.FACE_BIOMES_CODEC.optionalFieldOf("face_biomes", Map.of()).forGetter(Preset::faceBiomes)
		).apply(i, (name, biomes, structures, temperature, humidity, land, climate, faceBiomes) -> new Preset(
			Component.literal(name), SAVED_ICON, Set.copyOf(biomes), Set.copyOf(structures), temperature, humidity, land, climate, faceBiomes
		)));

		Preset {
			faceBiomes = Map.copyOf(faceBiomes);
		}

		static Preset of(String key, Item icon, List<String> biomes, List<String> structures) {
			return builtIn(key, icon, biomes, structures, 0, 0, 0, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that sets how much of the cube is land, see {@link CubeSettings#land}. */
		static Preset land(String key, Item icon, int land) {
			return builtIn(key, icon, List.of(), List.of(), 0, 0, land, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that shifts the climate, in hundredths of its range, so that the biomes are common. */
		static Preset planet(String key, Item icon, int temperature, int humidity, List<String> biomes) {
			return builtIn(key, icon, biomes, List.of(), temperature, humidity, 0, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that gives faces their own biomes. */
		static Preset faces(String key, Item icon, CubeSettings.ClimateMode climate, Map<Direction, List<String>> faces) {
			Map<Direction, List<ResourceKey<Biome>>> faceBiomes = new EnumMap<>(Direction.class);
			faces.forEach((face, paths) -> faceBiomes.put(face, paths.stream()
				.map(path -> ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(path))).toList()));
			return builtIn(key, icon, List.of(), List.of(), 0, 0, 0, climate, faceBiomes);
		}

		private static Preset builtIn(
			String key, Item icon, List<String> biomes, List<String> structures, int temperature, int humidity, int land,
			CubeSettings.ClimateMode climate, Map<Direction, List<ResourceKey<Biome>>> faceBiomes
		) {
			return new Preset(
				Component.translatable("cubism.customize.preset." + key), icon,
				ids(biomes), ids(structures), temperature, humidity, land, climate, faceBiomes
			);
		}

		private static Set<Identifier> ids(List<String> paths) {
			return Set.copyOf(paths.stream().map(Identifier::withDefaultNamespace).toList());
		}

		Preset named(String name) {
			return new Preset(Component.literal(name), this.icon, this.biomes, this.structures, this.temperature, this.humidity, this.land, this.climate, this.faceBiomes);
		}
	}
}
