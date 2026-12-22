package net.pryzma.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import org.spongepowered.asm.mixin.Mixin;

import it.unimi.dsi.fastutil.objects.Object2IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.pryzma.entity.PrBlockEntityRenderStateDuck;
import net.pryzma.entity.PrEntityRenderStateDuck;
import net.pryzma.entity.model.PrCemContext;
import net.pryzma.entity.model.PrCemModels;
import net.pryzma.shader.shaderpack.materialmap.NamespacedId;
import net.pryzma.shader.shaderpack.materialmap.WorldRenderingSettings;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import org.spongepowered.asm.mixin.Unique;

/**
 * Restores {@link PrCemContext} and shader entity/block-entity IDs around deferred model
 * playback in {@link ModelFeatureRenderer} so CEM animations run after {@code setupAnim}
 * and {@code iris_Entity} receives accurate IDs during vertex emission.
 */
@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
    @Unique
    private static final NamespacedId CURRENT_PLAYER_ID = new NamespacedId("minecraft", "current_player");

    @Unique
    private static final NamespacedId CONVERTING_VILLAGER_ID = new NamespacedId("minecraft", "zombie_villager_converting");

    @Unique
    private static int resolveEntityId(Entity entity) {
        Object2IntFunction<NamespacedId> entityIds = WorldRenderingSettings.INSTANCE.getEntityIds();
        if (entityIds == null) {
            return -1;
        }
        Minecraft mc = Minecraft.getInstance();
        if ((entity == mc.getCameraEntity() || entity instanceof LocalPlayer) && entityIds.containsKey(CURRENT_PLAYER_ID)) {
            return entityIds.getInt(CURRENT_PLAYER_ID);
        }
        if (WorldRenderingSettings.INSTANCE.hasVillagerConversionId()
                && entity instanceof ZombieVillager zombieVillager
                && zombieVillager.isConverting()
                && entityIds.containsKey(CONVERTING_VILLAGER_ID)) {
            return entityIds.getInt(CONVERTING_VILLAGER_ID);
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        NamespacedId nsId = new NamespacedId(typeKey.getNamespace(), typeKey.getPath());
        return entityIds.containsKey(nsId) ? entityIds.getInt(nsId) : -1;
    }

    @Unique
    private static int resolveBlockEntityId(BlockEntity blockEntity) {
        var blockStateIds = WorldRenderingSettings.INSTANCE.getBlockStateIds();
        return (blockStateIds != null && blockStateIds.containsKey(blockEntity.getBlockState()))
                ? blockStateIds.getInt(blockEntity.getBlockState())
                : -1;
    }

    @WrapMethod(method = "prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V")
    private <S> void prCemPrepareModel(ModelFeatureRenderer.Submit<S> submit, Operation<Void> original) {
        Object state = submit.state();
        PrCemContext.Scope cem = null;
        int prevEntityId = CapturedRenderingState.INSTANCE.getCurrentRenderedEntity();
        int prevBlockEntityId = CapturedRenderingState.INSTANCE.getCurrentRenderedBlockEntity();
        // Spent way too long wondering why first-person player shadows vanished into thin air — 26.4 defers actual vertex emission all the way out here, long after EntityRenderDispatcher cleared current_player. Never letting this scope slip again.
        if (state instanceof PrEntityRenderStateDuck duck && duck.prGetEntity() != null) {
            Entity entity = duck.prGetEntity();
            CapturedRenderingState.INSTANCE.setCurrentEntity(resolveEntityId(entity));
            cem = PrCemContext.begin(entity, duck.prGetRenderer(), 0.0F);
            PrCemModels.modelTexture(entity);
            if (state instanceof LivingEntityRenderState living) {
                PrCemContext.onSetupAnim(living.walkAnimationPos, living.walkAnimationSpeed, living.ageInTicks,
                        living.yRot, living.xRot);
            }
        } else if (state instanceof PrBlockEntityRenderStateDuck beDuck && beDuck.prGetBlockEntity() != null) {
            BlockEntity be = beDuck.prGetBlockEntity();
            CapturedRenderingState.INSTANCE.setCurrentBlockEntity(resolveBlockEntityId(be));
            cem = PrCemContext.begin(be, 0.0F);
        }
        try {
            original.call(submit);
        } finally {
            CapturedRenderingState.INSTANCE.setCurrentEntity(prevEntityId);
            CapturedRenderingState.INSTANCE.setCurrentBlockEntity(prevBlockEntityId);
            if (cem != null) {
                PrCemContext.end(cem);
            }
        }
    }
}
