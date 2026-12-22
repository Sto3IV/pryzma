package net.pryzma.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.pryzma.PryzmaConfig;
import net.pryzma.font.PrSystemFontProvider;
import net.pryzma.render.PrFontUtils;

/**
 * Reloads the active OS FreeType font when GUI scale changes so its rasterization oversample
 * stays locked 1:1 to physical display pixels instead of going blurry or aliased after resizing.
 */
@Mixin(Minecraft.class)
abstract class MinecraftGuiScaleMixin {
    @Shadow
    @Final
    private Window window;

    @Inject(method = "resizeGui", at = @At("TAIL"))
    private void pryzma$syncSystemFontOversample(CallbackInfo ci) {
        if (PryzmaConfig.prSystemFont == null || PryzmaConfig.prSystemFont.isBlank()) {
            return;
        }
        int currentScale = this.window.getGuiScale();
        if (PrSystemFontProvider.needsReloadForGuiScale(currentScale)) {
            PrFontUtils.reloadFonts();
        }
    }
}
