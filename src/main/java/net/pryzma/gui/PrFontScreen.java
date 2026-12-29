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
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.font.AllMissingGlyphProvider;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.GlyphStitcher;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.FontOptionsScreen;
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
 * Unified Font Settings screen (extends vanilla {@link FontOptionsScreen} for full mod compatibility)
 * combining vanilla Unicode/Japanese glyph toggles with Pryzma's native FreeType OS font picker and live preview.
 */
public final class PrFontScreen extends FontOptionsScreen {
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
    private static final int LOCK_BANNER_BG = 0xF50E1520;
    private static final int LOCK_BANNER_BORDER = 0xAA58738E;

    // Sto3IV caught that the tiny light strip behind §0 looked like a stray band-aid.
    // Turning the old dummy preview button into a real backdrop cycler fixed two eyesores at once,
    // and pulling a real nine-slice GUI surface from the active resource pack means pack users see their actual HUD palette.
    private enum PreviewBackdrop {
        RESOURCE_PACK("pack", 0, 0, 0, COLOR_AMBER, 0xFFE8EEF5, COLOR_MUTED, 0x337CCEF0, true, false),
        DARK("dark", 0xCC121720, 0xFF4A5B6E, 0x887CCEF0, COLOR_AMBER, 0xFFE8EEF5, COLOR_MUTED, 0x337CCEF0, true, false),
        VANILLA("vanilla", 0xFFC6C6C6, 0xFF555555, 0xFFFFFFFF, 0xFF7A4400, 0xFF1F1F1F, 0xFF4A4A4A, 0x55555555, false, true),
        LIGHT("light", 0xFFF4ECDA, 0xFF9E8E72, 0xFFFFFBF0, 0xFF7A4400, 0xFF1E1B16, 0xFF5A5246, 0x558B7B60, false, true);

        final String key;
        final int bg;
        final int border;
        final int topAccent;
        final int titleColor;
        final int bodyColor;
        final int digitsColor;
        final int dividerColor;
        final boolean textShadow;
        final boolean darkFormats;

        PreviewBackdrop(String key, int bg, int border, int topAccent, int titleColor, int bodyColor,
                int digitsColor, int dividerColor, boolean textShadow, boolean darkFormats) {
            this.key = key;
            this.bg = bg;
            this.border = border;
            this.topAccent = topAccent;
            this.titleColor = titleColor;
            this.bodyColor = bodyColor;
            this.digitsColor = digitsColor;
            this.dividerColor = dividerColor;
            this.textShadow = textShadow;
            this.darkFormats = darkFormats;
        }

        PreviewBackdrop next() {
            PreviewBackdrop[] all = values();
            return all[(ordinal() + 1) % all.length];
        }
    }

    private static final int ROW_HEIGHT = 15;

    private final Screen parent;
    private final PrTooltips tooltips = new PrTooltips(this);
    private List<PrSystemFont> allFonts = List.of();
    private List<PrSystemFont> filteredFonts = List.of();
    private boolean scanning = true;

    private EditBox filterBox;
    private String filterText = "";
    private PrOptionButton resourcePackFontBtn;
    private PreviewBackdropButton previewBgBtn;
    private AbstractWidget forceUnicodeBtn;
    private AbstractWidget japaneseGlyphsBtn;
    private PrButton resetBtn;
    private PrPackGuiBackdrop packBackdrop;
    private PreviewBackdrop previewBackdrop = null;
    private boolean lastForceUnicode;
    private String lastScreenLang = "";

    private int selectedIndex = -1;
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private boolean draggingScrollbar = false;

    // Layout bounds computed in init()
    private int listX, listY, listW, listH;
    private int prevX, prevY, prevW, prevH;
    private int previewBtnY;
    private int previewGuiTopY;
    private boolean previewAllowTwoLine;
    private List<FormattedCharSequence> previewWrappedSample = List.of();

