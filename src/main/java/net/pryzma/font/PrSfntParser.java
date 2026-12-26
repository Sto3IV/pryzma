package net.pryzma.font;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java SFNT/TTC header parser for TrueType ({@code .ttf}), OpenType ({@code .otf}),
 * and TrueType Collection ({@code .ttc}/{@code .otc}) files.
 *
 * <p>Avoids {@code java.awt} completely so macOS {@code -XstartOnFirstThread} and Linux headless/Wayland
 * environments stay safe, while reading only the table directory plus {@code name}, {@code OS/2},
 * and {@code cmap} tables instead of loading entire multi-megabyte CJK fonts during directory scans.
 */
public final class PrSfntParser {
    private static final int MAGIC_TTF = 0x00010000;
    private static final int MAGIC_TRUE = 0x74727565; // 'true'
    private static final int MAGIC_OTTO = 0x4F54544F; // 'OTTO'
    private static final int MAGIC_TTCF = 0x74746366; // 'ttcf'

    private static final int TAG_NAME = tag("name");
    private static final int TAG_OS2 = tag("OS/2");
    private static final int TAG_CMAP = tag("cmap");
    private static final int TAG_GLYF = tag("glyf");
    private static final int TAG_CFF = tag("CFF ");
    private static final int TAG_CFF2 = tag("CFF2");

    private static final int MAX_TABLE_READ = 2 * 1024 * 1024;

    private PrSfntParser() {
    }

    public static List<PrSystemFont> parse(Path path) {
        List<PrSystemFont> result = new ArrayList<>();
        // Parsing raw SFNT headers by hand instead of touching java.awt — macOS -XstartOnFirstThread still haunts me.
        // Bonus: 330+ system fonts scan in ~200ms without loading a single 30 MB CJK glyf table into RAM.
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < 12) {
                return result;
            }
            ByteBuffer head = readSlice(ch, 0, 12);
            if (head == null) {
                return result;
            }
            int magic = head.getInt(0);
            if (magic == MAGIC_TTCF) {
                int numFonts = head.getInt(8);
                if (numFonts <= 0 || numFonts > 128) {
                    return result;
                }
                ByteBuffer offsets = readSlice(ch, 12, numFonts * 4);
                if (offsets == null) {
                    return result;
                }
                for (int i = 0; i < numFonts; i++) {
                    long faceOffset = Integer.toUnsignedLong(offsets.getInt(i * 4));
                    PrSystemFont font = parseFace(ch, fileSize, path, faceOffset, i);
                    if (font != null) {
                        result.add(font);
                    }
                }
            } else if (magic == MAGIC_TTF || magic == MAGIC_TRUE || magic == MAGIC_OTTO) {
                PrSystemFont font = parseFace(ch, fileSize, path, 0, 0);
                if (font != null) {
                    result.add(font);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Unreadable or malformed font files on the host OS are simply skipped.
        }
        return result;
    }

