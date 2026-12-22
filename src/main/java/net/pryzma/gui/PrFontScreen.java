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
import net.minecraft.resources.Identifier;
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
    private static final int LIST_BORDER = 0x664A5B6E;
    private static final int ROW_HOVER = 0x443B4D61;
    private static final int ROW_SELECTED = 0x7735536E;
    private static final int COLOR_AMBER = 0xFFFFC857;
    private static final int COLOR_SKY = 0xFF7CCEF0;
    private static final int COLOR_MUTED = 0xFF9ABBD1;
    private static final int COLOR_TEXT = 0xFFD4DCE4;
    private static final int COLOR_TEXT_BRIGHT = 0xFFFFFFFF;
    private static final int GUI_PANEL_BG = 0xCC121720;
    private static final int GUI_PANEL_BORDER = 0xFF4A5B6E;

    private static final int ROW_HEIGHT = 15;
    private static final long DOUBLE_CLICK_MS = 350L;

    private final Screen parent;
    private List<PrSystemFont> allFonts = List.of();
    private List<PrSystemFont> filteredFonts = List.of();
    private boolean scanning = true;

    private EditBox filterBox;
    private String filterText = "";
    private Button resetBtn;
    private Button applyBtn;

    private int selectedIndex = -1;
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private boolean draggingScrollbar = false;
    private int lastClickIndex = -1;
    private long lastClickTime = 0L;

    // Layout bounds computed in init()
    private int listX, listY, listW, listH;
    private int prevX, prevY, prevW, prevH;

    // Live isolated FreeType preview font (rebuilt only when highlighted entry changes)
    private String previewedFamily = null;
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
        int top = 36;
        int bottom = height - 34;
        int totalW = Math.min(width - 20, 520);
        int startX = (width - totalW) / 2;
        int gap = 10;

        listW = Math.max(148, (int) (totalW * 0.43f));
        listX = startX;
        int searchH = 18;
        listY = top + searchH + 4;
        listH = Math.max(40, bottom - listY);

        prevX = listX + listW + gap;
        prevY = top;
        prevW = totalW - listW - gap;
        prevH = Math.max(60, bottom - top);

        filterBox = new EditBox(font, listX, top, listW, searchH, Component.translatable("pr.options.fonts.search"));
        filterBox.setMaxLength(64);
        filterBox.setHint(Component.translatable("pr.options.fonts.search"));
        filterBox.setValue(filterText);
        filterBox.setResponder(this::onFilterChanged);
        addRenderableWidget(filterBox);

        int btnW = Math.min(98, (totalW - 12) / 3);
        int rowW = btnW * 3 + 12;
        int btnX = (width - rowW) / 2;
        int btnY = height - 26;

        resetBtn = addRenderableWidget(new PrButton(241, btnX, btnY, btnW,
                Component.translatable("pr.options.fonts.reset"), b -> resetToDefault()));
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

    private void applySelected() {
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
        boolean changed = !PryzmaConfig.prSystemFont.isEmpty();
        PryzmaConfig.prSystemFont = "";
        selectedIndex = -1;
        closePreviewResources();
        previewedFamily = null;
        previewFailed = false;
        if (changed) {
            PryzmaConfig.save();
            PrFontUtils.reloadFonts();
        }
        updateActionButtons();
    }

    private void updateActionButtons() {
        if (resetBtn != null) {
            resetBtn.active = !PryzmaConfig.prSystemFont.isEmpty() || selectedIndex >= 0;
        }
        if (applyBtn != null) {
            PrSystemFont chosen = getSelectedFont();
            applyBtn.active = chosen != null && !chosen.family().equalsIgnoreCase(PryzmaConfig.prSystemFont);
        }
    }

    /** Programmatic helper for dev self-test automation. */
    public boolean selectAndApplyByName(String familyPrefix) {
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

    private void rebuildPreviewFont(PrSystemFont target) {
        if (target == null) {
            closePreviewResources();
            previewedFamily = null;
            previewFailed = false;
            return;
        }
        if (target.family().equals(previewedFamily) && previewFont != null) {
            return;
        }
        closePreviewResources();
        previewedFamily = target.family();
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
        addChars(set, fontName);
        addChars(set, previewSampleLine1());
        addChars(set, previewSampleLine2());
        addChars(set, previewButtonLabel());
        addChars(set, previewGuiBody());
        addChars(set, "0123456789 +-*/ !?.,:; ()[] %@#");
        addChars(set, "Bold Italic Underline HP Lv. ·");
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
        if (mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH && maxScrollPx > 0) {
            scrollPx = Math.clamp(scrollPx - (int) Math.round(scrollY * ROW_HEIGHT * 2), 0, maxScrollPx);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x();
        double my = event.y();
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT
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
        if (draggingScrollbar && maxScrollPx > 0) {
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
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        g.fill(0, 0, width, 32, STRIP_VEIL);
        g.fill(0, height - 32, width, height, STRIP_VEIL);
        super.extractRenderState(g);

        // Header title & active font status
        g.centeredText(font, title, width / 2, 6, COLOR_TEXT_BRIGHT);
        drawActiveStatus(g);

        // Left: system fonts list
        renderFontList(g, g.mouseX(), g.mouseY());

        // Right: live 3-context preview (Transparent / Button / GUI)
        renderPreviewPanel(g);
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
        g.centeredText(font, status, width / 2, 19, color);
    }

    private void renderFontList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        g.fill(listX, listY, listX + listW, listY + listH, LIST_BG);
        drawBorder(g, listX, listY, listW, listH, LIST_BORDER);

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
            boolean hovered = mouseX >= listX + 1 && mouseX < listX + listW - (maxScrollPx > 0 ? 7 : 1)
                    && mouseY >= Math.max(listY + 1, rowY) && mouseY < Math.min(listY + listH - 1, rowY + ROW_HEIGHT);

            if (isSelected) {
                g.fill(listX + 1, rowY, listX + listW - 1, rowY + ROW_HEIGHT, ROW_SELECTED);
            } else if (hovered) {
                g.fill(listX + 1, rowY, listX + listW - 1, rowY + ROW_HEIGHT, ROW_HOVER);
            }

            boolean langOk = entry.supportsLanguage(langCode);
            int labelLimit = langOk ? textMaxW : Math.max(40, textMaxW - 22);
            String label = trimToWidth(font, entry.family(), labelLimit);
            int textColor = isActive ? COLOR_AMBER : (isSelected ? COLOR_TEXT_BRIGHT : COLOR_TEXT);
            g.text(font, label, listX + 5, rowY + 3, textColor, true);

            if (!langOk) {
                String badge = "ABC";
                int bw = font.width(badge);
                g.text(font, badge, listX + listW - (maxScrollPx > 0 ? 9 : 4) - bw, rowY + 3, 0xFF7B8B9A, false);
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
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xCC9ABBD1);
        }
    }

    private void renderPreviewPanel(GuiGraphicsExtractor g) {
        PrSystemFont chosen = getSelectedFont();
        Font sampleFont = (previewFont != null && !previewFailed) ? previewFont : this.font;
        String previewName = chosen != null ? chosen.family() : I18n.get("pr.options.fonts.defaultName");

        int y = prevY;

        // 1. Transparent background preview (HUD / chat over live world)
        g.text(font, I18n.get("pr.options.fonts.preview.transparent"), prevX, y, COLOR_SKY, true);
        if (chosen != null && !chosen.supportsLanguage(minecraft.options.languageCode)) {
            String note = I18n.get("pr.options.fonts.partialScript");
            int nw = font.width(note);
            if (prevW - nw > font.width(I18n.get("pr.options.fonts.preview.transparent")) + 8) {
                g.text(font, note, prevX + prevW - nw, y, COLOR_AMBER, true);
            }
        }
        y += 12;
        g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine1(), prevW), prevX, y, COLOR_TEXT_BRIGHT, true);
        y += 12;
        g.text(sampleFont, trimToWidth(sampleFont, previewSampleLine2(), prevW), prevX, y, COLOR_TEXT, true);
        y += 16;

        // 2. Vanilla button preview (exact 20 px 9-slice widget)
        g.text(font, I18n.get("pr.options.fonts.preview.button"), prevX, y, COLOR_SKY, true);
        y += 11;
        int btnY = y;
        g.blitSprite(GuiPipeline.TEXTURED, BUTTON_SPRITE, prevX, btnY, prevW, 20);
        String btnText = trimToWidth(sampleFont, previewButtonLabel(), prevW - 12);
        int btnTextW = sampleFont.width(btnText);
        g.text(sampleFont, btnText, prevX + (prevW - btnTextW) / 2, btnY + 6, COLOR_TEXT_BRIGHT, true);
        y += 26;

        // 3. Framed GUI panel preview (tooltip / inventory card)
        g.text(font, I18n.get("pr.options.fonts.preview.gui"), prevX, y, COLOR_SKY, true);
        y += 11;
        int panelH = Math.max(46, (prevY + prevH) - y);
        g.fill(prevX, y, prevX + prevW, y + panelH, GUI_PANEL_BG);
        drawBorder(g, prevX, y, prevW, panelH, GUI_PANEL_BORDER);
        g.fill(prevX + 1, y + 1, prevX + prevW - 1, y + 2, 0x887CCEF0);

        int innerX = prevX + 7;
        int innerW = prevW - 14;
        int ty = y + 7;
        g.text(sampleFont, trimToWidth(sampleFont, previewName, innerW), innerX, ty, COLOR_AMBER, true);
        ty += 12;
        if (ty + 9 < y + panelH) {
            g.text(sampleFont, trimToWidth(sampleFont, previewGuiBody(), innerW), innerX, ty, 0xFFE8EEF5, true);
            ty += 12;
        }
        if (ty + 9 < y + panelH) {
            g.text(sampleFont, trimToWidth(sampleFont, "0123456789  +-*/  !?.,:;  ()[]", innerW), innerX, ty, COLOR_MUTED, true);
            ty += 14;
        }
        if (ty + 26 < y + panelH) {
            g.fill(innerX, ty, innerX + innerW, ty + 1, 0x337CCEF0);
            ty += 6;
            Component stylesLine = Component.literal("Bold").withStyle(ChatFormatting.BOLD, ChatFormatting.WHITE)
                    .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal("Italic").withStyle(ChatFormatting.ITALIC, ChatFormatting.AQUA))
                    .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal("Underline").withStyle(ChatFormatting.UNDERLINE, ChatFormatting.GREEN));
            g.text(sampleFont, stylesLine, innerX, ty, 0xFFFFFFFF, true);
            ty += 13;
            if (ty + 9 < y + panelH) {
                Component statsLine = Component.literal("HP 20/20").withStyle(ChatFormatting.GREEN)
                        .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                        .append(Component.literal("Lv. 30").withStyle(ChatFormatting.GOLD))
                        .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                        .append(Component.literal("100%").withStyle(ChatFormatting.AQUA));
                g.text(sampleFont, statsLine, innerX, ty, 0xFFFFFFFF, true);
            }
        }
    }

    private String previewSampleLine1() {
        return I18n.get("pr.options.fonts.preview.sample");
    }

    private String previewSampleLine2() {
        return "XYZ: 128, 64, -256  ·  382 FPS";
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
