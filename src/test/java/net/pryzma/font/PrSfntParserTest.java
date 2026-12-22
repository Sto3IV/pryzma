package net.pryzma.font;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

class PrSfntParserTest {
    @Test
    void scansHostSystemFontsCleanlyWithoutSymbolFaces() {
        List<PrSystemFont> fonts = PrSystemFonts.getFonts();
        assertFalse(fonts.isEmpty(), "Host OS should expose at least one readable TrueType/OpenType font");

        for (PrSystemFont font : fonts) {
            assertNotNull(font.family());
            assertFalse(font.family().isBlank());
            assertFalse(font.family().contains(":"), "Family names must not break optionspr.txt key:value syntax");
            String lower = font.family().toLowerCase(Locale.ROOT);
            assertFalse(lower.contains("wingdings"), "Symbol fonts must be filtered out: " + font.family());
            assertFalse(lower.contains("webdings"), "Symbol fonts must be filtered out: " + font.family());
            assertFalse(lower.contains("mdl2"), "Icon fonts must be filtered out: " + font.family());
            assertTrue(font.hasLatin() || font.hasCyrillic() || font.hasCjk(),
                    "Every exposed font must cover at least one text script: " + font.family());
        }
    }

    @Test
    void familyLookupIsCaseInsensitive() {
        List<PrSystemFont> fonts = PrSystemFonts.getFonts();
        assertFalse(fonts.isEmpty());
        PrSystemFont first = fonts.get(0);
        PrSystemFont matched = PrSystemFonts.findByFamily(first.family().toUpperCase(Locale.ROOT));
        assertNotNull(matched);
        assertTrue(first.family().equalsIgnoreCase(matched.family()));
    }
}
