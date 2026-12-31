package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.pryzma.item.PrCitGlint;
import net.pryzma.item.PrCitItemSubmitDuck;

@Mixin(ItemFeatureRenderer.Submit.class)
abstract class ItemFeatureRendererSubmitMixin implements PrCitItemSubmitDuck {
    @Unique
    private PrCitGlint.Effects prCitEffects;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void prCaptureEffectsOnInit(CallbackInfo ci) {
        this.prCitEffects = PrCitGlint.currentCapturingEffects();
    }

    @Override
    public PrCitGlint.Effects prGetCitEffects() {
        return this.prCitEffects;
    }
}
