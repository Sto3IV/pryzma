package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/**
 * A {@link VulkanGpuTextureView} whose {@code VkImageView} exposes strictly
 * {@code VK_IMAGE_ASPECT_DEPTH_BIT} so combined depth-stencil attachments
 * (such as {@code D24_UNORM_S8_UINT} / {@code D32_FLOAT_S8_UINT}) can be sampled
 * by shaders without triggering {@code VUID-VkDescriptorImageInfo-imageView-01976}.
 */
public final class VulkanDepthOnlyView extends VulkanGpuTextureView {
	private final VulkanDevice vkDevice;
	private final long depthOnlyVkImageView;

	public VulkanDepthOnlyView(VulkanDevice device, VulkanGpuTexture texture) {
		super(device, texture, 0, 1);
		this.vkDevice = device;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageViewCreateInfo createInfo = VkImageViewCreateInfo.calloc(stack).sType$Default();
			createInfo.image(texture.vkImage());
			createInfo.viewType(VK12.VK_IMAGE_VIEW_TYPE_2D);
			createInfo.format(VulkanConst.toVk(texture.getFormat()));
			VkImageSubresourceRange range = createInfo.subresourceRange();
			range.aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT);
			range.baseMipLevel(0);
			range.levelCount(1);
			range.baseArrayLayer(0);
			range.layerCount(1);

			LongBuffer out = stack.callocLong(1);
			VulkanUtils.crashIfFailure(
				device,
				VK12.vkCreateImageView(device.vkDevice(), createInfo, null, out),
				"Failed to create depth-only VkImageView for " + texture.getLabel()
			);
			this.depthOnlyVkImageView = out.get(0);
		}
	}

	@Override
	public long vkImageView() {
		return this.depthOnlyVkImageView;
	}

	@Override
	public void destroy() {
		if (this.depthOnlyVkImageView != 0L) {
			VK12.vkDestroyImageView(this.vkDevice.vkDevice(), this.depthOnlyVkImageView, null);
		}
		super.destroy();
	}
}
