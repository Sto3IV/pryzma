package net.pryzma.gui;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.pryzma.PryzmaConfig;
import net.pryzma.shader.PryzmaShaders;

/**
 * Shared frame of the Pryzma settings screens: the 1.x two-column grid, right-click routing,
 * option tooltips, saving on close, and global cross-language settings search.
 */
public abstract class PrScreen extends Screen {
    private static final int SEARCH_VISIBLE_ROWS = 9;
    private static final int SEARCH_VISIBLE_SLOTS = SEARCH_VISIBLE_ROWS * 2;
    private static final int SEARCH_COUNT_COLOR = 0xFF8AA2B5;
    private static final int SEARCH_EMPTY_COLOR = 0xFFA0B0C0;
    private static final int SCROLL_TRACK_COLOR = 0x55000000;
    private static final int SCROLL_THUMB_COLOR = 0xCC9ABBD1;

    /** A vanilla option placed in the grid, with the key its 1.x tooltip lines hang off. */
    record Vanilla(String key, OptionInstance<?> option) {
    }

    /** An option that spans both columns in the grid (width 310). */
    record Wide(Object option) {
    }

    record Split(Object left, Object right) {
    }

    /** A sub-screen / action button placed directly inside the grid or a Split cell. */
    record Action(int id, String key, Runnable onPress) {
    }

    protected final Screen parent;
    private final PrTooltips tooltips = new PrTooltips(this);
    final Map<AbstractWidget, String> vanillaKeys = new IdentityHashMap<>();
    private final Map<AbstractWidget, String> searchBreadcrumbs = new IdentityHashMap<>();
    private final List<AbstractWidget> contentWidgets = new ArrayList<>();

    private boolean searchActive;
    private String searchQuery = "";
    private int searchScrollRow;
    private List<PrOptionCatalog.Entry> searchResults = List.of();
    private PrSearchIconButton searchToggleBtn;
    private PrSearchIconButton searchCloseBtn;
    private EditBox searchBox;
    private boolean lastObservedFullscreen;
    private boolean lastObservedExclusive;

    PrScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    static Vanilla vanilla(String key, OptionInstance<?> option) {
        return new Vanilla(key, option);
    }

    static Wide wide(Object option) {
        return new Wide(option);
    }

    static Split split(Object left, Object right) {
        return new Split(left, right);
    }

    static Action action(int id, String key, Runnable onPress) {
        return new Action(id, key, onPress);
    }

    /** Subclasses populate their normal page widgets here. */
    protected abstract void initContent();

    /** Translation key of this screen's title, used for search relevance boost. */
    protected abstract String screenTitleKey();

    /** Navigates to a child screen while letting subclasses track child transitions. */
    void openChildScreen(Screen child) {
        minecraft.gui.setScreen(child);
    }

    @Override
    protected void init() {
        contentWidgets.clear();
        vanillaKeys.clear();
        searchBreadcrumbs.clear();

        int headerY = searchHeaderY();
        int leftEdge = gridLeft();
        int totalW = gridTotalWidth();
        int rightBtnX = leftEdge + totalW - 20;

        searchToggleBtn = new PrSearchIconButton(
                rightBtnX, headerY, true, "pr.options.search",
                Component.translatable("pr.options.search"),
                b -> openSearch());
        addRenderableWidget(searchToggleBtn);

        searchBox = new EditBox(font, leftEdge, headerY, Math.max(80, totalW - 24), 20, Component.translatable("pr.options.search"));
        searchBox.setMaxLength(80);
        searchBox.setHint(Component.translatable("pr.options.search.hint"));
        searchBox.setValue(searchQuery);
        searchBox.setResponder(this::onSearchQueryChanged);
        addRenderableWidget(searchBox);

        searchCloseBtn = new PrSearchIconButton(
                rightBtnX, headerY, false, "pr.options.search.clear",
                Component.translatable("pr.options.search.clear"),
                b -> closeSearch());
        addRenderableWidget(searchCloseBtn);

        syncSearchHeaderVisibility();
        lastObservedFullscreen = minecraft.options.fullscreen().get();
        lastObservedExclusive = minecraft.options.exclusiveFullscreen().get();
        rebuildContentWidgets();

        if (searchActive) {
            setFocused(searchBox);
            searchBox.setFocused(true);
        }
    }

