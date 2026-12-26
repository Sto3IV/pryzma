package net.pryzma.gui;

/**
 * Implemented by sliders whose handle position snaps to discrete option steps during mouse
 * interaction so the visual thumb never drifts off-grid while pressed and snaps back on release.
 */
public interface PrSnappingSlider {
    double prSnapSliderValue(double rawClamped);
}
