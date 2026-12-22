package net.pryzma.gui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.platform.InputConstants;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.font.AllMissingGlyphProvider;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.GlyphStitcher;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.pryzma.Pryzma;
import net.pryzma.PryzmaConfig;
import net.pryzma.font.PrSystemFont;
import net.pryzma.font.PrSystemFontProvider;
import net.pryzma.font.PrSystemFonts;
import net.pryzma.render.PrFontUtils;

/**
 * System font picker with instant FreeType preview across three live contexts:
 * transparent HUD/chat overlay, a vanilla button widget, and a framed GUI panel.
 */
public final class PrFontScreen extends Screen {
    private static final Identifier BUTTON_SPRITE = Identifier.withDefaultNamespace("widget/button");
    private static final Identifier PREVIEW_FONT_ID = Identifier.fromNamespaceAndPath(Pryzma.MODID, "font_preview");

    private static final int STRIP_VEIL = 0x520B1017;
    private static final int LIST_BG = 0x660B1017;
    private static final int LIST_BG_LOCKED = 0x88080C12;
    private static final int LIST_BORDER = 0x664A5B6E;
    private static final int LIST_BORDER_LOCKED = 0x5536414F;
    private static final int ROW_HOVER = 0x443B4D61;
    private static final int ROW_SELECTED = 0x7735536E;
    private static final int ROW_SELECTED_LOCKED = 0x3335536E;
    private static final int COLOR_AMBER = 0xFFFFC857;
    private static final int COLOR_SKY = 0xFF7CCEF0;
    private static final int COLOR_MUTED = 0xFF9ABBD1;
    private static final int COLOR_TEXT = 0xFFD4DCE4;
    private static final int COLOR_TEXT_LOCKED = 0xFF6B7580;
    private static final int COLOR_TEXT_BRIGHT = 0xFFFFFFFF;
    private static final int GUI_PANEL_BG = 0xCC121720;
    private static final int GUI_PANEL_BORDER = 0xFF4A5B6E;
    private static final int LOCK_BANNER_BG = 0xF50E1520;
    private static final int LOCK_BANNER_BORDER = 0xAA58738E;

    private static final int ROW_HEIGHT = 15;
    private static final long DOUBLE_CLICK_MS = 350L;

    private final Screen parent;
    private final PrTooltips tooltips = new PrTooltips(this);
    private List<PrSystemFont> allFonts = List.of();
    private List<PrSystemFont> filteredFonts = List.of();
    private boolean scanning = true;

    private EditBox filterBox;
    private String filterText = "";
    private PrOptionButton resourcePackFontBtn;
    private PrButton resetBtn;
    private PrButton applyBtn;

    private int selectedIndex = -1;
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private boolean draggingScrollbar = false;
    private int lastClickIndex = -1;
    private long lastClickTime = 0L;

    // Layout bounds computed in init()
    private int listX, listY, listW, listH;
    private int prevX, prevY, prevW, prevH;

    // Live isolated FreeType preview font (rebuilt only when highlighted entry, UI language, or GUI scale changes)
    private String previewedFamily = null;
    private String previewedLang = null;
    private int previewedGuiScale = -1;
    private FontSet previewFontSet;
    private GlyphProvider previewProvider;
    private Font previewFont;
    private boolean previewFailed = false;

