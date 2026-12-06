package net.pryzma.mixin;

import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.resources.Identifier;

/** Exposes resolved unbaked models, item tint specs, and shared baking state on {@link ModelBakery}. */
@Mixin(ModelBakery.class)
public interface ModelBakeryAccessor {
    @Accessor("resolvedModels")
    Map<Identifier, ResolvedModel> pryzma$resolvedModels();

    @Accessor("missingModel")
    ResolvedModel pryzma$missingModel();

    @Accessor("entityModelSet")
    EntityModelSet pryzma$entityModelSet();

    @Accessor("sprites")
    SpriteGetter pryzma$sprites();

    @Accessor("playerSkinRenderCache")
    PlayerSkinRenderCache pryzma$playerSkinRenderCache();

    @Accessor("clientInfos")
    Map<Identifier, ClientItem> pryzma$clientInfos();
}
