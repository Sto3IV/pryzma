package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.gl.texture.PixelFormat;
import net.pryzma.shader.gl.texture.PixelType;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.shaderpack.ImageInformation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;

/**
 * VMA-backed 1D/2D/3D Vulkan image for Iris custom storage images ({@code image.*}) and
 * raw 3D custom textures ({@code TEXTURE_3D}, e.g. Photon atmospheric scattering &amp; Worley noise).
 * Lives permanently in {@code VK_IMAGE_LAYOUT_GENERAL} and exposes both raw {@code vkImageView}
 * (for {@code VK_DESCRIPTOR_TYPE_STORAGE_IMAGE}) and a {@link VulkanGpuTextureView} proxy
 * (for seamless sampling via RenderPearl {@link TextureViewAndSampler}).
 */
public final class VulkanStorageImage implements AutoCloseable {
	private final String name;
	@Nullable
	private final String samplerName;
	private final TextureType target;
	private final InternalTextureFormat internalFormat;
	private final GpuFormat gpuFormat;
	private final int vkFormat;
	private final boolean isInteger;
	private final boolean shouldClear;
	private final boolean relative;
	private final float relativeWidth;
	private final float relativeHeight;
	private final boolean enableStorageUsage;
	private final VulkanDevice device;
	private final VulkanGpuTexture proxyBackingTexture;

	private int width;
	private int height;
	private int depth;
	private long vkImage;
	private long vmaAllocation;
	private long vkImageView;
	private ProxyView samplerViewProxy;
	private boolean closed;

	private static final class ProxyView extends VulkanGpuTextureView {
		private final long customView;

		ProxyView(VulkanDevice device, VulkanGpuTexture dummyBacking, long customView) {
			super(device, dummyBacking, 0, 1);
			this.customView = customView;
		}

		@Override
		public long vkImageView() {
			return this.customView;
		}
	}

	private VulkanStorageImage(
		String name,
		@Nullable String samplerName,
		TextureType target,
		InternalTextureFormat internalFormat,
		boolean shouldClear,
		boolean relative,
		float relativeWidth,
		float relativeHeight,
		int width,
		int height,
		int depth,
		boolean enableStorageUsage,
		VulkanGpuTexture proxyBackingTexture
	) {
		this.name = name;
		this.samplerName = samplerName;
		this.target = target;
		this.internalFormat = internalFormat;
		this.gpuFormat = VulkanFormatMapper.toColorFormat(internalFormat);
		this.vkFormat = VulkanConst.toVk(this.gpuFormat);
		this.isInteger = internalFormat.getPixelFormat().isInteger();
		this.shouldClear = shouldClear;
		this.relative = relative;
		this.relativeWidth = relativeWidth;
		this.relativeHeight = relativeHeight;
		this.enableStorageUsage = enableStorageUsage;
		this.device = PrVk.device();
		this.proxyBackingTexture = proxyBackingTexture;
		allocate(Math.max(1, width), Math.max(1, height), Math.max(1, depth));
	}

	public static VulkanStorageImage createCustomImage(
		ImageInformation info,
		int screenWidth,
		int screenHeight,
		VulkanGpuTexture proxyBackingTexture
	) {
		int w = info.isRelative() ? Math.max(1, (int) (screenWidth * info.relativeWidth())) : Math.max(1, info.width());
		int h = info.isRelative() ? Math.max(1, (int) (screenHeight * info.relativeHeight())) : Math.max(1, info.height());
		int d = info.target() == TextureType.TEXTURE_3D ? Math.max(1, info.depth()) : 1;
		VulkanStorageImage img = new VulkanStorageImage(
			info.name(),
			info.samplerName(),
			info.target(),
			info.internalTextureFormat(),
			info.clear(),
			info.isRelative(),
			info.relativeWidth(),
			info.relativeHeight(),
			w, h, d,
			true,
			proxyBackingTexture
		);
		img.clear();
		return img;
	}

	public static VulkanStorageImage createRaw3D(
		String label,
		int width,
		int height,
		int depth,
		InternalTextureFormat internalFormat,
		PixelFormat pixelFormat,
		PixelType pixelType,
		byte[] rawBytes,
		VulkanGpuTexture proxyBackingTexture
	) {
		VulkanStorageImage img = new VulkanStorageImage(
			label,
			label,
			TextureType.TEXTURE_3D,
			internalFormat,
			false,
			false,
			0.0f,
			0.0f,
			width, height, depth,
			false,
			proxyBackingTexture
		);
		img.uploadRaw(rawBytes, pixelFormat, pixelType);
		return img;
	}

