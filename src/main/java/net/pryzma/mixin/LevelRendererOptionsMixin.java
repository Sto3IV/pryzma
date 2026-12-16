package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import net.minecraft.TracingExecutor;
import net.minecraft.client.renderer.LevelRenderer;
import net.pryzma.perf.PrChunkWorkers;
import net.pryzma.render.PrRenderHooks;

/** Leaf cutout rendering and the dedicated Pryzma chunk worker pool. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererOptionsMixin {
    /** Trees: leaf transparency follows the Trees option rather than vanilla's cutoutLeaves flag. */
    @ModifyArg(method = "invalidateCompiledGeometry", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/LeavesBlock;setCutoutLeaves(Z)V"),
            index = 0, require = 1)
    private boolean prTreesCutoutBlock(boolean cutoutLeaves) {
        return PrRenderHooks.isTreesFancy(cutoutLeaves);
    }

    /** Trees: keep SectionCompiler's cutoutLeaves flag synchronized with the Trees option. */
    @ModifyArg(method = "invalidateCompiledGeometry", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionCompiler;<init>(ZZLnet/minecraft/client/renderer/block/BlockStateModelSet;Lnet/minecraft/client/renderer/block/FluidStateModelSet;Lnet/minecraft/client/color/block/BlockColors;)V"),
            index = 1, require = 1)
    private boolean prTreesCutoutCompiler(boolean cutoutLeaves) {
        return PrRenderHooks.isTreesFancy(cutoutLeaves);
    }

    /** Chunk Updates: section builds run on the Pryzma worker pool, wherever the dispatcher is created. */
    // Ranni: 26.3 moved SectionRenderDispatcher.<init> out of setLevel into invalidateCompiledGeometry.
    // Leaving this comment here so neither of us forgets why defaultRequire=0 hid it until PrPerfTest screamed.
    @ModifyArg(method = "invalidateCompiledGeometry", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;<init>(Lnet/minecraft/TracingExecutor;Lnet/minecraft/client/renderer/RenderBuffers;Lnet/minecraft/client/renderer/chunk/SectionCompiler;Ljava/util/function/Consumer;)V"),
            index = 0, require = 1)
    private TracingExecutor prChunkWorkers(TracingExecutor vanilla) {
        return new TracingExecutor(PrChunkWorkers.pool());
    }
}
