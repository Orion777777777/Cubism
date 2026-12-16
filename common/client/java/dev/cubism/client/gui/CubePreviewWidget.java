package dev.cubism.client.gui;

import dev.cubism.worldgen.FlatLayers;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.cubism.worldgen.CubeBiomeMap;
import dev.cubism.core.CoreCavern;
import dev.cubism.cube.CubePlanetMath;
import dev.cubism.cube.SeamLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.Biome;
import org.joml.Matrix3f;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * The surface biomes of the cube, seen from outside in perspective. The cube turns slowly about an axis that it leans
 * on, so that each face comes into view. A drag turns it freely by hand, about any axis, and a drag that starts at the
 * off the cube rolls it. A thrown cube goes on turning and slows down. After a pause the cube turns again about the same axis
 * as at the start, from the orientation that it was left in. The biome under the mouse shows as a tooltip, and a
 * highlighted biome keeps its color while the others dim.
 *
 * <p>The layer view turns the cube to look at one corner and cuts the octant of that corner out, down to the center. The
 * cut shows the stone, the deepslate and the bedrock core, and a drag of the hexagon at the top of a layer sets its depth.
 * The octant is mined out like a block when the view opens, and put back when it closes.
 */
final class CubePreviewWidget extends AbstractWidget {
	private static final float TURN_PER_MS = 0.0003F;
	/** After a drag, the cube stays still this long before it turns again. */
	private static final long PAUSE_AFTER_DRAG_MS = 3000L;
	private static final float DRAG_SPEED = 0.015F;
	/** A thrown cube slows down with this time constant. */
	private static final float SPIN_DECAY_MS = 1000.0F;
	/** Below this turn speed, in radians per ms, a thrown cube stops. */
	private static final float MIN_SPIN = 0.0004F;
	private static final float MAX_SPIN = 0.1F;
	/** The speed of the hand is an average over about this long, in ms, so that two moves in one frame do not skew it. */
	private static final float SPEED_WINDOW_MS = 20.0F;
	/**
	 * A release throws the cube with the speed of the hand minus this, in radians per ms. A slow hand throws nothing, so
	 * that the cube stops where the hand stops, and the throw grows from zero with the speed of the hand.
	 */
	private static final float THROW_DEADZONE = 0.003F;
	/** A release this long after the last drag movement throws nothing. */
	private static final long THROW_WINDOW_MS = 100L;
	private static final float START_YAW = Mth.PI / 4.0F;
	private static final float START_PITCH = Mth.PI / 12.0F;
	/** The axis of the turn of the cube, in the view. */
	private static final Vector3f TURN_AXIS = new Matrix3f().rotateX(START_PITCH).transform(new Vector3f(0.0F, 1.0F, 0.0F));
	private static final float DIMMED = 0.35F;
	private static final int PIN_COLOR = 0xFFFFD83A;
	private static final int PIN_COLOR_DIMMED = 0x60FFD83A;
	/** The height above the center of the cube, in cube radii, of the label of a direction. */
	private static final float LABEL_HEIGHT = 1.3F;
	private static final int DIMMED_LABEL = 0x90FFFFFF;
	private static final int SELECTED_LABEL = 0xFFFFD83A;
	private static final Direction[] LABEL_FACES = {Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH};
	private static final Component[] DIRECTION_LABELS = new Component[LABEL_FACES.length];
	private static final Vector3f[] DIRECTION_AXES = new Vector3f[LABEL_FACES.length];
	static {
		for (int i = 0; i < LABEL_FACES.length; i++) {
			DIRECTION_LABELS[i] = Component.translatable("cubism.customize.preview." + LABEL_FACES[i].getSerializedName());
			DIRECTION_AXES[i] = vector(LABEL_FACES[i].getUnitVec3i());
		}
	}
	/** Where the selected face turns to: toward the viewer, and a little up so that its top edge shows. */
	private static final Vector3f FOCUS = new Vector3f(0.0F, 0.45F, 1.0F).normalize();
	private static final float FOCUS_MS = 180.0F;
	/** A click that moves the mouse less than this is a click, not a drag. */
	private static final double CLICK_SLOP = 3.0;
	private static final Vector3f LIGHT = new Vector3f(-0.4F, 0.7F, 0.6F).normalize();
	/**
	 * The lean of the cube on its turn axis. The view looks down by less than this, so the bottom face also comes into
	 * view once in each turn.
	 */
	private static final float LEAN = Mth.PI / 6.0F;
	/** The distance of the eye from the center, in cube radii. Less is a stronger perspective. */
	private static final float EYE_DISTANCE = 5.0F;
	private static final int CRACK_TEXELS = 16;
	private static final float SEAM_GROW_PIXELS = 0.5F;
	private static final float CUBE_CORNER = Mth.sqrt(3.0F);
	/** The layer view looks at the corner (+X, +Y, +Z) along the diagonal, with up on the cube still up on the screen. */
	private static final Matrix3f CUT_VIEW = new Matrix3f()
		.setRow(0, new Vector3f(1.0F, 0.0F, -1.0F).normalize())
		.setRow(1, new Vector3f(-1.0F, 2.0F, -1.0F).normalize())
		.setRow(2, new Vector3f(1.0F, 1.0F, 1.0F).normalize());
	private static final Quaternionf CUT_POSE = new Quaternionf().setFromNormalized(CUT_VIEW);
	/** How long the cube takes to turn to the corner of the layer view and back. */
	private static final float CUT_TURN_MS = 500.0F;
	/** The mining starts when the cube has turned this far to the corner. */
	private static final float MINE_FROM_TURN = 0.3F;
	/**
	 * On a cube deeper than the deepest crust, the crust takes this share of the radius in the cut and the core the rest.
	 * True to size, the crust of a large cube is too thin to see.
	 */
	private static final float CRUST_SHARE = 0.75F;
	private static final int STONE = 0xFF7D7D7D;
	private static final int DEEPSLATE = 0xFF4A4A52;
	private static final int BEDROCK = 0xFF262626;
	private static final int LAVA = 0xFFD9661A;
	/**
	 * The main ores of the overworld with their vanilla height ranges, which the layer view shows as cells. The world
	 * places them by the same rule: a range above the bottom counts from the core, an absolute one goes with the layers.
	 */
	private static final Ore COAL = new Ore(0xFF2B2B2B, false, 0, 192);
	private static final Ore COPPER = new Ore(0xFFE0734D, false, -16, 112);
	private static final Ore IRON = new Ore(0xFFD8AF93, false, -24, 56);
	private static final Ore LAPIS = new Ore(0xFF3459C9, false, -32, 32);
	private static final Ore GOLD = new Ore(0xFFFCEE4B, false, -64, 32);
	private static final Ore REDSTONE = new Ore(0xFFE01515, true, -32, 32);
	private static final Ore DIAMOND = new Ore(0xFF4AEDD9, true, -80, 80);
	/**
	 * The ores of the strip on each cut face, by the axis of the face: one that the world places deep, from the core
	 * up, and one that it places high, from the surface down. Lapis lies between redstone and coal. The floor of the cut
	 * has diamonds.
	 */
	private static final Ore[][] ORE_STRIPS = {{GOLD, IRON}, {DIAMOND, COPPER}, {REDSTONE, LAPIS, COAL}};

