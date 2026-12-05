package net.pryzma.mixin;

import java.util.Map;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.MeshData;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.pryzma.render.IPrCompiledMesh;
import net.pryzma.render.IPrMeshData;

/**
 * Phase B4: Stores precomputed core-only {@link SectionMesh.SectionDraw} entries per layer for sections
 * compiled with deferred decorator LOD.
 */
@Mixin(CompiledSectionMesh.class)
abstract class CompiledSectionMeshMixin implements IPrCompiledMesh {
    @Shadow @Final private Map<ChunkSectionLayer, SectionMesh.SectionDraw> draws;

    @Unique
    private SectionMesh.SectionDraw[] pryzma$coreDraws;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void prInitCoreDraws(TranslucencyPointOfView pov, SectionCompiler.Results results, long startTimeNs, CallbackInfo ci) {
        if (results == null || results.renderedLayers.isEmpty()) {
            return;
        }
        SectionMesh.SectionDraw[] core = null;
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            ChunkSectionLayer layer = entry.getKey();
            if (layer == ChunkSectionLayer.TRANSLUCENT) {
                continue;
            }
            int coreVerts = ((IPrMeshData) (Object) entry.getValue()).pryzma$getCoreVertices();
            if (coreVerts < 0) {
                continue;
            }
            if (coreVerts == 0) {
                if (core == null) {
                    core = new SectionMesh.SectionDraw[ChunkSectionLayer.values().length];
                }
                core[layer.ordinal()] = EMPTY_DRAW;
                continue;
            }
            SectionMesh.SectionDraw full = this.draws.get(layer);
            int coreIndices = (coreVerts / 4) * 6;
            if (full != null && !full.hasCustomIndexBuffer() && coreIndices < full.indexCount()) {
                if (core == null) {
                    core = new SectionMesh.SectionDraw[ChunkSectionLayer.values().length];
                }
                core[layer.ordinal()] = new SectionMesh.SectionDraw(coreIndices, full.indexType(), false);
            }
        }
        this.pryzma$coreDraws = core;
    }

    @Override
    @Nullable
    public SectionMesh.SectionDraw pryzma$getCoreDraw(ChunkSectionLayer layer) {
        return this.pryzma$coreDraws != null ? this.pryzma$coreDraws[layer.ordinal()] : null;
    }
}
