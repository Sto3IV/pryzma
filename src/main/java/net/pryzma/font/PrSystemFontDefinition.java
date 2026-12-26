package net.pryzma.font;

import java.io.IOException;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.MapCodec;
import net.minecraft.client.gui.font.providers.GlyphProviderDefinition;
import net.minecraft.client.gui.font.providers.GlyphProviderType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.pryzma.Pryzma;
import net.pryzma.PryzmaConfig;
import net.pryzma.render.PrFontUtils;

/**
 * Injected into {@code minecraft:default} by {@code FontManagerMixin}.
 *
 * <p>Priority contract:
 * <ol>
 *   <li>If vanilla {@code Force Unicode Font} is ON, it overrides both resource-pack and OS fonts.</li>
 *   <li>Otherwise, if {@code Resourcepack Font} ({@link PryzmaConfig#prCustomFonts}) is ON and an active resource pack
 *       provides its own default font, the resource pack wins.</li>
 *   <li>Otherwise, if the player chose an OS font ({@link PryzmaConfig#prSystemFont}), it is loaded
 *       natively through FreeType on top of the vanilla fallback stack.</li>
 *   <li>Otherwise, vanilla Minecraft fonts render untouched.</li>
 * </ol>
 */
public final class PrSystemFontDefinition implements GlyphProviderDefinition {
    public static final PrSystemFontDefinition INSTANCE = new PrSystemFontDefinition();

    private PrSystemFontDefinition() {
    }

    @Override
    public GlyphProviderType type() {
        return GlyphProviderType.TTF;
    }

    @Override
    public Either<Loader, Reference> unpack() {
        return Either.left(this::load);
    }

    private GlyphProvider load(ResourceManager resourceManager) {
        if (PrFontUtils.isForceUnicodeActive()) {
            return PrSystemFontProvider.EMPTY_PROVIDER;
        }
        String family = PryzmaConfig.prSystemFont;
        if (family == null || family.isBlank()) {
            return PrSystemFontProvider.EMPTY_PROVIDER;
        }
        if (PryzmaConfig.prCustomFonts && PrFontUtils.hasResourcePackDefaultFont(resourceManager)) {
            return PrSystemFontProvider.EMPTY_PROVIDER;
        }
        PrSystemFont font = PrSystemFonts.findByFamily(family);
        if (font == null) {
            Pryzma.LOGGER.warn("Configured system font '{}' was not found on this system; falling back to default.", family);
            return PrSystemFontProvider.EMPTY_PROVIDER;
        }
        try {
            return PrSystemFontProvider.load(font, null);
        } catch (IOException e) {
            Pryzma.LOGGER.warn("Failed to load system font '{}' from {}", font.family(), font.path(), e);
            return PrSystemFontProvider.EMPTY_PROVIDER;
        }
    }

    public static MapCodec<PrSystemFontDefinition> codec() {
        return MapCodec.unit(INSTANCE);
    }
}
