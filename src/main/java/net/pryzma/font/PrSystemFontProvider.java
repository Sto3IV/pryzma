package net.pryzma.font;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.providers.FreeTypeUtil;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.freetype.FT_Face;
import org.lwjgl.util.freetype.FT_Glyph_Metrics;
import org.lwjgl.util.freetype.FreeType;

/**
 * Loads an OS font file directly into Minecraft's native LWJGL FreeType {@link TrueTypeGlyphProvider},
 * matching the rendering path of resource-pack TTF fonts on both Vulkan and OpenGL without any
 * AWT rasterization or user-facing quality sliders.
 */
public final class PrSystemFontProvider {
    private static final int PUA_START = 0xE000;
    private static final int PUA_END = 0xF8FF;
    private static volatile int lastLoadedOversample = -1;

    /** No-op provider returned when no system font is active or a resource-pack font takes priority. */
    public static final GlyphProvider EMPTY_PROVIDER = new GlyphProvider() {
        @Override
        public @Nullable UnbakedGlyph getGlyph(int codepoint) {
            return null;
        }

        @Override
        public IntSet getSupportedGlyphs() {
            return IntSets.EMPTY_SET;
        }
    };

    private PrSystemFontProvider() {
    }

    /**
     * Loads {@code font} into a native {@link TrueTypeGlyphProvider}.
     *
     * @param previewCodepoints when non-null, restricts {@link GlyphProvider#getSupportedGlyphs()}
     *                          to the given characters so preview {@code FontSet} reloads stay under 2 ms
     *                          even for huge CJK system fonts.
     */
    public static GlyphProvider load(PrSystemFont font, @Nullable IntSet previewCodepoints) throws IOException {
        byte[] bytes = Files.readAllBytes(font.path());
        ByteBuffer fontData = MemoryUtil.memAlloc(bytes.length);
        fontData.put(bytes).flip();

        FT_Face face = null;
        try {
            synchronized (FreeTypeUtil.LIBRARY_LOCK) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    PointerBuffer faceBuffer = stack.mallocPointer(1);
                    FreeTypeUtil.assertError(
                            FreeType.FT_New_Memory_Face(FreeTypeUtil.getLibrary(), fontData, font.faceIndex(), faceBuffer),
                            "Initializing system font face " + font.family()
                    );
                    face = FT_Face.create(faceBuffer.get());
                }

                // Unlike vanilla's JSON loader, FreeType handles OpenType CFF (.otf) identically to TrueType (.ttf).
                String format = FreeType.FT_Get_Font_Format(face);
                if (!"TrueType".equals(format) && !"CFF".equals(format)) {
                    throw new IOException("Unsupported font format '" + format + "' for " + font.family());
                }

                FreeTypeUtil.assertError(
                        FreeType.FT_Select_Charmap(face, FreeType.FT_ENCODING_UNICODE),
                        "Select unicode charmap for " + font.family()
                );

                float oversample = computeOversample();
                if (previewCodepoints == null) {
                    lastLoadedOversample = Math.round(oversample);
                }
                FontMetrics metrics = computeAutoMetrics(face);
                TrueTypeGlyphProvider delegate = new TrueTypeGlyphProvider(
                        fontData, face, metrics.size(), oversample, 0.0f, metrics.shiftY(), ""
                );
                return new FilteredGlyphProvider(delegate, previewCodepoints);
            }
        } catch (Exception ex) {
            synchronized (FreeTypeUtil.LIBRARY_LOCK) {
                if (face != null) {
                    FreeType.FT_Done_Face(face);
                }
            }
            MemoryUtil.memFree(fontData);
            if (ex instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("Failed to initialize system font " + font.family(), ex);
        }
    }

    /** Returns true when a GUI scale change moves the target FreeType oversample tier. */
    public static boolean needsReloadForGuiScale(int guiScale) {
        int loaded = lastLoadedOversample;
        if (loaded < 0) {
            return false;
        }
        return targetOversample(guiScale) != loaded;
    }

    private static int targetOversample(int guiScale) {
        // Clamping the floor at 3x looked clever at 1080p until we tested a 520x386 window at guiScale=1
        // and watched 3:1 bilinear minification without mipmaps chew horizontal strokes to ribbons. 1:1 wins.
        return Math.clamp(guiScale, 1, 6);
    }

    private static float computeOversample() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getWindow() != null) {
                return (float) targetOversample(mc.getWindow().getGuiScale());
            }
        } catch (Throwable ignored) {
        }
        return 3.0f;
    }

    /**
     * Normalizes cap-height and vertical baseline from the font's own FreeType metrics so any OS face
     * sits cleanly centered inside Minecraft's 8 px line height and 20 px buttons without manual tuning.
     */
    private static FontMetrics computeAutoMetrics(FT_Face face) {
        int unitsPerEm = Short.toUnsignedInt(face.units_per_EM());
        if (unitsPerEm <= 0) {
            return new FontMetrics(11.0f, 0.5f);
        }

        float capRatio = 0.70f;
        int hIdx = FreeType.FT_Get_Char_Index(face, 'H');
        if (hIdx != 0 && FreeType.FT_Load_Glyph(face, hIdx, FreeType.FT_LOAD_NO_SCALE) == 0 && face.glyph() != null) {
            FT_Glyph_Metrics gm = face.glyph().metrics();
            long hHeight = gm.height();
            if (hHeight > 0) {
                float measured = hHeight / (float) unitsPerEm;
                if (measured > 0.35f && measured < 1.05f) {
                    capRatio = measured;
                }
            }
        }

        // Target ~7.3 logical pixels of cap height (matches vanilla 7 px uppercase with subtle breathing room).
        float size = Math.clamp(7.3f / capRatio, 9.0f, 13.0f);
        // Center the measured cap height vertically inside Minecraft's 8 px glyph box (baseline sits at y = 7).
        float capPx = size * capRatio;
        float shiftY = Math.clamp((7.5f - capPx) * 0.5f + 0.35f, -1.0f, 1.5f);
        return new FontMetrics(size, shiftY);
    }

    private record FontMetrics(float size, float shiftY) {
    }

    /**
     * Wraps {@link TrueTypeGlyphProvider} to skip Private Use Area glyphs (preserving resource-pack
     * and server HUD icons) and optionally restrict codepoints for instant UI previews.
     */
    private static final class FilteredGlyphProvider implements GlyphProvider {
        private final TrueTypeGlyphProvider delegate;
        private final @Nullable IntSet previewSubset;
        private @Nullable IntSet cachedSupported;

        private FilteredGlyphProvider(TrueTypeGlyphProvider delegate, @Nullable IntSet previewSubset) {
            this.delegate = delegate;
            this.previewSubset = previewSubset;
        }

        @Override
        public @Nullable UnbakedGlyph getGlyph(int codepoint) {
            if (codepoint >= PUA_START && codepoint <= PUA_END) {
                return null;
            }
            if (previewSubset != null && !previewSubset.contains(codepoint)) {
                return null;
            }
            return delegate.getGlyph(codepoint);
        }

        @Override
        public IntSet getSupportedGlyphs() {
            if (cachedSupported != null) {
                return cachedSupported;
            }
            IntSet raw = delegate.getSupportedGlyphs();
            if (previewSubset != null) {
                IntSet filtered = new IntOpenHashSet(previewSubset.size());
                previewSubset.forEach(cp -> {
                    if ((cp < PUA_START || cp > PUA_END) && raw.contains(cp)) {
                        filtered.add(cp);
                    }
                });
                cachedSupported = filtered;
                return filtered;
            }
            IntSet filtered = new IntOpenHashSet(raw.size());
            raw.forEach(cp -> {
                if (cp < PUA_START || cp > PUA_END) {
                    filtered.add(cp);
                }
            });
            cachedSupported = filtered;
            return filtered;
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