    public PrFontScreen(Screen parent) {
        super(Component.translatable("pr.options.fontsTitle"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int top = 34;
        int bottom = height - 30;
        int margin = width <= 340 ? 6 : 10;
        int totalW = Math.min(Math.max(200, width - margin * 2), 520);
        int startX = (width - totalW) / 2;
        int gap = totalW < 340 ? 6 : 10;
        boolean narrow = totalW < 340;

        listW = Math.max(narrow ? 92 : 148, (int) (totalW * (narrow ? 0.39f : 0.43f)));
        listX = startX;
        int topControlH = 20;
        listY = top + topControlH + 4;
        listH = Math.max(40, bottom - listY);

        prevX = listX + listW + gap;
        prevW = Math.max(80, totalW - listW - gap);
        prevY = top + topControlH + 4;
        prevH = Math.max(40, bottom - prevY);

        filterBox = new EditBox(font, listX, top, listW, topControlH, Component.translatable("pr.options.fonts.search"));
        filterBox.setMaxLength(64);
        filterBox.setHint(Component.translatable("pr.options.fonts.search"));
        filterBox.setValue(filterText);
        filterBox.setResponder(this::onFilterChanged);
        addRenderableWidget(filterBox);

        // Moving Resourcepack Font inside the Fonts screen keeps the full 222..287 px width so long translations never clip.
        resourcePackFontBtn = addRenderableWidget(
                new PrOptionButton(prevX, top, prevW, PrOptions.CUSTOM_FONTS, this::onResourcePackFontChanged));

        int btnW = Math.min(98, (totalW - 12) / 3);
        int rowW = btnW * 3 + 12;
        int btnX = (width - rowW) / 2;
        int btnY = height - 25;

        resetBtn = addRenderableWidget(new PrButton(241, btnX, btnY, btnW,
                Component.translatable("pr.options.fonts.reset"), b -> resetToDefault()));
        resetBtn.setTooltipKey("pr.options.fonts.reset");
        applyBtn = addRenderableWidget(new PrButton(242, btnX + btnW + 6, btnY, btnW,
                Component.translatable("pr.options.fonts.apply"), b -> applySelected()));
        addRenderableWidget(new PrButton(200, btnX + (btnW + 6) * 2, btnY, btnW,
                CommonComponents.GUI_DONE, b -> onClose()));

        startFontScan();
        updateActionButtons();
    }

    private void startFontScan() {
        var future = PrSystemFonts.loadAsync();
        if (future.isDone()) {
            onFontsLoaded(future.join());
        } else {
            scanning = true;
            future.thenAccept(fonts -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null) {
                    mc.execute(() -> {
                        if (mc.gui.screen() == this) {
                            onFontsLoaded(fonts);
                        }
                    });
                }
            });
        }
    }

    private void onFontsLoaded(List<PrSystemFont> fonts) {
        allFonts = fonts;
        scanning = false;
        rebuildFilteredList(true);
    }

    private void onFilterChanged(String query) {
        filterText = query == null ? "" : query;
        rebuildFilteredList(false);
    }

    private void rebuildFilteredList(boolean selectActive) {
        String selectedFamilyBefore = getSelectedFont() != null ? getSelectedFont().family() : null;
        String needle = filterText.trim().toLowerCase(Locale.ROOT);
        List<PrSystemFont> next = new ArrayList<>();
        for (PrSystemFont f : allFonts) {
            if (needle.isEmpty() || f.family().toLowerCase(Locale.ROOT).contains(needle)) {
                next.add(f);
            }
        }
        filteredFonts = next;

        int contentH = filteredFonts.size() * ROW_HEIGHT;
        maxScrollPx = Math.max(0, contentH - listH);
        scrollPx = Math.clamp(scrollPx, 0, maxScrollPx);

        String targetFamily = selectActive && !PryzmaConfig.prSystemFont.isEmpty()
                ? PryzmaConfig.prSystemFont
                : selectedFamilyBefore;
        selectedIndex = -1;
        if (targetFamily != null && !targetFamily.isEmpty()) {
            for (int i = 0; i < filteredFonts.size(); i++) {
                if (filteredFonts.get(i).family().equalsIgnoreCase(targetFamily)) {
                    selectedIndex = i;
                    if (selectActive) {
                        ensureVisible(i);
                    }
                    break;
                }
            }
        }
        rebuildPreviewFont(getSelectedFont());
        updateActionButtons();
    }

    private PrSystemFont getSelectedFont() {
        return (selectedIndex >= 0 && selectedIndex < filteredFonts.size()) ? filteredFonts.get(selectedIndex) : null;
    }

    private void selectIndex(int idx) {
        if (idx < 0 || idx >= filteredFonts.size()) {
            return;
        }
        selectedIndex = idx;
        ensureVisible(idx);
        rebuildPreviewFont(filteredFonts.get(idx));
        updateActionButtons();
    }

    private void ensureVisible(int idx) {
        int rowTop = idx * ROW_HEIGHT;
        int rowBottom = rowTop + ROW_HEIGHT;
        if (rowTop < scrollPx) {
            scrollPx = rowTop;
        } else if (rowBottom > scrollPx + listH) {
            scrollPx = Math.min(maxScrollPx, rowBottom - listH);
        }
    }

    private boolean isSystemSelectionLocked() {
        return PryzmaConfig.prCustomFonts;
    }

    private void onResourcePackFontChanged() {
        PryzmaConfig.save();
        if (resourcePackFontBtn != null) {
            resourcePackFontBtn.refresh();
        }
        if (isSystemSelectionLocked()) {
            draggingScrollbar = false;
        }
        updateActionButtons();
    }

