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
 * Custom {@link VulkanGpuSampler} for terrain rendering that exposes independent control over
 * {@code minFilter}, {@code magFilter}, {@code mipmapMode} ({@code NEAREST} vs {@code LINEAR}),
 * {@code maxLod}, and hardware anisotropic filtering so all 4 Mipmap Types (Nearest, Linear,
 * Bilinear, Trilinear) and AF levels work identically on Vulkan and OpenGL.
 */
public final class VulkanTerrainSampler extends VulkanGpuSampler {
	private final VulkanDevice vkDevice;
	private final long customVkSampler;

	public VulkanTerrainSampler(
		VulkanDevice device,
		FilterMode minFilter,
		FilterMode magFilter,
		boolean mipmapLinear,
		int maxAnisotropy,
		boolean hasMipmaps
	) {
		super(
			device,
			AddressMode.CLAMP_TO_EDGE,
			AddressMode.CLAMP_TO_EDGE,
			minFilter,
			magFilter,
			Math.max(1, maxAnisotropy),
			hasMipmaps ? OptionalDouble.empty() : OptionalDouble.of(0.0)
		);
		this.vkDevice = device;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSamplerCreateInfo createInfo = VkSamplerCreateInfo.calloc(stack).sType$Default();
			createInfo.magFilter(VulkanConst.toVk(magFilter));
			createInfo.minFilter(VulkanConst.toVk(minFilter));
			// RenderPearl's VulkanGpuSampler hardcodes mipmapMode = 1 whenever maxLod is open,
			// silently collapsing Nearest into Linear and Bilinear into Trilinear. Never again.
			createInfo.mipmapMode(
				hasMipmaps && mipmapLinear
					? VK12.VK_SAMPLER_MIPMAP_MODE_LINEAR
					: VK12.VK_SAMPLER_MIPMAP_MODE_NEAREST
			);
			createInfo.addressModeU(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.addressModeV(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.addressModeW(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			createInfo.mipLodBias(0.0F);
			createInfo.minLod(0.0F);
			createInfo.maxLod(hasMipmaps ? 1000.0F : 0.0F);
			boolean useAniso = hasMipmaps && maxAnisotropy > 1;
			createInfo.anisotropyEnable(useAniso);
			createInfo.maxAnisotropy(useAniso ? (float) maxAnisotropy : 1.0F);
			createInfo.compareEnable(false);
			createInfo.borderColor(VK12.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK);
			createInfo.unnormalizedCoordinates(false);

			LongBuffer out = stack.callocLong(1);
			VulkanUtils.crashIfFailure(
				device,
				VK12.vkCreateSampler(device.vkDevice(), createInfo, null, out),
				"Failed to create Vulkan terrain sampler"
			);
			this.customVkSampler = out.get(0);
		}
	}

	@Override
	public long vkSampler() {
		return this.customVkSampler;
	}

	@Override
	public void destroy() {
		if (this.customVkSampler != 0L) {
			VK12.vkDestroySampler(this.vkDevice.vkDevice(), this.customVkSampler, null);
		}
		super.destroy();
	}
}
