package dev.cubism.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Picks the block of one band of a flat cube, from every block of the game and of mods, as vanilla Superflat allows. Air
 * leaves a band hollow. The other kinds of air would only do the same.
 */
final class BlockPickerScreen extends Screen {
	private static final Identifier SLOT_SPRITE = Identifier.withDefaultNamespace("container/slot");
	private static final List<Block> BLOCKS = BuiltInRegistries.BLOCK.stream()
		.filter(block -> block == Blocks.AIR || !block.defaultBlockState().isAir())
		.toList();
	private final Screen parent;
	private final Block current;
	private final Consumer<Block> onPick;
	private String filter = "";
	private BlockList list;
	private Button doneButton;

	BlockPickerScreen(Screen parent, Component title, Block current, Consumer<Block> onPick) {
		super(title);
		this.parent = parent;
		this.current = current;
		this.onPick = onPick;
	}

	@Override
	protected void init() {
		EditBox search = this.addRenderableWidget(new EditBox(this.font, 50, 24, this.width - 100, 20, Component.translatable("gui.recipebook.search_hint")));
		search.setHint(Component.translatable("gui.recipebook.search_hint"));
		search.setValue(this.filter);
		search.setResponder(text -> {
			this.filter = text;
			this.list.fill();
		});
		this.list = this.addRenderableWidget(new BlockList());
		int left = this.width / 2 - 155;
		this.doneButton = this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.pick())
			.bounds(left, this.height - 28, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
			.bounds(left + 160, this.height - 28, 150, 20).build());
		this.list.fill();
		this.setInitialFocus(search);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFFFF);
	}

	private void pick() {
		BlockList.Row row = this.list.getSelected();
		if (row != null) {
			this.onPick.accept(row.block);
			this.onClose();
		}
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	/** A list row with an item in a slot and a name beside it, as the vanilla Superflat screens draw them. */
	static void drawRow(GuiGraphicsExtractor graphics, Font font, int x, int y, ItemStack icon, Component name) {
		graphics.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_SPRITE, x + 1, y + 1, 18, 18);
		graphics.fakeItem(icon, x + 2, y + 2);
		graphics.text(font, name, x + 23, y + 6, 0xFFFFFFFF);
	}

	/** The name of a block, with air shown as hollow. */
	static Component name(Block block) {
		return block == Blocks.AIR ? Component.translatable("cubism.customize.flat.hollow") : block.getName();
	}

	/** The item that stands for a block: a barrier for air, the bucket of a fluid, or nothing for a block without an item. */
	static ItemStack icon(Block block) {
		if (block == Blocks.AIR) {
			return new ItemStack(Items.BARRIER);
		}
		if (block.asItem() != Items.AIR) {
			return new ItemStack(block.asItem());
		}
		return new ItemStack(block.defaultBlockState().getFluidState().getType().getBucket());
	}

	private final class BlockList extends ObjectSelectionList<BlockList.Row> {
		BlockList() {
			super(BlockPickerScreen.this.minecraft, BlockPickerScreen.this.width, BlockPickerScreen.this.height - 84, 50, 24);
		}

		void fill() {
			this.clearEntries();
			String filter = BlockPickerScreen.this.filter.strip().toLowerCase(Locale.ROOT);
			Row selected = null;
			for (Block block : BLOCKS) {
				if (!filter.isEmpty() && !name(block).getString().toLowerCase(Locale.ROOT).contains(filter)
					&& !BuiltInRegistries.BLOCK.getKey(block).toString().contains(filter)) {
					continue;
				}
				Row row = new Row(block);
				this.addEntry(row);
				if (block == BlockPickerScreen.this.current) {
					selected = row;
				}
			}
			this.setSelected(selected);
			if (selected != null) {
				this.scrollToEntry(selected);
			}
		}

		@Override
		public void setSelected(@Nullable Row selected) {
			super.setSelected(selected);
			BlockPickerScreen.this.doneButton.active = selected != null;
		}

		final class Row extends ObjectSelectionList.Entry<Row> {
			private final Block block;

			Row(Block block) {
				this.block = block;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float a) {
				drawRow(graphics, BlockPickerScreen.this.font, this.getContentX(), this.getContentY(), icon(this.block), name(this.block));
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				BlockList.this.setSelected(this);
				if (doubleClick) {
					BlockPickerScreen.this.pick();
				}
				return true;
			}

			@Override
			public Component getNarration() {
				return name(this.block);
			}
		}
	}
}
