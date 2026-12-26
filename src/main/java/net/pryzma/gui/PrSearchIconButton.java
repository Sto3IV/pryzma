package net.pryzma.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Compact 20x20 square button in the settings header (search trigger or close button).
 * Uses Minecraft's native button sprite so resource packs theme the button frame automatically:
 * Smart Hybrid icon resolution for search (pack's custom {@code minecraft:icon/search} when overridden,
 * otherwise Pryzma's crisp white magnifier), and a centered native font {@code X} for close so every
 * resource pack (including HD 32x/64x packs) renders it in its own font resolution and style.
 */
final class PrSearchIconButton extends Button implements PrOptionControl {
    static final Identifier VANILLA_SEARCH_SPRITE = Identifier.withDefaultNamespace("icon/search");
    private static final Identifier VANILLA_SEARCH_TEXTURE =
            Identifier.withDefaultNamespace("textures/gui/sprites/icon/search.png");
    static final Identifier PRYZMA_SEARCH_SPRITE = Identifier.fromNamespaceAndPath("pryzma", "icon/search");

    private final boolean isSearchTrigger;
    private final String tooltipKey;

    PrSearchIconButton(int x, int y, boolean isSearchTrigger, String tooltipKey, Component narration, OnPress onPress) {
        super(x, y, 20, 20, narration, onPress, DEFAULT_NARRATION);
        this.isSearchTrigger = isSearchTrigger;
        this.tooltipKey = tooltipKey;
    }

    /**
     * Smart Hybrid resolution: if the active resource pack stack overrides vanilla's
     * {@code icon/search.png}, render the pack's own sprite; otherwise render Pryzma's
     * white typographic magnifier that harmonizes with the two-column text buttons.
     */
    static Identifier resolveSearchIcon(Minecraft mc) {
        if (mc != null && mc.getResourceManager() != null) {
            var res = mc.getResourceManager().getResource(VANILLA_SEARCH_TEXTURE);
            if (res.isPresent()) {
                String packId = res.get().sourcePackId();
                if (packId != null && !"vanilla".equals(packId) && !"mod_resources".equals(packId)) {
                    return VANILLA_SEARCH_SPRITE;
                }
            }
        }
        return PRYZMA_SEARCH_SPRITE;
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        this.extractDefaultSprite(g);
        if (isSearchTrigger) {
            Identifier sprite = resolveSearchIcon(Minecraft.getInstance());
            g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, getX() + 4, getY() + 4, 12, 12);
        } else {
            Font font = Minecraft.getInstance().font;
            int glyphW = Math.max(1, font.width("X") - 1);
            int textX = getX() + (getWidth() - glyphW) / 2;
            int textY = getY() + (getHeight() - 8) / 2;
            int color = this.active ? ((this.isHovered() || this.isFocused()) ? 0xFFFFFFFF : 0xFFE0E0E0) : 0xFFA0A0A0;
            g.text(font, "X", textX, textY, color, true);
        }
    }

    @Override
    public String tooltipKey() {
        return tooltipKey;
    }

    @Override
    public void refresh() {
    }
}