    private static PrSystemFont parseFace(FileChannel ch, long fileSize, Path path, long offset, int faceIndex) throws IOException {
        if (offset < 0 || offset + 12 > fileSize) {
            return null;
        }
        ByteBuffer sfnt = readSlice(ch, offset, 12);
        if (sfnt == null) {
            return null;
        }
        int sfntVersion = sfnt.getInt(0);
        if (sfntVersion != MAGIC_TTF && sfntVersion != MAGIC_TRUE && sfntVersion != MAGIC_OTTO) {
            return null;
        }
        int numTables = Short.toUnsignedInt(sfnt.getShort(4));
        if (numTables <= 0 || numTables > 256) {
            return null;
        }
        ByteBuffer dir = readSlice(ch, offset + 12, numTables * 16);
        if (dir == null) {
            return null;
        }

        long nameOff = -1, os2Off = -1, cmapOff = -1;
        int nameLen = 0, os2Len = 0, cmapLen = 0;
        boolean hasOutlines = false;

        for (int i = 0; i < numTables; i++) {
            int base = i * 16;
            int tableTag = dir.getInt(base);
            long tOff = Integer.toUnsignedLong(dir.getInt(base + 8));
            int tLen = dir.getInt(base + 12);
            if (tableTag == TAG_GLYF || tableTag == TAG_CFF || tableTag == TAG_CFF2) {
                hasOutlines = true;
            } else if (tableTag == TAG_NAME) {
                nameOff = tOff;
                nameLen = tLen;
            } else if (tableTag == TAG_OS2) {
                os2Off = tOff;
                os2Len = tLen;
            } else if (tableTag == TAG_CMAP) {
                cmapOff = tOff;
                cmapLen = tLen;
            }
        }

        // Skip bitmap-only emoji or legacy raster fonts that carry no vector outlines.
        if (!hasOutlines || nameOff < 0 || nameLen <= 6 || nameLen > MAX_TABLE_READ) {
            return null;
        }

        String[] names = parseNameTable(ch, fileSize, nameOff, nameLen);
        if (names == null || names[0] == null || names[0].isBlank()) {
            return null;
        }
        String family = sanitizeName(names[0]);
        String style = names[1] != null ? sanitizeName(names[1]) : "Regular";
        if (family.isEmpty() || isSymbolFontName(family)) {
            return null;
        }

        int weight = 400;
        boolean italic = style.toLowerCase(Locale.ROOT).contains("italic") || style.toLowerCase(Locale.ROOT).contains("oblique");
        if (os2Off >= 0 && os2Len >= 64) {
            ByteBuffer os2 = readSlice(ch, os2Off, 64);
            if (os2 != null) {
                int w = Short.toUnsignedInt(os2.getShort(4));
                if (w >= 100 && w <= 1000) {
                    weight = w;
                }
                int fsSelection = Short.toUnsignedInt(os2.getShort(62));
                if ((fsSelection & 0x0001) != 0 || (fsSelection & 0x0200) != 0) {
                    italic = true;
                }
            }
        }

        boolean hasLatin = false;
        boolean hasCyrillic = false;
        boolean hasCjk = false;
        if (cmapOff >= 0 && cmapLen >= 4 && cmapLen <= MAX_TABLE_READ) {
            ByteBuffer cmap = readSlice(ch, cmapOff, cmapLen);
            if (cmap != null) {
                int mask = probeCmapScripts(cmap);
                hasLatin = (mask & 1) != 0;
                hasCyrillic = (mask & 2) != 0;
                hasCjk = (mask & 4) != 0;
            }
        }

        // Must at least cover basic Latin or CJK/Cyrillic text; excludes pure icon/symbol faces.
        if (!hasLatin && !hasCyrillic && !hasCjk) {
            return null;
        }

        return new PrSystemFont(family, style, path, faceIndex, weight, italic, hasLatin, hasCyrillic, hasCjk);
    }

    private static String[] parseNameTable(FileChannel ch, long fileSize, long offset, int length) throws IOException {
        if (offset + length > fileSize) {
            return null;
        }
        ByteBuffer buf = readSlice(ch, offset, length);
        if (buf == null || buf.remaining() < 6) {
            return null;
        }
        int count = Short.toUnsignedInt(buf.getShort(2));
        int stringOffset = Short.toUnsignedInt(buf.getShort(4));
        if (6 + count * 12 > buf.limit()) {
            count = Math.max(0, (buf.limit() - 6) / 12);
        }

        String prefFamily = null;
        int prefFamilyRank = -1;
        String legFamily = null;
        int legFamilyRank = -1;
        String prefStyle = null;
        int prefStyleRank = -1;
        String legStyle = null;
        int legStyleRank = -1;

        for (int i = 0; i < count; i++) {
            int rec = 6 + i * 12;
            int platformId = Short.toUnsignedInt(buf.getShort(rec));
            int encodingId = Short.toUnsignedInt(buf.getShort(rec + 2));
            int languageId = Short.toUnsignedInt(buf.getShort(rec + 4));
            int nameId = Short.toUnsignedInt(buf.getShort(rec + 6));
            int strLen = Short.toUnsignedInt(buf.getShort(rec + 8));
            int strOff = Short.toUnsignedInt(buf.getShort(rec + 10));

            if (nameId != 1 && nameId != 2 && nameId != 16 && nameId != 17) {
                continue;
            }
            int rank = nameRecordRank(platformId, encodingId, languageId);
            if (rank < 0) {
                continue;
            }
            int absStart = stringOffset + strOff;
            if (absStart < 0 || absStart + strLen > buf.limit() || strLen == 0) {
                continue;
            }
            String decoded = decodeName(buf, absStart, strLen, platformId, encodingId);
            if (decoded == null || decoded.isBlank()) {
                continue;
            }

            if (nameId == 16 && rank > prefFamilyRank) {
                prefFamily = decoded;
                prefFamilyRank = rank;
            } else if (nameId == 1 && rank > legFamilyRank) {
                legFamily = decoded;
                legFamilyRank = rank;
            } else if (nameId == 17 && rank > prefStyleRank) {
                prefStyle = decoded;
                prefStyleRank = rank;
            } else if (nameId == 2 && rank > legStyleRank) {
                legStyle = decoded;
                legStyleRank = rank;
            }
        }

        String family = prefFamily != null ? prefFamily : legFamily;
        String style = prefStyle != null ? prefStyle : legStyle;
        return family != null ? new String[]{family, style} : null;
    }

