package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import net.pryzma.shader.gl.buffer.BuiltShaderStorageInfo;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * VMA-backed Vulkan Shader Storage Buffer Object (SSBO) for Iris {@code bufferObject.*} declarations.
 * Supports fixed and screen-relative sizing, zero-initialization via {@code vkCmdFillBuffer},
 * indirect compute dispatch usage, and deferred destruction through {@link VulkanCommandEncoder#queueForDestroy}.
 */
public final class VulkanStorageBuffer implements AutoCloseable {
	private final int index;
	private final BuiltShaderStorageInfo info;
	private final VulkanDevice device;
	private long vkBuffer;
	private long vmaAllocation;
	private long size;
	private boolean closed;

	public VulkanStorageBuffer(int index, BuiltShaderStorageInfo info, int screenWidth, int screenHeight) {
		this.index = index;
		this.info = info;
		this.device = PrVk.device();
		allocate(computeByteSize(info, screenWidth, screenHeight));
	}

	private static long computeByteSize(BuiltShaderStorageInfo info, int screenWidth, int screenHeight) {
		long raw;
		if (info.relative()) {
			long w = Math.max(1L, (long) (screenWidth * info.scaleX()));
			long h = Math.max(1L, (long) (screenHeight * info.scaleY()));
			raw = w * h * Math.max(1L, info.size());
		} else {
			raw = Math.max(4L, info.size());
		}
		// vkCmdFillBuffer requires size to be a multiple of 4 bytes
		return (raw + 3L) & ~3L;
	}

	private void allocate(long byteSize) {
		this.size = Math.max(4L, byteSize);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo bufInfo = VkBufferCreateInfo.calloc(stack).sType$Default();
			bufInfo.size(this.size);
			bufInfo.usage(
				VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
					| VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT
					| VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
					| VK12.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
			);
			bufInfo.sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE);

			VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack);
			allocInfo.usage(Vma.VMA_MEMORY_USAGE_AUTO);

			LongBuffer bufOut = stack.callocLong(1);
			PointerBuffer allocOut = stack.callocPointer(1);
			VulkanUtils.crashIfFailure(
				device,
				Vma.vmaCreateBuffer(device.vma(), bufInfo, allocInfo, bufOut, allocOut, null),
				"Failed to allocate Vulkan SSBO bufferObject." + index
			);
			this.vkBuffer = bufOut.get(0);
			this.vmaAllocation = allocOut.get(0);
		}
		clearZero();
		if (info.content() != null && info.content().length > 0) {
			uploadInitialContent(info.content());
		}
	}

	private void uploadInitialContent(byte[] content) {
		VulkanCommandEncoder encoder = PrVk.encoder();
		if (encoder == null || vkBuffer == 0L) {
			return;
		}
		int len = (int) Math.min(content.length, this.size);
		ByteBuffer buf = MemoryUtil.memAlloc(len);
		try {
			buf.put(content, 0, len).flip();
			GpuBufferSlice staging = encoder.transientMemory().uploadStaging(buf, 1L, 16);
			VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack)
					.srcOffset(staging.offset())
					.dstOffset(0L)
					.size(len);
				VK12.vkCmdCopyBuffer(cmd, ((VulkanGpuBuffer) staging.buffer()).vkBuffer(), vkBuffer, copy);
				VulkanCommandEncoder.memoryBarrier(cmd, stack);
			}
			VK12.vkEndCommandBuffer(cmd);
			encoder.execute(cmd);
		} finally {
			MemoryUtil.memFree(buf);
		}
	}

	public void clearZero() {
		if (closed || vkBuffer == 0L) {
			return;
		}
		VulkanCommandEncoder encoder = PrVk.encoder();
		if (encoder == null) {
			return;
		}
		VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VK12.vkCmdFillBuffer(cmd, vkBuffer, 0L, size, 0);
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
		}
		VK12.vkEndCommandBuffer(cmd);
		encoder.execute(cmd);
	}

	public boolean resizeIfNeeded(int screenWidth, int screenHeight) {
		if (closed || !info.relative()) {
			return false;
		}
		long targetSize = computeByteSize(info, screenWidth, screenHeight);
		if (targetSize == this.size) {
			return false;
		}
		releaseHandles();
		allocate(targetSize);
		return true;
	}

	public int getIndex() {
		return index;
	}

	public long vkBuffer() {
		return vkBuffer;
	}

	public long size() {
		return size;
	}

	private void releaseHandles() {
		long buf = this.vkBuffer;
		long alloc = this.vmaAllocation;
		this.vkBuffer = 0L;
		this.vmaAllocation = 0L;
		if (buf != 0L && device != null) {
			device.createCommandEncoder().queueForDestroy(() -> Vma.vmaDestroyBuffer(device.vma(), buf, alloc));
		}
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		releaseHandles();
	}
}