	/** The cells of an ore strip on each side of the diagonal of its cut face. */
	private static final int ORE_STRIP_CELLS = 6;
	/** The least height of a thin band in the cut, in cube radii, so that it stays in sight. */
	private static final float MIN_BAND = 0.015F;
	/** The surface strip at the top of the cut, in cube radii. */
	private static final float SURFACE_STRIP = 0.03F;
	/** How long the octant takes to mine, after the cube has turned to the corner. */
	private static final float MINE_MS = 700.0F;
	private static final int CRACK_STAGES = 10;
	private static final Identifier[] CRACKS = new Identifier[CRACK_STAGES];
	static {
		for (int i = 0; i < CRACK_STAGES; i++) {
			CRACKS[i] = Identifier.withDefaultNamespace("textures/block/destroy_stage_" + i + ".png");
		}
	}
	/** A ring moves in steps of up to this many blocks. Shift moves it by single blocks. */
	private static final int RING_SNAP = 8;
	private static final int KNOB = 2;
	private static final int RING = 0xFFB0B0B0;
	private static final int RING_ACTIVE = 0xFFFFFFFF;
	/** A press this close to a ring, in pixels, grabs it. */
	private static final float RING_GRAB = 6.0F;
	/** The three cut faces, as the face axis and the two axes along it. Each faces into the cut. */
	private static final int[][] CUT_FACES = {{0, 1, 2}, {1, 2, 0}, {2, 0, 1}};

	private @Nullable CubeBiomeMap map;
	private Component placeholder = Component.empty();
	private boolean loading;
	private final Quaternionf orientation = startPose();
	/** The turn of a thrown cube as a rotation vector per ms, in the view. */
	private final Vector3f spin = new Vector3f();
	private boolean dragging;
	private List<Vector3f> pins = List.of();
	private boolean showDirections = true;
	/** The screen box of each direction label in the last frame, as {x0, y0, x1, y1}, or null when it was not drawn. */
	private final int[][] labelBoxes = new int[LABEL_FACES.length][];
	private @Nullable Direction selectedFace;
	private @Nullable FaceListener faceListener;
	private Function<Direction, int[]> faceMarks = face -> new int[0];
	private boolean labelPressed;
	private double pressX;
	private double pressY;
	private final List<AbstractWidget> overlays = new ArrayList<>();
	/** Whether the drag in progress started off the cube, and rolls the cube instead of tilting it. */
	private boolean rolling;
	private long lastFrame;
	private long lastActive;
	private long lastDragMove;
	private @Nullable Holder<Biome> highlighted;
	/** Whether the highlighted biome is on the surface of the map, or null when not known yet. */
	private @Nullable Boolean highlightOnSurface;
	private boolean cutaway;
	/** How far the cube has turned to the layer view: 0 not at all, 1 there. */
	private float cutBlend;
	/** How far the octant is mined, from 0 to 1. At 1 it is gone. */
	private float mined;
	private int radiusBlocks = 1;
	private int defaultDeepslateDepth = CubePlanetMath.DEFAULT_DEEPSLATE_DEPTH;
	private int defaultCoreDepth = CubePlanetMath.DEFAULT_CORE_DEPTH;
	private int deepslateDepth = 1;
	private int coreDepth = 2;
	/** The blocks of a flat cube, which the cut shows in place of stone, deepslate, ores and lava; null for normal terrain. */
	private @Nullable FlatLayers flat;
	private @Nullable LayerListener layerListener;
	/** The ring that a drag moves: 0 the deepslate, 1 the core, or -1 none. */
	private int draggedRing = -1;

	/** Takes the depths in blocks of the deepslate and of the core when a drag of a ring ends. */
	interface LayerListener {
		void layersChanged(int deepslateDepth, int coreDepth);
	}

	CubePreviewWidget() {
		super(0, 0, 0, 0, Component.translatable("cubism.customize.preview"));
	}

	void setMap(@Nullable CubeBiomeMap map) {
		if (map != this.map) {
			this.highlightOnSurface = null;
		}
		this.map = map;
	}

	/** The biome that keeps its color while the others dim, or null. A biome that is only underground dims nothing. */
	void setHighlighted(@Nullable Holder<Biome> highlighted) {
		if (highlighted != this.highlighted) {
			this.highlighted = highlighted;
			this.highlightOnSurface = null;
		}
	}

	/** Marks places on the surface of the cube, as points of a cube with a radius of 1. They show on the faces in view. */
	void setPins(List<Vector3f> pins) {
		this.pins = pins;
	}

	/** Called with the face of a clicked label, or with null for a click beside the cube. */
	interface FaceListener {
		void faceClicked(@Nullable Direction face);
	}

	void setFaceListener(FaceListener listener) {
		this.faceListener = listener;
	}

	/** The face that the cube turns to and whose label is marked, or null. */
	void setSelectedFace(@Nullable Direction face) {
		this.selectedFace = face;
	}

	/** The colors of the small marks under the label of a face: one for each biome that the face is limited to. */
	void setFaceMarks(Function<Direction, int[]> marks) {
		this.faceMarks = marks;
	}

	void setShowDirections(boolean showDirections) {
		this.showDirections = showDirections;
	}

	/** A widget drawn over the preview. A click on it goes to the widget, not to the cube. */
	void addOverlay(AbstractWidget overlay) {
		this.overlays.add(overlay);
	}

	@Override
	public boolean isMouseOver(double x, double y) {
		return super.isMouseOver(x, y) && this.overlays.stream().noneMatch(overlay -> overlay.isMouseOver(x, y));
	}

	/** Turns the cube to the layer view, or back to its own turn. */
	void setCutaway(boolean cutaway) {
		this.cutaway = cutaway;
		this.draggedRing = -1;
		if (!cutaway) {
			if (this.mined >= 1.0F) {
				playSound(SoundEvents.STONE_PLACE, 0.8F);
			}
			this.mined = 0.0F;
		}
	}