    private void applySelected() {
        if (isSystemSelectionLocked()) {
            return;
        }
        PrSystemFont chosen = getSelectedFont();
        if (chosen == null) {
            return;
        }
        if (!chosen.family().equalsIgnoreCase(PryzmaConfig.prSystemFont)) {
            PryzmaConfig.prSystemFont = chosen.family();
            PryzmaConfig.save();
            PrFontUtils.reloadFonts();
        }
        updateActionButtons();
    }

    private void resetToDefault() {
        boolean changed = !PryzmaConfig.prSystemFont.isEmpty() || PryzmaConfig.prCustomFonts;
        PryzmaConfig.prSystemFont = "";
        PryzmaConfig.prCustomFonts = false;
        selectedIndex = -1;
        closePreviewResources();
        previewedFamily = null;
        previewFailed = false;
        if (resourcePackFontBtn != null) {
            resourcePackFontBtn.refresh();
        }
        if (changed) {
            PryzmaConfig.save();
            PrFontUtils.reloadFonts();
        }
        updateActionButtons();
    }

    private void updateActionButtons() {
        boolean locked = isSystemSelectionLocked();
        if (filterBox != null) {
            filterBox.active = !locked;
            filterBox.setEditable(!locked);
            if (locked && filterBox.isFocused()) {
                filterBox.setFocused(false);
                if (getFocused() == filterBox) {
                    setFocused(null);
                }
            }
        }
        if (resetBtn != null) {
            resetBtn.active = !PryzmaConfig.prSystemFont.isEmpty() || selectedIndex >= 0 || PryzmaConfig.prCustomFonts;
        }
        if (applyBtn != null) {
            PrSystemFont chosen = getSelectedFont();
            applyBtn.active = !locked && chosen != null && !chosen.family().equalsIgnoreCase(PryzmaConfig.prSystemFont);
            applyBtn.setTooltipKey(locked ? "pr.options.fonts.locked" : null);
        }
    }

    /** Programmatic helper for dev self-test automation. */
    public boolean selectAndApplyByName(String familyPrefix) {
        if (isSystemSelectionLocked()) {
            return false;
        }
        if (scanning) {
            onFontsLoaded(PrSystemFonts.getFonts());
        }
        String needle = familyPrefix.toLowerCase(Locale.ROOT);
        for (int i = 0; i < filteredFonts.size(); i++) {
            if (filteredFonts.get(i).family().toLowerCase(Locale.ROOT).startsWith(needle)) {
                selectIndex(i);
                applySelected();
                return true;
            }
        }
        return false;
    }

    /** Programmatic helper for dev self-test automation. */
    public void resetFontFromTest() {
        resetToDefault();
    }

    /** Programmatic helper for dev self-test automation. */
    public void setResourcePackFontFromTest(boolean enabled) {
        if (PryzmaConfig.prCustomFonts != enabled) {
            PryzmaConfig.prCustomFonts = enabled;
            PrFontUtils.reloadFonts();
            onResourcePackFontChanged();
        }
    }

    private void rebuildPreviewFont(PrSystemFont target) {
        if (target == null) {
            closePreviewResources();
            previewedFamily = null;
            previewedGuiScale = -1;
            previewFailed = false;
            return;
        }
        String lang = minecraft != null && minecraft.options != null ? minecraft.options.languageCode : "";
        int guiScale = minecraft != null && minecraft.getWindow() != null ? minecraft.getWindow().getGuiScale() : -1;
        if (target.family().equals(previewedFamily) && lang.equals(previewedLang)
                && guiScale == previewedGuiScale && previewFont != null) {
            return;
        }
        closePreviewResources();
        previewedFamily = target.family();
        previewedLang = lang;
        previewedGuiScale = guiScale;
        previewFailed = false;

        try {
            IntSet previewCodepoints = collectPreviewCodepoints(target.family());
            GlyphProvider provider = PrSystemFontProvider.load(target, previewCodepoints);
            GlyphStitcher stitcher = new GlyphStitcher(minecraft.getTextureManager(), PREVIEW_FONT_ID);
            FontSet set = new FontSet(stitcher);
            set.reload(List.of(
                    new GlyphProvider.Conditional(provider, FontOption.Filter.ALWAYS_PASS),
                    new GlyphProvider.Conditional(new AllMissingGlyphProvider(), FontOption.Filter.ALWAYS_PASS)
            ), Set.of());

            this.previewProvider = provider;
            this.previewFontSet = set;
            this.previewFont = new Font(new Font.Provider() {
                @Override
                public GlyphSource glyphs(FontDescription fontDesc) {
                    return set.source(false);
                }

                @Override
                public EffectGlyph effect() {
                    return set.whiteGlyph();
                }
            });
        } catch (IOException | RuntimeException e) {
            Pryzma.LOGGER.warn("Preview failed for system font '{}'", target.family(), e);
            closePreviewResources();
            previewFailed = true;
        }
    }

