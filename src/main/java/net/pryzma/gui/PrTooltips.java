package net.pryzma.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;

/**
 * Pryzma 1.x option tooltips: after the mouse rests on an option for 700 ms, its
 * {@code <key>.tooltip.1..10} lines appear in a fixed 300 x 94 panel above or below the grid.
 */
final class PrTooltips {
    private static int DELAY_MS = 700;
    private static final int MAX_LINES = 10;
    private static final int PANEL = 0xFF080B10;
    private static final int BORDER = 0x884A5B6E;
    private static final int TITLE_TEXT = 0xFFFFFFFF;
    private static final int TEXT = 0xFFDDDDDD;
    private static final int WARNING = 0xFFFF2020;
    private static final int BREADCRUMB = 0xFF7CCEF0;

    private final Screen screen;
    private int lastX;
    private int lastY;
    private long stillSince;

    private boolean preparedActive;
    private List<String> preparedLines = List.of();
    private boolean preparedHasBreadcrumb;
    private int preparedX1;
    private int preparedY1;
    private int preparedW;
    private int preparedH;

    PrTooltips(Screen screen) {
        this.screen = screen;
    }

    /** @param keyOf tooltip key of a widget, or {@code null} when it has none */
    void render(GuiGraphicsExtractor g, int x, int y, List<AbstractWidget> widgets, Function<AbstractWidget, String> keyOf) {
        render(g, x, y, widgets, keyOf, null);
    }

    /** Renders tooltip with an optional category breadcrumb line (used in search results). */
    void render(GuiGraphicsExtractor g, int x, int y, List<AbstractWidget> widgets,
                Function<AbstractWidget, String> keyOf, Function<AbstractWidget, String> breadcrumbOf) {
        prepare(x, y, widgets, keyOf, breadcrumbOf, 6);
        drawPrepared(g);
    }

    /** Computes tooltip geometry ahead of footer rendering so screen footers never collide with active tooltips. */
    void prepare(int x, int y, List<AbstractWidget> widgets,
                 Function<AbstractWidget, String> keyOf, Function<AbstractWidget, String> breadcrumbOf,
                 int bottomClearance) {
        AbstractWidget hovered = widgetAt(widgets, x, y);
        String key = hovered == null ? null : keyOf.apply(hovered);
        String breadcrumb = (hovered == null || breadcrumbOf == null) ? null : breadcrumbOf.apply(hovered);
        prepareInternal(x, y, key, breadcrumb, 6, bottomClearance, hovered);
    }

    boolean isActive() {
        return preparedActive;
    }

    boolean overlapsY(int top, int bottom) {
        return preparedActive && preparedY1 < bottom && (preparedY1 + preparedH) > top;
    }

    /** Renders tooltip for a resolved key and optional breadcrumb (supports non-widget regions like lists). */
    void renderKey(GuiGraphicsExtractor g, int x, int y, String key, String breadcrumb) {
        prepareInternal(x, y, key, breadcrumb, 6, 6, null);
        drawPrepared(g);
    }

    /** Renders a bordered tooltip card over dense scrollable lists with custom header/footer clearance. */
    void renderOverList(GuiGraphicsExtractor g, int x, int y, String key, int verticalMargin) {
        prepareInternal(x, y, key, null, verticalMargin, verticalMargin, null);
        drawPrepared(g);
    }