	private static void playSound(SoundEvent sound, float pitch) {
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, 0.5F));
	}

	/** The radius of the cube and the depths of its layers, in blocks, that the layer view shows. */
	void setLayers(int radiusBlocks, int defaultDeepslateDepth, int defaultCoreDepth, int deepslateDepth, int coreDepth) {
		if (this.draggedRing < 0) {
			this.radiusBlocks = Math.max(1, radiusBlocks);
			this.defaultDeepslateDepth = defaultDeepslateDepth;
			this.defaultCoreDepth = defaultCoreDepth;
			this.deepslateDepth = deepslateDepth;
			this.coreDepth = coreDepth;
		}
	}

	void setFlat(@Nullable FlatLayers flat) {
		this.flat = flat;
	}

	void setLayerListener(LayerListener listener) {
		this.layerListener = listener;
	}

	/** Holds the cube still, as a drag does, before it turns again. */
	void pause() {
		this.spin.zero();
		this.lastActive = Util.getMillis();
	}

	private static Quaternionf startPose() {
		return new Quaternionf().rotateX(START_PITCH).rotateY(START_YAW).rotateZ(LEAN);
	}

	/** True while the map is out of date: the placeholder shows over the cube of the last map. */
	void setLoading(boolean loading) {
		this.loading = loading;
	}

	/** Text in place of the cube while there is no map, and over it while it loads. */
	void setPlaceholder(Component placeholder) {
		this.placeholder = placeholder;
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		long now = Util.getMillis();
		this.advance(now, this.lastFrame == 0L ? 0L : Math.min(now - this.lastFrame, 100L));
		this.lastFrame = now;
		CubeBiomeMap map = this.map;
		if (map == null) {
			graphics.centeredText(Minecraft.getInstance().font, this.placeholder, this.getX() + this.width / 2, this.getY() + this.height / 2 - 4, -1);
			return;
		}
		boolean cut = this.mined >= 1.0F && this.cutBlend >= 1.0F;
		Matrix3f view = new Matrix3f().set(this.cutBlend <= 0.0F ? this.orientation : new Quaternionf(this.orientation).slerp(CUT_POSE, smooth(this.cutBlend)));
		int side = map.cells;
		Holder<Biome> highlighted = this.highlightsSurface(map) ? this.highlighted : null;
		// At most three faces show, each with at most one run per cell, and the cut has a few more.
		int capacity = 3 * side * side + 3 * side + 64 + 3 * (2 * ORE_STRIP_CELLS + 1) * side;
		float[] quads = new float[capacity * 8];
		int[] colors = new int[capacity];
		int count = 0;
		Holder<Biome> hovered = null;
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			Holder<Biome>[] cells = map.surface[face];
			Vector3f normal = view.transform(vector(SeamLayout.FACES[face].getUnitVec3i()));
			// The face plane lies at a distance of 1 from the center.
			if (cells[0] == null || normal.z * EYE_DISTANCE <= 1.0F) {
				continue;
			}
			float[] grid = this.projectGrid(view, face, side);
			float grow = SEAM_GROW_PIXELS / (float) Minecraft.getInstance().getWindow().getGuiScale();
			float shade = 0.65F + 0.35F * Math.max(0.0F, normal.dot(LIGHT));
			boolean[] inCut = cut ? cutCells(face, side) : null;
			for (int s = 0; s < side; s++) {
				int start = 0;
				for (int t = 1; t <= side; t++) {
					if (t == side || cut && inCut[s * side + t] != inCut[s * side + start]
						|| cells[s * side + t] != cells[s * side + start]) {
						if (!cut || !inCut[s * side + start]) {
							addQuad(quads, count, grid, side, s, start, t);
							grow(quads, count, grow);
							Holder<Biome> biome = cells[s * side + start];
							colors[count++] = this.cellColor(biome, highlighted, shade);
						}
						start = t;
					}
				}
			}
			if (this.isHovered() && this.draggedRing < 0) {
				Holder<Biome> under = this.cellAt(view, normal, face, cells, side, mouseX, mouseY, cut);
				if (under != null) {
					hovered = under;
				}
			}
		}
		int hoveredRing = -1;
		if (cut) {
			count = this.addCutFaces(quads, colors, count, view, map, highlighted);
			hoveredRing = this.draggedRing >= 0 ? this.draggedRing : this.isHovered() ? this.ringAt(view, mouseX, mouseY) : -1;
			for (int ring = 0; ring < 2; ring++) {
				count = this.addRing(quads, colors, count, view, this.ringTop(ring), ring == hoveredRing);
			}
			if (hoveredRing >= 0) {
				hovered = null;
				graphics.requestCursor(CursorTypes.RESIZE_ALL);
			}
		}
		ScreenRectangle area = new ScreenRectangle(this.getX(), this.getY(), this.width, this.height);
		ScreenRectangle scissor = graphics.scissorStack.peek();
		graphics.guiRenderState.addGuiElement(new QuadsRenderState(
			new Matrix3x2f(graphics.pose()), quads, colors, count, scissor, scissor != null ? scissor.intersection(area) : area
		));
		if (this.mined > 0.0F && this.mined < 1.0F) {
			this.extractCracks(graphics, view, scissor != null ? scissor.intersection(area) : area);
		}
		if (cut) {
			this.extractRingLabels(graphics, view, hoveredRing);
		}
		this.extractPins(graphics, view);
		// The layer view has no labels, so that they do not cover the ring labels.
		if (this.showDirections && this.cutBlend <= 0.0F) {
			this.extractDirectionMarkers(graphics, view, mouseX, mouseY);
		}
		if (this.loading) {
			Font font = Minecraft.getInstance().font;
			int x = this.getX() + this.width / 2;
			int y = this.getY() + this.height / 2;
			int half = font.width(this.placeholder) / 2 + 4;
			graphics.fill(x - half, y - 7, x + half, y + 7, 0xA0000000);
			graphics.centeredText(font, this.placeholder, x, y - 4, -1);
		}
		if (hovered != null) {
			graphics.setTooltipForNextFrame(BiomeColors.name(hovered), mouseX, mouseY);
		}
		if (cut && this.radiusBlocks > CubePlanetMath.MAX_CRUST_DEPTH) {
			Font font = Minecraft.getInstance().font;
			Component note = Component.translatable("cubism.customize.layers.scale");
			graphics.text(font, note, this.getX() + this.width - font.width(note) - 3, this.getY() + this.height - 11, 0x90FFFFFF);
		}
	}

	private static float smooth(float t) {
		return t * t * (3.0F - 2.0F * t);
	}

	/** Whether the middle of a cell of a face lies in the octant that the layer view cuts out. */
	private static boolean inCut(int face, int side, int s, int t) {
		Vec3i n = SeamLayout.FACES[face].getUnitVec3i();
		Vec3i[] axes = CubeBiomeMap.axes(face);
		float u = -1.0F + (s + 0.5F) * 2.0F / side;
		float v = -1.0F + (t + 0.5F) * 2.0F / side;
		return n.getX() + axes[0].getX() * u + axes[1].getX() * v > 0.0F
			&& n.getY() + axes[0].getY() * u + axes[1].getY() * v > 0.0F
			&& n.getZ() + axes[0].getZ() * u + axes[1].getZ() * v > 0.0F;
	}

	/** {@link #inCut} for every cell of a face, so that a frame works it out once per cell. */
	private static boolean[] cutCells(int face, int side) {
		boolean[] cells = new boolean[side * side];
		for (int s = 0; s < side; s++) {
			for (int t = 0; t < side; t++) {
				cells[s * side + t] = inCut(face, side, s, t);
			}
		}
		return cells;
	}

	/**
	 * The distance from the center, in cube radii, of the top of a layer at a depth in blocks. A cube no deeper than the
	 * deepest crust shows true to size. On a larger one the crust takes {@link #CRUST_SHARE} of the radius.
	 */
	private float ringRadius(float depth) {
		return 1.0F - depth * this.radiiPerBlock();
	}

	/** The radius of a ring: 0 for the top of the deepslate, 1 for the top of the core. */
	private float ringTop(int ring) {
		return this.ringRadius(ring == 0 ? this.deepslateDepth : this.coreDepth);
	}

	private float ringDepth(float radius) {
		return (1.0F - radius) / this.radiiPerBlock();
	}

	/**
	 * The knob on the top corner of each ring, and the name and depth of each ring beside it. The core also says how wide
	 * it is, since on a large cube the cut does not show it to size, and when it makes chunks slower to generate.
	 */
	private void extractRingLabels(GuiGraphicsExtractor graphics, Matrix3f view, int activeRing) {
		Font font = Minecraft.getInstance().font;
		int coreLabel = Integer.MAX_VALUE;
		for (int ring = 1; ring >= 0; ring--) {
			float[] hexagon = this.ring(view, this.ringTop(ring));
			// Corner 0 is the top of the hexagon.
			int x = Math.round(hexagon[0]);
			int y = Math.round(hexagon[1]);
			int color = ring == activeRing ? RING_ACTIVE : RING;
			graphics.fill(x - KNOB - 1, y - KNOB - 1, x + KNOB + 2, y + KNOB + 2, 0xFF000000);
			graphics.fill(x - KNOB, y - KNOB, x + KNOB + 1, y + KNOB + 1, color);
			Component label = ring == 0
				? this.flat != null
				? Component.translatable("cubism.customize.layers.band", BlockPickerScreen.name(this.flat.lower()), this.deepslateDepth)
				: Component.translatable("cubism.customize.layers.deepslate", this.deepslateDepth)
				: Component.translatable("cubism.customize.layers.core", this.coreDepth, 2 * (this.radiusBlocks - this.coreDepth) + 1);
			// The deepslate ring is the outer one, so its label goes over the label of the core when they meet.
			int labelY = Math.min(y - 4, coreLabel - 10);
			coreLabel = labelY;
			graphics.text(font, label, x + KNOB + 4, labelY, ring == activeRing ? 0xFFFFFFFF : 0xC0FFFFFF, true);
			// A core under the default column makes every chunk generate a deeper column.
			if (ring == 1 && this.coreDepth > CubePlanetMath.CRUST_THICKNESS) {
				graphics.text(font, Component.translatable("cubism.customize.layers.slower"), x + KNOB + 4, labelY + 10, 0x90FFFFFF, true);
			}
		}
	}

	/** The crack of the mining stage on the three outer quadrants of the octant, as if the octant were one block. */
	private void extractCracks(GuiGraphicsExtractor graphics, Matrix3f view, ScreenRectangle bounds) {
		int stage = Math.min(CRACK_STAGES - 1, (int) (this.mined * CRACK_STAGES));
		// The GUI maps textures without perspective, so one quad per face bends the crack along its diagonal. A quad per
		// texel keeps the bend under a texel.
		float[] quads = new float[3 * CRACK_TEXELS * CRACK_TEXELS * 8];
		float[] uvs = new float[quads.length];
		int count = 0;
		float[] square = {0.0F, 0.0F, 1.0F, 0.0F, 1.0F, 1.0F, 0.0F, 1.0F};
		for (int[] axes : CUT_FACES) {
			Vector3f normal = new Vector3f();
			normal.setComponent(axes[0], 1.0F);
			// While the cube still turns, a face may look away, and its crack would show through the faces in front.
			if (view.transform(normal).z * EYE_DISTANCE <= 1.0F) {
				continue;
			}
			for (int u = 0; u < CRACK_TEXELS; u++) {
				for (int v = 0; v < CRACK_TEXELS; v++) {
					for (int i = 0; i < 4; i++) {
						float a = (u + square[2 * i]) / CRACK_TEXELS;
						float b = (v + square[2 * i + 1]) / CRACK_TEXELS;
						Vector3f p = new Vector3f();
						p.setComponent(axes[0], 1.0F);
						p.setComponent(axes[1], a);
						p.setComponent(axes[2], b);
						this.project(view, p, quads, count * 4 + i);
						uvs[count * 8 + 2 * i] = a;
						uvs[count * 8 + 2 * i + 1] = b;
					}
					count++;
				}
			}
		}
		ScreenRectangle scissor = graphics.scissorStack.peek();
		var texture = Minecraft.getInstance().getTextureManager().getTexture(CRACKS[stage]);
		graphics.guiRenderState.addGuiElement(new CrackRenderState(
			new Matrix3x2f(graphics.pose()), Arrays.copyOf(quads, count * 8), Arrays.copyOf(uvs, count * 8), TextureSetup.singleTexture(texture.getTextureView(), texture.getSampler()), scissor, bounds
		));
	}

	/**
	 * The three faces of the cut, each split into the stone, the deepslate and the core. On the face of axis {@code a}, a
	 * point lies in a layer by the larger of its two other coordinates, so each layer is an L around the corner of the
	 * core and the three L of a layer meet as a hexagon.
	 */
	private int addCutFaces(float[] quads, int[] colors, int count, Matrix3f view, CubeBiomeMap map, @Nullable Holder<Biome> highlighted) {
		float deepslate = this.ringRadius(this.deepslateDepth);
		float core = this.ringRadius(this.coreDepth);
		float strip = Math.min(SURFACE_STRIP, (1.0F - deepslate) / 2.0F);
		float[][] bands = {{deepslate, 1.0F - strip}, {core, deepslate}};
		FlatLayers flat = this.flat;
		int[] bandColors = flat == null ? new int[] {STONE, DEEPSLATE} : new int[] {blockColor(flat.top()), blockColor(flat.lower())};
		for (int[] axes : CUT_FACES) {
			Vector3f normal = new Vector3f();
			normal.setComponent(axes[0], 1.0F);
			float shade = 0.65F + 0.35F * Math.max(0.0F, view.transform(normal).dot(LIGHT));
			for (int b = 0; b < bands.length; b++) {
				float lo = bands[b][0];
				float hi = bands[b][1];
				if (bandColors[b] == 0) {
					continue;
				}
				int color = ARGB.scaleRGB(bandColors[b], shade);
				count = this.addCutRect(quads, colors, count, view, axes, lo, hi, 0.0F, hi, color);
				count = this.addCutRect(quads, colors, count, view, axes, 0.0F, lo, lo, hi, color);
			}
			if (flat == null) {
				count = this.addOreCells(quads, colors, count, view, axes, core, 1.0F - strip, shade, map.cells);
			}
			count = this.addCutRect(quads, colors, count, view, axes, 0.0F, core, 0.0F, core, ARGB.scaleRGB(BEDROCK, shade));
			if (flat == null) {
				count = this.addLavaSea(quads, colors, count, view, axes, core, shade);
			}
			count = this.addSurfaceStrip(quads, colors, count, view, axes, strip, shade, map, highlighted);
		}
		return count;
	}

	/**
	 * Ore cells in a strip along the diagonal of a cut face, through the corners of the rings on that face. The cells are
	 * the cells of the surface map, and each ore fills more of them toward the middle of its range, where the world
	 * places the most.
	 */
	private int addOreCells(float[] quads, int[] colors, int count, Matrix3f view, int[] axes, float core, float top, float shade, int side) {
		float cell = 2.0F / side;
		int cells = side / 2;
		for (int i = 0; i < cells; i++) {
			for (int j = Math.max(0, i - ORE_STRIP_CELLS); j <= Math.min(cells - 1, i + ORE_STRIP_CELLS); j++) {
				float inner = Math.max(i, j) * cell;
				if (inner <= core || inner + cell >= top) {
					continue;
				}
				float depth = this.ringDepth(inner + cell / 2.0F);
				// A fixed random number per cell, so that the cells hold still while a ring moves.
				float pick = (Mth.murmurHash3Mixer(i * 7919 + j * 104729) >>> 8) / (float) (1 << 24);
				for (Ore ore : ORE_STRIPS[axes[0]]) {
					float shallow = this.oreDepth(ore, ore.max);
					float deep = this.oreDepth(ore, ore.min);
					float share = ORE_SHARE * Math.max(0.0F, 1.0F - Math.abs(2.0F * depth - shallow - deep) / (deep - shallow));
					if (pick < share) {
						count = this.addCutRect(quads, colors, count, view, axes, i * cell, (i + 1) * cell, j * cell, (j + 1) * cell, ARGB.scaleRGB(ore.color, shade));
						break;
					}
					pick -= share;
				}
			}
		}
		return count;
	}

	/** The depth under the surface of a vanilla Y of an ore, as the world places it: see {@code VanillaHeights}. */
	private float oreDepth(Ore ore, int y) {
		if (ore.fromBottom) {
			return this.coreDepth - y;
		}
		int vanillaDepth = CubePlanetMath.TOP_SURFACE_Y - y;
		return vanillaDepth <= 0 ? vanillaDepth : CubePlanetMath.crustDepth(vanillaDepth, this.deepslateDepth, this.coreDepth);
	}

	/**
	 * An ore of the layer view. Its range runs from {@code min} to {@code max}, both above the bottom or both absolute.
	 */
	private record Ore(int color, boolean fromBottom, int min, int max) {}

	/** The share of the cells that an ore fills at the middle of its range. */
	private static final float ORE_SHARE = 0.45F;

	/** Blocks of the crust per cube radius in the cut, see {@link #ringRadius}. */
	private float radiiPerBlock() {
		int span = Math.min(this.radiusBlocks, CubePlanetMath.MAX_CRUST_DEPTH);
		return (this.radiusBlocks <= CubePlanetMath.MAX_CRUST_DEPTH ? 1.0F : CRUST_SHARE) / span;
	}

	/**
	 * The lava sea over the core, on the two faces of the core that a cut face crosses. It keeps away from the edges of
	 * the core as the sea of the world does, and a core too small for the margin has none.
	 */
	private int addLavaSea(float[] quads, int[] colors, int count, Matrix3f view, int[] axes, float core, float shade) {
		if (this.radiusBlocks - this.coreDepth <= CoreCavern.LAVA_SEA_EDGE_MARGIN) {
			return count;
		}
		float height = Math.max(MIN_BAND, CoreCavern.LAVA_SEA_HEIGHT * this.radiiPerBlock());
		float end = core - CoreCavern.LAVA_SEA_EDGE_MARGIN * this.radiiPerBlock();
		if (end <= 0.0F) {
			return count;
		}
		int color = ARGB.scaleRGB(LAVA, shade);
		count = this.addCutRect(quads, colors, count, view, axes, core, core + height, 0.0F, end, color);
		return this.addCutRect(quads, colors, count, view, axes, 0.0F, end, core, core + height, color);
	}

	/**
	 * The top of the cut takes the colors of the biomes of the surface next to it, cell by cell, so that the cut reads as
	 * a slice of the surface the outer faces show.
	 */
	private int addSurfaceStrip(
		float[] quads, int[] colors, int count, Matrix3f view, int[] axes, float strip, float shade, CubeBiomeMap map, @Nullable Holder<Biome> highlighted
	) {
		int side = map.cells;
		float cell = 2.0F / side;
		for (int edge = 1; edge <= 2; edge++) {
			int along = edge == 1 ? 2 : 1;
			int face = faceIndex(axes[edge]);
			Holder<Biome>[] cells = map.surface[face];
			for (float t0 = 0.0F; t0 < 1.0F - strip; t0 += cell) {
				float t1 = Math.min(t0 + cell, 1.0F - strip);
				// The cell of the outer face just on the solid side of the cut, at the middle of this piece of the edge.
				Vector3f p = new Vector3f();
				p.setComponent(axes[0], -cell / 2.0F);
				p.setComponent(axes[edge], 1.0F);
				p.setComponent(axes[along], (t0 + t1) / 2.0F);
				Holder<Biome> biome = cells[surfaceCell(face, side, p)];
				if (biome == null) {
					continue;
				}
				int color = this.cellColor(biome, highlighted, shade);
				count = edge == 1
					? this.addCutRect(quads, colors, count, view, axes, 1.0F - strip, 1.0F, t0, t1, color)
					: this.addCutRect(quads, colors, count, view, axes, t0, t1, 1.0F - strip, 1.0F, color);
			}
		}
		// The corner where the two edges meet.
		Vector3f corner = new Vector3f();
		corner.setComponent(axes[0], -cell / 2.0F);
		corner.setComponent(axes[1], 1.0F);
		corner.setComponent(axes[2], 1.0F);
		int face = faceIndex(axes[1]);
		Holder<Biome> biome = map.surface[face][surfaceCell(face, side, corner)];
		if (biome != null) {
			int color = this.cellColor(biome, highlighted, shade);
			count = this.addCutRect(quads, colors, count, view, axes, 1.0F - strip, 1.0F, 1.0F - strip, 1.0F, color);
		}
		return count;
	}

	/** The color of a surface cell, dimmed when another biome is highlighted. */
	private int cellColor(Holder<Biome> biome, @Nullable Holder<Biome> highlighted, float shade) {
		return ARGB.scaleRGB(this.surfaceColor(biome), highlighted == null || biome == highlighted ? shade : shade * DIMMED);
	}

	/**
	 * The color of a surface cell. A flat cube shows its top block, which is the surface block, or the first band under
	 * a hollow one. Grass takes the grass color of the biome, as in the world.
	 */
	private int surfaceColor(Holder<Biome> biome) {
		FlatLayers flat = this.flat;
		if (flat == null) {
			return BiomeColors.color(biome);
		}
		for (int band = 0; band < 3; band++) {
			Block block = flat.band(band);
			if (block == Blocks.GRASS_BLOCK) {
				return ARGB.opaque(biome.value().getGrassColor(0.0, 0.0));
			}
			if (block != Blocks.AIR) {
				return blockColor(block);
			}
		}
		return BEDROCK;
	}

	/** The map color of a block, or 0 for air, which the cut leaves open. */
	private static int blockColor(Block block) {
		return block == Blocks.AIR ? 0 : ARGB.opaque(block.defaultMapColor().col);
	}

	/** The index in {@link SeamLayout#FACES} of the face on the positive side of a cube axis. */
	private static int faceIndex(int axis) {
		return SeamLayout.indexOf(Direction.fromAxisAndDirection(Direction.Axis.VALUES[axis], Direction.AxisDirection.POSITIVE));
	}

	/** The index of the surface cell of a face that holds a point on the face plane, clamped to the face. */
	private static int surfaceCell(int face, int side, Vector3f p) {
		Vec3i[] axes = CubeBiomeMap.axes(face);
		int s = Mth.clamp(Mth.floor((p.dot(vector(axes[0])) + 1.0F) * side / 2.0F), 0, side - 1);
		int t = Mth.clamp(Mth.floor((p.dot(vector(axes[1])) + 1.0F) * side / 2.0F), 0, side - 1);
		return s * side + t;
	}

	/** A rectangle on a cut face, from u0 to u1 along its first axis and v0 to v1 along its second. */
	private int addCutRect(float[] quads, int[] colors, int count, Matrix3f view, int[] axes, float u0, float u1, float v0, float v1, int color) {
		if (u1 <= u0 || v1 <= v0) {
			return count;
		}
		float[] corners = new float[8];
		float[][] uv = {{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}};
		for (int i = 0; i < 4; i++) {
			Vector3f p = new Vector3f();
			p.setComponent(axes[1], uv[i][0]);
			p.setComponent(axes[2], uv[i][1]);
			this.project(view, p, corners, i);
		}
		addPolygon(quads, count, corners);
		colors[count] = color;
		return count + 1;
	}

	/** The six corners on the screen of the hexagon where the cut faces meet the top of the layer of radius {@code r}. */
	private float[] ring(Matrix3f view, float r) {
		float[][] points = {{0, r, 0}, {0, r, r}, {0, 0, r}, {r, 0, r}, {r, 0, 0}, {r, r, 0}};
		float[] screen = new float[12];
		for (int i = 0; i < 6; i++) {
			this.project(view, new Vector3f(points[i][0], points[i][1], points[i][2]), screen, i);
		}
		return screen;
	}

	private int addRing(float[] quads, int[] colors, int count, Matrix3f view, float r, boolean active) {
		float[] hexagon = this.ring(view, r);
		float width = active ? 1.5F : 1.0F;
		for (int i = 0; i < 6; i++) {
			float x0 = hexagon[2 * i];
			float y0 = hexagon[2 * i + 1];
			float x1 = hexagon[2 * ((i + 1) % 6)];
			float y1 = hexagon[2 * ((i + 1) % 6) + 1];
			float length = Math.max(1.0E-3F, Mth.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0)));
			// Past each end by the width, so that the corners close.
			float dx = (x1 - x0) / length * width;
			float dy = (y1 - y0) / length * width;
			addPolygon(quads, count, new float[] {
				x0 - dx + dy, y0 - dy - dx, x1 + dx + dy, y1 + dy - dx, x1 + dx - dy, y1 + dy + dx, x0 - dx - dy, y0 - dy + dx
			});
			colors[count++] = active ? RING_ACTIVE : RING;
		}
		return count;
	}

	/** The ring that a screen position grabs, the nearer of the two within {@link #RING_GRAB}, or -1. */
	private int ringAt(Matrix3f view, double x, double y) {
		int best = -1;
		float bestDistance = RING_GRAB;
		for (int ring = 0; ring < 2; ring++) {
			float[] hexagon = this.ring(view, this.ringTop(ring));
			for (int i = 0; i < 6; i++) {
				float distance = segmentDistance((float) x, (float) y, hexagon, i, (i + 1) % 6);
				if (distance < bestDistance) {
					bestDistance = distance;
					best = ring;
				}
			}
		}
		return best;
	}

	private static float segmentDistance(float x, float y, float[] points, int a, int b) {
		float ax = points[2 * a];
		float ay = points[2 * a + 1];
		float bx = points[2 * b] - ax;
		float by = points[2 * b + 1] - ay;
		float t = Mth.clamp(((x - ax) * bx + (y - ay) * by) / Math.max(1.0E-6F, bx * bx + by * by), 0.0F, 1.0F);
		float dx = x - (ax + t * bx);
		float dy = y - (ay + t * by);
		return Mth.sqrt(dx * dx + dy * dy);
	}

	/** The radius of the ring through a screen position: the hexagon grows with its radius, so a search finds it. */
	private float ringThrough(Matrix3f view, double x, double y) {
		float lo = 0.0F;
		float hi = 1.0F;
		for (int i = 0; i < 20; i++) {
			float mid = (lo + hi) / 2.0F;
			if (inside(this.ring(view, mid), (float) x, (float) y)) {
				hi = mid;
			} else {
				lo = mid;
			}
		}
		return (lo + hi) / 2.0F;
	}

	private static boolean inside(float[] polygon, float x, float y) {
		boolean in = false;
		int n = polygon.length / 2;
		for (int i = 0, j = n - 1; i < n; j = i++) {
			float xi = polygon[2 * i];
			float yi = polygon[2 * i + 1];
			float xj = polygon[2 * j];
			float yj = polygon[2 * j + 1];
			if (yi > y != yj > y && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
				in = !in;
			}
		}
		return in;
	}

	/** Puts the screen position of a point of the cube, with a radius of 1, at {@code out[2 * i]}. */
	private void project(Matrix3f view, Vector3f point, float[] out, int i) {
		Vector3f p = view.transform(point);
		float k = this.scale() / (EYE_DISTANCE - p.z);
		out[2 * i] = this.getX() + this.width / 2.0F + p.x * k;
		out[2 * i + 1] = this.getY() + this.height / 2.0F - p.y * k;
	}

	/** Adds a quad with four free corners, wound the way the GUI draws its rectangles. */
	private static void addPolygon(float[] quads, int index, float[] corners) {
		float area = 0.0F;
		for (int i = 0; i < 4; i++) {
			int n = (i + 1) % 4;
			area += corners[2 * i] * corners[2 * n + 1] - corners[2 * n] * corners[2 * i + 1];
		}
		for (int i = 0; i < 4; i++) {
			int c = area < 0.0F ? i : 3 - i;
			quads[index * 8 + 2 * i] = corners[2 * c];
			quads[index * 8 + 2 * i + 1] = corners[2 * c + 1];
		}
	}

	private void extractPins(GuiGraphicsExtractor graphics, Matrix3f view) {
		float scale = this.scale();
		float cx = this.getX() + this.width / 2.0F;
		float cy = this.getY() + this.height / 2.0F;
		for (Vector3f pin : this.pins) {
			// The face of a place is the one that its largest coordinate points to. A pin on a face that turns away is dim.
			float ax = Math.abs(pin.x);
			float ay = Math.abs(pin.y);
			float az = Math.abs(pin.z);
			Vector3f normal = ax >= ay && ax >= az ? new Vector3f(Math.signum(pin.x), 0.0F, 0.0F)
				: ay >= az ? new Vector3f(0.0F, Math.signum(pin.y), 0.0F) : new Vector3f(0.0F, 0.0F, Math.signum(pin.z));
			boolean visible = view.transform(normal).z * EYE_DISTANCE > 1.0F;
			Vector3f p = view.transform(new Vector3f(pin));
			float k = scale / (EYE_DISTANCE - p.z);
			int x = Math.round(cx + p.x * k);
			int y = Math.round(cy - p.y * k);
			graphics.fill(x - 3, y - 3, x + 3, y + 3, visible ? 0xFF000000 : 0x60000000);
			graphics.fill(x - 2, y - 2, x + 2, y + 2, visible ? PIN_COLOR : PIN_COLOR_DIMMED);
		}
	}

	/**
	 * The labels of the six directions, each floating over the middle of its face so that it covers no biome. A label is
	 * dim while its face turns away from the viewer. A click on a label selects its face, and the marks under it show the
	 * biomes that the face is limited to.
	 */
	private void extractDirectionMarkers(GuiGraphicsExtractor graphics, Matrix3f view, int mouseX, int mouseY) {
		float scale = this.scale();
		float cx = this.getX() + this.width / 2.0F;
		float cy = this.getY() + this.height / 2.0F;
		Font font = Minecraft.getInstance().font;
		int hovered = this.labelAt(mouseX, mouseY);
		for (int i = 0; i < DIRECTION_LABELS.length; i++) {
			Vector3f axis = DIRECTION_AXES[i];
			boolean facing = view.transform(new Vector3f(axis)).z * EYE_DISTANCE > 1.0F;
			int color = LABEL_FACES[i] == this.selectedFace ? SELECTED_LABEL : facing || i == hovered ? 0xFFFFFFFF : DIMMED_LABEL;
			Vector3f p = view.transform(new Vector3f(axis).mul(LABEL_HEIGHT));
			float k = scale / (EYE_DISTANCE - p.z);
			int half = font.width(DIRECTION_LABELS[i]) / 2;
			int x = Mth.clamp(Math.round(cx + p.x * k), this.getX() + half + 2, this.getX() + this.width - half - 2);
			int y = Mth.clamp(Math.round(cy - p.y * k) - 4, this.getY() + 2, this.getY() + this.height - 14);
			if (i == hovered) {
				graphics.fill(x - half, y + 9, x + half, y + 10, color);
			}
			graphics.centeredText(font, DIRECTION_LABELS[i], x, y, color);
			this.labelBoxes[i] = new int[] {x - half - 2, y - 2, x + half + 2, y + 13};
			int[] marks = this.faceMarks.apply(LABEL_FACES[i]);
			int left = x - (marks.length * 4 - 1) / 2;
			for (int m = 0; m < marks.length; m++) {
				graphics.fill(left + 4 * m, y + 10, left + 4 * m + 3, y + 13, facing ? marks[m] : ARGB.color(0x90, marks[m]));
			}
		}
		if (hovered >= 0) {
			graphics.requestCursor(CursorTypes.POINTING_HAND);
		}
	}

	/** The label under a screen position, as an index in {@link #LABEL_FACES}, or -1. The labels in front win. */
	private int labelAt(double x, double y) {
		if (!this.showDirections || this.cutBlend > 0.0F) {
			Arrays.fill(this.labelBoxes, null);
			return -1;
		}
		for (int i = LABEL_FACES.length - 1; i >= 0; i--) {
			int[] box = this.labelBoxes[i];
			if (box != null && x >= box[0] && x < box[2] && y >= box[1] && y < box[3]) {
				return i;
			}
		}
		return -1;
	}

	/** Moves the cube by one frame: a thrown spin, or its own turn after a pause, from the orientation it is in. */
	private void advance(long now, long dt) {
		this.cutBlend = Mth.clamp(this.cutBlend + (this.cutaway ? dt : -dt) / CUT_TURN_MS, 0.0F, 1.0F);
		if (this.cutaway && this.cutBlend >= MINE_FROM_TURN && this.mined < 1.0F) {
			int before = (int) (this.mined * CRACK_STAGES);
			this.mined = Math.min(1.0F, this.mined + dt / MINE_MS);
			int after = (int) (this.mined * CRACK_STAGES);
			if (this.mined >= 1.0F) {
				playSound(SoundEvents.STONE_BREAK, 0.8F);
			} else if (after != before && after % 2 == 0) {
				playSound(SoundEvents.STONE_HIT, 0.5F);
			}
		}
		if (this.cutaway || this.cutBlend > 0.0F) {
			// The cube holds still in the layer view and on its way there and back, and turns again after the pause.
			this.spin.zero();
			this.lastActive = now;
			return;
		}
		if (this.dragging) {
			this.lastActive = now;
			return;
		}
		if (this.selectedFace != null) {
			// The selected face turns to the viewer by the shortest way, and the cube holds still there.
			this.spin.zero();
			this.lastActive = now;
			Vector3f facing = this.orientation.transform(vector(this.selectedFace.getUnitVec3i()));
			Quaternionf step = new Quaternionf().slerp(new Quaternionf().rotationTo(facing, FOCUS), 1.0F - (float) Math.exp(-dt / FOCUS_MS));
			this.orientation.set(step.mul(new Quaternionf(this.orientation)));
			return;
		}
		float speed = this.spin.length();
		if (speed > MIN_SPIN) {
			this.turn(new Vector3f(this.spin).normalize(), speed * dt);
			this.spin.mul((float) Math.exp(-dt / SPIN_DECAY_MS));
			this.lastActive = now;
			return;
		}
		this.spin.zero();
		if (now - this.lastActive > PAUSE_AFTER_DRAG_MS) {
			this.turn(TURN_AXIS, dt * TURN_PER_MS);
		}
	}

	/** Turns the cube in the view by an angle about an axis. */
	private void turn(Vector3f axis, float angle) {
		if (angle > 0.0F) {
			this.orientation.set(new Quaternionf().rotationAxis(angle, axis).mul(new Quaternionf(this.orientation)));
		}
	}

	private boolean highlightsSurface(CubeBiomeMap map) {
		if (this.highlighted == null) {
			return false;
		}
		if (this.highlightOnSurface == null) {
			boolean found = false;
			for (Holder<Biome>[] face : map.surface) {
				for (Holder<Biome> biome : face) {
					found |= biome == this.highlighted;
				}
			}
			this.highlightOnSurface = found;
		}
		return this.highlightOnSurface;
	}

	/** The screen scale of a cube radius at the center, so that the whole cube fits in the widget from any side. */
	private float scale() {
		return Math.min(this.width, this.height) / 2.0F * Mth.sqrt(EYE_DISTANCE * EYE_DISTANCE - 3.0F) / CUBE_CORNER;
	}

	/**
	 * The screen positions of the cell corners of a face, as x and y for corner (s, t) at {@code 2 * (s * (side + 1) + t)}.
	 * The cube has a radius of 1, and corner (0, 0) is at {@code n - a - b}.
	 */
	private float[] projectGrid(Matrix3f view, int face, int side) {
		Vec3i[] axes = CubeBiomeMap.axes(face);
		Vector3f a = view.transform(vector(axes[0]));
		Vector3f b = view.transform(vector(axes[1]));
		Vector3f origin = view.transform(vector(SeamLayout.FACES[face].getUnitVec3i())).sub(a).sub(b);
		float step = 2.0F / side;
		float scale = this.scale();
		float cx = this.getX() + this.width / 2.0F;
		float cy = this.getY() + this.height / 2.0F;
		float[] grid = new float[2 * (side + 1) * (side + 1)];
		Vector3f p = new Vector3f();
		for (int s = 0; s <= side; s++) {
			for (int t = 0; t <= side; t++) {
				origin.fma(s * step, a, p).fma(t * step, b);
				float k = scale / (EYE_DISTANCE - p.z);
				int i = 2 * (s * (side + 1) + t);
				// Screen y grows down.
				grid[i] = cx + p.x * k;
				grid[i + 1] = cy - p.y * k;
			}
		}
		return grid;
	}

	/**
	 * Moves each edge of a quad out by a distance. Runs of adjacent rows end at different cells, and the rasterizer leaves
	 * single-pixel specks along such joins. A small overlap of the runs covers them.
	 */
	private static void grow(float[] quads, int index, float distance) {
		int o = index * 8;
		float cx = (quads[o] + quads[o + 2] + quads[o + 4] + quads[o + 6]) / 4.0F;
		float cy = (quads[o + 1] + quads[o + 3] + quads[o + 5] + quads[o + 7]) / 4.0F;
		float[] moved = new float[8];
		for (int i = 0; i < 4; i++) {
			for (int edge : new int[] {(i + 3) % 4, i}) {
				int a = o + 2 * edge;
				int b = o + 2 * ((edge + 1) % 4);
				float nx = quads[b + 1] - quads[a + 1];
				float ny = quads[a] - quads[b];
				float length = Mth.sqrt(nx * nx + ny * ny);
				if (length > 0.0F) {
					// Point the normal away from the center of the quad, whatever its winding.
					float sign = nx * (quads[a] - cx) + ny * (quads[a + 1] - cy) < 0.0F ? -1.0F : 1.0F;
					moved[2 * i] += sign * nx / length * distance;
					moved[2 * i + 1] += sign * ny / length * distance;
				}
			}
		}
		for (int i = 0; i < 8; i++) {
			quads[o + i] += moved[i];
		}
	}

	/** Adds the run of cells from t0 to t1 in row s as a quad, wound the way the GUI draws its rectangles. */
	private static void addQuad(float[] quads, int index, float[] grid, int side, int s, int t0, int t1) {
		int[] corners = {s * (side + 1) + t0, (s + 1) * (side + 1) + t0, (s + 1) * (side + 1) + t1, s * (side + 1) + t1};
		float area = 0.0F;
		for (int i = 0; i < 4; i++) {
			int c = 2 * corners[i];
			int n = 2 * corners[(i + 1) % 4];
			area += grid[c] * grid[n + 1] - grid[n] * grid[c + 1];
		}
		// The GUI culls quads of the other winding.
		for (int i = 0; i < 4; i++) {
			int c = 2 * corners[area < 0.0F ? i : 3 - i];
			quads[index * 8 + 2 * i] = grid[c];
			quads[index * 8 + 2 * i + 1] = grid[c + 1];
		}
	}

	/** The cell of a face under a screen position: where the ray from the eye through it meets the face plane. */
	private @Nullable Holder<Biome> cellAt(Matrix3f view, Vector3f normal, int face, Holder<Biome>[] cells, int side, double x, double y, boolean cut) {
		float scale = this.scale();
		Vector3f ray = new Vector3f(
			(float) (x - (this.getX() + this.width / 2.0)) / scale, (float) -(y - (this.getY() + this.height / 2.0)) / scale, -1.0F
		);
		float along = ray.dot(normal);
		if (along >= 0.0F) {
			return null;
		}
		float distance = (1.0F - EYE_DISTANCE * normal.z) / along;
		Vector3f hit = ray.mul(distance).add(0.0F, 0.0F, EYE_DISTANCE);
		Vector3f onCube = new Matrix3f(view).transpose().transform(hit);
		Vec3i[] axes = CubeBiomeMap.axes(face);
		int s = Mth.floor((onCube.dot(vector(axes[0])) + 1.0F) * side / 2.0F);
		int t = Mth.floor((onCube.dot(vector(axes[1])) + 1.0F) * side / 2.0F);
		return s >= 0 && s < side && t >= 0 && t < side && !(cut && inCut(face, side, s, t)) ? cells[s * side + t] : null;
	}

	private static Vector3f vector(Vec3i v) {
		return new Vector3f(v.getX(), v.getY(), v.getZ());
	}

	/** Whether the ray from the eye through a screen position meets the cube, which has its faces at 1 from the center. */
	private boolean overCube(double x, double y) {
		float scale = this.scale();
		Matrix3f toCube = new Matrix3f().set(this.orientation).transpose();
		Vector3f origin = toCube.transform(new Vector3f(0.0F, 0.0F, EYE_DISTANCE));
		Vector3f ray = toCube.transform(new Vector3f(
			(float) (x - (this.getX() + this.width / 2.0)) / scale, (float) -(y - (this.getY() + this.height / 2.0)) / scale, -1.0F
		));
		float near = Float.NEGATIVE_INFINITY;
		float far = Float.POSITIVE_INFINITY;
		for (int axis = 0; axis < 3; axis++) {
			float o = origin.get(axis);
			float d = ray.get(axis);
			if (d == 0.0F) {
				if (Math.abs(o) > 1.0F) {
					return false;
				}
				continue;
			}
			float t0 = (-1.0F - o) / d;
			float t1 = (1.0F - o) / d;
			near = Math.max(near, Math.min(t0, t1));
			far = Math.min(far, Math.max(t0, t1));
		}
		return near <= far && far > 0.0F;
	}

	/** A right click on a ring of the layer view puts that layer back at its default depth. */
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() != InputConstants.MOUSE_BUTTON_RIGHT || !this.cutaway || this.mined < 1.0F || this.layerListener == null
			|| !this.isMouseOver(event.x(), event.y())) {
			return super.mouseClicked(event, doubleClick);
		}
		int ring = this.ringAt(CUT_VIEW, event.x(), event.y());
		if (ring < 0) {
			return false;
		}
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.6F, 0.2F));
		int deepslate = ring == 0 ? this.defaultDeepslateDepth : this.deepslateDepth;
		int core = ring == 1 ? this.defaultCoreDepth : this.coreDepth;
		this.layerListener.layersChanged(deepslate, core);
		return true;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubleClick) {
		this.pressX = event.x();
		this.pressY = event.y();
		int label = this.cutaway ? -1 : this.labelAt(event.x(), event.y());
		this.labelPressed = label >= 0;
		if (this.labelPressed) {
			Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.6F, 0.2F));
			if (this.faceListener != null) {
				this.faceListener.faceClicked(LABEL_FACES[label] == this.selectedFace ? null : LABEL_FACES[label]);
			}
			return;
		}
		if (this.cutaway) {
			this.draggedRing = this.mined >= 1.0F ? this.ringAt(CUT_VIEW, event.x(), event.y()) : -1;
			return;
		}
		this.rolling = !this.overCube(event.x(), event.y());
		this.spin.zero();
		this.dragging = true;
		this.lastDragMove = Util.getMillis();
	}

	/**
	 * A drag turns the cube about the axis across the movement. A drag that started off the cube turns it about the look
	 * instead, by the angle that the mouse goes around the center. The cube keeps the turn of the last movement as its
	 * speed. The mode stays for the whole drag, so that no distance of the mouse ends the turn.
	 */
	@Override
	protected void onDrag(MouseButtonEvent event, double dx, double dy) {
		if (this.labelPressed) {
			return;
		}
		if (this.cutaway) {
			this.dragRing(event.x(), event.y());
			return;
		}
		long now = Util.getMillis();
		Vector3f turn;
		if (this.rolling) {
			float radius = Math.min(this.width, this.height) / 2.0F;
			float x1 = (float) (event.x() - (this.getX() + this.width / 2.0)) / radius;
			float y1 = -(float) (event.y() - (this.getY() + this.height / 2.0)) / radius;
			float x0 = x1 - (float) dx / radius;
			float y0 = y1 + (float) dy / radius;
			turn = new Vector3f(0.0F, 0.0F, (float) Math.atan2(x0 * y1 - y0 * x1, x0 * x1 + y0 * y1));
		} else {
			turn = new Vector3f((float) dy * DRAG_SPEED, (float) dx * DRAG_SPEED, 0.0F);
		}
		float angle = turn.length();
		if (angle > 0.0F) {
			this.turn(turn.div(angle), angle);
			float ms = Math.max(1L, now - this.lastDragMove);
			this.spin.lerp(new Vector3f(turn).mul(angle / ms), 1.0F - (float) Math.exp(-ms / SPEED_WINDOW_MS));
			if (this.spin.length() > MAX_SPIN) {
				this.spin.normalize(MAX_SPIN);
			}
		}
		this.lastDragMove = now;
		this.lastActive = now;
	}

	@Override
	public void onRelease(MouseButtonEvent event) {
		if (this.labelPressed) {
			this.labelPressed = false;
			return;
		}
		if (this.cutaway) {
			if (this.draggedRing >= 0 && this.layerListener != null) {
				this.draggedRing = -1;
				this.layerListener.layersChanged(this.deepslateDepth, this.coreDepth);
			}
			this.draggedRing = -1;
			return;
		}
		long now = Util.getMillis();
		this.dragging = false;
		this.lastActive = now;
		// A click beside the cube, with no drag, lets go of the selected face.
		if (this.rolling && this.selectedFace != null && this.faceListener != null
			&& Math.abs(event.x() - this.pressX) < CLICK_SLOP && Math.abs(event.y() - this.pressY) < CLICK_SLOP) {
			this.faceListener.faceClicked(null);
		}
		float speed = this.spin.length();
		if (now - this.lastDragMove > THROW_WINDOW_MS || speed <= THROW_DEADZONE) {
			this.spin.zero();
		} else {
			this.spin.mul((speed - THROW_DEADZONE) / speed);
		}
	}

	/**
	 * Moves the dragged ring to the mouse. The deepslate stays over the core, and the core keeps a radius of at least 1
	 * and lies no deeper than the deepest crust.
	 */
	private void dragRing(double x, double y) {
		if (this.draggedRing < 0) {
			return;
		}
		int depth = Math.round(this.ringDepth(this.ringThrough(CUT_VIEW, x, y)));
		if (!Minecraft.getInstance().hasShiftDown()) {
			// Small cubes take finer steps, so that a step stays a small share of the radius.
			int span = Math.min(this.radiusBlocks, CubePlanetMath.MAX_CRUST_DEPTH);
			int step = Math.max(1, Math.min(RING_SNAP, Integer.highestOneBit(Math.max(1, span / 32))));
			depth = Math.round((float) depth / step) * step;
		}
		int deepest = Math.min(this.radiusBlocks - 1, CubePlanetMath.MAX_CRUST_DEPTH);
		if (this.draggedRing == 0) {
			this.deepslateDepth = Mth.clamp(depth, 1, this.coreDepth - 1);
		} else {
			this.coreDepth = Mth.clamp(depth, this.deepslateDepth + 1, deepest);
		}
	}

	@Override
	public void playDownSound(SoundManager soundManager) {
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}

	/** Textured quads with free corners, over the whole texture each. */
	private record CrackRenderState(
		Matrix3x2fc pose, float[] quads, float[] uvs, TextureSetup textureSetup, @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds
	) implements GuiElementRenderState {
		@Override
		public void buildVertices(VertexConsumer vertexConsumer) {
			for (int q = 0; q < this.quads.length / 8; q++) {
				float area = 0.0F;
				for (int i = 0; i < 4; i++) {
					int n = (i + 1) % 4;
					area += this.quads[q * 8 + 2 * i] * this.quads[q * 8 + 2 * n + 1] - this.quads[q * 8 + 2 * n] * this.quads[q * 8 + 2 * i + 1];
				}
				// The GUI culls quads of the other winding.
				for (int k = 0; k < 4; k++) {
					int i = area < 0.0F ? k : 3 - k;
					vertexConsumer.addVertexWith2DPose(this.pose, this.quads[q * 8 + 2 * i], this.quads[q * 8 + 2 * i + 1])
						.setUv(this.uvs[q * 8 + 2 * i], this.uvs[q * 8 + 2 * i + 1]).setColor(0xFFFFFFFF);
				}
			}
		}

		@Override
		public RenderPipeline pipeline() {
			return RenderPipelines.GUI_TEXTURED;
		}
	}

	/** Flat colored quads with free corners. The rectangles of the GUI take an affine pose, which has no perspective. */
	private record QuadsRenderState(
		Matrix3x2fc pose, float[] quads, int[] colors, int count, @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds
	) implements GuiElementRenderState {
		@Override
		public void buildVertices(VertexConsumer vertexConsumer) {
			for (int q = 0; q < this.count; q++) {
				for (int i = 0; i < 4; i++) {
					vertexConsumer.addVertexWith2DPose(this.pose, this.quads[q * 8 + 2 * i], this.quads[q * 8 + 2 * i + 1]).setColor(this.colors[q]);
				}
			}
		}

		@Override
		public RenderPipeline pipeline() {
			return RenderPipelines.GUI;
		}

		@Override
		public TextureSetup textureSetup() {
			return TextureSetup.noTexture();
		}
	}
}
