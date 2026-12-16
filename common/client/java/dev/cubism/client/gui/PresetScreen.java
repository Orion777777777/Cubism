package dev.cubism.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/**
 * The presets of the Customize screen, as a list like the Superflat presets. As there, the box at the top holds the
 * code of the current filters and climate, or of the selected preset, and Use Preset uses the code in the box, so a
 * pasted code works too. The player can save the code in the box under a name, and delete a saved preset.
 */
final class PresetScreen extends Screen {
	private static final Component SHARE_TEXT = Component.translatable("createWorld.customize.presets.share");
	private static final Component LIST_TEXT = Component.translatable("createWorld.customize.presets.list");
	private static final int LABEL_COLOR = 0xFFA0A0A0;
	private final Screen parent;
	private final List<CustomizeCubismScreen.Preset> builtIn;
	private final List<CustomizeCubismScreen.Preset> saved = PresetStore.load();
	private final Consumer<CustomizeCubismScreen.Preset> onUse;
	private String code;
	private String name = "";
	private EditBox codeBox;
	private EditBox nameBox;
	private PresetList list;
	private Button useButton;
	private Button saveButton;
	private Button deleteButton;

	PresetScreen(Screen parent, List<CustomizeCubismScreen.Preset> builtIn, CustomizeCubismScreen.Preset current, Consumer<CustomizeCubismScreen.Preset> onUse) {
		super(Component.translatable("cubism.customize.presets.title"));
		this.parent = parent;
		this.builtIn = builtIn;
		this.onUse = onUse;
		this.code = PresetStore.code(current);
	}

	/** The layout of the Superflat presets screen, with a row for the name box, Save and Delete above the buttons. */
	@Override
	protected void init() {
		this.codeBox = this.addRenderableWidget(new EditBox(this.font, 50, 40, this.width - 100, 20, SHARE_TEXT));
		this.codeBox.setMaxLength(32768);
		this.codeBox.setValue(this.code);
		this.codeBox.moveCursorToStart(false);
		this.codeBox.setResponder(text -> {
			this.code = text;
			this.updateButtons();
		});
		this.list = this.addRenderableWidget(new PresetList());
		int left = this.width / 2 - 155;
		this.nameBox = this.addRenderableWidget(new EditBox(this.font, left, this.height - 52, 150, 20, Component.translatable("cubism.customize.presets.name")));
		this.nameBox.setHint(Component.translatable("cubism.customize.presets.name"));
		this.nameBox.setValue(this.name);
		this.nameBox.setResponder(text -> {
			this.name = text;
			this.updateButtons();
		});
		this.saveButton = this.addRenderableWidget(Button.builder(Component.translatable("cubism.customize.presets.save"), button -> this.save())
			.bounds(left + 160, this.height - 52, 70, 20).build());
		this.deleteButton = this.addRenderableWidget(Button.builder(Component.translatable("cubism.customize.presets.delete"), button -> this.delete())
			.bounds(left + 240, this.height - 52, 70, 20).build());
		this.useButton = this.addRenderableWidget(Button.builder(Component.translatable("cubism.customize.presets.use"), button -> this.use())
			.bounds(left, this.height - 28, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
			.bounds(left + 160, this.height - 28, 150, 20).build());
		this.list.fill(null);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFFFF);
		graphics.text(this.font, SHARE_TEXT, 51, 30, LABEL_COLOR);
		graphics.text(this.font, LIST_TEXT, 51, 68, LABEL_COLOR);
	}

	private void updateButtons() {
		boolean valid = PresetStore.parse(this.code) != null;
		this.useButton.active = valid;
		this.saveButton.active = valid && !this.nameBox.getValue().isBlank();
		PresetList.Row row = this.list.getSelected();
		this.deleteButton.active = row != null && row.saved;
	}

	private void use() {
		CustomizeCubismScreen.Preset preset = PresetStore.parse(this.code);
		if (preset != null) {
			this.onUse.accept(preset);
			this.onClose();
		}
	}

	/** Saves the code in the box under the name, in place of a saved preset with the same name. */
	private void save() {
		CustomizeCubismScreen.Preset preset = PresetStore.parse(this.code);
		String name = this.nameBox.getValue().strip();
		if (preset == null || name.isEmpty()) {
			return;
		}
		CustomizeCubismScreen.Preset named = preset.named(name);
		int index = this.indexOf(name);
		if (index >= 0) {
			this.saved.set(index, named);
		} else {
			this.saved.add(named);
		}
		PresetStore.save(this.saved);
		this.nameBox.setValue("");
		this.list.fill(named);
	}

	private void delete() {
		PresetList.Row row = this.list.getSelected();
		if (row != null && row.saved) {
			this.saved.remove(row.preset);
			PresetStore.save(this.saved);
			this.list.fill(null);
		}
	}

	private int indexOf(String name) {
		for (int i = 0; i < this.saved.size(); i++) {
			if (this.saved.get(i).name().getString().equals(name)) {
				return i;
			}
		}
		return -1;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	private final class PresetList extends ObjectSelectionList<PresetList.Row> {
		PresetList() {
			super(PresetScreen.this.minecraft, PresetScreen.this.width, PresetScreen.this.height - 140, 80, 24);
		}

		/** Lists the presets again, with {@code selected} selected. */
		void fill(CustomizeCubismScreen.@Nullable Preset selected) {
			this.clearEntries();
			PresetScreen.this.builtIn.forEach(preset -> this.addEntry(new Row(preset, false)));
			for (CustomizeCubismScreen.Preset preset : PresetScreen.this.saved) {
				Row row = new Row(preset, true);
				this.addEntry(row);
				if (preset == selected) {
					super.setSelected(row);
					this.scrollToEntry(row);
				}
			}
			if (selected == null) {
				super.setSelected(null);
			}
			PresetScreen.this.updateButtons();
		}

		@Override
		public void setSelected(@Nullable Row selected) {
			super.setSelected(selected);
			if (selected != null) {
				PresetScreen.this.codeBox.setValue(PresetStore.code(selected.preset));
				PresetScreen.this.codeBox.moveCursorToStart(false);
			}
			PresetScreen.this.updateButtons();
		}

		final class Row extends ObjectSelectionList.Entry<Row> {
			private final CustomizeCubismScreen.Preset preset;
			private final boolean saved;

			Row(CustomizeCubismScreen.Preset preset, boolean saved) {
				this.preset = preset;
				this.saved = saved;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float a) {
				BlockPickerScreen.drawRow(graphics, PresetScreen.this.font, this.getContentX(), this.getContentY(), new ItemStack(this.preset.icon()), this.preset.name());
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				PresetList.this.setSelected(this);
				if (doubleClick) {
					PresetScreen.this.use();
				}
				return true;
			}

			@Override
			public Component getNarration() {
				return this.preset.name();
			}
		}
	}
}
