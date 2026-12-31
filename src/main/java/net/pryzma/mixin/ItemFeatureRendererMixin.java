package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.pryzma.item.PrCitGlint;
import net.pryzma.item.PrCitItemSubmitDuck;

@Mixin(ItemFeatureRenderer.class)
abstract class ItemFeatureRendererMixin extends RenderTypeFeatureRenderer<ItemFeatureRenderer.Submit> {
    @Inject(method = "prepareMainSubmit(Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer$Submit;)V", at = @At("TAIL"))
    private void prEmitCitGlintLayers(ItemFeatureRenderer.Submit submit, CallbackInfo ci) {
        if ((Object) submit instanceof PrCitItemSubmitDuck duck) {
            PrCitGlint.Effects effects = duck.prGetCitEffects();
            if (effects != null && !effects.isEmpty()) {
                PrCitGlint.emitItemLayers(submit.pose(), submit.quads(), effects, (RenderType rt) -> this.getVertexBuilder(rt));
            }
        }
    }
}
