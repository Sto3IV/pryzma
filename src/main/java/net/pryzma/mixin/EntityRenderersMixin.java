package net.pryzma.mixin;

import java.util.HashMap;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.pryzma.entity.model.PrCemModels;

/** Random CEM model variants get their own renderers, built right after the regular ones. */
@Mixin(EntityRenderers.class)
abstract class EntityRenderersMixin {
    @Inject(method = "createEntityRenderers", at = @At("RETURN"))
    private static void prCemVariants(EntityRendererProvider.Context context,
            CallbackInfoReturnable<Map<EntityType<?>, EntityRenderer<?, ?>>> cir) {
        Map<EntityType<?>, EntityRendererProvider<?>> providers = new HashMap<>();
        for (Holder.Reference<EntityType<?>> type : BuiltInRegistries.ENTITY_TYPE.holders()) {
            ResourceKey<EntityRendererProvider<?>> key = ResourceKey.create(
                ClientRegistries.ENTITY_RENDERER, type.key().identifier());
            EntityRendererProvider<?> provider = BuiltInClientRegistries.ENTITY_RENDERER.getValue(key);
            if (provider != null) {
                providers.put(type.value(), provider);
            }
        }
        PrCemModels.onEntityRenderersCreated(context, providers, cir.getReturnValue());
    }
}
