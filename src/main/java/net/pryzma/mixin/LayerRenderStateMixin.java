package net.pryzma.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.world.item.ItemDisplayContext;
import net.pryzma.PryzmaConfig;
import net.pryzma.item.PrCitGlint;
import net.pryzma.item.PrCitLayerStateDuck;
import net.pryzma.item.PrFlatItem;

/**
 * Dropped Items flattening and CIT {@code useGlint} vanilla foil suppression.
 */
@Mixin(ItemStackRenderState.LayerRenderState.class)
abstract class LayerRenderStateMixin implements PrCitLayerStateDuck {
    @Unique
    private boolean prEmissiveOverlay;

    @Override
    public void prMarkEmissiveOverlay() {
        this.prEmissiveOverlay = true;
    }

    @Override
    public boolean prIsEmissiveOverlay() {
        return this.prEmissiveOverlay;
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void prClearEmissiveFlag(CallbackInfo ci) {
        this.prEmissiveOverlay = false;
    }

    @WrapOperation(
            method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitItem(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;III[ILnet/minecraft/client/resources/model/geometry/ItemQuads;Lnet/minecraft/client/renderer/item/ItemStackRenderState$FoilType;)V")
    )
    private void prFlattenItemQuads(SubmitNodeCollector collector, PoseStack poseStack, ItemDisplayContext displayContext,
            int lightCoords, int overlayCoords, int outlineColor, int[] tints, ItemQuads quads,
            ItemStackRenderState.FoilType foilType, Operation<Void> original) {
        if (displayContext == ItemDisplayContext.GROUND && !PryzmaConfig.isDroppedItemsFancy()) {
            quads = PrFlatItem.flatten(quads);
        }
        if (this.prEmissiveOverlay) {
            PrCitGlint.Effects prev = PrCitGlint.beginCapture(null);
            try {
                original.call(collector, poseStack, displayContext, lightCoords, overlayCoords, outlineColor, tints, quads,
                        ItemStackRenderState.FoilType.NONE);
            } finally {
                PrCitGlint.endCapture(prev);
            }
            return;
        }
        PrCitGlint.Effects effects = PrCitGlint.currentCapturingEffects();
        if (effects != null && !effects.vanilla()) {
            foilType = ItemStackRenderState.FoilType.NONE;
        }
        original.call(collector, poseStack, displayContext, lightCoords, overlayCoords, outlineColor, tints, quads, foilType);
    }
}
