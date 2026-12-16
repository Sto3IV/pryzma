package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.pryzma.PryzmaConfig;
import net.pryzma.render.PrRenderHooks;

/**
 * Per-type particle switches and Firework spark filtering.
 */
@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
    /** FireworkParticles.SparkParticle is package-private; matched by name. */
    private static final String SPARK = "net.minecraft.client.particle.FireworkParticles$SparkParticle";

    @Inject(method = "createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
            at = @At("HEAD"), cancellable = true, require = 1)
    private void prParticleSwitches(ParticleOptions options, double x, double y, double z,
            double xSpeed, double ySpeed, double zSpeed, CallbackInfoReturnable<Particle> cir) {
        if (!PrRenderHooks.isParticleEnabled(options)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void prFireworkSparks(Particle particle, CallbackInfo ci) {
        if (!PryzmaConfig.prFireworkParticles && particle.getClass().getName().equals(SPARK)) {
            ci.cancel();
        }
    }
}