    // Live isolated FreeType preview font (rebuilt only when highlighted entry, UI language, or GUI scale changes)
    private String previewedFamily = null;
    private String previewedLang = null;
    private int previewedGuiScale = -1;
    private FontSet previewFontSet;
    private GlyphProvider previewProvider;
    private Font previewFont;
    private boolean previewFailed = false;

    public PrFontScreen(Screen parent) {
        super(parent, Minecraft.getInstance().options);
        this.parent = parent;
    }

    private int footerButtonY() {
        if (height <= 204) {
            return height - 24;
        }
        return height >= 250 ? height - 29 : height - 27;
    }

    private int footerVeilTopY() {
        return footerButtonY() - (height <= 204 ? 3 : 5);
    }

    @Override
    protected void init() {
        ensurePackBackdropLoaded();
        if (previewBackdrop == null) {
            previewBackdrop = (packBackdrop != null && packBackdrop.isCustomPack())
                    ? PreviewBackdrop.RESOURCE_PACK
                    : PreviewBackdrop.DARK;
        }

        boolean tinyH = height <= 204;
        int top = tinyH ? 28 : 34;
        int bottom = footerVeilTopY() - 2;
        int margin = width <= 340 ? 6 : 10;
        int totalW = Math.min(Math.max(200, width - margin * 2), 520);
        int startX = (width - totalW) / 2;
        int gap = totalW < 340 ? 6 : 10;
        boolean narrow = totalW < 340;

        listW = Math.max(narrow ? 92 : 148, (int) (totalW * (narrow ? 0.39f : 0.43f)));
        listX = startX;
        int topControlH = 20;
        int vanillaBtnH = 20;
        int vanillaGap = tinyH ? 2 : 3;
        int jpY = bottom - vanillaBtnH;
        int unicodeY = jpY - vanillaBtnH - vanillaGap;
        listY = top + topControlH + 4;
        listH = Math.max(30, unicodeY - 3 - listY);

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

        // Vanilla Font Settings toggles live cleanly under the OS font list so the live preview keeps every pixel of height.
        forceUnicodeBtn = addRenderableWidget(
                minecraft.options.forceUnicodeFont().createButton(minecraft.options, listX, unicodeY, listW));
        forceUnicodeBtn.setTooltip(null);
        japaneseGlyphsBtn = addRenderableWidget(
                minecraft.options.japaneseGlyphVariants().createButton(minecraft.options, listX, jpY, listW));
        japaneseGlyphsBtn.setTooltip(null);

        resourcePackFontBtn = addRenderableWidget(
                new PrOptionButton(prevX, top, prevW, PrOptions.CUSTOM_FONTS, this::onResourcePackFontChanged));

        // Live button widget: renders its own label in the previewed font while cycling the GUI preview backdrop.
        previewBgBtn = addRenderableWidget(new PreviewBackdropButton(prevX, prevY, prevW));

        int footerGap = narrow ? 6 : 10;
        int btnW = Math.min(150, (totalW - footerGap) / 2);
        int rowW = btnW * 2 + footerGap;
        int btnX = (width - rowW) / 2;
        int btnY = footerButtonY();

        resetBtn = addRenderableWidget(new PrButton(241, btnX, btnY, btnW,
                Component.translatable("pr.options.fonts.reset"), b -> resetToDefault()));
        resetBtn.setTooltipKey("pr.options.fonts.reset");
        addRenderableWidget(new PrButton(200, btnX + btnW + footerGap, btnY, btnW,
                CommonComponents.GUI_DONE, b -> onClose()));

        lastForceUnicode = isForceUnicodeLocked();
        lastScreenLang = minecraft.options.languageCode;
        startFontScan();
        updateActionButtons();
        layoutPreviewMetrics();
    }

