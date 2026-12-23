package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import net.pryzma.PryzmaConfig;

/**
 * Classic Clear Water: pushes back murky underwater fog when enabled.
 */
@Mixin(WaterFogEnvironment.class)
public abstract class WaterFogEnvironmentMixin {
    @Inject(method = "setupFog", at = @At("TAIL"))
    private void prClearWaterFog(FogData fog, Camera camera, ClientLevel level, float renderDistance,
            DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!PryzmaConfig.prClearWater) {
            return;
        }
        fog.environmentalStart = -8.0F;
        fog.environmentalEnd = Math.max(fog.environmentalEnd * 4.0F, Math.min(renderDistance, 192.0F));
        fog.skyEnd = fog.environmentalEnd;
        fog.cloudEnd = fog.environmentalEnd;
    }
}
