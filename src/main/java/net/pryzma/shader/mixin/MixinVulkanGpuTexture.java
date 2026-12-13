package net.pryzma.shader.mixin;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import net.pryzma.shader.vulkan.PrVk;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Adds {@code VK_IMAGE_USAGE_STORAGE_BIT} to Pryzma {@code colortex} render targets when requested via
 * {@link PrVk#requestStorageUsage(boolean)} and supported by the format, enabling {@code colorimg0..15}
 * {@code imageStore}/{@code imageLoad} directly on RenderPearl Vulkan textures.
 */
@Mixin(VulkanGpuTexture.class)
public class MixinVulkanGpuTexture {
	@Redirect(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanConst;textureUsageToVk(ILcom/mojang/renderpearl/api/GpuFormat;)I"
		),
		remap = false
	)
	private int pryzma$maybeAddStorageUsage(int usage, GpuFormat format) {
		int vkUsage = VulkanConst.textureUsageToVk(usage, format);
		if (PrVk.isStorageUsageRequested() && format.hasColorAspect()) {
			int vkFormat = VulkanConst.toVk(format);
			if (PrVk.supportsStorageImage(vkFormat)) {
				vkUsage |= VK12.VK_IMAGE_USAGE_STORAGE_BIT;
			}
		}
		return vkUsage;
	}
}