	private void allocate(int w, int h, int d) {
		this.width = w;
		this.height = h;
		this.depth = d;

		int imageType;
		int viewType;
		if (target == TextureType.TEXTURE_3D) {
			imageType = VK12.VK_IMAGE_TYPE_3D;
			viewType = VK12.VK_IMAGE_VIEW_TYPE_3D;
		} else if (target == TextureType.TEXTURE_1D) {
			imageType = VK12.VK_IMAGE_TYPE_1D;
			viewType = VK12.VK_IMAGE_VIEW_TYPE_1D;
		} else {
			imageType = VK12.VK_IMAGE_TYPE_2D;
			viewType = VK12.VK_IMAGE_VIEW_TYPE_2D;
		}

		int usage = VK12.VK_IMAGE_USAGE_SAMPLED_BIT
			| VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT
			| VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
		if (enableStorageUsage && PrVk.supportsStorageImage(vkFormat)) {
			usage |= VK12.VK_IMAGE_USAGE_STORAGE_BIT;
		}

		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCreateInfo imgInfo = VkImageCreateInfo.calloc(stack).sType$Default();
			imgInfo.imageType(imageType);
			imgInfo.extent().set(w, target == TextureType.TEXTURE_1D ? 1 : h, target == TextureType.TEXTURE_3D ? d : 1);
			imgInfo.mipLevels(1);
			imgInfo.arrayLayers(1);
			imgInfo.format(vkFormat);
			imgInfo.tiling(VK12.VK_IMAGE_TILING_OPTIMAL);
			imgInfo.initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
			imgInfo.usage(usage);
			imgInfo.sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE);
			imgInfo.samples(VK12.VK_SAMPLE_COUNT_1_BIT);

			VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack);
			allocInfo.usage(Vma.VMA_MEMORY_USAGE_AUTO);

			LongBuffer imgOut = stack.callocLong(1);
			PointerBuffer allocOut = stack.callocPointer(1);
			VulkanUtils.crashIfFailure(
				device,
				Vma.vmaCreateImage(device.vma(), imgInfo, allocInfo, imgOut, allocOut, null),
				"Failed to create VulkanStorageImage " + name
			);
			this.vkImage = imgOut.get(0);
			this.vmaAllocation = allocOut.get(0);

			VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default();
			viewInfo.image(this.vkImage);
			viewInfo.viewType(viewType);
			viewInfo.format(vkFormat);
			viewInfo.subresourceRange()
				.aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
				.baseMipLevel(0)
				.levelCount(1)
				.baseArrayLayer(0)
				.layerCount(1);

			LongBuffer viewOut = stack.callocLong(1);
			VulkanUtils.crashIfFailure(
				device,
				VK12.vkCreateImageView(device.vkDevice(), viewInfo, null, viewOut),
				"Failed to create VkImageView for VulkanStorageImage " + name
			);
			this.vkImageView = viewOut.get(0);

			// Transition UNDEFINED -> GENERAL
			VulkanCommandEncoder encoder = PrVk.encoder();
			VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
			VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default();
			barrier.oldLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
			barrier.newLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
			barrier.srcAccessMask(0);
			barrier.dstAccessMask(VK12.VK_ACCESS_MEMORY_READ_BIT | VK12.VK_ACCESS_MEMORY_WRITE_BIT);
			barrier.srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED);
			barrier.dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED);
			barrier.image(this.vkImage);
			barrier.subresourceRange()
				.aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
				.baseMipLevel(0)
				.levelCount(1)
				.baseArrayLayer(0)
				.layerCount(1);
			VK12.vkCmdPipelineBarrier(
				cmd,
				VK12.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
				VK12.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
				0, null, null, barrier
			);
			VK12.vkEndCommandBuffer(cmd);
			encoder.execute(cmd);
		}

		this.samplerViewProxy = new ProxyView(device, proxyBackingTexture, this.vkImageView);
	}

	public void clear() {
		if (closed || vkImage == 0L) {
			return;
		}
		VulkanCommandEncoder encoder = PrVk.encoder();
		if (encoder == null) {
			return;
		}
		VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkClearColorValue clearVal = VkClearColorValue.calloc(stack);
			VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
				.aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
				.baseMipLevel(0)
				.levelCount(1)
				.baseArrayLayer(0)
				.layerCount(1);
			VK12.vkCmdClearColorImage(cmd, vkImage, VK12.VK_IMAGE_LAYOUT_GENERAL, clearVal, range);
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
		}
		VK12.vkEndCommandBuffer(cmd);
		encoder.execute(cmd);
	}

	private void uploadRaw(byte[] rawBytes, PixelFormat pixelFormat, PixelType pixelType) {
		if (closed || vkImage == 0L || rawBytes == null || rawBytes.length == 0) {
			return;
		}
		int texelCount = width * height * depth;
		int dstBytesPerTexel = gpuFormat.blockSize();
		int expectedDstBytes = texelCount * dstBytesPerTexel;

		ByteBuffer upload = MemoryUtil.memAlloc(expectedDstBytes).order(ByteOrder.LITTLE_ENDIAN);
		try {
			int srcChannels = srcChannelCount(pixelFormat);
			int bpc = bytesPerComponent(pixelType);
			boolean bgr = pixelFormat == PixelFormat.BGR || pixelFormat == PixelFormat.BGR_INTEGER;

			if (srcChannels == 3 && dstBytesPerTexel == 4 * bpc) {
				// Expand 3-channel RGB/BGR (e.g. RGB16F scattering.dat) -> 4-channel RGBA with alpha=1
				int srcStride = 3 * bpc;
				for (int i = 0; i < texelCount; i++) {
					int off = i * srcStride;
					if (off + srcStride > rawBytes.length) {
						for (int k = 0; k < 4 * bpc; k++) upload.put((byte) 0);
						continue;
					}
					if (bgr) {
						upload.put(rawBytes, off + 2 * bpc, bpc);
						upload.put(rawBytes, off + bpc, bpc);
						upload.put(rawBytes, off, bpc);
					} else {
						upload.put(rawBytes, off, srcStride);
					}
					putAlphaOne(upload, pixelType);
				}
			} else {
				int copyLen = Math.min(rawBytes.length, expectedDstBytes);
				upload.put(rawBytes, 0, copyLen);
				while (upload.hasRemaining()) {
					upload.put((byte) 0);
				}
			}
			upload.flip();

			VulkanCommandEncoder encoder = PrVk.encoder();
			GpuBufferSlice staging = encoder.transientMemory().uploadStaging(upload, 1L, 16);
			VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
				region.bufferOffset(staging.offset());
				region.bufferRowLength(width);
				region.bufferImageHeight(height);
				region.imageSubresource()
					.aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
					.mipLevel(0)
					.baseArrayLayer(0)
					.layerCount(1);
				region.imageOffset().set(0, 0, 0);
				region.imageExtent().set(width, height, depth);
				VK12.vkCmdCopyBufferToImage(
					cmd,
					((VulkanGpuBuffer) staging.buffer()).vkBuffer(),
					vkImage,
					VK12.VK_IMAGE_LAYOUT_GENERAL,
					region
				);
				VulkanCommandEncoder.memoryBarrier(cmd, stack);
			}
			VK12.vkEndCommandBuffer(cmd);
			encoder.execute(cmd);
		} finally {
			MemoryUtil.memFree(upload);
		}
	}

	private static int srcChannelCount(PixelFormat fmt) {
		if (fmt == null) return 4;
		return switch (fmt) {
			case RED, RED_INTEGER -> 1;
			case RG, RG_INTEGER -> 2;
			case RGB, BGR, RGB_INTEGER, BGR_INTEGER -> 3;
			default -> 4;
		};
	}

	private static int bytesPerComponent(PixelType pt) {
		if (pt == null) return 1;
		return switch (pt) {
			case BYTE, UNSIGNED_BYTE -> 1;
			case SHORT, UNSIGNED_SHORT, HALF_FLOAT -> 2;
			case INT, UNSIGNED_INT, FLOAT -> 4;
			default -> 1;
		};
	}

	private static void putAlphaOne(ByteBuffer dst, PixelType pt) {
		switch (pt) {
			case HALF_FLOAT -> dst.putShort((short) 0x3C00); // 1.0h
			case FLOAT -> dst.putFloat(1.0f);
			case UNSIGNED_BYTE -> dst.put((byte) 0xFF);
			case BYTE -> dst.put((byte) 0x7F);
			case UNSIGNED_SHORT -> dst.putShort((short) 0xFFFF);
			case SHORT -> dst.putShort((short) 0x7FFF);
			case INT, UNSIGNED_INT -> dst.putInt(1);
			default -> dst.put((byte) 0xFF);
		}
	}

	public boolean resizeIfNeeded(int screenWidth, int screenHeight) {
		if (closed || !relative) {
			return false;
		}
		int newW = Math.max(1, (int) (screenWidth * relativeWidth));
		int newH = Math.max(1, (int) (screenHeight * relativeHeight));
		if (newW == this.width && newH == this.height) {
			return false;
		}
		releaseHandles();
		allocate(newW, newH, this.depth);
		clear();
		return true;
	}

	public String getName() {
		return name;
	}

	@Nullable
	public String getSamplerName() {
		return samplerName;
	}

	public InternalTextureFormat getInternalFormat() {
		return internalFormat;
	}

	public boolean isInteger() {
		return isInteger;
	}

	public boolean shouldClear() {
		return shouldClear;
	}

	public long vkImageView() {
		return vkImageView;
	}

	public TextureViewAndSampler asSampled(GpuSampler sampler) {
		return new TextureViewAndSampler(samplerViewProxy, sampler);
	}

	private void releaseHandles() {
		if (samplerViewProxy != null) {
			samplerViewProxy.close();
			samplerViewProxy = null;
		}
		long view = this.vkImageView;
		long img = this.vkImage;
		long alloc = this.vmaAllocation;
		this.vkImageView = 0L;
		this.vkImage = 0L;
		this.vmaAllocation = 0L;
		if (device != null) {
			VulkanCommandEncoder encoder = device.createCommandEncoder();
			if (view != 0L) {
				encoder.queueForDestroy(() -> VK12.vkDestroyImageView(device.vkDevice(), view, null));
			}
			if (img != 0L) {
				encoder.queueForDestroy(() -> Vma.vmaDestroyImage(device.vma(), img, alloc));
			}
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