    @Override
    protected void repositionElements() {
        // Learned this the hard way: leaving this empty after extending FontOptionsScreen froze the old 427x240 layout
        // right on top of a 320x180 Force Unicode rescale. Never skip rebuildWidgets() here.
        rebuildWidgets();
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

    private void selectAndApplyIndex(int idx) {
        if (idx < 0 || idx >= filteredFonts.size()) {
            return;
        }
        selectedIndex = idx;
        ensureVisible(idx);
        PrSystemFont chosen = filteredFonts.get(idx);
        rebuildPreviewFont(chosen);
        if (!isSystemSelectionLocked() && !chosen.family().equalsIgnoreCase(PryzmaConfig.prSystemFont)) {
            PryzmaConfig.prSystemFont = chosen.family();
            PryzmaConfig.save();
            PrFontUtils.reloadFonts();
        }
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

    private boolean isForceUnicodeLocked() {
        return minecraft != null && minecraft.options != null
                && Boolean.TRUE.equals(minecraft.options.forceUnicodeFont().get());
    }

    private boolean isSystemSelectionLocked() {
        return isForceUnicodeLocked() || PryzmaConfig.prCustomFonts;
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

    private void syncForceUnicodeChange() {
        String currentLang = minecraft != null && minecraft.options != null ? minecraft.options.languageCode : "";
        if (!currentLang.equals(lastScreenLang)) {
            lastScreenLang = currentLang;
            if (resourcePackFontBtn != null) {
                resourcePackFontBtn.refresh();
            }
            if (previewBgBtn != null) {
                previewBgBtn.setMessage(previewBackdropButtonText());
            }
        }
        boolean nowUnicode = isForceUnicodeLocked();
        if (nowUnicode == lastForceUnicode) {
            return;
        }
        lastForceUnicode = nowUnicode;
        if (nowUnicode) {
            draggingScrollbar = false;
        }
        if (PryzmaConfig.prCustomFonts) {
            PrFontUtils.reloadFonts();
        }
        rebuildWidgets();
    }

    private void ensurePackBackdropLoaded() {
        if (packBackdrop == null && minecraft != null) {
            packBackdrop = PrPackGuiBackdrop.load(minecraft.getResourceManager());
        }
    }

    private void resetToDefault() {
        boolean unicodeWasOn = isForceUnicodeLocked();
        boolean changed = !PryzmaConfig.prSystemFont.isEmpty() || PryzmaConfig.prCustomFonts;
        PryzmaConfig.prSystemFont = "";
        PryzmaConfig.prCustomFonts = false;
        selectedIndex = -1;
        closePreviewResources();
        previewedFamily = null;
        previewedGuiScale = -1;
        previewFailed = false;
        if (unicodeWasOn) {
            minecraft.options.forceUnicodeFont().set(false);
            minecraft.options.save();
            lastForceUnicode = false;
        }
        if (resourcePackFontBtn != null) {
            resourcePackFontBtn.refresh();
        }
        if (changed || unicodeWasOn) {
            PryzmaConfig.save();
            PrFontUtils.reloadFonts();
        }
        if (unicodeWasOn) {
            // Yes, toggling Force Unicode already triggers resizeDisplay() on auto-scale windows,
            // but fixed GUI scales don't resize at all — rebuildWidgets() keeps the button label from staying stuck on ON.
            rebuildWidgets();
            return;
        }
        updateActionButtons();
    }

    private void updateActionButtons() {
        boolean unicodeLocked = isForceUnicodeLocked();
        boolean locked = unicodeLocked || PryzmaConfig.prCustomFonts;
        if (resourcePackFontBtn != null) {
            // Force Unicode overrides both OS fonts and resource pack fonts, so lock the Resourcepack toggle too.
            resourcePackFontBtn.active = !unicodeLocked;
        }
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
            resetBtn.active = !PryzmaConfig.prSystemFont.isEmpty()
                    || selectedIndex >= 0
                    || PryzmaConfig.prCustomFonts
                    || unicodeLocked;
        }
    }

    /** Selects and immediately applies the first discovered font family matching {@code familyPrefix}. */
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
                selectAndApplyIndex(i);
                return true;
            }
        }
        return false;
    }

    /** Switches the preview panel backdrop mode by key ({@code dark}, {@code vanilla}, or {@code pack}). */
    public void selectPreviewBackdrop(String key) {
        for (PreviewBackdrop bd : PreviewBackdrop.values()) {
            if (bd.key.equalsIgnoreCase(key)) {
                previewBackdrop = bd;
                if (previewBgBtn != null) {
                    previewBgBtn.setMessage(previewBackdropButtonText());
                }
                return;
            }
        }
    }

    /** Resets system font, resource-pack font priority, and Force Unicode back to defaults. */
    public void resetFontSelection() {
        resetToDefault();
    }

    /** Toggles resource-pack font priority and triggers an immediate font manager reload. */
    public void setResourcePackFont(boolean enabled) {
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
        for (PreviewBackdrop mode : PreviewBackdrop.values()) {
            addChars(set, I18n.get("pr.options.fonts.preview.bg", I18n.get("pr.options.fonts.preview.bg." + mode.key)));
        }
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
        PryzmaConfig.save();
        closePreviewResources();
        packBackdrop = null;
    }

    @Override
    public void onClose() {
        closePreviewResources();
        packBackdrop = null;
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
                selectAndApplyIndex(row);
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
                selectAndApplyIndex(Math.min(filteredFonts.size() - 1, Math.max(0, selectedIndex + 1)));
                return true;
            }
            if (event.key() == InputConstants.KEY_UP && !filteredFonts.isEmpty()) {
                selectAndApplyIndex(Math.max(0, selectedIndex <= 0 ? 0 : selectedIndex - 1));
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        syncForceUnicodeChange();
        syncPreviewFontState();
        layoutPreviewMetrics();
        boolean tinyH = height <= 204;
        g.fill(0, 0, width, tinyH ? 25 : 30, STRIP_VEIL);
        g.fill(0, footerVeilTopY(), width, height, STRIP_VEIL);
        if (forceUnicodeBtn != null) {
            forceUnicodeBtn.setTooltip(null);
        }
        if (japaneseGlyphsBtn != null) {
            japaneseGlyphsBtn.setTooltip(null);
        }
        super.extractRenderState(g);

        // Header title & active font status
        g.centeredText(font, title, width / 2, tinyH ? 3 : 5, COLOR_TEXT_BRIGHT);
        drawActiveStatus(g, tinyH ? 14 : 17);

        // Left: system fonts list (dimmed & locked while Force Unicode or Resourcepack Font is ON)
        renderFontList(g, g.mouseX(), g.mouseY());

        // Right: live preview (Transparent / interactive Backdrop Button / framed GUI card)
        renderPreviewPanel(g);

        // Native Pryzma tooltips for Resourcepack Font, Reset Font, Preview Backdrop, and locked selection notice
        renderTooltips(g, g.mouseX(), g.mouseY());
    }

    private void renderTooltips(GuiGraphicsExtractor g, int mx, int my) {
        boolean unicodeLocked = isForceUnicodeLocked();
        String key = null;
        if (isHoveredWidget(japaneseGlyphsBtn, mx, my)) {
            key = "options.japaneseGlyphVariants";
        } else if (isHoveredWidget(forceUnicodeBtn, mx, my)) {
            key = null;
        } else if (isHoveredWidget(resourcePackFontBtn, mx, my)) {
            key = unicodeLocked ? "pr.options.fonts.lockedUnicode" : resourcePackFontBtn.tooltipKey();
        } else if (isHoveredWidget(previewBgBtn, mx, my)) {
            key = "pr.options.fonts.preview.bg";
        } else if (isHoveredWidget(resetBtn, mx, my)) {
            key = "pr.options.fonts.reset";
        } else if (isSystemSelectionLocked()
                && (isHoveredWidget(filterBox, mx, my)
                        || (mx >= listX && mx < listX + listW && my >= listY && my < listY + listH))) {
            key = unicodeLocked ? "pr.options.fonts.lockedUnicode" : "pr.options.fonts.locked";
        }
        tooltips.renderKey(g, mx, my, key, null);
    }

    private static boolean isHoveredWidget(AbstractWidget w, int mx, int my) {
        return w != null && w.isVisible()
                && mx >= w.getX() && mx < w.getX() + w.getWidth()
                && my >= w.getY() && my < w.getY() + w.getHeight();
    }

    private void drawActiveStatus(GuiGraphicsExtractor g, int statusY) {
        boolean unicodeOverride = isForceUnicodeLocked();
        boolean packOverride = !unicodeOverride && PryzmaConfig.prCustomFonts
                && PrFontUtils.hasResourcePackDefaultFont(minecraft.getResourceManager());
        String status;
        int color;
        if (unicodeOverride) {
            status = I18n.get("pr.options.fonts.status.unicodeOverride");
            color = COLOR_SKY;
        } else if (packOverride) {
            status = I18n.get("pr.options.fonts.status.packOverride");
            color = COLOR_SKY;
        } else if (!PryzmaConfig.prSystemFont.isEmpty()) {
            status = I18n.get("pr.options.fonts.status.active", PryzmaConfig.prSystemFont);
            color = COLOR_AMBER;
        } else {
            status = I18n.get("pr.options.fonts.status.default");
            color = COLOR_MUTED;
        }
        g.centeredText(font, trimToWidth(font, status, width - 12), width / 2, statusY, color);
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
            String bannerKey = isForceUnicodeLocked() ? "pr.options.fonts.lockedUnicodeBanner" : "pr.options.fonts.lockedBanner";
            String lockText = trimToWidth(font, I18n.get(bannerKey), bannerW - 6);
            g.centeredText(font, lockText, listX + listW / 2, bannerY + 7, COLOR_MUTED);
        }
    }

    private Font resolvePreviewSampleFont() {
        boolean locked = isSystemSelectionLocked();
        return (!locked && previewFont != null && !previewFailed) ? previewFont : this.font;
    }

    private void syncPreviewFontState() {
        boolean locked = isSystemSelectionLocked();
        PrSystemFont chosen = locked ? null : getSelectedFont();
        String currentLang = minecraft.options.languageCode;
        int currentGuiScale = minecraft.getWindow() != null ? minecraft.getWindow().getGuiScale() : -1;
        if (chosen != null && (!currentLang.equals(previewedLang) || currentGuiScale != previewedGuiScale)) {
            rebuildPreviewFont(chosen);
            if (resourcePackFontBtn != null) {
                resourcePackFontBtn.refresh();
            }
            if (previewBgBtn != null) {
                previewBgBtn.setMessage(previewBackdropButtonText());
            }
        }
    }

    private void layoutPreviewMetrics() {
        int prevBottom = prevY + prevH;
        boolean ultraCompact = prevH < 125;
        int y = prevY;
        if (!ultraCompact) {
            y += 10;
        }
        y += 9;
        Font sampleFont = resolvePreviewSampleFont();
        String sample1 = previewSampleLine1();
        previewWrappedSample = sampleFont.split(Component.literal(sample1), Math.max(24, prevW));
        // Allow two-line wrap for authentic OS pangrams whenever vertical space still leaves >= 62 px for the GUI card.
        previewAllowTwoLine = previewWrappedSample.size() > 1 && (prevBottom - (y + 18 + 10 + 22 + 9)) >= 62;
        if (previewAllowTwoLine) {
            y += 9 + 9 + 10;
        } else {
            y += 9 + (ultraCompact ? 10 : 11);
        }
        previewBtnY = y;
        boolean showBtn = previewBtnY + 20 <= prevBottom;
        if (previewBgBtn != null) {
            previewBgBtn.setX(prevX);
            previewBgBtn.setY(previewBtnY);
            previewBgBtn.setWidth(prevW);
            previewBgBtn.setVisibleState(showBtn);
            previewBgBtn.active = showBtn;
        }
        previewGuiTopY = showBtn ? previewBtnY + (ultraCompact ? 22 : 23) : previewBtnY;
    }

    private void cyclePreviewBackdrop() {
        previewBackdrop = previewBackdrop.next();
        if (previewBgBtn != null) {
            previewBgBtn.setMessage(previewBackdropButtonText());
        }
    }

    private Component previewBackdropButtonText() {
        PreviewBackdrop active = previewBackdrop != null ? previewBackdrop : PreviewBackdrop.DARK;
        return Component.translatable("pr.options.fonts.preview.bg",
                Component.translatable("pr.options.fonts.preview.bg." + active.key));
    }

    private final class PreviewBackdropButton extends Button {
        PreviewBackdropButton(int x, int y, int width) {
            super(x, y, width, 20, previewBackdropButtonText(), b -> cyclePreviewBackdrop(), DEFAULT_NARRATION);
        }

        void setVisibleState(boolean show) {
            this.visible = show;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor graphics) {
            this.extractDefaultSprite(graphics);
            Font sampleFont = resolvePreviewSampleFont();
            String label = trimToWidth(sampleFont, getMessage().getString(), Math.max(8, this.width - 10));
            int textW = sampleFont.width(label);
            int color = this.active ? COLOR_TEXT_BRIGHT : COLOR_TEXT_LOCKED;
            graphics.text(sampleFont, label, this.getX() + (this.width - textW) / 2, this.getY() + (this.height - 8) / 2, color, true);
        }
    }

    private void renderPreviewPanel(GuiGraphicsExtractor g) {
        boolean unicodeOverride = isForceUnicodeLocked();
        boolean locked = isSystemSelectionLocked();
        boolean packOverride = !unicodeOverride && locked && PrFontUtils.hasResourcePackDefaultFont(minecraft.getResourceManager());
        PrSystemFont chosen = locked ? null : getSelectedFont();
        Font sampleFont = resolvePreviewSampleFont();
        String previewName;
        if (unicodeOverride) {
            previewName = I18n.get("options.forceUnicodeFont");
        } else if (packOverride) {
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

        String sample1 = previewSampleLine1();
        if (previewAllowTwoLine) {
            g.text(sampleFont, previewWrappedSample.get(0), prevX, y, COLOR_TEXT_BRIGHT, true);
            y += 9;
            if (previewWrappedSample.size() == 2) {
                g.text(sampleFont, previewWrappedSample.get(1), prevX, y, COLOR_TEXT_BRIGHT, true);
            } else {
                // Trim tail cleanly when a very narrow panel splits a long pangram into 3+ lines.
                String firstPart = sampleFont.plainSubstrByWidth(sample1, Math.max(24, prevW));
                String rest = sample1.substring(Math.min(sample1.length(), firstPart.length())).trim();
                g.text(sampleFont, trimToWidth(sampleFont, rest, prevW), prevX, y, COLOR_TEXT_BRIGHT, true);
            }
            y += 9;
            g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine2(), prevW), prevX, y, COLOR_TEXT, true);
        } else {
            g.text(sampleFont, trimToWidth(sampleFont, sample1, prevW), prevX, y, COLOR_TEXT_BRIGHT, true);
            y += 9;
            g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine2(), prevW), prevX, y, COLOR_TEXT, true);
        }

        // 2. Interactive backdrop button (rendered above via super.extractRenderState using sampleFont)
        // 3. Framed GUI panel preview (tooltip / inventory / parchment card) — strictly clamped & scissored inside prevBottom
        y = previewGuiTopY;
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
        PreviewBackdrop bd = previewBackdrop != null ? previewBackdrop : PreviewBackdrop.DARK;
        int titleCol = bd.titleColor;
        int bodyCol = bd.bodyColor;
        int digitsCol = bd.digitsColor;
        int dividerCol = bd.dividerColor;
        boolean shadow = bd.textShadow;
        boolean darkFmt = bd.darkFormats;

        if (bd == PreviewBackdrop.RESOURCE_PACK) {
            ensurePackBackdropLoaded();
            if (packBackdrop != null) {
                packBackdrop.render(g, prevX, y, prevW, panelH);
                titleCol = packBackdrop.titleColor();
                bodyCol = packBackdrop.bodyColor();
                digitsCol = packBackdrop.digitsColor();
                dividerCol = packBackdrop.dividerColor();
                shadow = packBackdrop.textShadow();
                darkFmt = packBackdrop.darkFormats();
            } else {
                g.fill(prevX, y, prevX + prevW, y + panelH, PreviewBackdrop.VANILLA.bg);
                drawBorder(g, prevX, y, prevW, panelH, PreviewBackdrop.VANILLA.border);
            }
        } else {
            g.fill(prevX, y, prevX + prevW, y + panelH, bd.bg);
            drawBorder(g, prevX, y, prevW, panelH, bd.border);
            g.fill(prevX + 1, y + 1, prevX + prevW - 1, y + 2, bd.topAccent);
        }

        int basePad = prevW < 190 ? 5 : 7;
        int packInset = (bd == PreviewBackdrop.RESOURCE_PACK && packBackdrop != null)
                ? (prevW < 140 ? Math.min(2, packBackdrop.contentInsetX()) : packBackdrop.contentInsetX())
                : 0;
        int innerPad = basePad + packInset;
        int innerX = prevX + innerPad;
        int innerW = Math.max(16, prevW - innerPad * 2);
        boolean tightCard = panelH <= 66;
        int packInsetY = (!tightCard && bd == PreviewBackdrop.RESOURCE_PACK && packBackdrop != null)
                ? packBackdrop.contentInsetY()
                : 0;
        int ty = y + (tightCard ? 4 : 5) + packInsetY;
        int panelBottom = y + panelH - 2;

        g.enableScissor(prevX + 1, y + 1, prevX + prevW - 1, y + panelH - 1);
        g.text(sampleFont, trimToWidth(sampleFont, previewName, innerW), innerX, ty, titleCol, shadow);
        ty += tightCard ? 9 : 10;

        // When vertical height is very tight, prioritize the §-color/format showcase over the descriptive line.
        boolean showBody = panelH >= 52;
        if (showBody && ty + 8 <= panelBottom) {
            g.text(sampleFont, trimToWidth(sampleFont, previewGuiBody(), innerW), innerX, ty, bodyCol, shadow);
            ty += tightCard ? 9 : 10;
        }
        if (panelH >= 40 && ty + 8 <= panelBottom) {
            g.text(sampleFont, trimToWidth(sampleFont, "0123456789  +-*/  !?.,:;  ()[]", innerW), innerX, ty, digitsCol, shadow);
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
            g.fill(innerX, ty, innerX + innerW, ty + 1, dividerCol);
            ty += tightCard ? 2 : 4;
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
                FormattedCharSequence fmtLine = buildMinecraftFormatsLine("  ", darkFmt);
                if (sampleFont.width(fmtLine) > innerW) {
                    fmtLine = buildMinecraftFormatsLine(" ", darkFmt);
                }
                g.text(sampleFont, fmtLine, innerX, ty, 0xFFFFFFFF, !darkFmt);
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

    private static FormattedCharSequence buildMinecraftFormatsLine(String sep, boolean darkText) {
        Style base = Style.EMPTY.applyFormat(darkText ? ChatFormatting.BLACK : ChatFormatting.WHITE);
        Style codeDim = Style.EMPTY.applyFormat(darkText ? ChatFormatting.DARK_GRAY : ChatFormatting.GRAY);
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
        if (h > 1) {
            g.fill(x, y + h - 1, x + w, y + h, color);
        }
        if (h > 2) {
            g.fill(x, y + 1, x + 1, y + h - 1, color);
            if (w > 1) {
                g.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
            }
        }
    }
}
