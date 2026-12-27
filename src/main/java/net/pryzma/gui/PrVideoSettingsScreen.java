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

    private AbstractWidget guiScale;
    /** Set while leaving for a page or the shader screen, which come back here. */
    private boolean toChild;

    public PrVideoSettingsScreen(Screen parent) {
        super(Component.translatable("options.videoTitle"), parent);
        net.pryzma.render.PrTextureFilter.captureAtlasState(Minecraft.getInstance());
    }

    /** Opens the Quality settings sub-screen directly for cross-menu navigation links. */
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
                PrOptions.GRAPHICS, PrOptions.renderDistanceSlider(minecraft),
                vanilla("options.ao", o.ambientOcclusion()), PrOptions.simulationDistanceSlider(minecraft),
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
        if (!net.pryzma.shader.PryzmaShaders.isShadersBackendSupported()) {
            shadersBtn.active = false;
            shadersBtn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                Component.literal("Shaders require OpenGL on Minecraft 26.3. Switch Graphics API to OpenGL in Other... and restart.")));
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
        int doneW = Math.min(200, gridTotalWidth());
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
            return super.onRightClick(widget);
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

    private boolean versionsFitAtBottom(int leftW, int rightW) {
        if (doneSharesFooterBand()) {
            int doneHalf = Math.min(200, gridTotalWidth()) / 2;
            return (2 + leftW + 6 <= width / 2 - doneHalf)
                    && (width - rightW - 2 >= width / 2 + doneHalf + 6);
        }
        return (2 + leftW + 8 <= width - rightW - 2);
    }

    @Override
    protected int tooltipBottomClearance() {
        String version = versionLabel();
        String mc = minecraftLabel();
        int leftW = font.width(version);
        int rightW = font.width(mc);
        boolean footerFits = versionsFitAtBottom(leftW, rightW);
        int doneBottom = bottomY() + 20;
        if (minecraft.options.isRestartRequiredToApplyVideoSettings()) {
            int msgW = font.width(RESTART_REQUIRED);
            int leftBound = footerFits ? (2 + leftW + 8) : 4;
            int rightBound = footerFits ? (width - rightW - 10) : (width - 4);
            boolean fitsBetween = (width / 2 - msgW / 2 > leftBound && width / 2 + msgW / 2 < rightBound);
            if (!fitsBetween && height - 20 >= doneBottom + 2) {
                return 23;
            }
            if (height - 10 >= doneBottom + 2) {
                return 13;
            }
        }
        return footerFits ? 13 : 6;
    }

    @Override
    protected void extractFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        String version = versionLabel();
        String mc = minecraftLabel();
        int leftW = font.width(version);
        int rightW = font.width(mc);
        boolean showVersions = versionsFitAtBottom(leftW, rightW);
        int doneBottom = bottomY() + 20;

        boolean drawRestart = false;
        int restartX = width / 2;
        int restartY = height - 10;
        boolean restartCentered = true;

        if (minecraft.options.isRestartRequiredToApplyVideoSettings()) {
            int msgW = font.width(RESTART_REQUIRED);
            int leftBound = showVersions ? (2 + leftW + 8) : 4;
            int rightBound = showVersions ? (width - rightW - 10) : (width - 4);
            boolean fitsBetween = (width / 2 - msgW / 2 > leftBound && width / 2 + msgW / 2 < rightBound);

            if (height - 10 >= doneBottom + 2 && fitsBetween) {
                drawRestart = true;
                restartY = height - 10;
            } else if (height - 20 >= doneBottom + 2) {
                drawRestart = true;
                restartY = height - 20;
            } else if (height - 10 >= doneBottom + 2) {
                drawRestart = true;
                restartY = height - 10;
                showVersions = false;
            } else if (6 + msgW < width / 2 - font.width(title) / 2 - 6) {
                drawRestart = true;
                restartCentered = false;
                restartX = 6;
                restartY = 2;
            }
        }

        if (showVersions && !isTooltipOverlappingY(height - 11, height)) {
            g.text(font, version, 2, height - 10, VERSION_COLOR);
            g.text(font, mc, width - rightW - 2, height - 10, VERSION_COLOR);
        }
        if (drawRestart && !isTooltipOverlappingY(restartY - 1, restartY + 9)) {
            if (restartCentered) {
                g.centeredText(font, RESTART_REQUIRED, restartX, restartY, RESTART_REQUIRED_COLOR);
            } else {
                g.text(font, RESTART_REQUIRED, restartX, restartY, RESTART_REQUIRED_COLOR);
            }
        }
    }

    /** Vanilla applies a new mipmap level when its video settings close; so does this screen. */
    @Override
    public void removed() {
        super.removed();
        if (!toChild) {
            net.pryzma.render.PrTextureFilter.applyPendingAtlasReloadIfNeeded(minecraft);
        }
    }
}
