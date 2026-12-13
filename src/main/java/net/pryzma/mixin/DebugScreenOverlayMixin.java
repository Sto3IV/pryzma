package net.pryzma.mixin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.debug.DebugColumn;
import net.minecraft.client.gui.components.debug.DebugGroup;
import net.minecraft.client.gui.components.debug.DebugGroupContents;
import net.pryzma.gui.PrDebugOverlay;
import net.pryzma.render.PrF3RenderCache;

/**
 * The Pryzma lines of the F3 screen ({@link PrDebugOverlay}) and its cache invalidation.
 */
@Mixin(DebugScreenOverlay.class)
abstract class DebugScreenOverlayMixin {

    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/debug/DebugColumn;newFrame()V", ordinal = 0))
    private void prExtractLines(GuiGraphicsExtractor graphics, CallbackInfo ci,
            @Local(ordinal = 0) DebugGroupContents leftPriority,
            @Local(ordinal = 1) DebugGroupContents rightPriority,
            @Local Map<DebugGroup, DebugGroupContents> groups) {
        List<List<String>> leftGroups = new ArrayList<>();
        List<List<String>> rightGroups = new ArrayList<>();
        if (!leftPriority.lines().isEmpty()) {
            leftGroups.add(leftPriority.lines());
        }
        if (!rightPriority.lines().isEmpty()) {
            rightGroups.add(rightPriority.lines());
        }
        for (DebugGroupContents contents : groups.values()) {
            var side = contents.group().preferredColumn();
            if (side.isPresent() && side.get() == DebugColumn.Side.RIGHT) {
                rightGroups.add(contents.lines());
            } else {
                leftGroups.add(contents.lines());
            }
        }
        PrDebugOverlay.applyColumns(leftGroups, rightGroups);
    }

    /** The chart line changes with every toggle, and a reopened F3 shows fresh text. */
    @Inject(method = {"toggleNetworkCharts", "toggleFpsCharts", "toggleProfilerChart", "reset"}, at = @At("TAIL"))
    private void prInvalidate(CallbackInfo ci) {
        PrF3RenderCache.invalidate();
    }
}
