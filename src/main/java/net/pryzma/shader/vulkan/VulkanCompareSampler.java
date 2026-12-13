package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;
import java.util.OptionalDouble;

/**
 * A {@link VulkanGpuSampler} configured with hardware depth comparison
 * ({@code compareEnable = true, compareOp = VK_COMPARE_OP_LESS_OR_EQUAL}) for
 * GLSL {@code sampler2DShadow} shadow-map lookups ({@code shadow}, {@code watershadow},
 * {@code shadowtex0HW}, {@code shadowtex1HW}).
 */
public final class VulkanCompareSampler extends VulkanGpuSampler {
	private final VulkanDevice vkDevice;
	private final long compareVkSampler;

	public VulkanCompareSampler(VulkanDevice device, FilterMode filterMode) {
		super(device, AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, filterMode, filterMode, 1, OptionalDouble.of(0.0));
		this.vkDevice = device;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSamplerCreateInfo createInfo = VkSamplerCreateInfo.calloc(stack).sType$Default();
			int vkFilter = VulkanConst.toVk(filterMode);
			createInfo.magFilter(vkFilter);
			createInfo.minFilter(vkFilter);
			createInfo.mipmapMode(VK12.VK_SAMPLER_MIPMAP_MODE_NEAREST);
			createInfo.addressModeU(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.addressModeV(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.addressModeW(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.mipLodBias(0.0F);
			createInfo.anisotropyEnable(false);
			createInfo.maxAnisotropy(1.0F);
			createInfo.compareEnable(true);
			createInfo.compareOp(VK12.VK_COMPARE_OP_LESS_OR_EQUAL);
			createInfo.minLod(0.0F);
			createInfo.maxLod(0.0F);
			createInfo.borderColor(VK12.VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE);
			createInfo.unnormalizedCoordinates(false);

			LongBuffer out = stack.callocLong(1);
			VulkanUtils.crashIfFailure(
				device,
				VK12.vkCreateSampler(device.vkDevice(), createInfo, null, out),
				"Failed to create Vulkan depth compare sampler"
			);
			this.compareVkSampler = out.get(0);
		}
	}

	@Override
	public long vkSampler() {
		return this.compareVkSampler;
	}

	@Override
	public void destroy() {
		if (this.compareVkSampler != 0L) {
			VK12.vkDestroySampler(this.vkDevice.vkDevice(), this.compareVkSampler, null);
		}
		super.destroy();
	}
}