    private int searchHeaderY() {
        return height < 252 ? 3 : 7;
    }

    private int titleY() {
        return height < 252 ? 10 : 15;
    }

    private int gridTopY() {
        // Keep Done comfortably off the window floor on 720p/480p (height == 240) instead of leaving a 1 px gap.
        int classicTop = height / 6 - 12;
        return Math.max(24, Math.min(classicTop, height - 218));
    }

    private void syncSearchHeaderVisibility() {
        if (searchToggleBtn != null) {
            searchToggleBtn.visible = !searchActive;
            searchToggleBtn.active = !searchActive;
        }
        if (searchBox != null) {
            searchBox.setVisible(searchActive);
            searchBox.active = searchActive;
        }
        if (searchCloseBtn != null) {
            searchCloseBtn.visible = searchActive;
            searchCloseBtn.active = searchActive;
        }
    }

    /** Opens search mode without recreating the EditBox (safe for CJK/IME). */
    public void openSearch() {
        if (searchActive) {
            if (searchBox != null) {
                setFocused(searchBox);
                searchBox.setFocused(true);
            }
            return;
        }
        searchActive = true;
        searchScrollRow = 0;
        syncSearchHeaderVisibility();
        if (searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
        }
        if (!searchQuery.isBlank()) {
            searchResults = PrSearchIndex.search(searchQuery, screenTitleKey());
            rebuildContentWidgets();
        }
    }

    /** Closes search mode and restores the screen's normal grid. */
    public void closeSearch() {
        if (!searchActive) {
            return;
        }
        searchActive = false;
        boolean hadQuery = !searchQuery.isBlank();
        searchQuery = "";
        searchScrollRow = 0;
        searchResults = List.of();
        if (searchBox != null) {
            searchBox.setFocused(false);
            searchBox.setResponder(s -> {});
            searchBox.setValue("");
            searchBox.setResponder(this::onSearchQueryChanged);
        }
        syncSearchHeaderVisibility();
        setFocused(null);
        if (hadQuery) {
            rebuildContentWidgets();
        }
    }

    private void onSearchQueryChanged(String value) {
        String next = value == null ? "" : value;
        boolean wasBlank = searchQuery.isBlank();
        boolean nowBlank = next.isBlank();
        searchQuery = next;
        searchScrollRow = 0;
        if (nowBlank) {
            searchResults = List.of();
            if (!wasBlank) {
                rebuildContentWidgets();
            }
        } else {
            searchResults = PrSearchIndex.search(searchQuery, screenTitleKey());
            rebuildContentWidgets();
        }
        // Keep focus solidly anchored in the search EditBox across live result updates (IME-safe)
        if (searchActive && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
        }
    }

    private boolean isShowingSearchResults() {
        return searchActive && !searchQuery.isBlank();
    }

    private void rebuildContentWidgets() {
        for (AbstractWidget w : contentWidgets) {
            removeWidget(w);
            vanillaKeys.remove(w);
            searchBreadcrumbs.remove(w);
        }
        contentWidgets.clear();
        if (isShowingSearchResults()) {
            populateSearchResults();
        } else {
            initContent();
        }
    }

    private void populateSearchResults() {
        int totalRows = (searchResults.size() + 1) / 2;
        int maxScroll = Math.max(0, totalRows - SEARCH_VISIBLE_ROWS);
        searchScrollRow = Math.max(0, Math.min(searchScrollRow, maxScroll));

        int startIdx = searchScrollRow * 2;
        int endIdx = Math.min(searchResults.size(), startIdx + SEARCH_VISIBLE_SLOTS);
        int cw = colWidth();
        for (int i = startIdx; i < endIdx; i++) {
            int slot = i - startIdx;
            PrOptionCatalog.Entry entry = searchResults.get(i);
            AbstractWidget widget = createSearchResultWidget(entry, cellX(slot), cellY(slot), cw);
            if (widget != null) {
                searchBreadcrumbs.put(widget, entry.localizedBreadcrumb());
            }
        }
        int doneW = Math.min(200, gridTotalWidth());
        addContentWidget(new PrButton(200, width / 2 - doneW / 2, bottomY(), doneW, CommonComponents.GUI_DONE, b -> onClose()));
        PrOptionCatalog.refreshDependentStates(minecraft, contentWidgets, vanillaKeys);
    }

