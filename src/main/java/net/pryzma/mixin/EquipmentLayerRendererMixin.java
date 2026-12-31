package net.pryzma.mixin;

import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.pryzma.entity.texture.PrEntityTextures;
import net.pryzma.item.PrCit;
import net.pryzma.item.PrCitGlint;

@Mixin(EquipmentLayerRenderer.class)
abstract class EquipmentLayerRendererMixin {
    @WrapOperation(method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
            at = @At(value = "INVOKE", target = "Ljava/util/function/Function;apply(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object prCitArmorTexture(Function<?, ?> instance, Object key, Operation<Object> original,
            @Local(argsOnly = true) EquipmentClientInfo.LayerType layerType,
            @Local(argsOnly = true) ItemStack itemStack) {
        Object res = original.call(instance, key);
        if (res instanceof Identifier id && itemStack != null && !itemStack.isEmpty()) {
            return layerType == EquipmentClientInfo.LayerType.WINGS
                    ? PrCit.elytraTexture(itemStack, id)
                    : PrCit.armorTexture(itemStack, id);
        }
        return res;
    }

    @WrapOperation(method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;hasFoil()Z"))
    private boolean prCitSuppressArmorFoil(ItemStack stack, Operation<Boolean> original) {
        PrCitGlint.Effects effects = PrCitGlint.activeArmorEffects(stack);
        if (effects != null && !effects.vanilla()) {
            return false;
        }
        return original.call(stack);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @ModifyReturnValue(method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
            at = @At("RETURN"))
    private int prCitSubmitArmorGlintLayers(int nextOrder,
            @Local(argsOnly = true) Model model,
            @Local(argsOnly = true) Object state,
            @Local(argsOnly = true) ItemStack itemStack,
            @Local(argsOnly = true) PoseStack poseStack,
            @Local(argsOnly = true) SubmitNodeCollector collector,
            @Local(argsOnly = true, ordinal = 0) int lightCoords) {
        if (PrEntityTextures.isEmissivePass()) {
            return nextOrder;
        }
        PrCitGlint.Effects effects = PrCitGlint.activeArmorEffects(itemStack);
        if (effects == null || effects.isEmpty()) {
            return nextOrder;
        }
        return PrCitGlint.submitArmorLayers(collector, nextOrder, model, state, poseStack, lightCoords, effects);
    }
}
