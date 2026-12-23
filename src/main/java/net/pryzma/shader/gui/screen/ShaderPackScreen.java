package net.pryzma.shader.gui.screen;

import net.pryzma.shader.gl.PrGl;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.api.v0.ShaderApi;
import net.pryzma.shader.gui.GuiUtil;
import net.pryzma.shader.gui.NavigationController;
import net.pryzma.shader.gui.element.ShaderPackOptionList;
import net.pryzma.shader.gui.element.ShaderPackSelectionList;
import net.pryzma.shader.gui.element.screen.ShaderButton;
import net.pryzma.shader.gui.element.widget.AbstractElementWidget;
import net.pryzma.shader.gui.element.widget.CommentedElementWidget;
import net.pryzma.shader.mixin.GameRendererAccessor;
import net.pryzma.shader.platform.ShaderPlatformHelpers;
import net.pryzma.shader.shaderpack.ShaderPack;
import net.pryzma.shader.uniforms.FrameUpdateNotifier;
import net.pryzma.shader.uniforms.transforms.SmoothedFloat;
import net.minecraft.ChatFormatting;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public class ShaderPackScreen extends Screen implements HudHideable {
	/**
	 * Queue rendering to happen on top of all elements. Useful for tooltips or dialogs.
	 */
	public static final Set<Runnable> TOP_LAYER_RENDER_QUEUE = new HashSet<>();

	private static final Component SELECT_TITLE = Component.translatable("pack.pryzma.select.title").withStyle(style -> style.withColor(0xFFD8E6F2).withItalic(true));
	private static final Component CONFIGURE_TITLE = Component.translatable("pack.pryzma.configure.title").withStyle(style -> style.withColor(0xFFD8E6F2).withItalic(true));
	private static final int COMMENT_PANEL_WIDTH = 314;
	private static final int STRIP_VEIL_COLOR = 0x520B1017;
	private static final int COLOR_ICE_PRIMARY = 0xFFE2F5FF;
	private static final int COLOR_SKY_BLUE = 0xFF7CCEF0;
	private static final int COLOR_MUTED_BLUE = 0xFF9ABBD1;
	private static final int COLOR_GPU_DEVICE = 0xFFD4EEFC;
	private static final int COLOR_SEP = 0xFF8AA2B5;
	private static String cachedGpuInfo = null;
	private static String cachedGpuApi = null;
	private static String cachedGpuDevice = null;

	public static String getGpuInfo() {
		ensureGpuInfoCached();
		return cachedGpuInfo;
	}

	private static void ensureGpuInfoCached() {
		if (cachedGpuInfo != null) {
			return;
		}
		try {
			if (net.pryzma.shader.vulkan.PrVk.isVulkanActive()) {
				var info = com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo();
				String name = info.name() != null ? info.name().trim() : "Unknown GPU";
				String driver = info.driverInfo() != null ? info.driverInfo().trim() : "";
				cachedGpuInfo = driver.isEmpty() ? ("Vulkan: " + name) : ("Vulkan: " + name + ", " + driver);
				String verToken = extractLeadingVersion(driver);
				cachedGpuApi = verToken.isEmpty() ? "Vulkan" : ("Vulkan " + verToken);
				cachedGpuDevice = name;
			} else {
				String ver = PrGl._getString(GL11.GL_VERSION);
				String vendor = PrGl._getString(GL11.GL_VENDOR);
				String renderer = PrGl._getString(GL11.GL_RENDERER);
				cachedGpuInfo = "OpenGL: " + (ver != null ? ver : "Unknown") + ", " +
					(vendor != null ? vendor : "Unknown") + ", " +
					(renderer != null ? renderer : "Unknown");
				String verToken = extractLeadingVersion(ver);
				cachedGpuApi = verToken.isEmpty() ? "OpenGL" : ("OpenGL " + verToken);
				cachedGpuDevice = renderer != null ? renderer.split("/")[0].trim() : "Unknown GPU";
			}
		} catch (Throwable t) {
			cachedGpuInfo = "GPU: Unknown";
			cachedGpuApi = "GPU";
			cachedGpuDevice = "Unknown";
		}
	}

	private static String extractLeadingVersion(@Nullable String raw) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String first = raw.trim().split("\\s+")[0];
		return first.matches("\\d+\\.\\d+(\\.\\d+)?") ? first : "";
	}
	private final Screen parent;
	private final MutableComponent modVersionLine;
	private final @Nullable MutableComponent shaderEngineLine;
	private final FrameUpdateNotifier notifier = new FrameUpdateNotifier();
	private ShaderPackSelectionList shaderPackList;
	private @Nullable ShaderPackOptionList shaderOptionList = null;
	private @Nullable NavigationController navigation = null;
	private Button screenSwitchButton;
	private Component notificationDialog = null;
	private int notificationDialogTimer = 0;
	private @Nullable AbstractElementWidget<?> hoveredElement = null;
	private Optional<Component> hoveredElementCommentTitle = Optional.empty();
	private List<FormattedCharSequence> hoveredElementCommentBody = new ArrayList<>();
	private int hoveredElementCommentTimer = 0;
	private boolean optionMenuOpen = false;
	private boolean dropChanges = false;
	private boolean guiHidden = false;
	public final SmoothedFloat blurTransition = new SmoothedFloat(2, 2, () -> {
		if (guiHidden) {
			return 0.0f;
		} else if (this.optionMenuOpen) {
			return 0.1f;
		} else {
			return (float) this.minecraft.options.getMenuBackgroundBlurriness();
		}
	}, notifier);
	private float guiButtonHoverTimer = 0.0f;
	private Button openFolderButton;
	private float backgroundInit = 0.0f;
	public final SmoothedFloat listTransition = new SmoothedFloat(1, 1, () -> {
		if (guiHidden || this.optionMenuOpen) {
			return 0.0f;
		} else {
			return backgroundInit;
		}
	}, notifier);

	public final SmoothedFloat buttonTransition = new SmoothedFloat(1, 1, () -> {
		if (guiHidden) {
			return 0.0f;
		} else {
			return backgroundInit;
		}
	}, notifier);
	private Button showHideButton;

	public ShaderPackScreen(Screen parent) {
		super(Component.translatable("options.pryzma.shaderPackSelection.title"));

		this.parent = parent;

		String rawVersion = PryzmaShaders.getVersion();
		String primaryVersion = rawVersion;
		String engineLabel = null;
		String engineVersion = null;
		int openParen = rawVersion.indexOf('(');
		int closeParen = rawVersion.lastIndexOf(')');
		if (openParen > 0 && closeParen > openParen) {
			primaryVersion = rawVersion.substring(0, openParen).trim();
			String inside = rawVersion.substring(openParen + 1, closeParen).trim();
			int space = inside.indexOf(' ');
			if (space > 0) {
				engineLabel = inside.substring(0, space);
				engineVersion = inside.substring(space + 1).trim();
			} else if (!inside.isEmpty()) {
				engineLabel = inside;
			}
		}

		MutableComponent line1 = Component.literal(PryzmaShaders.MODNAME + " ").withStyle(s -> s.withColor(COLOR_ICE_PRIMARY))
			.append(Component.literal(primaryVersion).withStyle(s -> s.withColor(COLOR_SKY_BLUE)));
		if (ShaderPlatformHelpers.getInstance().isDevelopmentEnvironment()) {
			line1.append(Component.literal(" dev").withStyle(s -> s.withColor(COLOR_MUTED_BLUE)));
		}
		this.modVersionLine = line1;

		if (engineLabel != null) {
			String secondLine = (engineVersion != null && !engineVersion.isEmpty())
				? (engineLabel + " " + engineVersion)
				: engineLabel;
			this.shaderEngineLine = Component.literal(secondLine).withStyle(s -> s.withColor(COLOR_MUTED_BLUE));
		} else {
			this.shaderEngineLine = null;
		}

		refreshForChangedPack();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor guiGraphics) {
		notifier.onNewFrame();
		backgroundInit = 1.0f;

		if (GuiUtil.hasControlDown() && com.mojang.blaze3d.platform.InputConstants.isKeyDown(com.mojang.blaze3d.platform.InputConstants.KEY_D)) {
			Minecraft.getInstance().gui.setScreen(new ConfirmScreen((option) -> {
				PryzmaShaders.setDebug(option);
				Minecraft.getInstance().gui.setScreen(this);
			}, Component.literal("Shader Compiler Diagnostics"),
				Component.literal("Enable verbose compiler logs and shader source dumps for pack troubleshooting?"),
				Component.literal("Yes"),
				Component.literal("No")));
		}

		if (GuiUtil.hasControlDown() && com.mojang.blaze3d.platform.InputConstants.isKeyDown(com.mojang.blaze3d.platform.InputConstants.KEY_G)) {
			Minecraft.getInstance().gui.setScreen(new ConfirmScreen((option) -> {
				try {
					PryzmaShaders.getShaderConfig().setUnknown(option);
				} catch (IOException e) {
					throw new RuntimeException(e);
				}
				Minecraft.getInstance().gui.setScreen(this);
			}, Component.literal("Experimental Shader Pack Loading"),
				Component.literal("Allow loading shader packs with unrecognized format metadata?"),
				Component.literal("Enable"),
				Component.literal("Disable")));
		}

		if (!this.guiHidden) {
			guiGraphics.fill(0, 0, this.width, 36, STRIP_VEIL_COLOR);
			guiGraphics.fill(0, this.height - 66, this.width, this.height, STRIP_VEIL_COLOR);
			super.extractRenderState(guiGraphics);
		} else {
			if (this.showHideButton != null) {
				this.showHideButton.extractRenderState(guiGraphics);
			}
		}

		float previousHoverTimer = this.guiButtonHoverTimer;
		if (previousHoverTimer == this.guiButtonHoverTimer) {
			this.guiButtonHoverTimer = 0.0f;
		}

		if (!this.guiHidden) {
			guiGraphics.centeredText(this.font, this.title, (int) (this.width * 0.5), 8, 0xFFFFFFFF);

			if (notificationDialog != null && notificationDialogTimer > 0) {
				guiGraphics.centeredText(this.font, notificationDialog, (int) (this.width * 0.5), 21, 0xFFFFFFFF);
			} else {
				if (optionMenuOpen) {
					guiGraphics.centeredText(this.font, CONFIGURE_TITLE, (int) (this.width * 0.5), 21, 0xFFFFFFFF);
				} else {
					guiGraphics.centeredText(this.font, SELECT_TITLE, (int) (this.width * 0.5), 21, 0xFFFFFFFF);
				}
			}

			drawVersionBadge(guiGraphics);

			if (!optionMenuOpen) {
				drawGpuBadge(guiGraphics);
			}

			// Draw the comment panel
			if (this.isDisplayingComment()) {
				// Determine panel height and position
				int panelHeight = Math.max(50, 18 + (this.hoveredElementCommentBody.size() * 10));
				int x = (int) (0.5 * this.width) - 157;
				int y = this.height - (panelHeight + 4);
				// Draw panel
				GuiUtil.drawPanel(guiGraphics, x, y, COMMENT_PANEL_WIDTH, panelHeight);
				// Draw text
				guiGraphics.text(font, this.hoveredElementCommentTitle.orElse(Component.empty()), x + 4, y + 4, 0xFFFFFFFF);
				for (int i = 0; i < this.hoveredElementCommentBody.size(); i++) {
					guiGraphics.text(font, this.hoveredElementCommentBody.get(i), x + 4, (y + 16) + (i * 10), 0xFFFFFFFF);
				}
			}
		}

		// Render everything queued to render last
		for (Runnable render : TOP_LAYER_RENDER_QUEUE) {
			render.run();
		}
		TOP_LAYER_RENDER_QUEUE.clear();
	}

	private void drawVersionBadge(GuiGraphicsExtractor guiGraphics) {
		int headerHalfWidth = Math.max(this.font.width(this.title),
			this.font.width(optionMenuOpen ? CONFIGURE_TITLE : SELECT_TITLE)) / 2;
		int maxTextWidth = (this.width / 2 - headerHalfWidth) - 16;
		if (maxTextWidth < 36) {
			return;
		}

		FormattedCharSequence line1 = fitComponent(this.modVersionLine, maxTextWidth);
		FormattedCharSequence line2 = this.shaderEngineLine != null ? fitComponent(this.shaderEngineLine, maxTextWidth) : null;

		int textX = 8;
		if (line2 != null) {
			guiGraphics.text(this.font, line1, textX, 8, 0xFFFFFFFF, true);
			guiGraphics.text(this.font, line2, textX, 20, 0xFFFFFFFF, true);
		} else {
			guiGraphics.text(this.font, line1, textX, 14, 0xFFFFFFFF, true);
		}
	}

	private void drawGpuBadge(GuiGraphicsExtractor guiGraphics) {
		ensureGpuInfoCached();
		int maxTextWidth = this.width - 24;
		if (maxTextWidth < 40) {
			return;
		}

		String api = cachedGpuApi != null ? cachedGpuApi : "GPU";
		String sep = " \u00B7 ";
		String device = cachedGpuDevice != null ? cachedGpuDevice : "Unknown";
		int prefixWidth = this.font.width(api + sep);
		String shownDevice = device;
		if (prefixWidth + this.font.width(device) > maxTextWidth) {
			int avail = maxTextWidth - prefixWidth - this.font.width("\u2026");
			shownDevice = avail > 8 ? (this.font.plainSubstrByWidth(device, avail) + "\u2026") : "";
		}

		MutableComponent gpuLabel = Component.literal(api).withStyle(s -> s.withColor(COLOR_GPU_DEVICE));
		if (!shownDevice.isEmpty()) {
			gpuLabel.append(Component.literal(sep).withStyle(s -> s.withColor(COLOR_SEP)))
				.append(Component.literal(shownDevice).withStyle(s -> s.withColor(COLOR_SKY_BLUE)));
		}

		int textWidth = this.font.width(gpuLabel);
		int textX = (this.width - textWidth) / 2;
		int textY = this.height - 62;

		guiGraphics.text(this.font, gpuLabel, textX, textY, 0xFFFFFFFF, true);

		int mouseX = guiGraphics.mouseX();
		int mouseY = guiGraphics.mouseY();
		if (mouseX >= textX - 4 && mouseX <= textX + textWidth + 4 && mouseY >= textY - 2 && mouseY <= textY + 10) {
			Component fullInfo = Component.literal(cachedGpuInfo).withStyle(s -> s.withColor(COLOR_ICE_PRIMARY));
			TOP_LAYER_RENDER_QUEUE.add(() -> {
				int panelW = Math.min(this.width - 8, this.font.width(fullInfo) + 8);
				int panelX = Math.clamp((this.width - panelW) / 2, 4, Math.max(4, this.width - panelW - 4));
				int panelY = Math.max(4, textY - 19);
				if (this.font.width(fullInfo) + 8 <= this.width - 8) {
					GuiUtil.drawTextPanel(this.font, guiGraphics, fullInfo, panelX, panelY);
				} else {
					List<FormattedCharSequence> wrapped = this.font.split(fullInfo, panelW - 8);
					int panelH = wrapped.size() * 10 + 6;
					int wrappedY = Math.max(4, textY - panelH - 4);
					GuiUtil.drawPanel(guiGraphics, panelX, wrappedY, panelW, panelH);
					for (int i = 0; i < wrapped.size(); i++) {
						guiGraphics.text(this.font, wrapped.get(i), panelX + 4, wrappedY + 4 + i * 10, 0xFFFFFFFF, true);
					}
				}
			});
		}
	}

	private FormattedCharSequence fitComponent(Component component, int maxWidth) {
		if (this.font.width(component) <= maxWidth) {
			return component.getVisualOrderText();
		}
		int ellipsisW = this.font.width("\u2026");
		if (maxWidth <= ellipsisW) {
			return Component.literal("\u2026").getVisualOrderText();
		}
		return net.minecraft.locale.Language.getInstance().getVisualOrder(
			net.minecraft.network.chat.FormattedText.composite(
				this.font.substrByWidth(component, maxWidth - ellipsisW),
				Component.literal("\u2026").withStyle(s -> s.withColor(COLOR_SKY_BLUE))
			)
		);
	}

	@Override
	protected void init() {
		super.init();
		int bottomCenter = this.width / 2 - 50;
		int topCenter = this.width / 2 - 76;
		boolean inWorld = this.minecraft.level != null;

		this.removeWidget(this.shaderPackList);
		this.removeWidget(this.shaderOptionList);

		this.shaderPackList = new ShaderPackSelectionList(this, this.minecraft, this.width, this.height, 32, this.height - 58 - 44, 0, this.width);

		if (PryzmaShaders.getCurrentPack().isPresent() && this.navigation != null) {
			ShaderPack currentPack = PryzmaShaders.getCurrentPack().get();

			this.shaderOptionList = new ShaderPackOptionList(this, this.navigation, currentPack, this.minecraft, this.width, this.height, 32, this.height - 58 - 44, 0, this.width);
			this.navigation.setActiveOptionList(this.shaderOptionList);

			this.shaderOptionList.rebuild();
		} else {
			optionMenuOpen = false;
			this.shaderOptionList = null;
		}

		this.clearWidgets();

		if (!this.guiHidden) {
			if (optionMenuOpen && shaderOptionList != null) {
				this.addRenderableWidget(shaderOptionList);
			} else {
				this.addRenderableWidget(shaderPackList);
			}

			this.addRenderableWidget(ShaderButton.pryzma$builder(CommonComponents.GUI_DONE, button -> onClose(), buttonTransition).bounds(bottomCenter + 104, this.height - 27, 100, 20
			).build());

			this.addRenderableWidget(ShaderButton.pryzma$builder(Component.translatable("options.pryzma.apply"), button -> this.applyChanges(), buttonTransition).bounds(bottomCenter, this.height - 27, 100, 20
			).build());

			this.addRenderableWidget(ShaderButton.pryzma$builder(CommonComponents.GUI_CANCEL, button -> this.dropChangesAndClose(), buttonTransition).bounds(bottomCenter - 104, this.height - 27, 100, 20
			).build());

			this.openFolderButton = ShaderButton.pryzma$builder(Component.translatable("options.pryzma.openShaderPackFolder"), button -> openShaderPackFolder(), buttonTransition).bounds(topCenter - 78, this.height - 51, 152, 20
			).build();
			this.addRenderableWidget(openFolderButton);

			this.screenSwitchButton = this.addRenderableWidget(ShaderButton.pryzma$builder(Component.translatable("options.pryzma.shaderPackList"), button -> {
					this.optionMenuOpen = !this.optionMenuOpen;

					// UX: Apply changes before switching screens to avoid unintuitive behavior
					//
					// Not doing this leads to unintuitive behavior, since selecting a pack in the
					// list (but not applying) would open the settings for the previous pack, rather
					// than opening the settings for the selected (but not applied) pack.
					this.applyChanges();
					setFocused(shaderPackList.getFocused());
					this.init();
				}
				, buttonTransition).bounds(topCenter + 78, this.height - 51, 152, 20
			).build());

			refreshScreenSwitchButton();
		}

		if (inWorld) {
			Component showOrHide = this.guiHidden
				? Component.translatable("options.pryzma.gui.show")
				: Component.translatable("options.pryzma.gui.hide");

			int buttonWidth = Math.max(76, this.font.width(showOrHide) + 16);
			int rightOfDone = this.width / 2 + 156;
			int x = this.width - buttonWidth - 10;
			int y = (this.guiHidden || this.width - buttonWidth - 10 >= rightOfDone)
				? this.height - 27
				: 6;

			this.showHideButton = Button.builder(showOrHide, button -> {
				this.guiHidden = !this.guiHidden;
				this.init();
			}).bounds(x, y, buttonWidth, 20).build();

			this.addRenderableWidget(showHideButton);
		}

		// NB: Don't let comment remain when exiting options screen
		// upstream issue #1494
		this.hoveredElement = null;
		this.hoveredElementCommentTimer = 0;
	}

	public void refreshForChangedPack() {
		if (PryzmaShaders.getCurrentPack().isPresent()) {
			ShaderPack currentPack = PryzmaShaders.getCurrentPack().get();

			this.navigation = new NavigationController(currentPack.getMenuContainer());

			if (this.shaderOptionList != null) {
				this.shaderOptionList.applyShaderPack(currentPack);
				this.shaderOptionList.rebuild();
			}
		} else {
			this.navigation = null;
		}

		refreshScreenSwitchButton();
	}

	public void refreshScreenSwitchButton() {
		if (this.screenSwitchButton != null) {
			this.screenSwitchButton.setMessage(
				optionMenuOpen ?
					Component.translatable("options.pryzma.shaderPackList")
					: Component.translatable("options.pryzma.shaderPackSettings")
			);
			this.screenSwitchButton.active = optionMenuOpen || shaderPackList.getTopButtonRow().shadersEnabled;
		}
	}

	@Override
	protected void extractBlurredBackground(GuiGraphicsExtractor guiGraphics) {
		float g = Math.min(this.minecraft.options.getMenuBackgroundBlurriness(), this.blurTransition.getAsFloat());
		if (g >= 1.0F) {
			guiGraphics.blurBeforeThisStratum();
		}
	}

	@Override
	public void tick() {
		super.tick();

		if (this.notificationDialogTimer > 0) {
			this.notificationDialogTimer--;
		}

		if (this.hoveredElement != null) {
			this.hoveredElementCommentTimer++;
		} else {
			this.hoveredElementCommentTimer = 0;
		}
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int key = event.key();
		if (key == InputConstants.KEY_ESCAPE) {
			if (this.guiHidden) {
				this.guiHidden = false;
				this.init();

				return true;
			} else if (this.navigation != null && this.navigation.hasHistory()) {
				this.navigation.back();

				return true;
			} else if (this.optionMenuOpen) {
				this.optionMenuOpen = false;
				this.init();

				return true;
			}
		} else if (key == InputConstants.KEY_TAB) {
			if (!optionMenuOpen) {
				shaderPackList.keyPressed(new KeyEvent(InputConstants.KEY_RETURN, 0, 0, false));
			}

			this.optionMenuOpen = !this.optionMenuOpen;

			this.applyChanges();

			this.init();

			this.setFocused(null);
		} else if (key == InputConstants.KEY_F1 && this.showHideButton != null) {
			this.guiHidden = !guiHidden;
			this.init();
		}

		return this.guiHidden || super.keyPressed(event);
	}

	@Override
	public void onFilesDrop(List<Path> paths) {
		if (this.optionMenuOpen) {
			onOptionMenuFilesDrop(paths);
		} else {
			onPackListFilesDrop(paths);
		}
	}

	public void onPackListFilesDrop(List<Path> paths) {
		List<Path> packs = paths.stream().filter(PryzmaShaders::isValidShaderpack).toList();

		for (Path pack : packs) {
			String fileName = pack.getFileName().toString();

			try {
				PryzmaShaders.getShaderpacksDirectoryManager().copyPackIntoDirectory(fileName, pack);
			} catch (FileAlreadyExistsException e) {
				this.notificationDialog = Component.translatable(
					"options.pryzma.shaderPackSelection.copyErrorAlreadyExists",
					fileName
				).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);

				this.notificationDialogTimer = 100;
				this.shaderPackList.refresh();

				return;
			} catch (IOException e) {
				PryzmaShaders.logger.warn("Error copying dragged shader pack", e);

				this.notificationDialog = Component.translatable(
					"options.pryzma.shaderPackSelection.copyError",
					fileName
				).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);

				this.notificationDialogTimer = 100;
				this.shaderPackList.refresh();

				return;
			}
		}

		// After copying the relevant files over to the folder, make sure to refresh the shader pack list.
		this.shaderPackList.refresh();

		if (packs.isEmpty()) {
			// If zero packs were added, then notify the user that the files that they added weren't actually shader
			// packs.

			if (paths.size() == 1) {
				// If a single pack could not be added, provide a message with that pack in the file name
				String fileName = paths.getFirst().getFileName().toString();

				this.notificationDialog = Component.translatable(
					"options.pryzma.shaderPackSelection.failedAddSingle",
					fileName
				).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);
			} else {
				// Otherwise, show a generic message.

				this.notificationDialog = Component.translatable(
					"options.pryzma.shaderPackSelection.failedAdd"
				).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);
			}

		} else if (packs.size() == 1) {
			// In most cases, users will drag a single pack into the selection menu. So, let's special case it.
			String packName = packs.getFirst().getFileName().toString();

			this.notificationDialog = Component.translatable(
				"options.pryzma.shaderPackSelection.addedPack",
				packName
			).withStyle(ChatFormatting.ITALIC, ChatFormatting.YELLOW);

			// Select the pack that the user just added, since if a user just dragged a pack in, they'll probably want
			// to actually use that pack afterwards.
			this.shaderPackList.select(packName);
		} else {
			// We also support multiple packs being dragged and dropped at a time. Just show a generic success message
			// in that case.
			this.notificationDialog = Component.translatable(
				"options.pryzma.shaderPackSelection.addedPacks",
				packs.size()
			).withStyle(ChatFormatting.ITALIC, ChatFormatting.YELLOW);
		}

		// Show the relevant message for 5 seconds (100 ticks)
		this.notificationDialogTimer = 100;
	}

	public void displayNotification(Component component) {
		this.notificationDialog = component;
		this.notificationDialogTimer = 100;
	}

	public void onOptionMenuFilesDrop(List<Path> paths) {
		// If more than one option file has been dragged, display an error
		// as only one option file should be imported at a time
		if (paths.size() != 1) {
			this.notificationDialog = Component.translatable(
				"options.pryzma.shaderPackOptions.tooManyFiles"
			).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);
			this.notificationDialogTimer = 100; // 5 seconds (100 ticks)

			return;
		}

		this.importPackOptions(paths.getFirst());
	}

	public void importPackOptions(Path settingFile) {
		try (InputStream in = Files.newInputStream(settingFile)) {
			Properties properties = new Properties();
			properties.load(in);

			PryzmaShaders.queueShaderPackOptionsFromProperties(properties);

			this.notificationDialog = Component.translatable(
				"options.pryzma.shaderPackOptions.importedSettings",
				settingFile.getFileName().toString()
			).withStyle(ChatFormatting.ITALIC, ChatFormatting.YELLOW);
			this.notificationDialogTimer = 100; // 5 seconds (100 ticks)

			if (this.navigation != null) {
				this.navigation.refresh();
			}
		} catch (Exception e) {
			// If the file could not be properly parsed or loaded,
			// log the error and display a message to the user
			PryzmaShaders.logger.error("Error importing shader settings file \"" + settingFile.toString() + "\"", e);

			this.notificationDialog = Component.translatable(
				"options.pryzma.shaderPackOptions.failedImport",
				settingFile.getFileName().toString()
			).withStyle(ChatFormatting.ITALIC, ChatFormatting.RED);
			this.notificationDialogTimer = 100; // 5 seconds (100 ticks)
		}
	}

	@Override
	public void onClose() {
		if (!dropChanges) {
			applyChanges();
		} else {
			discardChanges();
		}

		try {
			shaderPackList.close();
		} catch (IOException e) {
			PryzmaShaders.logger.error("Failed to safely close shaderpack selection!", e);
		}

		this.minecraft.gui.setScreen(parent);
	}

	private void dropChangesAndClose() {
		dropChanges = true;
		onClose();
	}

	public void applyChanges() {
		ShaderPackSelectionList.BaseEntry base = this.shaderPackList.getSelected();
		if (!(base instanceof ShaderPackSelectionList.ShaderPackEntry)) {
			base = this.shaderPackList.getApplied();
		}

		boolean enabled = this.shaderPackList.getTopButtonRow().shadersEnabled;
		boolean previousShadersEnabled = PryzmaShaders.getShaderConfig().areShadersEnabled();

		if (base instanceof ShaderPackSelectionList.ShaderPackEntry entry) {
			this.shaderPackList.setApplied(entry);
			String name = entry.getPackName();

			// If the pack is being changed, clear pending options from the previous pack to
			// avoid possible undefined behavior from applying one pack's options to another pack
			if (!name.equals(PryzmaShaders.getCurrentPackName())) {
				PryzmaShaders.clearShaderPackOptionQueue();
			}

			String previousPackName = PryzmaShaders.getShaderConfig().getShaderPackName().orElse(null);

			boolean packChanged = !name.equals(previousPackName);
			boolean toggled = enabled != previousShadersEnabled;
			boolean queueNonEmpty = !PryzmaShaders.getShaderPackOptionQueue().isEmpty();
			boolean resetOptions = PryzmaShaders.shouldResetShaderPackOptionsOnNextReload();

			if (packChanged || toggled || queueNonEmpty || resetOptions) {
				PryzmaShaders.getShaderConfig().setShaderPackName(name);
				ShaderApi.getInstance().getConfig().setShadersEnabledAndApply(enabled);
			}
		} else if (enabled != previousShadersEnabled) {
			ShaderApi.getInstance().getConfig().setShadersEnabledAndApply(enabled);
		}

		refreshForChangedPack();
	}

	private void discardChanges() {
		PryzmaShaders.clearShaderPackOptionQueue();
	}

	private void openShaderPackFolder() {
		CompletableFuture.runAsync(() -> com.mojang.blaze3d.Blaze3D.openUri(PryzmaShaders.getShaderpacksDirectoryManager().getDirectoryUri()));
	}

	// Let the screen know if an element is hovered or not, allowing for accurately updating which element is hovered
	public void setElementHoveredStatus(AbstractElementWidget<?> widget, boolean hovered) {
		if (hovered && widget != this.hoveredElement) {
			this.hoveredElement = widget;

			if (widget instanceof CommentedElementWidget) {
				this.hoveredElementCommentTitle = ((CommentedElementWidget<?>) widget).getCommentTitle();

				Optional<Component> commentBody = ((CommentedElementWidget<?>) widget).getCommentBody();
				if (commentBody.isEmpty()) {
					this.hoveredElementCommentBody.clear();
				} else {
					String rawCommentBody = commentBody.get().getString();

					// Strip any trailing "."s
					if (rawCommentBody.endsWith(".")) {
						rawCommentBody = rawCommentBody.substring(0, rawCommentBody.length() - 1);
					}
					// Split comment body into lines by separator ". "
					List<MutableComponent> splitByPeriods = Arrays.stream(rawCommentBody.split("\\. [ ]*")).map(Component::literal).toList();
					// Line wrap
					this.hoveredElementCommentBody = new ArrayList<>();
					for (MutableComponent text : splitByPeriods) {
						this.hoveredElementCommentBody.addAll(this.font.split(text, COMMENT_PANEL_WIDTH - 8));
					}
				}
			} else {
				this.hoveredElementCommentTitle = Optional.empty();
				this.hoveredElementCommentBody.clear();
			}

			this.hoveredElementCommentTimer = 0;
		} else if (!hovered && widget == this.hoveredElement) {
			this.hoveredElement = null;
			this.hoveredElementCommentTitle = Optional.empty();
			this.hoveredElementCommentBody.clear();
			this.hoveredElementCommentTimer = 0;
		}
	}

	public boolean isDisplayingComment() {
		return this.hoveredElementCommentTimer > 20 &&
			this.hoveredElementCommentTitle.isPresent() &&
			!this.hoveredElementCommentBody.isEmpty();
	}

	public Button getBottomRowOption() {
		return openFolderButton;
	}
}
