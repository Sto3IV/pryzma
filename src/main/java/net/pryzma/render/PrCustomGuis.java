package net.pryzma.render;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.VanillaPackResources;
import net.pryzma.PryzmaConfig;

/**
 * Enforces {@link PryzmaConfig#prCustomGuis}: when disabled, external resource packs cannot
 * override vanilla or mod GUI textures, sprites, or the GUI atlas definition.
 */
public final class PrCustomGuis {
    private PrCustomGuis() {
    }

    /** True when the given pack is a built-in vanilla or mod resource pack whose default GUIs must stay intact. */
    public static boolean isBuiltInOrModPack(PackResources pack) {
        if (pack == null) {
            return true;
        }
        if (pack instanceof VanillaPackResources) {
            return true;
        }
        String packId = pack.packId();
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

    /** Fast check for whether GUI filtering should apply to a pack at all. */
    public static boolean shouldFilterPack(PackType type, PackResources pack) {
        if (PryzmaConfig.prCustomGuis || type != PackType.CLIENT_RESOURCES || pack == null) {
            return false;
        }
        return !isBuiltInOrModPack(pack);
    }

    /**
     * Identifies GUI textures, sprites, nine-slice metadata, and GUI atlas definitions across both
     * vanilla ({@code textures/gui/...}) and mods ({@code textures/<mod>/gui/...}, e.g. JEI).
     */
    public static boolean isGuiResource(Identifier location) {
        if (location == null) {
            return false;
        }
        String path = location.getPath();
        if (path.endsWith(".mcmeta")) {
            path = path.substring(0, path.length() - ".mcmeta".length());
        }
        return path.startsWith("textures/gui/")
                || (path.startsWith("textures/") && path.contains("/gui/"))
                || path.startsWith("optifine/gui/")
                || path.startsWith("mcpatcher/gui/")
                || path.equals("atlases/gui.json");
    }

    public static boolean shouldSkip(PackType type, PackResources pack, Identifier location) {
        return shouldFilterPack(type, pack) && isGuiResource(location);
    }
}