    private void prepareInternal(int x, int y, String key, String breadcrumb,
                                 int topMargin, int bottomClearance, AbstractWidget hovered) {
        preparedActive = false;
        if (DELAY_MS > 0 && (Math.abs(x - lastX) > 5 || Math.abs(y - lastY) > 5)) {
            lastX = x;
            lastY = y;
            stillSince = System.currentTimeMillis();
            return;
        }
        if (System.currentTimeMillis() < stillSince + DELAY_MS) {
            return;
        }
        List<String> rawLines = key == null ? List.of() : lines(key);
        if (rawLines.isEmpty() && (breadcrumb == null || breadcrumb.isEmpty())) {
            return;
        }

        net.minecraft.client.gui.Font font = screen.getMinecraft().font;
        int maxAllowedLineWidth = Math.max(200, Math.min(320, screen.width - 32));
        List<String> lines = new ArrayList<>();
        boolean hasBreadcrumb = breadcrumb != null && !breadcrumb.isEmpty();
        if (hasBreadcrumb) {
            lines.add(breadcrumb);
        }
        lines.addAll(wrapLines(font, rawLines, maxAllowedLineWidth));
        if (lines.size() > MAX_LINES) {
            lines = new ArrayList<>(lines.subList(0, MAX_LINES));
            lines.set(MAX_LINES - 1, lines.get(MAX_LINES - 1) + " ...");
        }

        int maxTextWidth = 0;
        for (String line : lines) {
            maxTextWidth = Math.max(maxTextWidth, font.width(line));
        }
        int panelWidth = Math.min(Math.max(200, maxTextWidth + 14), screen.width - 16);
        int panelHeight = 8 + lines.size() * 11;
        int x1 = Math.max(8, Math.min(screen.width / 2 - panelWidth / 2, screen.width - panelWidth - 8));

        // Position panel opposite the hovered cursor, keeping clear of both the hovered control and footer hints
        int topClear = Math.max(4, topMargin);
        int bottomClear = Math.max(4, bottomClearance);
        int y1;
        if (y < screen.height / 2) {
            y1 = screen.height - panelHeight - bottomClear;
            if (hovered != null) {
                int minSafeY = hovered.getY() + hovered.getHeight() + 3;
                if (y1 < minSafeY) {
                    y1 = Math.max(minSafeY, screen.height - panelHeight - 4);
                }
            }
            y1 = Math.max(4, Math.min(y1, screen.height - panelHeight - 2));
        } else {
            y1 = topClear;
            if (hovered != null && y1 + panelHeight > hovered.getY() - 3) {
                y1 = Math.max(2, hovered.getY() - 3 - panelHeight);
            }
            y1 = Math.max(2, Math.min(y1, screen.height - panelHeight - 4));
        }

        preparedActive = true;
        preparedLines = lines;
        preparedHasBreadcrumb = hasBreadcrumb;
        preparedX1 = x1;
        preparedY1 = y1;
        preparedW = panelWidth;
        preparedH = panelHeight;
    }

    void drawPrepared(GuiGraphicsExtractor g) {
        if (!preparedActive) {
            return;
        }
        net.minecraft.client.gui.Font font = screen.getMinecraft().font;
        int x1 = preparedX1;
        int y1 = preparedY1;
        int panelWidth = preparedW;
        int panelHeight = preparedH;
        List<String> lines = preparedLines;
        boolean hasBreadcrumb = preparedHasBreadcrumb;
        int titleLineIndex = hasBreadcrumb ? 1 : 0;

        // The old translucent slab bled white KeyBindsList and Done labels right through the tooltip body,
        // and split(" ") down in wrapLines was quietly eating our two-space bullet indents whenever a line wrapped.
        g.nextStratum();
        g.fill(x1, y1, x1 + panelWidth, y1 + panelHeight, PANEL);
        g.fill(x1, y1, x1 + panelWidth, y1 + 1, BORDER);
        if (panelHeight > 1) {
            g.fill(x1, y1 + panelHeight - 1, x1 + panelWidth, y1 + panelHeight, BORDER);
        }
        // Vertical strokes stop at [y1 + 1, y1 + panelHeight - 1); full-height 0x884A5B6E edges double-blended
        // the four corner pixels bright enough that Celian caught them on sight.
        if (panelHeight > 2) {
            g.fill(x1, y1 + 1, x1 + 1, y1 + panelHeight - 1, BORDER);
            if (panelWidth > 1) {
                g.fill(x1 + panelWidth - 1, y1 + 1, x1 + panelWidth, y1 + panelHeight - 1, BORDER);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.isEmpty()) {
                int color;
                if (i == 0 && hasBreadcrumb) {
                    color = BREADCRUMB;
                } else if (line.endsWith("!") || line.endsWith("！") || line.startsWith("¡")) {
                    color = WARNING;
                } else if (i == titleLineIndex) {
                    color = TITLE_TEXT;
                } else {
                    color = TEXT;
                }
                g.text(font, line, x1 + 7, y1 + 5 + i * 11, color, true);
            }
        }
    }

