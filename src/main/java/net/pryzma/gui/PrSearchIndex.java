package net.pryzma.gui;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.client.resources.language.I18n;

/**
 * Cross-language search index over all Pryzma settings and categories.
 * Lazily indexes all bundled Pryzma locale files (45 languages) so a player using English or Russian
 * can type a Japanese, Chinese, German, or any other language name or tooltip phrase and still find
 * the exact option immediately.
 */
final class PrSearchIndex {
    private static final String[] BUNDLED_LANGS = {
            "bg_bg", "ca_es", "cs_cz", "de_ch", "de_de",
            "en_gb", "en_pt", "en_ud", "en_us",
            "es_ar", "es_ch", "es_cl", "es_es", "es_mx", "es_ve",
            "et_ee", "fa_ir", "fi_fi", "fr_ca", "fr_fr",
            "hu_hu", "id_id", "it_it", "ja_jp", "ko_kr",
            "lb_lu", "lol_us", "lzh", "nl_nl", "no_no",
            "pl_pl", "pr_pt", "pt_br", "pt_pt", "ro_ro",
            "ru_ru", "sk_sk", "sv_se", "th_th", "tr_tr",
            "uk_ua", "vi_vn", "zh_cn", "zh_hk", "zh_tw"
    };

    private static final class CrossLangCorpus {
        final Map<String, String> namesByKey;
        final Map<String, String> tooltipsByKey;

        CrossLangCorpus(Map<String, String> namesByKey, Map<String, String> tooltipsByKey) {
            this.namesByKey = namesByKey;
            this.tooltipsByKey = tooltipsByKey;
        }
    }

    private static volatile CrossLangCorpus corpus;

    private PrSearchIndex() {
    }

