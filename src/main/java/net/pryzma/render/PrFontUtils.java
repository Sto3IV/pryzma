package net.pryzma.render;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.VanillaPackResources;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.InactiveProfiler;
import net.pryzma.PryzmaConfig;
import net.pryzma.mixin.MinecraftAccessor;

/**
 * Manages custom font routing, legacy Classic resource-pack HD bitmap font mapping,
 * resource pack font filtering when custom fonts are disabled, and live font reloading.
 */
public final class PrFontUtils {
    private static final Object RELOAD_LOCK = new Object();
    private static boolean reloadInFlight = false;
    private static boolean reloadPending = false;

    private PrFontUtils() {}

    /** Returns true when vanilla Force Unicode Font is active (overrides both OS and resource-pack fonts). */
    public static boolean isForceUnicodeActive() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.options != null && Boolean.TRUE.equals(mc.options.forceUnicodeFont().get());
    }

    /**
     * Resolves high-definition bitmap font textures (Classic resource-pack formats)
     * when Custom Fonts is enabled and Force Unicode is off.
     *
     * <p>Checks {@code assets/<namespace>/optifine/font/...} and {@code assets/<namespace>/mcpatcher/font/...}.
     */
    public static Identifier getHdFontLocation(Identifier fontLoc, ResourceManager rm) {
        if (!PryzmaConfig.prCustomFonts || isForceUnicodeActive() || fontLoc == null || rm == null) {
            return fontLoc;
        }

        String path = fontLoc.getPath();
        String subPath;
        if (path.startsWith("textures/")) {
            subPath = path.substring("textures/".length());
        } else {
            subPath = path;
        }

        // 1. Check OptiFine path: optifine/...
        Identifier optifineLoc = Identifier.fromNamespaceAndPath(fontLoc.getNamespace(), "optifine/" + subPath);
        if (rm.getResource(optifineLoc).isPresent()) {
            return optifineLoc;
        }

        // 2. Check MCPatcher legacy path: mcpatcher/...
        Identifier mcpatcherLoc = Identifier.fromNamespaceAndPath(fontLoc.getNamespace(), "mcpatcher/" + subPath);
        if (rm.getResource(mcpatcherLoc).isPresent()) {
            return mcpatcherLoc;
        }

        return fontLoc;
    }

    /**
     * Opens an image stream for bitmap glyph providers.
     * <ul>
     *   <li>When Custom Fonts is ON: respects HD font overrides or active resource pack textures.</li>
     *   <li>When Custom Fonts is OFF: ignores pack overrides and forces genuine vanilla textures.</li>
     * </ul>
     */
    public static InputStream openFontImageStream(
        ResourceManager rm,
        Identifier location,
        Operation<InputStream> original
    ) throws IOException {
        if (!PryzmaConfig.prCustomFonts || isForceUnicodeActive()) {
            try {
                List<Resource> stack = rm.getResourceStack(location);
                for (Resource res : stack) {
                    if (isVanillaPack(res)) {
                        return res.open();
                    }
                }
            } catch (Exception ignored) {
            }
            return original.call(rm, location);
        }

        Identifier hdLoc = getHdFontLocation(location, rm);
        if (!hdLoc.equals(location)) {
            return rm.open(hdLoc);
        }
        return original.call(rm, location);
    }

    /**
     * Filters font definition resources when Custom Fonts is OFF,
     * stripping any font definitions originating from custom resource packs (e.g. TTF/OTF definitions).
     */
    public static List<Resource> filterCustomFontResources(List<Resource> resources) {
        if (resources == null || resources.isEmpty() || (PryzmaConfig.prCustomFonts && !isForceUnicodeActive())) {
            return resources;
        }

        List<Resource> filtered = new ArrayList<>();
        for (Resource res : resources) {
            if (isVanillaPack(res)) {
                filtered.add(res);
            }
        }
        return filtered;
    }

    /**
     * Checks whether any non-vanilla user resource pack currently provides a custom default font
     * (either via a {@code font/default.json} / {@code font/include/default.json} definition or
     * custom bitmap sheets under {@code textures/font/}, {@code optifine/font/}, or {@code mcpatcher/font/}).
     */
    public static boolean hasResourcePackDefaultFont(ResourceManager rm) {
        if (rm == null) {
            return false;
        }
        Identifier[] candidates = {
            Identifier.withDefaultNamespace("font/default.json"),
            Identifier.withDefaultNamespace("font/include/default.json"),
            Identifier.withDefaultNamespace("textures/font/ascii.png"),
            Identifier.withDefaultNamespace("optifine/font/ascii.png"),
            Identifier.withDefaultNamespace("mcpatcher/font/ascii.png"),
            Identifier.withDefaultNamespace("textures/font/nonlatin_european.png")
        };
        for (Identifier loc : candidates) {
            List<Resource> stack = rm.getResourceStack(loc);
            for (Resource res : stack) {
                if (!isVanillaPack(res)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Determines whether a resource originates from vanilla or built-in non-custom sources.
     */
    public static boolean isVanillaPack(Resource resource) {
        if (resource == null) {
            return false;
        }
        if (resource.source() instanceof VanillaPackResources) {
            return true;
        }
        String packId = resource.sourcePackId();
        if (packId == null) {
            return false;
        }
        return "vanilla".equals(packId)
            || "mod_resources".equals(packId)
            || "programmer_art".equals(packId)
            || "high_contrast".equals(packId)
            || packId.startsWith("mod/")
            || packId.startsWith("mod:");
    }

    /**
     * Asynchronously triggers a dynamic reload of the Minecraft FontManager without
     * reloading the entire texture manager or triggering an expensive texture atlas rebuild.
     * Coalesces rapid sequential selections so fast arrow-key scrolling never finishes out of order.
     */
    public static void reloadFonts() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        FontManager fontManager = ((MinecraftAccessor) mc).pryzma$getFontManager();
        if (fontManager == null) {
            return;
        }
        ResourceManager resourceManager = mc.getResourceManager();
        if (resourceManager == null) {
            return;
        }

        synchronized (RELOAD_LOCK) {
            if (reloadInFlight) {
                reloadPending = true;
                return;
            }
            reloadInFlight = true;
        }

        PreparableReloadListener.PreparationBarrier barrier = CompletableFuture::completedFuture;
        Executor background = Util.backgroundExecutor();
        try {
            fontManager.reload(new PreparableReloadListener.SharedState(resourceManager), background, barrier, mc)
                    .whenComplete((v, err) -> finishReload(mc));
        } catch (RuntimeException t) {
            finishReload(mc);
            throw t;
        }
    }

    private static void finishReload(Minecraft mc) {
        boolean runAgain;
        synchronized (RELOAD_LOCK) {
            if (reloadPending) {
                reloadPending = false;
                reloadInFlight = false;
                runAgain = true;
            } else {
                reloadInFlight = false;
                runAgain = false;
            }
        }
        if (runAgain && mc != null) {
            mc.execute(PrFontUtils::reloadFonts);
        }
    }
}
