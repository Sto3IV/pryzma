package net.pryzma.render;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLCapabilities;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.pryzma.PryzmaConfig;

/**
 * Mipmap Type, Texture Filtering, and Anisotropic Filtering coordination for the block atlas and
 * terrain samplers (OpenGL and Vulkan, with and without shaders).
 */
public final class PrTextureFilter {
    private static int anisotropy = -1;
    private static float maxAnisotropy;

    private static int appliedMipmapLevels = -1;
    private static int appliedAnisotropyBit = -1;

    private PrTextureFilter() {
    }

    /** GL minification filter for mipmapped terrain textures: Nearest, Linear, Bilinear, Trilinear. */
    public static int minFilter() {
        return switch (PryzmaConfig.prMipmapType) {
            case 1 -> GL11.GL_NEAREST_MIPMAP_LINEAR;
            case 2 -> GL11.GL_LINEAR_MIPMAP_NEAREST;
            case 3 -> GL11.GL_LINEAR_MIPMAP_LINEAR;
            default -> GL11.GL_NEAREST_MIPMAP_NEAREST;
        };
    }

    /** Effective anisotropy factor (1 when disabled, 2..16 clamped to hardware limit when active). */
    public static int effectiveAnisotropy(Options options) {
        if (options == null || options.mipmapLevels().get() <= 0
                || options.textureFiltering().get() != TextureFilteringMethod.ANISOTROPIC) {
            return 1;
        }
        int requested = PryzmaConfig.prAfLevel > 1 ? PryzmaConfig.prAfLevel : options.maxAnisotropyValue();
        int limit = 16;
        try {
            var device = RenderSystem.getDevice();
            if (device != null) {
                limit = Math.max(1, device.getDeviceInfo().limits().maxAnisotropy());
            }
        } catch (Throwable ignored) {
        }
        return Math.clamp(requested, 1, limit);
    }

    /** Effective anisotropy bit (0 when OFF/non-anisotropic, 1..4 for 2x..16x) for Stitcher padding. */
    public static int effectiveAnisotropyBit(Options options) {
        int af = effectiveAnisotropy(options);
        if (af <= 1) {
            return 0;
        }
        return Math.clamp(Integer.numberOfTrailingZeros(Integer.highestOneBit(af)), 1, 4);
    }

    /** Snapshots the atlas-relevant filtering state when a settings screen opens. */
    public static void captureAtlasState(Minecraft mc) {
        if (mc == null || mc.options == null) {
            return;
        }
        if (appliedMipmapLevels < 0) {
            appliedMipmapLevels = mc.options.mipmapLevels().get();
            appliedAnisotropyBit = effectiveAnisotropyBit(mc.options);
        }
    }

    /** Forces the tracked atlas state to match current options after an external reload. */
    public static void syncAppliedAtlasState(Minecraft mc) {
        if (mc == null || mc.options == null) {
            return;
        }
        appliedMipmapLevels = mc.options.mipmapLevels().get();
        appliedAnisotropyBit = effectiveAnisotropyBit(mc.options);
    }

    /** Triggers vanilla's mipmap + anisotropy atlas re-stitch whenever either parameter changed. */
    public static boolean applyPendingAtlasReloadIfNeeded(Minecraft mc) {
        if (mc == null || mc.options == null) {
            return false;
        }
        int curMip = mc.options.mipmapLevels().get();
        int curAnisoBit = effectiveAnisotropyBit(mc.options);
        if (appliedMipmapLevels < 0) {
            appliedMipmapLevels = curMip;
            appliedAnisotropyBit = curAnisoBit;
            return false;
        }
        if (curMip != appliedMipmapLevels || curAnisoBit != appliedAnisotropyBit) {
            appliedMipmapLevels = curMip;
            appliedAnisotropyBit = curAnisoBit;
            mc.updateMaxMipLevel(curMip);
            mc.delayTextureReload();
            resetTerrainSampler();
            return true;
        }
        return false;
    }

    /** Asks vanilla's LevelExtractor to recreate its chunkLayerSampler on the next frame. */
    public static void resetTerrainSampler() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.levelExtractor != null) {
            mc.levelExtractor.resetSampler();
        }
    }

    /** Legacy helper: sets anisotropy directly on a bound GL texture when no sampler object overrides it. */
    public static void applyAnisotropy() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null) {
            if (mc.options.mipmapLevels().get() == 0
                    || mc.options.textureFiltering().get() != TextureFilteringMethod.ANISOTROPIC) {
                return;
            }
        }
        try {
            if (anisotropy < 0) {
                GLCapabilities caps = GL.getCapabilities();
                anisotropy = caps != null && (caps.GL_EXT_texture_filter_anisotropic || caps.GL_ARB_texture_filter_anisotropic) ? 1 : 0;
                if (anisotropy == 1) {
                    maxAnisotropy = GL11.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                }
            }
            if (anisotropy == 1) {
                float level = Math.max(1.0F, Math.min(PryzmaConfig.prAfLevel, maxAnisotropy));
                GL11.glTexParameterf(GL11.GL_TEXTURE_2D, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, level);
            }
        } catch (Throwable ignored) {
            // Renderpearl Vulkan backend or headless environment where OpenGL context is absent
        }
    }
}
