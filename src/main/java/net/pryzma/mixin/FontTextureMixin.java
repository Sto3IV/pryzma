package net.pryzma.mixin;

import com.mojang.blaze3d.systems.SamplerCache;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.font.FontTexture;

/**
 * Switches monochrome FreeType glyph atlases ({@code !colored}, {@code R8_UNORM}) from
 * {@link FilterMode#NEAREST} to {@link FilterMode#LINEAR} with clamp-to-edge addressing.
 *
 * <p>Vanilla bitmap and Unihex atlases use {@code colored = true} ({@code RGBA8_UNORM}) and stay
 * strictly {@code NEAREST} so classic pixel-art text remains razor crisp, while FreeType system
 * and resource-pack TTF fonts stay smooth and legible at fractional HUD mod scales (0.5x–2.0x).
 */
@Mixin(FontTexture.class)
abstract class FontTextureMixin {
    @Shadow
    @Final
    private boolean colored;

    @Redirect(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/SamplerCache;getRepeat(Lcom/mojang/renderpearl/api/textures/FilterMode;)Lcom/mojang/renderpearl/api/textures/GpuSampler;"
            )
    )
    private GpuSampler pryzma$selectFontSampler(SamplerCache cache, FilterMode mode) {
        // Vanilla feeds FreeType R8_UNORM sheets through NEAREST and then wonders why 0.75x HUD mods shred thin stems.
        // Keeping colored=true atlases on NEAREST leaves classic pixel fonts completely untouched.
        return !this.colored ? cache.getClampToEdge(FilterMode.LINEAR) : cache.getRepeat(mode);
    }
}
