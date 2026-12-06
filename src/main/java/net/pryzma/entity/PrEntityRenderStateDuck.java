package net.pryzma.entity;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;

public interface PrEntityRenderStateDuck {
    Entity prGetEntity();
    void prSetEntity(Entity entity);

    default EntityRenderer<?, ?> prGetRenderer() {
        return null;
    }

    default void prSetRenderer(EntityRenderer<?, ?> renderer) {
    }
}