    private static int nameRecordRank(int platformId, int encodingId, int languageId) {
        if (platformId == 3 && (encodingId == 1 || encodingId == 10)) {
            return languageId == 0x0409 ? 100 : 70;
        }
        if (platformId == 0) {
            return 80;
        }
        if (platformId == 1 && encodingId == 0) {
            return languageId == 0 ? 50 : 30;
        }
        return -1;
    }

    private static String decodeName(ByteBuffer buf, int offset, int len, int platformId, int encodingId) {
        byte[] bytes = new byte[len];
        for (int i = 0; i < len; i++) {
            bytes[i] = buf.get(offset + i);
        }
        if (platformId == 3 || platformId == 0) {
            return new String(bytes, StandardCharsets.UTF_16BE).trim();
        }
        if (platformId == 1 && encodingId == 0) {
            return new String(bytes, StandardCharsets.ISO_8859_1).trim();
        }
        return null;
    }

    /**
     * Bitmask: 1 = Latin (A, a, 0), 2 = Cyrillic (А, я), 4 = CJK (あ or 中 or 한).
     */
    private static int probeCmapScripts(ByteBuffer cmap) {
        if (cmap.limit() < 4) {
            return 0;
        }
        int numTables = Short.toUnsignedInt(cmap.getShort(2));
        if (4 + numTables * 8 > cmap.limit()) {
            return 0;
        }
        int bestOffset = -1;
        int bestRank = -1;
        for (int i = 0; i < numTables; i++) {
            int rec = 4 + i * 8;
            int platformId = Short.toUnsignedInt(cmap.getShort(rec));
            int encodingId = Short.toUnsignedInt(cmap.getShort(rec + 2));
            int subOffset = cmap.getInt(rec + 4);
            if (subOffset < 0 || subOffset + 4 > cmap.limit()) {
                continue;
            }
            int fmt = Short.toUnsignedInt(cmap.getShort(subOffset));
            int rank = -1;
            if (fmt == 12 && ((platformId == 3 && encodingId == 10) || platformId == 0)) {
                rank = 100;
            } else if (fmt == 4 && ((platformId == 3 && encodingId == 1) || platformId == 0)) {
                rank = 80;
            }
            if (rank > bestRank) {
                bestRank = rank;
                bestOffset = subOffset;
            }
        }
        if (bestOffset < 0) {
            return 0;
        }

        int fmt = Short.toUnsignedInt(cmap.getShort(bestOffset));
        boolean lat = cmapHas(cmap, bestOffset, fmt, 'A')
                && cmapHas(cmap, bestOffset, fmt, 'a')
                && cmapHas(cmap, bestOffset, fmt, '0');
        boolean cyr = cmapHas(cmap, bestOffset, fmt, 0x0410) && cmapHas(cmap, bestOffset, fmt, 0x044F);
        boolean cjk = cmapHas(cmap, bestOffset, fmt, 0x3042)
                || cmapHas(cmap, bestOffset, fmt, 0x4E2D)
                || cmapHas(cmap, bestOffset, fmt, 0xD55C);
        return (lat ? 1 : 0) | (cyr ? 2 : 0) | (cjk ? 4 : 0);
    }

