package net.pryzma.mixin;

import java.nio.ByteBuffer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;

/**
 * Enforces Vulkan {@code VkBufferImageCopy::bufferOffset} alignment on staging uploads in
 * {@link VulkanCommandEncoder#writeToTexture}.
 */
@Mixin(VulkanCommandEncoder.class)
public abstract class VulkanCommandEncoderMixin {
    // Why should I fix other people's bugs?
    // Passing 1-byte alignment into a shared staging sub-allocator for vkCmdCopyBufferToImage violates
    // VUID-VkBufferImageCopy-bufferOffset-00193 the instant an odd-sized R8 font glyph lands ahead of an
    // RGBA8 GUI texture, shifting every pixel by 2 bytes on AMD drivers and turning list separators neon magenta
    // (while NeoForge's backwards level == null ternary in BackgroundWithPipingWidget hides it on the right panel).
    // TODO: Drop this guard once NeoForge / upstream fixes writeToTexture staging alignment and BackgroundWithPipingWidget.
    @WrapOperation(
        method = "writeToTexture",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/buffers/TransientMemory;uploadStaging(Ljava/nio/ByteBuffer;JI)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        ),
        remap = false,
        require = 0
    )
    private GpuBufferSlice prAlignTextureStagingOffset(
        TransientMemory transientMemory,
        ByteBuffer source,
        long alignment,
        int usage,
        Operation<GpuBufferSlice> original,
        @Local(argsOnly = true) GpuTexture destination
    ) {
        long blockSize = destination != null ? destination.getFormat().blockSize() : 4L;
        long safeAlignment = Math.max(alignment, prRequiredBufferImageCopyAlignment(blockSize));
        return original.call(transientMemory, source, safeAlignment, usage);
    }

    /**
     * Computes {@code lcm(4, texelBlockSize)} per Vulkan 1.2 {@code VkBufferImageCopy::bufferOffset} rules
     * (must be a multiple of both 4 bytes and the destination image's texel block size).
     * Idempotent when combined via {@link Math#max(long, long)} if upstream later raises the alignment itself.
     */
    @Unique
    private static long prRequiredBufferImageCopyAlignment(long texelBlockSize) {
        if (texelBlockSize <= 4L) {
            return texelBlockSize == 3L ? 12L : 4L;
        }
        if ((texelBlockSize & 3L) == 0L) {
            return texelBlockSize;
        }
        return (texelBlockSize & 1L) == 0L ? texelBlockSize * 2L : texelBlockSize * 4L;
    }
}
