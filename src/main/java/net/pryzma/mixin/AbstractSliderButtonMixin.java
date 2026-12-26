package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.pryzma.gui.PrSnappingSlider;

/**
 * Fixes two slider UX flaws shared across vanilla and custom option sliders:
 * <ol>
 *   <li>Clicking directly on the 8 px thumb handle grabs it in place (preserving the exact sub-handle
 *       grab offset during subsequent drag motion) instead of teleporting the thumb center under the cursor.</li>
 *   <li>Stepped sliders quantize their visual thumb position onto the step grid while held, eliminating the
 *       jarring visual shift-on-press and snap-back-on-release.</li>
 * </ol>
 */
@Mixin(AbstractSliderButton.class)
abstract class AbstractSliderButtonMixin extends AbstractWidget.WithInactiveMessage {
    @Shadow
    protected static int HANDLE_WIDTH;

    @Shadow
    protected double value;

    @Shadow
    protected boolean dragging;

    @Shadow
    protected abstract void setValue(double value);

    @Unique
    private double pryzma$grabOffset;

    private AbstractSliderButtonMixin(int x, int y, int width, int height, Component message) {
        super(x, y, width, height, message);
    }

    // Vanilla centers the 8 px thumb under mouseX the instant you press LMB, even if you clicked
    // right on the thumb itself—and on stepped sliders it sits off-grid until mouseup snaps it back.
    @Inject(method = "onClick", at = @At("HEAD"), cancellable = true)
    private void pryzma$grabHandleInPlace(MouseButtonEvent event, boolean doubleClick, CallbackInfo ci) {
        if (!this.active) {
            this.dragging = false;
            ci.cancel();
            return;
        }
        int trackWidth = Math.max(1, this.width - HANDLE_WIDTH);
        int handleX = this.getX() + (int) (this.value * (double) trackWidth);
        double mx = event.x();
        if (mx >= handleX && mx <= handleX + HANDLE_WIDTH) {
            double handleCenter = this.getX() + (HANDLE_WIDTH * 0.5) + this.value * (double) trackWidth;
            this.pryzma$grabOffset = mx - handleCenter;
            this.dragging = true;
            ci.cancel();
            return;
        }
        this.pryzma$grabOffset = 0.0;
    }

    @Inject(method = "setValueFromMouse", at = @At("HEAD"), cancellable = true)
    private void pryzma$applyOffsetAndSnapToStep(MouseButtonEvent event, CallbackInfo ci) {
        int trackWidth = Math.max(1, this.width - HANDLE_WIDTH);
        double raw = (event.x() - this.pryzma$grabOffset - (this.getX() + (HANDLE_WIDTH * 0.5))) / (double) trackWidth;
        double pos = Math.clamp(raw, 0.0, 1.0);
        if (this instanceof PrSnappingSlider snapping) {
            pos = snapping.prSnapSliderValue(pos);
        }
        this.setValue(pos);
        ci.cancel();
    }

    @Inject(method = "onRelease", at = @At("HEAD"))
    private void pryzma$clearGrabOffset(MouseButtonEvent event, CallbackInfo ci) {
        this.pryzma$grabOffset = 0.0;
    }
}
