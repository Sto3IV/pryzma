package net.pryzma.gui;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.ARGB;
import net.pryzma.render.PrFontUtils;

/**
 * Selects a clean, slot-free GUI panel region from the active resource pack stack and renders it
 * directly via UV nine-slice blits from Minecraft's native {@code TextureManager} (zero custom GPU
 * allocations, full HD 32x/64x/128x fidelity, and exact alpha transparency on both Vulkan and OpenGL).
 */
final class PrPackGuiBackdrop {
    private static final Identifier TEX_GENERIC_54 = Identifier.withDefaultNamespace("textures/gui/container/generic_54.png");
    private static final Identifier TEX_CRAFTING = Identifier.withDefaultNamespace("textures/gui/container/crafting_table.png");
    private static final Identifier TEX_DEMO_BG = Identifier.withDefaultNamespace("textures/gui/demo_background.png");
    private static final Identifier TEX_INVENTORY = Identifier.withDefaultNamespace("textures/gui/container/inventory.png");
    private static final Identifier TEX_EFFECT_BG = Identifier.withDefaultNamespace("textures/gui/sprites/container/inventory/effect_background.png");
    private static final Identifier TEX_SOCIAL_BG = Identifier.withDefaultNamespace("textures/gui/sprites/social_interactions/background.png");
    private static final Identifier TEX_POPUP_BG = Identifier.withDefaultNamespace("textures/gui/sprites/popup/background.png");
    private static final Identifier SPRITE_EFFECT_BG = Identifier.withDefaultNamespace("container/inventory/effect_background");
    private static final Identifier SPRITE_SOCIAL_BG = Identifier.withDefaultNamespace("social_interactions/background");
    private static final Identifier SPRITE_POPUP_BG = Identifier.withDefaultNamespace("popup/background");

    private record PatchSpec(
            Identifier texture,
            int texW,
            int texH,
            int srcX,
            int topY,
            int centerY,
            int centerH,
            int botY,
            int patchW,
            int bx,
            int topBy,
            int botBy
    ) {
    }

    private record SurfaceStats(double opaqueRatio, double avgR, double avgG, double avgB, double maxRowJump) {
        double luminance() {
            return 0.299 * avgR + 0.587 * avgG + 0.114 * avgB;
        }
    }

    private final PatchSpec spec;
    private final Identifier atlasSprite;
    private final boolean customPack;
    private final int contentInsetX;
    private final int contentInsetY;
    private final int titleColor;
    private final int bodyColor;
    private final int digitsColor;
    private final int dividerColor;
    private final boolean textShadow;
    private final boolean darkFormats;

    private PrPackGuiBackdrop(PatchSpec spec, Identifier atlasSprite, boolean customPack,
            int contentInsetX, int contentInsetY, SurfaceStats stats) {
        this.spec = spec;
        this.atlasSprite = atlasSprite;
        this.customPack = customPack;
        this.contentInsetX = contentInsetX;
        this.contentInsetY = contentInsetY;

        boolean lightSurface = stats.opaqueRatio() >= 0.55 && stats.luminance() >= 136.0;
        if (lightSurface) {
            this.titleColor = 0xFF7A4400;
            this.bodyColor = 0xFF1F1F1F;
            this.digitsColor = 0xFF4A4A4A;
            this.dividerColor = 0x44303030;
            this.textShadow = false;
            this.darkFormats = true;
        } else {
            this.titleColor = 0xFFFFC857;
            this.bodyColor = 0xFFE8EEF5;
            this.digitsColor = 0xFF9ABBD1;
            this.dividerColor = 0x447CCEF0;
            this.textShadow = true;
            this.darkFormats = false;
        }
    }

