package net.pryzma.gui;

import java.util.List;

import com.mojang.blaze3d.platform.Window;

import org.lwjgl.sdl.SDLMouse;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.pryzma.Pryzma;
import net.pryzma.shader.gui.screen.ShaderPackScreen;

/**
 * The Pryzma video settings screen in the classic two-column layout: eleven options in the
 * upper grid with Farlands in the twelfth cell, the six page buttons below it, and Done.
 */
public final class PrVideoSettingsScreen extends PrScreen {
    private static final int VERSION_COLOR = 0xFFA0A0A0;
    private static final int RESTART_REQUIRED_COLOR = 0xFFDF5050;
    private static final Component RESTART_REQUIRED = Component.translatable("options.restartRequired");

    private int mipmapsApplied;
    private AbstractWidget guiScale;
    /** Set while leaving for a page or the shader screen, which come back here. */
    private boolean toChild;

    public PrVideoSettingsScreen(Screen parent) {
        super(Component.translatable("options.videoTitle"), parent);
        this.mipmapsApplied = Minecraft.getInstance().options.mipmapLevels().get();
    }

    /** Creates the Quality settings sub-screen directly (used by self-tests and deep links). */
    public static Screen qualityScreen(Screen parent) {
        return new PrSettingsScreen(PrSettingsScreen.Page.QUALITY, parent);
    }

    @Override
    protected String screenTitleKey() {
        return "options.videoTitle";
    }