    private static boolean cmapHas(ByteBuffer cmap, int off, int fmt, int cp) {
        if (fmt == 4) {
            if (cp > 0xFFFF || off + 14 > cmap.limit()) {
                return false;
            }
            int segCount = Short.toUnsignedInt(cmap.getShort(off + 6)) / 2;
            int endCodes = off + 14;
            int startCodes = endCodes + segCount * 2 + 2;
            int idDeltas = startCodes + segCount * 2;
            int idRangeOffsets = idDeltas + segCount * 2;
            if (idRangeOffsets + segCount * 2 > cmap.limit()) {
                return false;
            }
            int lo = 0;
            int hi = segCount - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int end = Short.toUnsignedInt(cmap.getShort(endCodes + mid * 2));
                if (cp > end) {
                    lo = mid + 1;
                } else {
                    int start = Short.toUnsignedInt(cmap.getShort(startCodes + mid * 2));
                    if (cp < start) {
                        hi = mid - 1;
                    } else {
                        int rangeOffset = Short.toUnsignedInt(cmap.getShort(idRangeOffsets + mid * 2));
                        if (rangeOffset == 0) {
                            int delta = cmap.getShort(idDeltas + mid * 2);
                            return ((cp + delta) & 0xFFFF) != 0;
                        }
                        int glyphIdxAddr = idRangeOffsets + mid * 2 + rangeOffset + (cp - start) * 2;
                        if (glyphIdxAddr + 2 > cmap.limit()) {
                            return false;
                        }
                        return Short.toUnsignedInt(cmap.getShort(glyphIdxAddr)) != 0;
                    }
                }
            }
            return false;
        } else if (fmt == 12) {
            if (off + 16 > cmap.limit()) {
                return false;
            }
            int numGroups = cmap.getInt(off + 12);
            int groupsOff = off + 16;
            if (numGroups <= 0 || groupsOff + (long) numGroups * 12L > cmap.limit()) {
                return false;
            }
            int lo = 0;
            int hi = numGroups - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int g = groupsOff + mid * 12;
                int start = cmap.getInt(g);
                int end = cmap.getInt(g + 4);
                if (cp < start) {
                    hi = mid - 1;
                } else if (cp > end) {
                    lo = mid + 1;
                } else {
                    int startGlyph = cmap.getInt(g + 8);
                    return (startGlyph + (cp - start)) != 0;
                }
            }
            return false;
        }
        return false;
    }

    private static ByteBuffer readSlice(FileChannel ch, long offset, int length) throws IOException {
        if (offset < 0 || length <= 0) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.allocate(length).order(ByteOrder.BIG_ENDIAN);
        long pos = offset;
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) {
                return null;
            }
            pos += n;
        }
        buf.flip();
        return buf;
    }

    private static String sanitizeName(String raw) {
        // Strip colons/control chars so optionspr.txt key:value parsing always round-trips cleanly.
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != ':') {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    private static boolean isSymbolFontName(String family) {
        String lower = family.toLowerCase(Locale.ROOT);
        return lower.startsWith(".")
                || lower.contains("wingdings")
                || lower.contains("webdings")
                || lower.equals("symbol")
                || lower.endsWith(" symbol")
                || lower.endsWith(" symbols")
                || lower.equals("marlett")
                || lower.contains("cambria math")
                || lower.contains("mdl2")
                || lower.contains("fluent icons")
                || lower.contains("segoe icons")
                || lower.contains("emoji")
                || lower.contains("dingbats")
                || lower.contains("braille");
    }

    private static int tag(String s) {
        return (s.charAt(0) << 24) | (s.charAt(1) << 16) | (s.charAt(2) << 8) | s.charAt(3);
    }
}