    private IntSet collectPreviewCodepoints(String fontName) {
        IntSet set = new IntOpenHashSet(256);
        // Include full printable ASCII + section sign (§) so §0..§f and live §k obfuscation cycle rich glyphs.
        for (int cp = 0x20; cp <= 0x7E; cp++) {
            set.add(cp);
        }
        set.add('\u00A7');
        set.add('\u00B7');
        addChars(set, fontName);
        addChars(set, previewSampleLine1());
        addChars(set, previewSampleLine2());
        addChars(set, previewButtonLabel());
        addChars(set, previewGuiBody());
        return set;
    }

    private static void addChars(IntSet set, String text) {
        if (text != null) {
            text.codePoints().forEach(set::add);
        }
    }

    private void closePreviewResources() {
        previewFont = null;
        if (previewFontSet != null) {
            previewFontSet.close();
            previewFontSet = null;
        }
        if (previewProvider != null) {
            previewProvider.close();
            previewProvider = null;
        }
    }

    @Override
    public void removed() {
        super.removed();
        closePreviewResources();
    }

    @Override
    public void onClose() {
        closePreviewResources();
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!isSystemSelectionLocked()
                && mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH && maxScrollPx > 0) {
            scrollPx = Math.clamp(scrollPx - (int) Math.round(scrollY * ROW_HEIGHT * 2), 0, maxScrollPx);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x();
        double my = event.y();
        if (!isSystemSelectionLocked()
                && event.button() == InputConstants.MOUSE_BUTTON_LEFT
                && mx >= listX && mx <= listX + listW && my >= listY && my <= listY + listH) {
            int barX = listX + listW - 6;
            if (maxScrollPx > 0 && mx >= barX) {
                draggingScrollbar = true;
                updateScrollFromMouse(my);
                return true;
            }
            int row = ((int) my - listY + scrollPx) / ROW_HEIGHT;
            if (row >= 0 && row < filteredFonts.size()) {
                long now = System.currentTimeMillis();
                boolean isDouble = doubleClick || (row == lastClickIndex && (now - lastClickTime) <= DOUBLE_CLICK_MS);
                lastClickIndex = row;
                lastClickTime = now;
                selectIndex(row);
                if (isDouble) {
                    applySelected();
                }
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (!isSystemSelectionLocked() && draggingScrollbar && maxScrollPx > 0) {
            updateScrollFromMouse(event.y());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingScrollbar = false;
        return super.mouseReleased(event);
    }

    private void updateScrollFromMouse(double mouseY) {
        double ratio = Math.clamp((mouseY - listY) / Math.max(1.0, (double) listH), 0.0, 1.0);
        scrollPx = (int) Math.round(ratio * maxScrollPx);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape()) {
            onClose();
            return true;
        }
        if (!isSystemSelectionLocked()) {
            if (event.key() == InputConstants.KEY_DOWN && !filteredFonts.isEmpty()) {
                selectIndex(Math.min(filteredFonts.size() - 1, Math.max(0, selectedIndex + 1)));
                return true;
            }
            if (event.key() == InputConstants.KEY_UP && !filteredFonts.isEmpty()) {
                selectIndex(Math.max(0, selectedIndex <= 0 ? 0 : selectedIndex - 1));
                return true;
            }
            if (event.isConfirmation() && getSelectedFont() != null && !filterBox.isFocused()) {
                applySelected();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        g.fill(0, 0, width, 30, STRIP_VEIL);
        g.fill(0, height - 28, width, height, STRIP_VEIL);
        super.extractRenderState(g);

        // Header title & active font status
        g.centeredText(font, title, width / 2, 5, COLOR_TEXT_BRIGHT);
        drawActiveStatus(g);

        // Left: system fonts list (dimmed & locked while Resourcepack Font is ON)
        renderFontList(g, g.mouseX(), g.mouseY());

        // Right: live 3-context preview (Transparent / Button / GUI)
        renderPreviewPanel(g);

        // Native Pryzma tooltips for Resourcepack Font, Reset Font, and locked selection notice
        renderTooltips(g, g.mouseX(), g.mouseY());
    }

    private void renderTooltips(GuiGraphicsExtractor g, int mx, int my) {
        String key = null;
        if (isHoveredWidget(resourcePackFontBtn, mx, my)) {
            key = resourcePackFontBtn.tooltipKey();
        } else if (isHoveredWidget(resetBtn, mx, my)) {
            key = "pr.options.fonts.reset";
        } else if (isSystemSelectionLocked()
                && (isHoveredWidget(applyBtn, mx, my)
                        || isHoveredWidget(filterBox, mx, my)
                        || (mx >= listX && mx < listX + listW && my >= listY && my < listY + listH))) {
            key = "pr.options.fonts.locked";
        }
        tooltips.renderKey(g, mx, my, key, null);
    }

    private static boolean isHoveredWidget(net.minecraft.client.gui.components.AbstractWidget w, int mx, int my) {
        return w != null && w.isVisible()
                && mx >= w.getX() && mx < w.getX() + w.getWidth()
                && my >= w.getY() && my < w.getY() + w.getHeight();
    }

    private void drawActiveStatus(GuiGraphicsExtractor g) {
        boolean packOverride = PryzmaConfig.prCustomFonts
                && PrFontUtils.hasResourcePackDefaultFont(minecraft.getResourceManager());
        String status;
        int color;
        if (packOverride) {
            status = I18n.get("pr.options.fonts.status.packOverride");
            color = COLOR_SKY;
        } else if (!PryzmaConfig.prSystemFont.isEmpty()) {
            status = I18n.get("pr.options.fonts.status.active", PryzmaConfig.prSystemFont);
            color = COLOR_AMBER;
        } else {
            status = I18n.get("pr.options.fonts.status.default");
            color = COLOR_MUTED;
        }
        g.centeredText(font, trimToWidth(font, status, width - 12), width / 2, 17, color);
    }

    private void renderFontList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        boolean locked = isSystemSelectionLocked();
        g.fill(listX, listY, listX + listW, listY + listH, locked ? LIST_BG_LOCKED : LIST_BG);
        drawBorder(g, listX, listY, listW, listH, locked ? LIST_BORDER_LOCKED : LIST_BORDER);

        if (scanning) {
            g.centeredText(font, Component.translatable("pr.options.fonts.scanning"), listX + listW / 2, listY + listH / 2 - 4, COLOR_MUTED);
            return;
        }
        if (filteredFonts.isEmpty()) {
            g.centeredText(font, Component.translatable("pr.options.fonts.empty"), listX + listW / 2, listY + listH / 2 - 4, COLOR_MUTED);
            return;
        }

        String langCode = minecraft.options.languageCode;
        int textMaxW = listW - (maxScrollPx > 0 ? 14 : 8);

        g.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);
        int firstRow = Math.max(0, scrollPx / ROW_HEIGHT);
        int lastRow = Math.min(filteredFonts.size() - 1, (scrollPx + listH) / ROW_HEIGHT + 1);

        for (int i = firstRow; i <= lastRow; i++) {
            int rowY = listY + i * ROW_HEIGHT - scrollPx;
            PrSystemFont entry = filteredFonts.get(i);
            boolean isSelected = (i == selectedIndex);
            boolean isActive = entry.family().equalsIgnoreCase(PryzmaConfig.prSystemFont);
            boolean hovered = !locked
                    && mouseX >= listX + 1 && mouseX < listX + listW - (maxScrollPx > 0 ? 7 : 1)
                    && mouseY >= Math.max(listY + 1, rowY) && mouseY < Math.min(listY + listH - 1, rowY + ROW_HEIGHT);

            if (isSelected) {
                g.fill(listX + 1, rowY, listX + listW - 1, rowY + ROW_HEIGHT, locked ? ROW_SELECTED_LOCKED : ROW_SELECTED);
            } else if (hovered) {
                g.fill(listX + 1, rowY, listX + listW - 1, rowY + ROW_HEIGHT, ROW_HOVER);
            }

            boolean langOk = entry.supportsLanguage(langCode);
            int labelLimit = langOk ? textMaxW : Math.max(40, textMaxW - 22);
            String label = trimToWidth(font, entry.family(), labelLimit);
            int textColor = locked
                    ? COLOR_TEXT_LOCKED
                    : (isActive ? COLOR_AMBER : (isSelected ? COLOR_TEXT_BRIGHT : COLOR_TEXT));
            g.text(font, label, listX + 5, rowY + 3, textColor, !locked);

            if (!langOk) {
                String badge = "ABC";
                int bw = font.width(badge);
                g.text(font, badge, listX + listW - (maxScrollPx > 0 ? 9 : 4) - bw, rowY + 3,
                        locked ? 0xFF4F5861 : 0xFF7B8B9A, false);
            }
        }
        g.disableScissor();

        if (maxScrollPx > 0) {
            int trackX = listX + listW - 5;
            int trackTop = listY + 2;
            int trackH = Math.max(10, listH - 4);
            g.fill(trackX, trackTop, trackX + 3, trackTop + trackH, 0x44000000);
            int totalH = filteredFonts.size() * ROW_HEIGHT;
            int thumbH = Math.max(16, (int) ((long) trackH * listH / Math.max(1, totalH)));
            int thumbY = trackTop + (int) ((long) (trackH - thumbH) * scrollPx / Math.max(1, maxScrollPx));
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, locked ? 0x555E6A76 : 0xCC9ABBD1);
        }

        if (locked) {
            g.fill(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1, 0x44060A10);
            int bannerH = 22;
            int bannerW = Math.max(80, listW - 6);
            int bannerX = listX + (listW - bannerW) / 2;
            int bannerY = listY + (listH - bannerH) / 2;
            g.fill(bannerX, bannerY, bannerX + bannerW, bannerY + bannerH, LOCK_BANNER_BG);
            drawBorder(g, bannerX, bannerY, bannerW, bannerH, LOCK_BANNER_BORDER);
            String lockText = trimToWidth(font, I18n.get("pr.options.fonts.lockedBanner"), bannerW - 6);
            g.centeredText(font, lockText, listX + listW / 2, bannerY + 7, COLOR_MUTED);
        }
    }

    private void renderPreviewPanel(GuiGraphicsExtractor g) {
        boolean locked = isSystemSelectionLocked();
        boolean packOverride = locked && PrFontUtils.hasResourcePackDefaultFont(minecraft.getResourceManager());
        PrSystemFont chosen = locked ? null : getSelectedFont();
        String currentLang = minecraft.options.languageCode;
        int currentGuiScale = minecraft.getWindow() != null ? minecraft.getWindow().getGuiScale() : -1;
        if (chosen != null && (!currentLang.equals(previewedLang) || currentGuiScale != previewedGuiScale)) {
            rebuildPreviewFont(chosen);
            if (resourcePackFontBtn != null) {
                resourcePackFontBtn.refresh();
            }
        }
        Font sampleFont = (!locked && previewFont != null && !previewFailed) ? previewFont : this.font;
        String previewName;
        if (packOverride) {
            previewName = I18n.get("pr.options.CUSTOM_FONTS");
        } else if (chosen != null) {
            previewName = chosen.family();
        } else if (!PryzmaConfig.prSystemFont.isEmpty()) {
            previewName = PryzmaConfig.prSystemFont;
        } else {
            previewName = I18n.get("pr.options.fonts.defaultName");
        }

        int prevBottom = prevY + prevH;
        int y = prevY;
        boolean ultraCompact = prevH < 125;

        // Subtle section header separating the interactive toggle above from the live preview below
        if (!ultraCompact) {
            String previewHeading = I18n.get("pr.options.fonts.preview.title");
            int headingW = font.width(previewHeading);
            g.text(font, trimToWidth(font, previewHeading, prevW), prevX, y, COLOR_MUTED, true);
            int ruleX = prevX + headingW + 6;
            if (ruleX < prevX + prevW - 8) {
                g.fill(ruleX, y + 4, prevX + prevW, y + 5, 0x447CCEF0);
            }
            y += 10;
        }

        // 1. Transparent background preview (HUD / chat over live world)
        String transLabel = I18n.get("pr.options.fonts.preview.transparent");
        g.text(font, trimToWidth(font, transLabel, prevW), prevX, y, COLOR_SKY, true);
        if (chosen != null && !chosen.supportsLanguage(minecraft.options.languageCode)) {
            String note = I18n.get("pr.options.fonts.partialScript");
            int nw = font.width(note);
            if (prevW - nw > font.width(transLabel) + 8) {
                g.text(font, note, prevX + prevW - nw, y, COLOR_AMBER, true);
            }
        }
        y += 9;

        // Allow two-line wrap for authentic OS pangrams whenever vertical space still leaves >= 62 px for the GUI card.
        String sample1 = previewSampleLine1();
        List<FormattedCharSequence> wrappedSample = sampleFont.split(Component.literal(sample1), Math.max(24, prevW));
        boolean allowTwoLinePangram = wrappedSample.size() > 1 && (prevBottom - (y + 18 + 10 + 9 + 22 + 9)) >= 62;
        if (allowTwoLinePangram) {
            g.text(sampleFont, wrappedSample.get(0), prevX, y, COLOR_TEXT_BRIGHT, true);
            y += 9;
            if (wrappedSample.size() == 2) {
                g.text(sampleFont, wrappedSample.get(1), prevX, y, COLOR_TEXT_BRIGHT, true);
            } else {
                // Trim tail cleanly when a very narrow panel splits a long pangram into 3+ lines.
                String firstPart = sampleFont.plainSubstrByWidth(sample1, Math.max(24, prevW));
                String rest = sample1.substring(Math.min(sample1.length(), firstPart.length())).trim();
                g.text(sampleFont, trimToWidth(sampleFont, rest, prevW), prevX, y, COLOR_TEXT_BRIGHT, true);
            }
            y += 9;
            g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine2(), prevW), prevX, y, COLOR_TEXT, true);
            y += 10;
        } else {
            g.text(sampleFont, trimToWidth(sampleFont, sample1, prevW), prevX, y, COLOR_TEXT_BRIGHT, true);
            y += 9;
            g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine2(), prevW), prevX, y, COLOR_TEXT, true);
            y += ultraCompact ? 10 : 11;
        }

        // 2. Vanilla button preview (exact 20 px 9-slice widget)
        if (y + 29 <= prevBottom) {
            g.text(font, trimToWidth(font, I18n.get("pr.options.fonts.preview.button"), prevW), prevX, y, COLOR_SKY, true);
            y += 9;
            int btnY = y;
            g.blitSprite(GuiPipeline.TEXTURED, BUTTON_SPRITE, prevX, btnY, prevW, 20);
            String btnText = trimToWidth(sampleFont, previewButtonLabel(), prevW - 10);
            int btnTextW = sampleFont.width(btnText);
            g.text(sampleFont, btnText, prevX + (prevW - btnTextW) / 2, btnY + 6, COLOR_TEXT_BRIGHT, true);
            y += ultraCompact ? 21 : 22;
        }

        // 3. Framed GUI panel preview (tooltip / inventory card) — strictly clamped & scissored inside prevBottom
        int remaining = prevBottom - y;
        if (remaining < 24) {
            return;
        }
        g.text(font, trimToWidth(font, I18n.get("pr.options.fonts.preview.gui"), prevW), prevX, y, COLOR_SKY, true);
        y += 9;
        int panelH = prevBottom - y;
        if (panelH < 15) {
            return;
        }
        g.fill(prevX, y, prevX + prevW, y + panelH, GUI_PANEL_BG);
        drawBorder(g, prevX, y, prevW, panelH, GUI_PANEL_BORDER);
        g.fill(prevX + 1, y + 1, prevX + prevW - 1, y + 2, 0x887CCEF0);

        int innerPad = prevW < 190 ? 5 : 7;
        int innerX = prevX + innerPad;
        int innerW = Math.max(16, prevW - innerPad * 2);
        boolean tightCard = panelH <= 66;
        int ty = y + (tightCard ? 4 : 5);
        int panelBottom = y + panelH - 2;

        g.enableScissor(prevX + 1, y + 1, prevX + prevW - 1, y + panelH - 1);
        g.text(sampleFont, trimToWidth(sampleFont, previewName, innerW), innerX, ty, COLOR_AMBER, true);
        ty += tightCard ? 9 : 10;

        // When vertical height is very tight, prioritize the §-color/format showcase over the descriptive line.
        boolean showBody = panelH >= 52;
        if (showBody && ty + 8 <= panelBottom) {
            g.text(sampleFont, trimToWidth(sampleFont, previewGuiBody(), innerW), innerX, ty, 0xFFE8EEF5, true);
            ty += tightCard ? 9 : 10;
        }
        if (panelH >= 40 && ty + 8 <= panelBottom) {
            g.text(sampleFont, trimToWidth(sampleFont, "0123456789  +-*/  !?.,:;  ()[]", innerW), innerX, ty, COLOR_MUTED, true);
            ty += tightCard ? 10 : 11;
        }

        FormattedCharSequence colorsFull = buildMinecraftColorsLine(0, 16, true);
        boolean splitColors = sampleFont.width(colorsFull) > innerW;
        if (splitColors) {
            FormattedCharSequence colorsTight = buildMinecraftColorsLine(0, 16, false);
            if (sampleFont.width(colorsTight) <= innerW) {
                colorsFull = colorsTight;
                splitColors = false;
            }
        }
        int neededForCodes = splitColors ? 20 : 15;
        if (ty + neededForCodes <= panelBottom) {
            g.fill(innerX, ty, innerX + innerW, ty + 1, 0x337CCEF0);
            ty += tightCard ? 2 : 4;
            int blackW = sampleFont.width(literalStyled("\u00A70", Style.EMPTY));
            g.fill(innerX - 1, ty - 1, innerX + blackW + 1, ty + 9, 0x38FFFFFF);
            if (!splitColors) {
                g.text(sampleFont, colorsFull, innerX, ty, 0xFFFFFFFF, true);
                ty += tightCard ? 10 : 11;
            } else {
                g.text(sampleFont, buildMinecraftColorsLine(0, 8, false), innerX, ty, 0xFFFFFFFF, true);
                ty += 9;
                if (ty + 8 <= panelBottom) {
                    g.text(sampleFont, buildMinecraftColorsLine(8, 16, false), innerX, ty, 0xFFFFFFFF, true);
                    ty += 9;
                }
            }
            if (ty + 8 <= panelBottom) {
                FormattedCharSequence fmtLine = buildMinecraftFormatsLine("  ");
                if (sampleFont.width(fmtLine) > innerW) {
                    fmtLine = buildMinecraftFormatsLine(" ");
                }
                g.text(sampleFont, fmtLine, innerX, ty, 0xFFFFFFFF, true);
            }
        }
        g.disableScissor();
    }

    private static FormattedCharSequence buildMinecraftColorsLine(int start, int end, boolean groupGap) {
        final char[] codes = {'0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'};
        List<FormattedCharSequence> parts = new ArrayList<>(end - start + 1);
        for (int i = start; i < end; i++) {
            if (groupGap && i == 8 && start < 8) {
                parts.add(literalStyled(" ", Style.EMPTY));
            }
            ChatFormatting fmt = ChatFormatting.getByCode(codes[i]);
            Style style = fmt != null ? Style.EMPTY.applyFormat(fmt) : Style.EMPTY;
            parts.add(literalStyled("\u00A7" + codes[i], style));
        }
        return FormattedCharSequence.composite(parts);
    }

    private static FormattedCharSequence buildMinecraftFormatsLine(String sep) {
        Style base = Style.EMPTY.applyFormat(ChatFormatting.WHITE);
        Style codeDim = Style.EMPTY.applyFormat(ChatFormatting.GRAY);
        List<FormattedCharSequence> parts = new ArrayList<>(12);
        parts.add(literalStyled("\u00A7lAa", base.withBold(true)));
        parts.add(literalStyled(sep, base));
        parts.add(literalStyled("\u00A7oAa", base.withItalic(true)));
        parts.add(literalStyled(sep, base));
        parts.add(literalStyled("\u00A7nAa", base.withUnderlined(true)));
        parts.add(literalStyled(sep, base));
        parts.add(literalStyled("\u00A7mAa", base.withStrikethrough(true)));
        parts.add(literalStyled(sep, base));
        parts.add(literalStyled("\u00A7k", codeDim));
        parts.add(literalStyled("AaBb", base.withObfuscated(true)));
        return FormattedCharSequence.composite(parts);
    }

    /** Emits codepoints directly with the given style so literal '§' characters are never stripped by legacy parsing. */
    private static FormattedCharSequence literalStyled(String text, Style style) {
        // Feeding Component.literal("§a") strips the section sign before it ever hits the glyph sink; emitting raw codepoints fixes it cleanly.
        return sink -> {
            for (int i = 0; i < text.length(); i++) {
                if (!sink.accept(i, style, text.charAt(i))) {
                    return false;
                }
            }
            return true;
        };
    }

    private String previewSampleLine1() {
        return I18n.get("pr.options.fonts.preview.sample");
    }

    private String previewSampleLine2() {
        int fps = minecraft != null ? minecraft.getFps() : 0;
        return "XYZ: 128, 64, -256  ·  " + fps + " FPS";
    }

    private String previewButtonLabel() {
        return I18n.get("pr.options.fonts.preview.buttonText");
    }

    private String previewGuiBody() {
        return I18n.get("pr.options.fonts.preview.guiBody");
    }

    private static String trimToWidth(Font f, String text, int maxW) {
        if (text == null || maxW <= 0) {
            return "";
        }
        if (f.width(text) <= maxW) {
            return text;
        }
        String ellipsis = "...";
        int limit = Math.max(0, maxW - f.width(ellipsis));
        return f.plainSubstrByWidth(text, limit) + ellipsis;
    }

    private static void drawBorder(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
    }
}
