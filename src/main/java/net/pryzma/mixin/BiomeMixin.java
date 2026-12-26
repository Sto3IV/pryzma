package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.level.biome.Biome;
import net.pryzma.color.PryzmaColormaps;

/**
 * Swamp colours: the swamp grass/foliage colormaps, or plains colours while "Swamp Colors" is off.
 * These run inside vanilla's biome tint resolvers, so the results land in vanilla's tint caches.
 */
@Mixin(Biome.class)
public abstract class BiomeMixin {
    // Switching NO_COLOR from -1 to 0 while leaving the old `!= -1` guard here turned every
    // non-swamp hillside in 26.3 pitch-black on first boot. Never compare colour sentinels by raw literal.
    @Inject(method = "getGrassColor", at = @At("HEAD"), cancellable = true)
    private void prGrassColor(double x, double z, CallbackInfoReturnable<Integer> cir) {
        int argb = PryzmaColormaps.grass((Biome) (Object) this, x, z);
        if (argb != PryzmaColormaps.NO_COLOR) {
            cir.setReturnValue(argb);
        }
    }

    @Inject(method = "getFoliageColor", at = @At("HEAD"), cancellable = true)
    private void prFoliageColor(CallbackInfoReturnable<Integer> cir) {
        int argb = PryzmaColormaps.foliage((Biome) (Object) this);
        if (argb != PryzmaColormaps.NO_COLOR) {
            cir.setReturnValue(argb);
        }
    }

    @Inject(method = "getWaterColor", at = @At("HEAD"), cancellable = true)
    private void prWaterColor(CallbackInfoReturnable<Integer> cir) {
        int argb = PryzmaColormaps.biomeWater((Biome) (Object) this);
        if (argb != PryzmaColormaps.NO_COLOR) {
            cir.setReturnValue(argb);
        }
    }
}