    @Override
    protected void initContent() {
        toChild = false;
        Options o = minecraft.options;
        List<AbstractWidget> cells = grid(
                PrOptions.GRAPHICS, vanilla("options.renderDistance", o.renderDistance()),
                vanilla("options.ao", o.ambientOcclusion()), vanilla("options.simulationDistance", o.simulationDistance()),
                PrOptions.AO_LEVEL, PrOptions.FRAMERATE_LIMIT,
                vanilla("options.guiScale", o.guiScale()), null,
                // Celian: Menu Background Blur has zero business hiding in the Items tab. Put it here next to Brightness.
                // Ranni: Restored to root video grid. Semantic order is satisfied.
                vanilla("options.gamma", o.gamma()), vanilla("options.menuBackgroundBlurriness", o.menuBackgroundBlurriness()),
                PrOptions.DYNAMIC_LIGHTS, null);
        guiScale = cells.get(6);

        int cw = colWidth();
        PrButton itemsBtn = new PrButton(225, cellX(7), cellY(7), cw, Component.translatable("pr.options.items"),
                b -> open(PrSettingsScreen.Page.ITEMS));
        itemsBtn.setTooltipKey("pr.options.items");
        addContentWidget(itemsBtn);
        PrButton farlandsBtn = new PrButton(215, cellX(11), cellY(11), cw,
                Component.translatable("pr.options.farlandsOptions"),
                b -> open(PrSettingsScreen.Page.FARLANDS));
        farlandsBtn.setTooltipKey("pr.options.farlandsOptions");
        addContentWidget(farlandsBtn);
        int y = cellY(12);
        int left = gridLeft();
        int right = gridRight();
        PrButton shadersBtn = new PrButton(231, left, y, cw, Component.translatable("pr.options.shaders"), b -> openShaders());
        if (!net.pryzma.shader.vulkan.PrVk.isShadersBackendSupported()) {
            shadersBtn.active = false;
            shadersBtn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                Component.literal("Shaders require OpenGL or Vulkan. Switch Graphics API in Other... and restart.")));
        }
        addContentWidget(shadersBtn);
        addContentWidget(new PrButton(202, right, y, cw, Component.translatable("pr.options.quality"),
                b -> open(PrSettingsScreen.Page.QUALITY)));
        y += 21;
        addContentWidget(new PrButton(201, left, y, cw, Component.translatable("pr.options.details"),
                b -> open(PrSettingsScreen.Page.DETAILS)));
        addContentWidget(new PrButton(212, right, y, cw, Component.translatable("pr.options.performance"),
                b -> open(PrSettingsScreen.Page.PERFORMANCE)));
        y += 21;
        addContentWidget(new PrButton(211, left, y, cw, Component.translatable("pr.options.animations"),
                b -> open(PrSettingsScreen.Page.ANIMATIONS)));
        addContentWidget(new PrButton(222, right, y, cw, Component.translatable("pr.options.other"),
                b -> open(PrSettingsScreen.Page.OTHER)));
        int doneW = computeDoneButtonWidth();
        addContentWidget(new PrButton(200, width / 2 - doneW / 2, bottomY(), doneW, CommonComponents.GUI_DONE, b -> onClose()));
        onOptionsChanged();
    }

    private String versionLabel() {
        return "Pryzma " + ModList.get().getModContainerById(Pryzma.MODID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("2.3.0");
    }

    private String minecraftLabel() {
        return "Minecraft " + SharedConstants.getCurrentVersion().name();
    }

    private boolean doneSharesFooterBand() {
        return bottomY() + 20 >= height - 12;
    }

    private int computeDoneButtonWidth() {
        int maxW = Math.min(200, gridTotalWidth());
        if (!doneSharesFooterBand()) {
            return maxW;
        }
        int sideMax = Math.max(font.width(versionLabel()), font.width(minecraftLabel())) + 8;
        int safeCenterW = width - sideMax * 2;
        if (safeCenterW >= maxW) {
            return maxW;
        }
        return safeCenterW >= 88 ? safeCenterW : Math.min(maxW, Math.max(88, width - 20));
    }

    @Override
    void onOptionsChanged() {
        PrOptionCatalog.refreshDependentStates(minecraft, widgets(), vanillaKeys);
    }

    @Override
    void openChildScreen(Screen child) {
        toChild = true;
        super.openChildScreen(child);
    }

    private void open(PrSettingsScreen.Page page) {
        openChildScreen(new PrSettingsScreen(page, this));
    }

    /** The shader pack screen of the Pryzma Shaders; it returns here. */
    private void openShaders() {
        openChildScreen(new ShaderPackScreen(this));
    }

    /** 1.x: right-click lowers GUI Scale, wrapping from Auto to the largest scale that fits. */
    @Override
    boolean onRightClick(AbstractWidget widget) {
        if (widget != guiScale) {
            return false;
        }
        Window window = minecraft.getWindow();
        int scale = minecraft.options.guiScale().get() - 1;
        if (scale < 0) {
            scale = window.calculateScale(0, minecraft.isEnforceUnicode());
        }
        minecraft.options.guiScale().set(scale);
        keepCursorOnGuiScale();
        return true;
    }

    /** The GUI scale changed under the cursor; put the cursor back on the (moved) button. */
    private void keepCursorOnGuiScale() {
        minecraft.resizeGui();
        Window window = minecraft.getWindow();
        int x = guiScale.getX() + (guiScale.getWidth() - guiScale.getHeight());
        int y = guiScale.getY() + guiScale.getHeight() / 2;
        SDLMouse.SDL_WarpMouseInWindow(window.handle(), (float) (x * window.getGuiScale()), (float) (y * window.getGuiScale()));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        super.extractRenderState(g);
        String version = versionLabel();
        String mc = minecraftLabel();
        int leftW = font.width(version);
        int rightW = font.width(mc);
        boolean footerFits;
        if (doneSharesFooterBand()) {
            int doneHalf = computeDoneButtonWidth() / 2;
            footerFits = (2 + leftW + 4 <= width / 2 - doneHalf)
                    && (width - rightW - 2 >= width / 2 + doneHalf + 4);
        } else {
            footerFits = (2 + leftW + 8 <= width - rightW - 2);
        }
        if (footerFits) {
            g.text(font, version, 2, height - 10, VERSION_COLOR);
            g.text(font, mc, width - rightW - 2, height - 10, VERSION_COLOR);
        }
        if (minecraft.options.isRestartRequiredToApplyVideoSettings()) {
            int msgW = font.width(RESTART_REQUIRED);
            int leftBound = footerFits ? (2 + leftW + 8) : 4;
            int rightBound = footerFits ? (width - rightW - 10) : (width - 4);
            int msgY = (width / 2 - msgW / 2 > leftBound && width / 2 + msgW / 2 < rightBound) ? height - 10 : height - 20;
            g.centeredText(font, RESTART_REQUIRED, width / 2, msgY, RESTART_REQUIRED_COLOR);
        }
    }

    /** Vanilla applies a new mipmap level when its video settings close; so does this screen. */
    @Override
    public void removed() {
        super.removed();
        int mipmaps = minecraft.options.mipmapLevels().get();
        if (mipmaps != mipmapsApplied && !toChild) {
            mipmapsApplied = mipmaps;
            minecraft.updateMaxMipLevel(mipmaps);
            minecraft.delayTextureReload();
        }
    }
}
