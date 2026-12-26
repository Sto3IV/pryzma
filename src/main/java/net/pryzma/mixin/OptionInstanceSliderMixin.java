package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.client.OptionInstance;
import net.pryzma.gui.PrSnappingSlider;

/**
 * Exposes step quantization on vanilla {@link OptionInstance.OptionInstanceSliderButton} instances
 * (e.g. Menu Background Blur, Biome Blend, Entity Distance, FOV) so their visual thumb stays
 * locked to discrete option steps during mouse presses instead of snapping back on release.
 */
@Mixin(OptionInstance.OptionInstanceSliderButton.class)
abstract class OptionInstanceSliderMixin<N> implements PrSnappingSlider {
    @Shadow
    @Final
    private OptionInstance.SliderableValueSet<N> values;

    @Override
    public double prSnapSliderValue(double rawClamped) {
        return Math.clamp(this.values.toSliderValue(this.values.fromSliderValue(rawClamped)), 0.0, 1.0);
    }
}
