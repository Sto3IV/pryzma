package net.pryzma.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import org.spongepowered.asm.mixin.Mixin;

import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.pryzma.entity.PrBlockEntityRenderStateDuck;
import net.pryzma.entity.PrEntityRenderStateDuck;
import net.pryzma.entity.model.PrCemContext;
import net.pryzma.entity.model.PrCemModels;

/**
 * Restores {@link PrCemContext} around deferred model submission playback in
 * {@link ModelFeatureRenderer} so CEM animations run after each model's {@code setupAnim}.
 */
@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
    @WrapMethod(method = "prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V")
    private <S> void prCemPrepareModel(ModelFeatureRenderer.Submit<S> submit, Operation<Void> original) {
        Object state = submit.state();
        PrCemContext.Scope cem = null;
        if (state instanceof PrEntityRenderStateDuck duck && duck.prGetEntity() != null) {
            Entity entity = duck.prGetEntity();
            cem = PrCemContext.begin(entity, duck.prGetRenderer(), 0.0F);
            PrCemModels.modelTexture(entity);
            if (state instanceof LivingEntityRenderState living) {
                PrCemContext.onSetupAnim(living.walkAnimationPos, living.walkAnimationSpeed, living.ageInTicks,
                        living.yRot, living.xRot);
            }
        } else if (state instanceof PrBlockEntityRenderStateDuck beDuck && beDuck.prGetBlockEntity() != null) {
            BlockEntity be = beDuck.prGetBlockEntity();
            cem = PrCemContext.begin(be, 0.0F);
        }
        try {
            original.call(submit);
        } finally {
            if (cem != null) {
                PrCemContext.end(cem);
            }
        }
    }
}
