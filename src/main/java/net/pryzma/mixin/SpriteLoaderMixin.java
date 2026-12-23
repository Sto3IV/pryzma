package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.Stitcher;
import net.pryzma.render.PrTextureFilter;

/**
 * Feeds Pryzma's full anisotropy bit (supporting up to 16x / bit 4 without violating vanilla's
 * IntRange(1, 3) on {@code maxAnisotropyBit}) into {@link Stitcher} so atlas sprites receive proper
 * anisotropic padding at 16x.
 */
@Mixin(SpriteLoader.class)
public abstract class SpriteLoaderMixin {
    @Redirect(
        method = "stitch",
        at = @At(value = "NEW", target = "(IIII)Lnet/minecraft/client/renderer/texture/Stitcher;")
    )
    private Stitcher<?> prCreateStitcher(int maxWidth, int maxHeight, int mipLevel, int anisotropyBit) {
        // Whoever locked vanilla maxAnisotropyBit to IntRange(1, 3) so 16x quietly snaps back to 4x owes us an hour of sleep.
        Minecraft mc = Minecraft.getInstance();
        int effectiveBit = (mc != null && mc.options != null)
            ? PrTextureFilter.effectiveAnisotropyBit(mc.options)
            : anisotropyBit;
        return new Stitcher<>(maxWidth, maxHeight, mipLevel, effectiveBit);
    }
}