    static PrPackGuiBackdrop load(ResourceManager rm) {
        if (rm != null) {
            // 1. Clean container header + bottom border (generic_54 / crafting_table) when overridden and free of slot bars.
            PrPackGuiBackdrop containerHdr = tryContainerHeader(rm, TEX_GENERIC_54, 216);
            if (containerHdr != null) {
                return containerHdr;
            }
            containerHdr = tryContainerHeader(rm, TEX_CRAFTING, 160);
            if (containerHdr != null) {
                return containerHdr;
            }

            // 2. Custom slot-free demo_background window (0..248 x 0..166), skipping untouched 16x vanilla grey copies.
            PrPackGuiBackdrop demo = tryDemoWindow(rm, true, false);
            if (demo != null) {
                return demo;
            }

            // 3. Modern 1.20.2+ GUI-atlas nine-slice clean panels (rendered via blitSprite so 24-bit RGB sprites use RGBA8 gui.png-atlas).
            PrPackGuiBackdrop spritePanel = tryNineSliceSprite(rm, TEX_EFFECT_BG, SPRITE_EFFECT_BG);
            if (spritePanel != null) {
                return spritePanel;
            }
            spritePanel = tryNineSliceSprite(rm, TEX_SOCIAL_BG, SPRITE_SOCIAL_BG);
            if (spritePanel != null) {
                return spritePanel;
            }
            spritePanel = tryNineSliceSprite(rm, TEX_POPUP_BG, SPRITE_POPUP_BG);
            if (spritePanel != null) {
                return spritePanel;
            }

            // 4. Classic potion-effect plaque below inventory.png (0..120 x 166..198) for RPG packs with transparent container headers.
            PrPackGuiBackdrop plaque = tryInventoryPlaque(rm);
            if (plaque != null) {
                return plaque;
            }

            // 5. Transparent glass HUD packs that intentionally clear the interior of demo_background.
            PrPackGuiBackdrop glassDemo = tryDemoWindow(rm, true, true);
            if (glassDemo != null) {
                return glassDemo;
            }

            // 6. Standard vanilla textured window fallback when the active pack defines no custom GUI panels.
            PrPackGuiBackdrop vanillaDemo = tryDemoWindow(rm, false, true);
            if (vanillaDemo != null) {
                return vanillaDemo;
            }
        }
        return new PrPackGuiBackdrop(null, null, false, 0, 0, new SurfaceStats(1.0, 198, 198, 198, 0.0));
    }

    boolean isCustomPack() {
        return customPack;
    }

    int contentInsetX() {
        return contentInsetX;
    }

    int contentInsetY() {
        return contentInsetY;
    }

    int titleColor() {
        return titleColor;
    }

    int bodyColor() {
        return bodyColor;
    }

    int digitsColor() {
        return digitsColor;
    }

    int dividerColor() {
        return dividerColor;
    }

    boolean textShadow() {
        return textShadow;
    }

    boolean darkFormats() {
        return darkFormats;
    }

