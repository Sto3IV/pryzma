package net.pryzma.lightmap;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.pryzma.Pryzma;

/**
 * The GUI draws with a white lightmap while the game's lightmap texture holds a custom lightmap, as OptiFine
 * does ({@code LightTexture.setAllowed(false)} around the GUI in {@code GameRenderer.render}).
 */
public final class PrGuiLightmap {
    public static final Identifier WHITE_LIGHTMAP = Identifier.fromNamespaceAndPath(Pryzma.MODID, "dynamic/gui_lightmap");

    private static boolean customLightmap;
    private static boolean guiPhase;
    private static TextureResources white;

    private PrGuiLightmap() {
    }

    public static void onLevelLightmap(boolean custom) {
        customLightmap = custom;
    }

    public static void beginGui() {
        guiPhase = true;
    }

    public static void endGui() {
        guiPhase = false;
    }

    public static boolean replacesLightmap() {
        return guiPhase && customLightmap;
    }

    public static Identifier substitute(Identifier location) {
        if (!replacesLightmap()) {
            return location;
        }
        if (white == null) {
            try (NativeImage pixels = new NativeImage(16, 16, false)) {
                pixels.fillRect(0, 0, 16, 16, 0xFFFFFFFF);
                white = TextureResources.from2dImage(() -> "pryzma_white_lightmap", pixels);
            }
            Minecraft.getInstance().getTextureManager().registerProvider(WHITE_LIGHTMAP, new ExternalTextureProvider(white));
        }
        return WHITE_LIGHTMAP;
    }
}
