package net.pryzma.render;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.NyliumBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.pryzma.PryzmaConfig;
import net.pryzma.ctm.PrCtmModel;
import net.pryzma.ctm.PrQuads;

/**
 * Universal Better Grass engine for Vanilla and all modded grass blocks (The Aether, Biomes O' Plenty, etc.).
 * Dynamically projects top quad sprites and tint indices onto exposed side faces in Fast and Fancy modes.
 */
public final class PrBetterGrass {
    private static final ThreadLocal<BlockAndTintGetter> CURRENT_LEVEL = new ThreadLocal<>();
    private static final ThreadLocal<BlockPos> CURRENT_POS = new ThreadLocal<>();
    private static final ThreadLocal<BlockState> CURRENT_STATE = new ThreadLocal<>();

    private record CacheKey(BlockStateModelPart part, Direction facing, boolean snowy) {}
    private static final Map<CacheKey, List<BakedQuad>> CACHE = new ConcurrentHashMap<>();
    private static final Map<Block, Boolean> HEURISTIC_TURF_CACHE = new ConcurrentHashMap<>();
    private static volatile TextureAtlasSprite snowSprite;

    private PrBetterGrass() {
    }

    public static void setContext(@Nullable BlockAndTintGetter level, @Nullable BlockPos pos, @Nullable BlockState state) {
        CURRENT_LEVEL.set(level);
        CURRENT_POS.set(pos);
        CURRENT_STATE.set(state);
    }

    public static void clearContext() {
        CURRENT_LEVEL.remove();
        CURRENT_POS.remove();
        CURRENT_STATE.remove();
    }

    @Nullable
    public static BlockAndTintGetter getCurrentLevel() {
        return CURRENT_LEVEL.get();
    }

    @Nullable
    public static BlockPos getCurrentPos() {
        return CURRENT_POS.get();
    }

    @Nullable
    public static BlockState getCurrentState() {
        return CURRENT_STATE.get();
    }

    public static void clearCaches() {
        CACHE.clear();
        HEURISTIC_TURF_CACHE.clear();
        snowSprite = null;
    }

    private static boolean isExcludedNonTurfShape(BlockState state) {
        Block block = state.getBlock();
        return block instanceof VegetationBlock
                || block instanceof DoublePlantBlock
                || block instanceof LeavesBlock
                || block instanceof SlabBlock
                || block instanceof StairBlock
                || block instanceof WallBlock
                || block instanceof FenceBlock
                || block instanceof FenceGateBlock
                || block instanceof CrossCollisionBlock
                || block instanceof SnowLayerBlock
                || block instanceof CarpetBlock
                || state.is(BlockTags.LEAVES);
    }

    public static boolean isDirtPathLike(Block block) {
        return block == Blocks.DIRT_PATH || Blocks.DIRT_PATH.getClass().isInstance(block);
    }

    public static boolean isDirtPathState(@Nullable BlockState state) {
        return state != null && !state.isAir() && isDirtPathLike(state.getBlock());
    }

    public static boolean isExplicitTurfState(@Nullable BlockState state) {
        return state != null && !state.isAir() && isExplicitTurf(state);
    }