    private AbstractWidget createSearchResultWidget(PrOptionCatalog.Entry entry, int x, int y, int w) {
        if (entry.isCategoryNav()) {
            int id = "pr.options.farlandsOptions".equals(entry.key()) ? 215 : 230;
            PrButton btn = new PrButton(id, x, y, w, Component.translatable(entry.key()), b -> entry.navAction().accept(this));
            btn.setTooltipKey(entry.key());
            if ("pr.options.shaders".equals(entry.key()) && !PryzmaShaders.isShadersBackendSupported()) {
                btn.active = false;
            }
            return addContentWidget(btn);
        }
        Object opt = entry.optionFactory().apply(minecraft);
        return addOption(opt, x, y, w);
    }

    /** Adds a content widget tracked separately from the persistent search header. */
    protected <T extends AbstractWidget> T addContentWidget(T widget) {
        contentWidgets.add(widget);
        return addRenderableWidget(widget);
    }

    /** Horizontal gap between the two option columns (stays 10 px on all standard widths). */
    int gridGap() {
        return width < 322 ? 6 : 10;
    }

    /** Column width: exact 150 px on width >= 322, scaling cleanly on narrow/portrait windows so widgets never clip off-screen. */
    int colWidth() {
        int available = Math.min(310, Math.max(160, width - 12));
        return Math.max(76, (available - gridGap()) / 2);
    }

    /** Combined width of both columns and their gap (310 px on width >= 322). */
    int gridTotalWidth() {
        return colWidth() * 2 + gridGap();
    }

    int gridLeft() {
        return (width - gridTotalWidth()) / 2;
    }

    int gridRight() {
        return gridLeft() + colWidth() + gridGap();
    }

    /** Grid cell {@code i}: two columns, rows 21 apart, matching the classic two-column settings page. */
    int cellX(int i) {
        return i % 2 == 0 ? gridLeft() : gridRight();
    }

    int cellY(int i) {
        return gridTopY() + 21 * (i / 2);
    }

    /** Raised Y coordinate of the Done button row: sits cleanly under the 9-row grid and above the in-game HUD hotbar. */
    public static int doneButtonY(int height) {
        int classicTop = height / 6 - 12;
        int top = Math.max(24, Math.min(classicTop, height - 218));
        int classicGap = height < 252 ? 22 : 23;
        return top + 168 + classicGap;
    }

    /** Combined two-column grid width (310 px on width >= 322, scaling cleanly on narrow windows). */
    public static int gridTotalWidthFor(int width) {
        int gap = width < 322 ? 6 : 10;
        int available = Math.min(310, Math.max(160, width - 12));
        int cw = Math.max(76, (available - gap) / 2);
        return cw * 2 + gap;
    }

    /** The y of the Done row, shared with OptionsScreen so Done stays above the HUD hotbar and never jumps. */
    int bottomY() {
        return doneButtonY(height);
    }

    /** Places {@code entries} in the grid; {@code null} leaves its cell empty. */
    List<AbstractWidget> grid(Object... entries) {
        int cw = colWidth();
        int totalW = gridTotalWidth();
        List<AbstractWidget> added = new ArrayList<>(entries.length);
        for (int i = 0; i < entries.length; i++) {
            if (entries[i] == null) {
                added.add(null);
            } else if (entries[i] instanceof Wide w) {
                added.add(addOption(w.option(), cellX(i), cellY(i), totalW));
            } else if (entries[i] instanceof Split s) {
                int cx = cellX(i);
                int cy = cellY(i);
                int w1 = (cw - 2) / 2;
                int w2 = cw - w1 - 2;
                AbstractWidget wt1 = addOption(s.left(), cx, cy, w1);
                AbstractWidget wt2 = addOption(s.right(), cx + w1 + 2, cy, w2);
                added.add(wt1);
                added.add(wt2);
            } else {
                added.add(addOption(entries[i], cellX(i), cellY(i), cw));
            }
        }
        return added;
    }

