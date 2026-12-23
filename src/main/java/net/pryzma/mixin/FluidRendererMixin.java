package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.fluid.FluidTintSource;
import net.pryzma.PryzmaConfig;

/**
 * Classic Clear Water surface clarity: lowers water surface vertex opacity slightly when
 * {@link PryzmaConfig#prClearWater} is enabled so lakebeds remain clearly visible from above.
 */
@Mixin(FluidRenderer.class)
public abstract class FluidRendererMixin {
    private static final int CLEAR_WATER_ALPHA_NUM = 176;

    @WrapOperation(
        method = "tesselate",
        at = @At(
            value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/fluid/FluidTintSource;colorInWorld(Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;)I"
        )
    )
    private int prClearWaterTint(
        FluidTintSource source,
        FluidState fluidState,
        BlockState blockState,
        BlockAndTintGetter level,
        BlockPos pos,
        Operation<Integer> original
    ) {
        int tint = original.call(source, fluidState, blockState, level, pos);
        if (PryzmaConfig.prClearWater && fluidState.is(FluidTags.WATER)) {
            int alpha = (((tint >>> 24) & 0xFF) * CLEAR_WATER_ALPHA_NUM) / 255;
            return (alpha << 24) | (tint & 0xFFFFFF);
        }
        return tint;
    }
}
