package net.pryzma.detail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.EnumMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.pryzma.render.IPrCompiledMesh;

/** Contracts of the per-worker deferred detail queue and empty core-draw sentinel. */
class PrDeferredDetailQueueTest {

    @Test
    void copiesCursorPositionReusesEntriesAndClearsReferences() {
        PrDeferredDetailQueue queue = PrDeferredDetailQueue.get();
        queue.clear();
        try {
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(10, 64, -20);
            queue.add(null, 10.0F, 0.0F, 12.0F, cursor, null, null, 111L);

            cursor.set(11, 65, -19);
            queue.add(null, 11.0F, 1.0F, 13.0F, cursor, null, null, 222L);

            cursor.set(0, 0, 0);
            assertEquals(2, queue.size());

            PrDeferredDetailQueue.Entry first = queue.get(0);
            PrDeferredDetailQueue.Entry second = queue.get(1);
            assertNotSame(first, second);
            assertEquals(new BlockPos(10, 64, -20), first.pos);
            assertEquals(new BlockPos(11, 65, -19), second.pos);
            assertEquals(111L, first.seed);
            assertEquals(222L, second.seed);

            queue.clear();
            assertEquals(0, queue.size());
            assertNull(first.output);
            assertNull(first.state);
            assertNull(first.model);

            queue.add(null, 1.0F, 2.0F, 3.0F, new BlockPos(1, 2, 3), null, null, 333L);
            assertEquals(1, queue.size());
            assertSame(first, queue.get(0), "warm pool reuses cleared entries without allocating");
            assertEquals(new BlockPos(1, 2, 3), first.pos);
        } finally {
            queue.clear();
        }
    }

    @Test
    void snapshotsNonTranslucentCoreVerticesAndResetsToMinusOne() {
        PrDeferredDetailQueue queue = PrDeferredDetailQueue.get();
        queue.clear();
        try {
            Map<ChunkSectionLayer, SectionBufferBuilder> layers = new EnumMap<>(ChunkSectionLayer.class);
            layers.put(ChunkSectionLayer.SOLID, null);
            layers.put(ChunkSectionLayer.TRANSLUCENT, null);

            // TRANSLUCENT is always excluded (-1); null/absent builders snapshot to 0.
            queue.snapshotCoreVertices(layers, builder -> 99);
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                int expected = layer == ChunkSectionLayer.TRANSLUCENT ? -1 : 0;
                assertEquals(expected, queue.coreVertices(layer), "layer=" + layer);
            }

            queue.clear();
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                assertEquals(-1, queue.coreVertices(layer));
            }
        } finally {
            queue.clear();
        }
    }

    @Test
    void emptyDrawSentinelHasZeroIndicesAndNoCustomIndexBuffer() {
        assertEquals(0, IPrCompiledMesh.EMPTY_DRAW.indexCount());
        assertFalse(IPrCompiledMesh.EMPTY_DRAW.hasCustomIndexBuffer());
    }
}
