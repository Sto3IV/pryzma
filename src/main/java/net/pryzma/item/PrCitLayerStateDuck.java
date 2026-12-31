package net.pryzma.item;

/** Marks an {@code ItemStackRenderState.LayerRenderState} emitted by a baked emissive overlay. */
public interface PrCitLayerStateDuck {
    void prMarkEmissiveOverlay();

    boolean prIsEmissiveOverlay();
}
