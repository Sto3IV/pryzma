package net.pryzma.detail;

import java.util.Arrays;
import java.util.Map;
import java.util.function.ToIntFunction;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Phase B4: the decorator blocks one chunk worker deferred while meshing one section, and for each
 * non-translucent chunk layer, the vertex count it held before they were replayed ({@code [core | decorators]}).
 * One instance per thread, reset at the start and the end of every compile; allocation-free once warm.
 */
public final class PrDeferredDetailQueue {
    /** One deferred {@code tesselateBlock} call. The position is copied: the caller's is a loop cursor. */
    public static final class Entry {
        public BlockQuadOutput output;
        public float x;
        public float y;
        public float z;
        public final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        public BlockState state;
        public BlockStateModel model;
        public long seed;
    }

    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();
    private static final ThreadLocal<PrDeferredDetailQueue> QUEUES = ThreadLocal.withInitial(PrDeferredDetailQueue::new);

    private final ObjectArrayList<Entry> entries = new ObjectArrayList<>();
    private final int[] coreVertices = new int[LAYERS.length];
    private int size;

    private PrDeferredDetailQueue() {
        Arrays.fill(coreVertices, -1);
    }

    public static PrDeferredDetailQueue get() {
        return QUEUES.get();
    }

    public void add(BlockQuadOutput output, float x, float y, float z, BlockPos pos, BlockState state, BlockStateModel model, long seed) {
        if (size == entries.size()) {
            entries.add(new Entry());
        }
        Entry e = entries.get(size++);
        e.output = output;
        e.x = x;
        e.y = y;
        e.z = z;
        e.pos.set(pos);
        e.state = state;
        e.model = model;
        e.seed = seed;
    }

    /** Records vertex counts held by each non-translucent layer right before deferred decorators replay. */
    public void snapshotCoreVertices(Map<ChunkSectionLayer, SectionBufferBuilder> layers, ToIntFunction<SectionBufferBuilder> vertexCount) {
        for (int i = 0; i < LAYERS.length; i++) {
            ChunkSectionLayer layer = LAYERS[i];
            if (layer == ChunkSectionLayer.TRANSLUCENT) {
                coreVertices[i] = -1;
                continue;
            }
            SectionBufferBuilder builder = layers.get(layer);
            coreVertices[i] = builder != null ? vertexCount.applyAsInt(builder) : 0;
        }
    }

    public int coreVertices(ChunkSectionLayer layer) {
        return coreVertices[layer.ordinal()];
    }

    public int size() {
        return size;
    }

    public Entry get(int index) {
        return entries.get(index);
    }

    /** Drops every reference, so a worker parked in its pool keeps no block state or model data alive. */
    public void clear() {
        for (int i = 0; i < size; i++) {
            Entry e = entries.get(i);
            e.output = null;
            e.state = null;
            e.model = null;
        }
        size = 0;
        Arrays.fill(coreVertices, -1);
    }
}