    private static CrossLangCorpus getCorpus() {
        CrossLangCorpus c = corpus;
        if (c != null) {
            return c;
        }
        synchronized (PrSearchIndex.class) {
            if (corpus != null) {
                return corpus;
            }
            Map<String, StringBuilder> names = new HashMap<>(256);
            Map<String, StringBuilder> tips = new HashMap<>(256);
            for (String code : BUNDLED_LANGS) {
                String path = "/assets/pryzma/lang/" + code + ".json";
                try (InputStream in = PrSearchIndex.class.getResourceAsStream(path)) {
                    if (in == null) {
                        continue;
                    }
                    JsonElement parsed = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    if (!parsed.isJsonObject()) {
                        continue;
                    }
                    JsonObject obj = parsed.getAsJsonObject();
                    for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                        if (!e.getValue().isJsonPrimitive()) {
                            continue;
                        }
                        String rawKey = e.getKey();
                        String val = e.getValue().getAsString();
                        if (val.isEmpty()) {
                            continue;
                        }
                        int tipIdx = rawKey.indexOf(".tooltip.");
                        if (tipIdx > 0) {
                            String base = rawKey.substring(0, tipIdx);
                            // Line 1 of tooltip is always the localized option title (crucial for vanilla options.*!).
                            if (rawKey.endsWith(".tooltip.1")) {
                                names.computeIfAbsent(base, k -> new StringBuilder(128)).append(' ').append(val);
                            }
                            tips.computeIfAbsent(base, k -> new StringBuilder(512)).append(' ').append(val);
                        } else if (rawKey.startsWith("pr.options.") || rawKey.startsWith("options.")) {
                            names.computeIfAbsent(rawKey, k -> new StringBuilder(128)).append(' ').append(val);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            Map<String, String> normNames = new HashMap<>(names.size() * 2);
            for (Map.Entry<String, StringBuilder> e : names.entrySet()) {
                normNames.put(e.getKey(), normalize(e.getValue().toString()));
            }
            Map<String, String> normTips = new HashMap<>(tips.size() * 2);
            for (Map.Entry<String, StringBuilder> e : tips.entrySet()) {
                normTips.put(e.getKey(), normalize(e.getValue().toString()));
            }
            corpus = new CrossLangCorpus(normNames, normTips);
            return corpus;
        }
    }

    /**
     * Normalizes text for resilient cross-language matching:
     * NFKC (full-width -> half-width), lowercase, and Japanese Katakana -> Hiragana folding
     * so both hiragana and katakana queries match identically.
     */
    static String normalize(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String s = Normalizer.normalize(input, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            // Strip Minecraft formatting codes (§x)
            if (ch == '§' && i + 1 < s.length()) {
                i++;
                continue;
            }
            // Fold Katakana (U+30A1..U+30F6) to Hiragana (U+3041..U+3096) for effortless Japanese search
            if (ch >= 0x30A1 && ch <= 0x30F6) {
                ch = (char) (ch - 0x60);
            } else if (ch == 'ё') {
                // Nobody reaches for the corner 'ё' key when typing fast into a settings search bar.
                ch = 'е';
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    static List<PrOptionCatalog.Entry> search(String rawQuery, String currentScreenTitleKey) {
        String normQuery = normalize(rawQuery).trim();
        if (normQuery.isEmpty()) {
            return List.of();
        }
        String[] tokens = normQuery.split("\\s+");
        CrossLangCorpus c = getCorpus();

        record Scored(PrOptionCatalog.Entry entry, int score, int order) {
        }
        List<Scored> matches = new ArrayList<>();
        List<PrOptionCatalog.Entry> all = PrOptionCatalog.all();

        for (int idx = 0; idx < all.size(); idx++) {
            PrOptionCatalog.Entry entry = all.get(idx);
            String nameKey = "options.graphics".equals(entry.key()) ? "pr.options.GRAPHICS" : entry.key();
            String activeName = normalize(I18n.get(nameKey));
            String activeCat = normalize(entry.localizedBreadcrumb());
            StringBuilder activeTipSb = new StringBuilder();
            for (String line : PrTooltips.lines(entry.key())) {
                activeTipSb.append(' ').append(line);
            }
            String activeTip = normalize(activeTipSb.toString());

            String crossNames = c.namesByKey.getOrDefault(entry.key(), "");
            String crossTips = c.tooltipsByKey.getOrDefault(entry.key(), "");
            String crossCat = c.namesByKey.getOrDefault(entry.categoryTitleKey(), "");
            if (entry.parentCategoryTitleKey() != null) {
                crossCat = crossCat + " " + c.namesByKey.getOrDefault(entry.parentCategoryTitleKey(), "");
            }

            StringBuilder aliasSb = new StringBuilder();
            for (String a : entry.aliases()) {
                aliasSb.append(' ').append(a);
            }
            String aliases = normalize(aliasSb.toString());

            int totalScore = 0;
            boolean allMatched = true;
            for (String tok : tokens) {
                if (tok.isEmpty()) {
                    continue;
                }
                int tokScore = 0;
                if (activeName.startsWith(tok)) {
                    tokScore = 1000;
                } else if (activeName.contains(tok)) {
                    tokScore = 800;
                } else if (crossNames.contains(tok)) {
                    tokScore = 650;
                } else if (activeTip.contains(tok)) {
                    tokScore = 500;
                } else if (aliases.contains(tok)) {
                    tokScore = 450;
                } else if (crossTips.contains(tok)) {
                    tokScore = 350;
                } else if (activeCat.contains(tok) || crossCat.contains(tok)) {
                    tokScore = 250;
                } else {
                    allMatched = false;
                    break;
                }
                totalScore += tokScore;
            }
            if (!allMatched) {
                continue;
            }
            // Promote direct section navigation buttons when query matches the section name directly
            if (entry.isCategoryNav() && (activeName.contains(normQuery) || crossNames.contains(normQuery) || aliases.contains(normQuery))) {
                totalScore += 120;
            }
            if (currentScreenTitleKey != null && currentScreenTitleKey.equals(entry.categoryTitleKey())) {
                totalScore += 20;
            }
            matches.add(new Scored(entry, totalScore, idx));
        }

        matches.sort(Comparator.comparingInt(Scored::score).reversed().thenComparingInt(Scored::order));
        List<PrOptionCatalog.Entry> out = new ArrayList<>(matches.size());
        for (Scored s : matches) {
            out.add(s.entry());
        }
        return out;
    }
}
