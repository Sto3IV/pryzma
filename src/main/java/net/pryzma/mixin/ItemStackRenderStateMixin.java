package net.pryzma.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.pryzma.item.PrCitGlint;
import net.pryzma.item.PrCitItemStateDuck;

@Mixin(ItemStackRenderState.class)
abstract class ItemStackRenderStateMixin implements PrCitItemStateDuck {
    @Unique
    private PrCitGlint.Effects prCitEffects;

    @Override
    public PrCitGlint.Effects prGetCitEffects() {
        return this.prCitEffects;
    }

    @Override
    public void prSetCitEffects(PrCitGlint.Effects effects) {
        this.prCitEffects = effects;
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void prClearCitEffects(CallbackInfo ci) {
        this.prCitEffects = null;
    }

    @WrapMethod(method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V")
    private void prCaptureCitEffects(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
            int overlayCoords, int outlineColor, Operation<Void> original) {
        PrCitGlint.Effects prev = PrCitGlint.beginCapture(this.prCitEffects);
        try {
            original.call(poseStack, collector, lightCoords, overlayCoords, outlineColor);
        } finally {
            PrCitGlint.endCapture(prev);
        }
    }
}
