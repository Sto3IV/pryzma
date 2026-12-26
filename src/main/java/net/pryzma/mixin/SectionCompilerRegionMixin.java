package net.pryzma.mixin;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.pryzma.PryzmaConfig;
import net.pryzma.detail.PrDeferredDetailQueue;
import net.pryzma.detail.PrDetailClassifier;
import net.pryzma.perf.PrDebugTracker;
import net.pryzma.render.IPrMeshData;
import net.pryzma.shader.vertices.BlockContext;

/**
 * Tracks chunk section compilation and partitions deferred decorator blocks after core terrain
 * ({@code [core | decorators]}) when {@link PryzmaConfig#prDetailDistance} is enabled.
 */
@Mixin(value = SectionCompiler.class, priority = 900)
abstract class SectionCompilerRegionMixin {
    private static final String COMPILE = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";

    @Shadow @Final private boolean ambientOcclusion;
    @Shadow @Final private BlockColors blockColors;

    /** Clears any leftover thread-local queue from an aborted compile before starting a new section. */
    @Inject(method = COMPILE, at = @At("HEAD"))
    private void prResetDetailQueue(SectionPos pos, RenderSectionRegion region, VertexSorting sorting,
            SectionBufferBuilderPack buffers, List<?> additionalRenderers,
            CallbackInfoReturnable<SectionCompiler.Results> cir) {
        PrDeferredDetailQueue.get().clear();
    }

    @WrapOperation(method = COMPILE, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"))
    private void prDeferDetailBlock(ModelBlockRenderer renderer, BlockQuadOutput output,
            float x, float y, float z, BlockAndTintGetter region, BlockPos pos,
            BlockState state, BlockStateModel model, long seed, Operation<Void> original) {
        if (PryzmaConfig.prDetailDistance != 0 && PrDetailClassifier.isDetail(state, region, pos)) {
            PrDeferredDetailQueue.get().add(output, x, y, z, pos, state, model, seed);
            return;
        }
        original.call(renderer, output, x, y, z, region, pos, state, model, seed);
    }

    @SuppressWarnings("unchecked")
    @WrapOperation(method = COMPILE, at = @At(value = "INVOKE", target = "Ljava/util/Map;entrySet()Ljava/util/Set;"))
    private Set<Map.Entry<ChunkSectionLayer, SectionBufferBuilder>> prReplayDeferredDetails(
            Map<ChunkSectionLayer, SectionBufferBuilder> layers,
            Operation<Set<Map.Entry<ChunkSectionLayer, SectionBufferBuilder>>> original,
            @Local(argsOnly = true) RenderSectionRegion region) {
        PrDeferredDetailQueue queue = PrDeferredDetailQueue.get();
        int count = queue.size();
        if (count > 0) {
            queue.snapshotCoreVertices(layers, b -> ((SectionBufferBuilderAccessor) b).pryzma$getVertices());
            ModelBlockRenderer renderer = new ModelBlockRenderer(this.ambientOcclusion, true, this.blockColors);
            for (int i = 0; i < count; i++) {
                PrDeferredDetailQueue.Entry e = queue.get(i);
                boolean pushed = BlockContext.pushBlock(e.state, e.pos);
                try {
                    renderer.tesselateBlock(e.output, e.x, e.y, e.z, region, e.pos, e.state, e.model, e.seed);
                } finally {
                    if (pushed) {
                        BlockContext.clear();
                    }
                }
            }
        }
        return original.call(layers);
    }

    @Inject(method = COMPILE, at = @At("RETURN"))
    private void prOnSectionCompiled(CallbackInfoReturnable<SectionCompiler.Results> cir) {
        PrDebugTracker.onSectionCompiled();
        PrDeferredDetailQueue queue = PrDeferredDetailQueue.get();
        try {
            if (queue.size() > 0) {
                Map<ChunkSectionLayer, MeshData> rendered = cir.getReturnValue().renderedLayers;
                for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                    if (layer == ChunkSectionLayer.TRANSLUCENT) {
                        continue;
                    }
                    int core = queue.coreVertices(layer);
                    MeshData mesh = rendered.get(layer);
                    if (mesh != null && core >= 0 && mesh.drawState().vertexCount() > core) {
                        ((IPrMeshData) (Object) mesh).pryzma$setCoreVertices(core);
                    }
                }
            }
        } finally {
            queue.clear();
        }
    }
}