    AbstractWidget addOption(Object entry, int x, int y, int w) {
        AbstractWidget widget = switch (entry) {
            case PrOption.Cycle c -> new PrOptionButton(x, y, w, c, this::refreshOptions);
            case PrOption.Slider s -> new PrOptionSlider(x, y, w, s, this::refreshOptions);
            case Vanilla v -> {
                AbstractWidget made = v.option().createButton(minecraft.options, x, y, w);
                made.setTooltip(null);
                vanillaKeys.put(made, v.key());
                yield made;
            }
            case Action a -> {
                PrButton btn = new PrButton(a.id(), x, y, w, Component.translatable(a.key()), b -> a.onPress().run());
                btn.setTooltipKey(a.key());
                yield btn;
            }
            default -> throw new IllegalArgumentException("Not an option: " + entry);
        };
        return addContentWidget(widget);
    }

    /** Redraws every option label; one option may change what another shows. */
    void refreshOptions() {
        for (GuiEventListener child : children()) {
            if (child instanceof PrOptionControl control) {
                control.refresh();
            }
        }
        suppressVanillaTooltips();
        if (isShowingSearchResults()) {
            PrOptionCatalog.refreshDependentStates(minecraft, contentWidgets, vanillaKeys);
        } else {
            onOptionsChanged();
        }
    }

    // Calling setTooltip(null) once at widget creation felt so clean until dragging Menu Background Blur
    // resurrected Mojang's purple tooltip box right on top of ours because OptionInstanceSliderButton.updateMessage()
    // and AbstractCycleButton.updateTooltip() quietly re-apply their supplier on every single value change.
    private void suppressVanillaTooltips() {
        if (!vanillaKeys.isEmpty()) {
            for (AbstractWidget widget : vanillaKeys.keySet()) {
                widget.setTooltip(null);
            }
        }
    }

    void onOptionsChanged() {
    }