    void render(GuiGraphicsExtractor g, int x, int y, int width, int height) {
        if (width <= 2 || height <= 2) {
            return;
        }
        if (atlasSprite != null) {
            g.blitSprite(RenderPipelines.GUI_TEXTURED, atlasSprite, x, y, width, height);
            return;
        }
        if (spec == null) {
            g.fill(x, y, x + width, y + height, 0xFFC6C6C6);
            return;
        }
        int bx = Math.min(spec.bx(), Math.min(spec.patchW() / 3, width / 3));
        int topBy = Math.min(spec.topBy(), height / 3);
        int botBy = Math.min(spec.botBy(), height / 3);
        int cw = Math.max(1, spec.patchW() - bx * 2);
        int ch = Math.max(1, spec.centerH());
        int rightSrcX = spec.srcX() + spec.patchW() - bx;
        int innerX0 = x + bx;
        int innerX1 = x + width - bx;
        int innerY0 = y + topBy;
        int innerY1 = y + height - botBy;

        // Center tiles
        for (int dy = innerY0; dy < innerY1; dy += ch) {
            int th = Math.min(ch, innerY1 - dy);
            for (int dx = innerX0; dx < innerX1; dx += cw) {
                int tw = Math.min(cw, innerX1 - dx);
                g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), dx, dy,
                        (float) (spec.srcX() + bx), (float) spec.centerY(), tw, th, spec.texW(), spec.texH());
            }
        }
        // Top & bottom borders
        for (int dx = innerX0; dx < innerX1; dx += cw) {
            int tw = Math.min(cw, innerX1 - dx);
            if (topBy > 0) {
                g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), dx, y,
                        (float) (spec.srcX() + bx), (float) spec.topY(), tw, topBy, spec.texW(), spec.texH());
            }
            if (botBy > 0) {
                g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), dx, innerY1,
                        (float) (spec.srcX() + bx), (float) spec.botY(), tw, botBy, spec.texW(), spec.texH());
            }
        }
        // Left & right borders
        if (bx > 0) {
            for (int dy = innerY0; dy < innerY1; dy += ch) {
                int th = Math.min(ch, innerY1 - dy);
                g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), x, dy,
                        (float) spec.srcX(), (float) spec.centerY(), bx, th, spec.texW(), spec.texH());
                g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), innerX1, dy,
                        (float) rightSrcX, (float) spec.centerY(), bx, th, spec.texW(), spec.texH());
            }
        }
        // Four corners
        if (bx > 0 && topBy > 0) {
            g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), x, y,
                    (float) spec.srcX(), (float) spec.topY(), bx, topBy, spec.texW(), spec.texH());
            g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), innerX1, y,
                    (float) rightSrcX, (float) spec.topY(), bx, topBy, spec.texW(), spec.texH());
        }
        if (bx > 0 && botBy > 0) {
            g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), x, innerY1,
                    (float) spec.srcX(), (float) spec.botY(), bx, botBy, spec.texW(), spec.texH());
            g.blit(RenderPipelines.GUI_TEXTURED, spec.texture(), innerX1, innerY1,
                    (float) rightSrcX, (float) spec.botY(), bx, botBy, spec.texW(), spec.texH());
        }
    }

    private static PrPackGuiBackdrop tryContainerHeader(ResourceManager rm, Identifier loc, int bottomRowY) {
        try (NativeImage img = readImage(rm, loc, true)) {
            if (img == null || img.getWidth() < 176 || img.getHeight() < 222) {
                return null;
            }
            double s = img.getWidth() / 256.0;
            SurfaceStats stats = analyzeRect(img,
                    (int) Math.round(6 * s), (int) Math.round(5 * s),
                    (int) Math.round(164 * s), (int) Math.round(10 * s));
            if (stats.opaqueRatio() >= 0.92 && stats.maxRowJump() <= 16.0) {
                PatchSpec spec = new PatchSpec(loc, 256, 256, 0, 0, 5, 10, bottomRowY, 176, 6, 5, 6);
                return new PrPackGuiBackdrop(spec, null, true, 0, 0, stats);
            }
        }
        return null;
    }

    private static PrPackGuiBackdrop tryDemoWindow(ResourceManager rm, boolean requireCustomPack, boolean allowTransparentOrFlat) {
        try (NativeImage img = readImage(rm, TEX_DEMO_BG, requireCustomPack)) {
            if (img == null || img.getWidth() < 248 || img.getHeight() < 166) {
                return null;
            }
            double s = img.getWidth() / 256.0;
            SurfaceStats stats = analyzeRect(img,
                    (int) Math.round(8 * s), (int) Math.round(8 * s),
                    (int) Math.round(232 * s), (int) Math.round(150 * s));
            boolean unmodified16xVanillaCopy = img.getWidth() == 256 && isFlatVanillaGrey(stats);
            if (allowTransparentOrFlat || (stats.opaqueRatio() >= 0.85 && !unmodified16xVanillaCopy)) {
                PatchSpec spec = new PatchSpec(TEX_DEMO_BG, 256, 256, 0, 0, 8, 150, 158, 248, 8, 8, 8);
                return new PrPackGuiBackdrop(spec, null, requireCustomPack, 3, 4, stats);
            }
        }
        return null;
    }

    private static PrPackGuiBackdrop tryNineSliceSprite(ResourceManager rm, Identifier fileLoc, Identifier spriteId) {
        try (NativeImage img = readImage(rm, fileLoc, true)) {
            if (img == null || img.getWidth() < 16 || img.getHeight() < 12) {
                return null;
            }
            int pxBx = Math.max(2, img.getWidth() / 4);
            int pxBy = Math.max(2, img.getHeight() / 4);
            SurfaceStats stats = analyzeRect(img, pxBx, pxBy,
                    Math.max(1, img.getWidth() - pxBx * 2), Math.max(1, img.getHeight() - pxBy * 2));
            if (stats.opaqueRatio() >= 0.80) {
                return new PrPackGuiBackdrop(null, spriteId, true, 2, 1, stats);
            }
        }
        return null;
    }

    private static PrPackGuiBackdrop tryInventoryPlaque(ResourceManager rm) {
        try (NativeImage img = readImage(rm, TEX_INVENTORY, true)) {
            if (img == null || img.getWidth() < 120 || img.getHeight() < 198) {
                return null;
            }
            double s = img.getWidth() / 256.0;
            // 120x32 legacy effect plaque at (0, 166) with wide 30px side margins so scroll curls stay strictly on the edges.
            int bx = 30;
            int by = 10;
            SurfaceStats stats = analyzeRect(img,
                    (int) Math.round(bx * s), (int) Math.round((166 + by) * s),
                    (int) Math.round((120 - bx * 2) * s), (int) Math.round((32 - by * 2) * s));
            if (stats.opaqueRatio() >= 0.80) {
                PatchSpec spec = new PatchSpec(TEX_INVENTORY, 256, 256, 0, 166, 166 + by, 32 - by * 2, 198 - by, 120, bx, by, by);
                return new PrPackGuiBackdrop(spec, null, true, 5, 1, stats);
            }
        }
        return null;
    }

    private static NativeImage readImage(ResourceManager rm, Identifier loc, boolean requireCustomPack) {
        Optional<Resource> opt = rm.getResource(loc);
        if (opt.isEmpty()) {
            return null;
        }
        Resource res = opt.get();
        if (requireCustomPack && PrFontUtils.isVanillaPack(res)) {
            return null;
        }
        try (InputStream in = res.open()) {
            return NativeImage.read(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isFlatVanillaGrey(SurfaceStats s) {
        return Math.abs(s.avgR() - 198.0) < 3.0
                && Math.abs(s.avgG() - 198.0) < 3.0
                && Math.abs(s.avgB() - 198.0) < 3.0
                && s.maxRowJump() < 1.5;
    }

    private static SurfaceStats analyzeRect(NativeImage img, int rx, int ry, int rw, int rh) {
        int ix0 = Math.clamp(rx, 0, Math.max(0, img.getWidth() - 1));
        int iy0 = Math.clamp(ry, 0, Math.max(0, img.getHeight() - 1));
        int ix1 = Math.clamp(rx + Math.max(1, rw), ix0 + 1, img.getWidth());
        int iy1 = Math.clamp(ry + Math.max(1, rh), iy0 + 1, img.getHeight());

        long total = 0;
        long opaque = 0;
        double sumR = 0.0;
        double sumG = 0.0;
        double sumB = 0.0;
        double prevRowLum = Double.NaN;
        double maxJump = 0.0;

        for (int y = iy0; y < iy1; y++) {
            double rowLumSum = 0.0;
            int rowOp = 0;
            for (int x = ix0; x < ix1; x++) {
                total++;
                int px = img.getPixel(x, y);
                int a = ARGB.alpha(px);
                if (a >= 100) {
                    int r = ARGB.red(px);
                    int g = ARGB.green(px);
                    int b = ARGB.blue(px);
                    opaque++;
                    sumR += r;
                    sumG += g;
                    sumB += b;
                    rowLumSum += 0.299 * r + 0.587 * g + 0.114 * b;
                    rowOp++;
                }
            }
            if (rowOp > 0) {
                double rowLum = rowLumSum / rowOp;
                if (!Double.isNaN(prevRowLum)) {
                    maxJump = Math.max(maxJump, Math.abs(rowLum - prevRowLum));
                }
                prevRowLum = rowLum;
            }
        }
        if (total == 0 || opaque == 0) {
            return new SurfaceStats(0.0, 0.0, 0.0, 0.0, 0.0);
        }
        return new SurfaceStats(
                (double) opaque / (double) total,
                sumR / opaque,
                sumG / opaque,
                sumB / opaque,
                maxJump);
    }
}
