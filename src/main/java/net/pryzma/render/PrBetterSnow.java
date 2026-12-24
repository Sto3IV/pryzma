package net.pryzma.render;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LilyPadBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * Universal Better Snow engine for Vanilla and modded blocks.
 * Dynamically synthesizes a ground snow layer under plants, flowers, fences, walls, stairs, and slabs
 * whenever bordered by snow blocks or layers.
 */
public final class PrBetterSnow {
    private static final ThreadLocal<Boolean> RENDERING_SNOW = ThreadLocal.withInitial(() -> false);
    private static volatile BlockState snowLayerState;
    private static volatile BlockStateModel snowModel;

    private PrBetterSnow() {
    }

    private static BlockState getSnowLayerState() {
        BlockState state = snowLayerState;
        if (state == null) {
            state = Blocks.SNOW.defaultBlockState();
            snowLayerState = state;
        }
        return state;
    }

    public static boolean isRenderingSnow() {
        return RENDERING_SNOW.get();
    }

    public static void clearCaches() {
        snowModel = null;
        snowLayerState = null;
    }

    /**
     * Determines whether {@code state} is a block type that can host a ground snow layer,
     * independent of world position.
     */
    public static boolean isSnowBlockCandidate(BlockState state) {
        if (state == null || state.isAir() || state.isSolidRender()) {
            return false;
        }
        if (state.is(BlockTags.SNOW) || state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK)) {
            return false;
        }
        if (!state.getFluidState().isEmpty()) {
            return false;
        }

        Block block = state.getBlock();
        // Mojang quietly split BushBlock into VegetationBlock in 26.4, and half the ecosystem tags
        // flowering tree leaves under #minecraft:flowers. Filter leaves and waterlilies up front or
        // blossom canopies turn into cursed z-fighting snowballs.
        if (block instanceof LeavesBlock || state.is(BlockTags.LEAVES) || block instanceof LilyPadBlock) {
            return false;
        }
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.LOWER) {
            return false;
        }

        // Fences, walls, glass panes, iron bars
        if (block instanceof FenceBlock
                || block instanceof WallBlock
                || block instanceof IronBarsBlock
                || block instanceof CrossCollisionBlock
                || block instanceof FenceGateBlock) {
            return true;
        }

        // Stairs & Slabs (must be bottom half)
        if (block instanceof StairBlock) {
            return state.hasProperty(BlockStateProperties.HALF) && state.getValue(BlockStateProperties.HALF) == Half.BOTTOM;
        }
        if (block instanceof SlabBlock) {
            return state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM;
        }

        // All 26.4+ vegetation (short/tall grass, ferns, clovers, shrubs, flowers, saplings, crops, mushrooms)
        if (block instanceof VegetationBlock || block instanceof SugarCaneBlock) {
            return true;
        }

        // Floor attachments: levers, buttons, redstone wire, lanterns, flower pots
        if (block instanceof RedstoneWireBlock || block instanceof FlowerPotBlock || block instanceof DiodeBlock) {
            return true;
        }
        if (block instanceof LeverBlock || block instanceof ButtonBlock) {
            return state.hasProperty(BlockStateProperties.ATTACH_FACE) && state.getValue(BlockStateProperties.ATTACH_FACE) == AttachFace.FLOOR;
        }
        if (block instanceof LanternBlock) {
            return state.hasProperty(BlockStateProperties.HANGING) && !state.getValue(BlockStateProperties.HANGING);
        }

        // Tag fallback for modded non-VegetationBlock flora & pots
        return state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SMALL_FLOWERS)
                || state.is(BlockTags.FLOWER_POTS)
                || state.is(BlockTags.CROPS)
                || state.is(BlockTags.SAPLINGS);
    }

    /**
     * Verifies that the block directly below {@code pos} provides a valid surface for a snow layer,
     * preventing floating snow sheets over water, air, or lower plant stems.
     */
    public static boolean hasSnowSupport(@Nullable BlockAndTintGetter level, @Nullable BlockPos pos) {
        if (level == null || pos == null) {
            return true;
        }
        BlockPos belowPos = pos.below();
        BlockState belowState = level.getBlockState(belowPos);
        if (belowState.isAir() || !belowState.getFluidState().isEmpty() || belowState.is(BlockTags.CANNOT_SUPPORT_SNOW_LAYER)) {
            return false;
        }
        if (belowState.is(BlockTags.SUPPORT_OVERRIDE_SNOW_LAYER)
                || belowState.is(BlockTags.SUPPORTS_CROPS)
                || belowState.is(Blocks.FARMLAND)
                || belowState.is(Blocks.DIRT_PATH)
                || Blocks.FARMLAND.getClass().isInstance(belowState.getBlock())
                || Blocks.DIRT_PATH.getClass().isInstance(belowState.getBlock())) {
            return true;
        }
        if (belowState.is(Blocks.SNOW)
                && belowState.hasProperty(SnowLayerBlock.LAYERS)
                && belowState.getValue(SnowLayerBlock.LAYERS) == 8) {
            return true;
        }
        return Block.isFaceFull(belowState.getCollisionShape(level, belowPos), Direction.UP);
    }

    /**
     * Determines whether {@code state} can receive Better Snow underneath/around it at {@code pos}.
     */
    public static boolean isSnowEligible(BlockState state, BlockAndTintGetter level, BlockPos pos) {
        return isSnowBlockCandidate(state) && hasSnowSupport(level, pos);
    }

    /**
     * Checks whether at least one horizontal neighbor is a snow block, snow layer, or snowy turf.
     */
    public static boolean hasSnowNeighbours(BlockAndTintGetter level, BlockPos pos) {
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos neighborPos = pos.relative(dir);
            BlockState neighbor = level.getBlockState(neighborPos);
            if (neighbor.is(BlockTags.SNOW) || neighbor.is(Blocks.SNOW) || neighbor.is(Blocks.SNOW_BLOCK)) {
                return true;
            }
            if (neighbor.hasProperty(BlockStateProperties.SNOWY) && neighbor.getValue(BlockStateProperties.SNOWY)) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldRender(BlockAndTintGetter level, BlockState state, BlockPos pos) {
        return isSnowEligible(state, level, pos) && hasSnowNeighbours(level, pos);
    }

    /**
     * Performs auxiliary rendering of a 1-layer snow model at {@code pos}.
     * In MC 26.4+, {@link ModelBlockRenderer#tesselateBlock} receives grid-aligned {@code (x, y, z)}
     * coordinates before applying {@code blockState.getOffset(pos)} internally, so passing {@code (x, y, z)}
     * directly places the snow layer flush on the block grid without double-offsetting XZ-shifted flora.
     */
    public static void renderSnow(
            ModelBlockRenderer renderer,
            BlockQuadOutput output,
            float x,
            float y,
            float z,
            BlockAndTintGetter level,
            BlockState hostState,
            BlockPos pos,
            long seed
    ) {
        RENDERING_SNOW.set(true);
        try {
            BlockState snowState = getSnowLayerState();
            BlockStateModel model = snowModel;
            if (model == null) {
                model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(snowState);
                snowModel = model;
            }
            if (model != null) {
                // 26.4 tesselateBlock already adds host getOffset(pos) internally — subtracting it manually
                // like the old pipeline shifted every snow plate off-grid under XZ-jittered tall grass.
                renderer.tesselateBlock(output, x, y, z, level, pos, snowState, model, seed);
            }
        } finally {
            RENDERING_SNOW.set(false);
        }
    }
}
