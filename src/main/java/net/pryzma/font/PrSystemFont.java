package net.pryzma.font;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Metadata for a single discovered system font face (TTF, OTF, or TTC member).
 */
public record PrSystemFont(
        String family,
        String style,
        Path path,
        int faceIndex,
        int weight,
        boolean italic,
        boolean hasLatin,
        boolean hasCyrillic,
        boolean hasCjk
) {
    /**
     * Checks whether this font covers the primary script of a Minecraft language code
     * (e.g. {@code ru_ru}, {@code ja_jp}, {@code zh_cn}, {@code en_us}).
     */
    public boolean supportsLanguage(String langCode) {
        if (langCode == null || langCode.isEmpty()) {
            return hasLatin;
        }
        String lower = langCode.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ru") || lower.startsWith("uk") || lower.startsWith("bg")
                || lower.startsWith("be") || lower.startsWith("sr") || lower.startsWith("mk")) {
            return hasCyrillic;
        }
        if (lower.startsWith("ja") || lower.startsWith("zh") || lower.startsWith("ko") || lower.equals("lzh")) {
            return hasCjk;
        }
        return hasLatin;
    }

    /** Score used when picking the default representative face for a font family (lower is better). */
    int regularRank() {
        int score = Math.abs(weight - 400);
        if (italic) {
            score += 500;
        }
        String st = style == null ? "" : style.toLowerCase(Locale.ROOT);
        if (st.equals("regular") || st.equals("normal") || st.equals("book") || st.equals("roman")) {
            score -= 100;
        }
        if (st.contains("condensed") || st.contains("narrow") || st.contains("compressed") || st.contains("extended")) {
            score += 250;
        }
        if (st.contains("light") || st.contains("thin") || st.contains("hairline") || st.contains("black") || st.contains("heavy")) {
            score += 120;
        }
        return score;
    }
}
