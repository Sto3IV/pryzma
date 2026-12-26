package net.pryzma.mixin;

import java.util.ArrayList;
import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.pryzma.PryzmaConfig;
import net.pryzma.gui.PrScreen;

/**
 * TELEMETRY_ATTRIBUTION + raised Done alignment.
 * Skips "Telemetry Data" and "Credits &amp; Attribution" when disabled, and raises the footer
 * Done button onto {@link PrScreen#doneButtonY(int)} so it stays above the in-game HUD hotbar
 * and aligns pixel-for-pixel with Video Settings and all Pryzma sub-screens.
 */
@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {
    @Shadow
    @Final
    private HeaderAndFooterLayout layout;

    protected OptionsScreenMixin(Component title) {
        super(title);
    }

    /** The skipped button is still returned: init() goes on to set the telemetry button's active state and tooltip. */
    @WrapOperation(method = "init()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/layouts/GridLayout$RowHelper;addChild(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"))
    private LayoutElement prAddOptionsChild(GridLayout.RowHelper rowHelper, LayoutElement child, Operation<LayoutElement> original) {
        if (!PryzmaConfig.prTelemetryAttribution && child instanceof AbstractWidget widget
                && widget.getMessage().getContents() instanceof TranslatableContents contents
                && ("options.telemetry".equals(contents.getKey()) || "options.credits_and_attribution".equals(contents.getKey()))) {
            return child;
        }
        return original.call(rowHelper, child);
    }

    // Vanilla parks OptionsScreen's footer right across the in-game HUD hotbar while Video Settings sits
    // comfortably above it, turning Video Settings -> Done -> Done into cursor whack-a-mole. Lift it up to match.
    @Inject(method = "repositionElements()V", at = @At("RETURN"))
    private void prRaiseDoneButton(CallbackInfo ci) {
        HeaderAndFooterLayoutAccessor acc = (HeaderAndFooterLayoutAccessor) this.layout;
        List<AbstractWidget> headerWidgets = collectWidgets(acc.prGetHeaderFrame());
        List<AbstractWidget> contentWidgets = collectWidgets(acc.prGetContentsFrame());
        List<AbstractWidget> footerWidgets = collectWidgets(acc.prGetFooterFrame());
        if (footerWidgets.isEmpty()) {
            return;
        }

        int targetY = Math.min(PrScreen.doneButtonY(this.height), Math.max(24, this.height - 24));

        int headerBottom = 0;
        for (AbstractWidget w : headerWidgets) {
            headerBottom = Math.max(headerBottom, w.getY() + w.getHeight());
        }

        if (!contentWidgets.isEmpty()) {
            int contentTop = Integer.MAX_VALUE;
            int contentBottom = Integer.MIN_VALUE;
            for (AbstractWidget w : contentWidgets) {
                contentTop = Math.min(contentTop, w.getY());
                contentBottom = Math.max(contentBottom, w.getY() + w.getHeight());
            }
            if (contentBottom + 4 > targetY) {
                int maxShiftUp = Math.max(0, contentTop - (headerBottom + 6));
                int shiftUp = Math.min(maxShiftUp, (contentBottom + 4) - targetY);
                if (shiftUp > 0) {
                    for (AbstractWidget w : contentWidgets) {
                        w.setY(w.getY() - shiftUp);
                    }
                    contentBottom -= shiftUp;
                }
                if (contentBottom + 4 > targetY) {
                    targetY = Math.min(Math.max(24, this.height - 22), contentBottom + 4);
                }
            }
        }

        int oldFooterY = Integer.MAX_VALUE;
        for (AbstractWidget w : footerWidgets) {
            oldFooterY = Math.min(oldFooterY, w.getY());
        }
        int dy = targetY - oldFooterY;
        if (dy != 0) {
            for (AbstractWidget w : footerWidgets) {
                w.setY(w.getY() + dy);
            }
        }
        if (footerWidgets.size() == 1) {
            int doneW = Math.min(200, PrScreen.gridTotalWidthFor(this.width));
            AbstractWidget done = footerWidgets.get(0);
            done.setWidth(doneW);
            done.setX(this.width / 2 - doneW / 2);
        }
    }

    private static List<AbstractWidget> collectWidgets(FrameLayout frame) {
        List<AbstractWidget> out = new ArrayList<>();
        if (frame != null) {
            frame.visitWidgets(out::add);
        }
        return out;
    }
}
