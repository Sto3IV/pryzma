package net.pryzma.render;

import org.jetbrains.annotations.Nullable;

import com.mojang.renderpearl.api.pipeline.IndexType;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;

/**
 * Phase B4: Decorator LOD truncation contract on {@link net.minecraft.client.renderer.chunk.CompiledSectionMesh}.
 */
public interface IPrCompiledMesh {
    /** Sentinel indicating a layer in this section contains only decorators and can be skipped beyond detail distance. */
    SectionMesh.SectionDraw EMPTY_DRAW = new SectionMesh.SectionDraw(0, IndexType.SHORT, false);

    /**
     * Returns the truncated core-only {@link SectionMesh.SectionDraw} for {@code layer}, {@link #EMPTY_DRAW} if
     * all geometry in {@code layer} is decorators, or {@code null} if {@code layer} has no deferred split.
     */
    @Nullable
    SectionMesh.SectionDraw pryzma$getCoreDraw(ChunkSectionLayer layer);
}