    public static boolean isHeuristicTurfState(@Nullable BlockState state) {
        if (state == null || state.isAir() || isExcludedNonTurfShape(state)) {
            return false;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (!isHeuristicTurfName(path)) {
            return false;
        }
        return state.isSolidRender() || path.endsWith("_dirt_path") || path.endsWith("_grass_path");
    }

    private static boolean isExplicitTurf(BlockState state) {
        if (isExcludedNonTurfShape(state)) {
            return false;
        }
        Block block = state.getBlock();
        if (isDirtPathLike(block) || block instanceof NyliumBlock) {
            return true;
        }
        if (state.hasProperty(BlockStateProperties.SNOWY)) {
            return true;
        }
        return state.is(BlockTags.GRASS_BLOCKS) || state.is(BlockTags.NYLIUM);
    }

    static boolean isHeuristicTurfName(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        return path.endsWith("_grass_block")
                || path.contains("grass_block")
                || path.endsWith("_nylium")
                || path.endsWith("_mycelium")
                || path.endsWith("_podzol")
                || path.endsWith("_turf")
                || path.endsWith("_sod")
                || path.endsWith("_dirt_path")
                || path.endsWith("_grass_path")
                || path.startsWith("overgrown_")
                || path.startsWith("algal_")
                || path.startsWith("mossy_");
    }

    static boolean isSafeOfflineTurfName(String path) {
        if (!isHeuristicTurfName(path)) {
            return false;
        }
        if (path.contains("cobble") || path.contains("brick") || path.contains("plank")
                || path.contains("log") || path.contains("wood") || path.contains("slab")
                || path.contains("stair") || path.contains("wall") || path.contains("fence")
                || path.contains("carpet")) {
            return false;
        }
        if (path.startsWith("mossy_")) {
            return path.endsWith("_sand")
                    || path.endsWith("_dirt")
                    || path.endsWith("_soil")
                    || path.endsWith("_mud")
                    || path.endsWith("_clay")
                    || path.endsWith("_gravel")
                    || path.endsWith("_netherrack")
                    || path.endsWith("_end_stone");
        }
        return true;
    }

    private static boolean hasDistinctTopAndBottom(BlockStateModelPart part) {
        List<BakedQuad> up = part.getQuads(Direction.UP);
        List<BakedQuad> down = part.getQuads(Direction.DOWN);
        if (up.isEmpty() || down.isEmpty()) {
            return false;
        }
        return up.get(0).materialInfo().sprite() != down.get(0).materialInfo().sprite();
    }

    private static boolean probeHeuristicTurfModel(Block block, String path) {
        Boolean cached = HEURISTIC_TURF_CACHE.get(block);
        if (cached != null) {
            return cached;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getModelManager() != null) {
                BlockStateModel model = mc.getModelManager().getBlockStateModelSet().get(block.defaultBlockState());
                if (model != null) {
                    List<BlockStateModelPart> parts = new ArrayList<>();
                    model.collectParts(RandomSource.create(42L), parts);
                    if (!parts.isEmpty()) {
                        boolean distinct = hasDistinctTopAndBottom(parts.get(0));
                        HEURISTIC_TURF_CACHE.put(block, distinct);
                        return distinct;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return isSafeOfflineTurfName(path);
    }

    /**
     * Determines whether {@code state} is a grass-like turf block eligible for Better Grass.
     * Supports Vanilla, The Aether, Biomes O' Plenty (including mossy_black_sand and algal_end_stone),
     * Nylium, Podzol, Mycelium, Dirt Path, and modded turf blocks while rejecting uniform blocks like mossy_cobblestone.
     */
    public static boolean isGrassLike(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        if (isExplicitTurf(state)) {
            return true;
        }
        if (isExcludedNonTurfShape(state)) {
            return false;
        }
        Block block = state.getBlock();
        String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
        if (!isHeuristicTurfName(path)) {
            return false;
        }
        if (!state.isSolidRender() && !path.endsWith("_dirt_path") && !path.endsWith("_grass_path")) {
            return false;
        }
        return probeHeuristicTurfModel(block, path);
    }

    /**
     * Checks whether {@code neighbor} connects seamlessly to {@code self} on Better Grass Fancy slopes
     * (including inter-biome borders between vanilla and modded grass blocks).
     */
    public static boolean isCompatibleTurf(BlockState self, BlockState neighbor) {
        if (neighbor == null || neighbor.isAir()) {
            return false;
        }
        if (self.getBlock() == neighbor.getBlock()) {
            return true;
        }
        if (isDirtPathLike(self.getBlock())) {
            return isDirtPathLike(neighbor.getBlock());
        }
        return isGrassLike(neighbor);
    }

    /**
     * Checks whether the block at {@code pos} is currently covered with snow.
     */
    public static boolean isSnowy(BlockAndTintGetter level, BlockPos pos, BlockState state) {
        if (state.hasProperty(BlockStateProperties.SNOWY) && state.getValue(BlockStateProperties.SNOWY)) {
            return true;
        }
        BlockState above = level.getBlockState(pos.above());
        if (above.is(BlockTags.SNOW) || above.is(Blocks.SNOW) || above.is(Blocks.SNOW_BLOCK)) {
            return true;
        }
        if (PryzmaConfig.prBetterSnow && PrBetterSnow.shouldRender(level, above, pos.above())) {
            return true;
        }
        return false;
    }

    @Nullable
    private static TextureAtlasSprite getSnowSprite() {
        TextureAtlasSprite s = snowSprite;
        if (s == null) {
            try {
                // Query SNOW_BLOCK, never the 2/16 SNOW layer — a 1-layer sheet has zero Direction.UP culled quads,
                // which silently starved snowy slopes back to plain dirt and wasted twenty minutes of my life.
                BlockStateModel snowModel = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(Blocks.SNOW_BLOCK.defaultBlockState());
                List<BlockStateModelPart> parts = new ArrayList<>();
                snowModel.collectParts(RandomSource.create(42L), parts);
                if (!parts.isEmpty()) {
                    List<BakedQuad> quads = parts.get(0).getQuads(Direction.UP);
                    if (quads.isEmpty()) {
                        quads = parts.get(0).getQuads(null);
                    }
                    if (!quads.isEmpty()) {
                        s = quads.get(0).materialInfo().sprite();
                        snowSprite = s;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return s;
    }

    /**
     * Returns replacement side quads for Better Grass, or {@code null} if vanilla quads should be used.
     */
    @Nullable
    public static List<BakedQuad> getFaceQuads(
            BlockStateModelPart part,
            Direction facing
    ) {
        BlockState state = CURRENT_STATE.get();
        if (state == null || facing == null || !facing.getAxis().isHorizontal() || !isGrassLike(state)) {
            return null;
        }

        BlockAndTintGetter level = CURRENT_LEVEL.get();
        BlockPos pos = CURRENT_POS.get();
        if (level == null || pos == null) {
            return null;
        }

        boolean snowy = isSnowy(level, pos, state);

        if (PryzmaConfig.isBetterGrassFancy()) {
            BlockPos adjPos = pos.relative(facing);
            BlockState adjState = level.getBlockState(adjPos);
            if (adjState.isSolidRender()) {
                return null;
            }

            BlockPos belowPos = adjPos.below();
            BlockState belowState = level.getBlockState(belowPos);
            if (snowy) {
                boolean neighborHasSnow = adjState.is(BlockTags.SNOW)
                        || adjState.is(Blocks.SNOW)
                        || adjState.is(Blocks.SNOW_BLOCK)
                        || (PryzmaConfig.prBetterSnow && PrBetterSnow.shouldRender(level, adjState, adjPos));
                if (!neighborHasSnow
                        && !belowState.is(BlockTags.SNOW)
                        && !belowState.is(Blocks.SNOW)
                        && !belowState.is(Blocks.SNOW_BLOCK)) {
                    return null;
                }
            } else {
                if (!isCompatibleTurf(state, adjState) && !isCompatibleTurf(state, belowState)) {
                    return null;
                }
            }
        }

        boolean cacheable = part != null && !PrCtmModel.isDynamicPart(part);
        CacheKey key = cacheable ? new CacheKey(part, facing, snowy) : null;
        if (key != null) {
            List<BakedQuad> cached = CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }

        if (part == null) {
            return null;
        }
        if (!isExplicitTurf(state) && !hasDistinctTopAndBottom(part)) {
            return null;
        }

        List<BakedQuad> topQuads = snowy ? Collections.emptyList() : part.getQuads(Direction.UP);
        TextureAtlasSprite topSprite = topQuads.isEmpty() ? (snowy ? getSnowSprite() : null) : topQuads.get(0).materialInfo().sprite();
        if (topSprite == null && snowy) {
            topSprite = getSnowSprite();
        }
        if (topSprite == null) {
            return null;
        }

        int tintIndex = snowy ? -1 : (topQuads.isEmpty() ? -1 : topQuads.get(0).materialInfo().tintIndex());
        List<BakedQuad> sideQuads = part.getQuads(facing);
        if (sideQuads.isEmpty()) {
            return null;
        }

        List<BakedQuad> result = new ArrayList<>(sideQuads.size());
        for (BakedQuad side : sideQuads) {
            BakedQuad replaced = PrQuads.retexture(side, topSprite, tintIndex);
            int dupIdx = findMatchingQuadIndex(result, replaced);
            if (dupIdx >= 0) {
                if (replaced.materialInfo().layer() == ChunkSectionLayer.SOLID
                        && result.get(dupIdx).materialInfo().layer() != ChunkSectionLayer.SOLID) {
                    result.set(dupIdx, replaced);
                }
                continue;
            }
            result.add(replaced);
        }

        if (key != null) {
            CACHE.put(key, result);
        }
        return result;
    }

    private static int findMatchingQuadIndex(List<BakedQuad> existing, BakedQuad candidate) {
        for (int i = 0; i < existing.size(); i++) {
            if (sameQuadGeometry(existing.get(i), candidate)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean sameQuadGeometry(BakedQuad a, BakedQuad b) {
        if (a.direction() != b.direction()) {
            return false;
        }
        for (int v = 0; v < 4; v++) {
            var pa = a.position(v);
            var pb = b.position(v);
            if (Math.abs(pa.x() - pb.x()) > 1.0E-4F
                    || Math.abs(pa.y() - pb.y()) > 1.0E-4F
                    || Math.abs(pa.z() - pb.z()) > 1.0E-4F) {
                return false;
            }
        }
        return true;
    }
}