    private static List<String> wrapLines(net.minecraft.client.gui.Font font, List<String> rawLines, int maxLineWidth) {
        List<String> wrapped = new ArrayList<>();
        for (String raw : rawLines) {
            if (raw.isEmpty()) {
                wrapped.add("");
                continue;
            }
            if (font.width(raw) <= maxLineWidth) {
                wrapped.add(raw);
                continue;
            }
            int lead = 0;
            while (lead < raw.length() && raw.charAt(lead) == ' ') {
                lead++;
            }
            String indent = raw.substring(0, lead);
            String[] words = raw.substring(lead).split(" +");
            StringBuilder sb = new StringBuilder(indent);
            for (String word : words) {
                if (word.isEmpty()) {
                    continue;
                }
                if (font.width(indent + word) > maxLineWidth) {
                    // CJK/Thai/long token without spaces: break cleanly by character width
                    if (sb.length() > indent.length()) {
                        wrapped.add(sb.toString());
                        sb = new StringBuilder(indent);
                    }
                    StringBuilder chunk = new StringBuilder(indent);
                    for (int idx = 0; idx < word.length(); idx++) {
                        char ch = word.charAt(idx);
                        if (chunk.length() > indent.length() && font.width(chunk.toString() + ch) > maxLineWidth) {
                            wrapped.add(chunk.toString());
                            chunk = new StringBuilder(indent);
                        }
                        chunk.append(ch);
                    }
                    sb = chunk;
                } else if (sb.length() == indent.length()) {
                    sb.append(word);
                } else {
                    String test = sb + " " + word;
                    if (font.width(test) <= maxLineWidth) {
                        sb.append(" ").append(word);
                    } else {
                        wrapped.add(sb.toString());
                        sb = new StringBuilder(indent).append(word);
                    }
                }
            }
            if (sb.length() > indent.length()) {
                wrapped.add(sb.toString());
            }
        }
        return wrapped;
    }

    static List<String> lines(String key) {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            String lineKey = key + ".tooltip." + i;
            if (!net.minecraft.locale.Language.getInstance().has(lineKey)) {
                break;
            }
            lines.add(I18n.get(lineKey));
        }
        if (lines.isEmpty()) {
            String singleKey = key + ".tooltip";
            if (net.minecraft.locale.Language.getInstance().has(singleKey)) {
                if (!key.startsWith("options.pryzma.") && net.minecraft.locale.Language.getInstance().has(key)) {
                    lines.add(I18n.get(key));
                }
                for (String part : I18n.get(singleKey).split("\n")) {
                    String trimmed = part.stripTrailing();
                    if (!trimmed.isEmpty()) {
                        lines.add(trimmed);
                    }
                }
            }
        }
        if (lines.size() > MAX_LINES) {
            lines = new ArrayList<>(lines.subList(0, MAX_LINES));
            lines.set(MAX_LINES - 1, lines.get(MAX_LINES - 1) + " ...");
        }
        return lines;
    }

    /** First visible widget under the point, in insertion order, as 1.x picked it. */
    static AbstractWidget widgetAt(List<AbstractWidget> widgets, double x, double y) {
        for (AbstractWidget w : widgets) {
            if (w.isVisible() && x >= w.getX() && y >= w.getY() && x < w.getX() + w.getWidth() && y < w.getY() + w.getHeight()) {
                return w;
            }
        }
        return null;
    }
}