    /** Right-click on a widget; true when handled. Cycles Pryzma cycle buttons backward. */
    boolean onRightClick(AbstractWidget widget) {
        if (widget instanceof PrOptionButton btn) {
            btn.step(-1);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        boolean ctrl = event.hasControlDownWithQuirk();
        if (!searchActive) {
            if ((key == InputConstants.KEY_F && ctrl) || key == InputConstants.KEY_SLASH) {
                openSearch();
                return true;
            }
            return super.keyPressed(event);
        }
        if (event.isEscape()) {
            closeSearch();
            return true;
        }
        if (key == InputConstants.KEY_F && ctrl) {
            if (searchBox != null) {
                setFocused(searchBox);
                searchBox.setFocused(true);
            }
            return true;
        }
        if (searchBox != null && searchBox.isFocused() && searchBox.keyPressed(event)) {
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (!searchActive) {
            if (event.codepoint() == '/') {
                openSearch();
                return true;
            }
            return super.charTyped(event);
        }
        if (searchBox != null) {
            if (!searchBox.isFocused()) {
                setFocused(searchBox);
                searchBox.setFocused(true);
            }
            if (searchBox.charTyped(event)) {
                return true;
            }
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (isShowingSearchResults()) {
            int totalRows = (searchResults.size() + 1) / 2;
            int maxScroll = Math.max(0, totalRows - SEARCH_VISIBLE_ROWS);
            if (maxScroll > 0 && scrollY != 0) {
                int next = Math.max(0, Math.min(maxScroll, searchScrollRow + (scrollY < 0 ? 1 : -1)));
                if (next != searchScrollRow) {
                    searchScrollRow = next;
                    rebuildContentWidgets();
                    if (searchBox != null) {
                        setFocused(searchBox);
                        searchBox.setFocused(true);
                    }
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            AbstractWidget widget = PrTooltips.widgetAt(widgets(), event.x(), event.y());
            if (widget != null && widget.active && onRightClick(widget)) {
                widget.playDownSound(minecraft.getSoundManager());
                return true;
            }
        }
        boolean handled = super.mouseClicked(event, doubleClick);
        if (handled) {
            refreshOptions();
        }
        return handled;
    }

    List<AbstractWidget> widgets() {
        List<AbstractWidget> out = new ArrayList<>();
        for (GuiEventListener child : children()) {
            if (child instanceof AbstractWidget w) {
                out.add(w);
            }
        }
        return out;
    }

    @Override
    protected void clearWidgets() {
        vanillaKeys.clear();
        searchBreadcrumbs.clear();
        contentWidgets.clear();
        super.clearWidgets();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        boolean fsNow = minecraft.options.fullscreen().get();
        boolean exNow = minecraft.options.exclusiveFullscreen().get();
        if (fsNow != lastObservedFullscreen || exNow != lastObservedExclusive) {
            lastObservedFullscreen = fsNow;
            lastObservedExclusive = exNow;
            refreshOptions();
        }
        suppressVanillaTooltips();
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        if (!searchActive) {
            g.centeredText(font, title, width / 2, titleY(), 0xFFFFFFFF);
        } else if (isShowingSearchResults()) {
            // Render match counter inside right side of EditBox when it won't overlap typed text
            if (searchBox != null) {
                int count = searchResults.size();
                String countText = count == 1
                        ? I18n.get("pr.options.search.matchOne")
                        : I18n.get("pr.options.search.matches", count);
                int countW = font.width(countText);
                int textW = font.width(searchQuery) + 14;
                if (textW + countW + 10 < searchBox.getWidth()) {
                    g.text(font, countText,
                            searchBox.getX() + searchBox.getWidth() - countW - 6,
                            searchBox.getY() + 6, SEARCH_COUNT_COLOR, false);
                }
            }
            if (searchResults.isEmpty()) {
                g.centeredText(font, Component.translatable("pr.options.search.noResults"),
                        width / 2, height / 2 - 4, SEARCH_EMPTY_COLOR);
            } else {
                renderSearchScrollbar(g);
            }
        }
        tooltips.prepare(mouseX, mouseY, widgets(),
                w -> w instanceof PrOptionControl c ? c.tooltipKey() : vanillaKeys.get(w),
                isShowingSearchResults() ? searchBreadcrumbs::get : null,
                tooltipBottomClearance());
        extractFooter(g, mouseX, mouseY, partialTick);
        tooltips.drawPrepared(g);
    }

    /** Minimum bottom margin (in GUI px) reserved for subclass footer labels below bottom-anchored tooltips. */
    protected int tooltipBottomClearance() {
        return 6;
    }

    /** True when the active tooltip card for this frame overlaps the given vertical band. */
    protected boolean isTooltipOverlappingY(int top, int bottom) {
        return tooltips.overlapsY(top, bottom);
    }

    /** Hook for subclass footers/warnings so tooltips always composite on top of them. */
    protected void extractFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
    }

    private void renderSearchScrollbar(GuiGraphicsExtractor g) {
        int totalRows = (searchResults.size() + 1) / 2;
        if (totalRows <= SEARCH_VISIBLE_ROWS) {
            return;
        }
        int trackX = Math.min(width - 4, gridLeft() + gridTotalWidth() + 3);
        int trackTop = cellY(0);
        int trackBottom = cellY((SEARCH_VISIBLE_ROWS - 1) * 2) + 20;
        int trackH = trackBottom - trackTop;
        g.fill(trackX, trackTop, trackX + 3, trackBottom, SCROLL_TRACK_COLOR);
        int thumbH = Math.max(18, trackH * SEARCH_VISIBLE_ROWS / totalRows);
        int maxScroll = totalRows - SEARCH_VISIBLE_ROWS;
        int thumbY = trackTop + (trackH - thumbH) * searchScrollRow / maxScroll;
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, SCROLL_THUMB_COLOR);
    }

    /** Search bar state accessors for screen navigation and external mod integration. */
    public boolean isSearchActive() {
        return searchActive;
    }

    public int getSearchMatchCount() {
        return searchResults.size();
    }

    public String getSearchQuery() {
        return searchQuery;
    }

    public void setSearchQueryDirect(String query) {
        if (!searchActive) {
            openSearch();
        }
        if (searchBox != null) {
            searchBox.setValue(query == null ? "" : query);
        }
    }

    @Override
    public void removed() {
        minecraft.getWindow().changeFullscreenVideoMode();
        minecraft.options.save();
        PryzmaConfig.save();
        super.removed();
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
