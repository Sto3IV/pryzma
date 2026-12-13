package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import net.pryzma.shader.gl.PrGl;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

/**
 * Facade over Minecraft 26.4's RenderPearl {@link VulkanDevice} backend.
 * Mirrors {@link PrGl} for zero-overhead hot-path access on Vulkan without touching OpenGL paths.
 */
public final class PrVk {
	private static GpuDevice cachedDevice;
	private static VulkanDevice cachedVkDevice;
	private static int cachedMaxColorAttachments = 8;
	private static int cachedMinUniformOffsetAlignment = 256;

	private static final ThreadLocal<Boolean> STORAGE_USAGE_REQUEST = ThreadLocal.withInitial(() -> Boolean.FALSE);
	private static final ThreadLocal<Int2IntMap> DESCRIPTOR_TYPE_OVERRIDES = new ThreadLocal<>();

	private PrVk() {
	}

	public static void requestStorageUsage(boolean enable) {
		if (enable) {
			STORAGE_USAGE_REQUEST.set(Boolean.TRUE);
		} else {
			STORAGE_USAGE_REQUEST.remove();
		}
	}

	public static boolean isStorageUsageRequested() {
		return Boolean.TRUE.equals(STORAGE_USAGE_REQUEST.get());
	}

	public static void setDescriptorTypeOverrides(@Nullable Int2IntMap overrides) {
		if (overrides == null || overrides.isEmpty()) {
			DESCRIPTOR_TYPE_OVERRIDES.remove();
		} else {
			DESCRIPTOR_TYPE_OVERRIDES.set(overrides);
		}
	}

	@Nullable
	public static Int2IntMap getDescriptorTypeOverrides() {
		return DESCRIPTOR_TYPE_OVERRIDES.get();
	}

	@Nullable
	public static VulkanDevice vkDevice() {
		GpuDevice dev = RenderSystem.getDevice();
		if (dev != cachedDevice) {
			cachedDevice = dev;
			if (dev instanceof FrontendGpuDevice fg && fg.backend instanceof VulkanDevice vd) {
				cachedVkDevice = vd;
				queryLimits(vd);
			} else {
				cachedVkDevice = null;
				cachedMaxColorAttachments = 8;
				cachedMinUniformOffsetAlignment = 256;
			}
		}
		return cachedVkDevice;
	}

	private static void queryLimits(VulkanDevice device) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceProperties(device.vkDevice().getPhysicalDevice(), props);
			cachedMaxColorAttachments = Math.max(4, props.limits().maxColorAttachments());
			cachedMinUniformOffsetAlignment = Math.max(16, (int) props.limits().minUniformBufferOffsetAlignment());
		}
	}

	@Nullable
	public static VulkanDevice device() {
		return vkDevice();
	}

	public static boolean isVulkanActive() {
		return vkDevice() != null;
	}

	public static boolean isShadersBackendSupported() {
		return PrGl.isOpenGlActive() || isVulkanActive();
	}

	@Nullable
	public static VulkanCommandEncoder encoder() {
		VulkanDevice dev = vkDevice();
		return dev != null ? dev.createCommandEncoder() : null;
	}

	public static int maxColorAttachments() {
		vkDevice();
		return cachedMaxColorAttachments;
	}

	public static int minUniformOffsetAlignment() {
		vkDevice();
		return cachedMinUniformOffsetAlignment;
	}

	/**
	 * Queries whether the active Vulkan physical device supports optimal-tiling color attachment
	 * and sampled-image usage for the given {@link GpuFormat}.
	 */
	public static boolean supportsColorAttachmentAndSampling(GpuFormat format) {
		VulkanDevice dev = vkDevice();
		if (dev == null) {
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties props = VkFormatProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceFormatProperties(dev.vkDevice().getPhysicalDevice(), VulkanConst.toVk(format), props);
			int required = VK12.VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
			return (props.optimalTilingFeatures() & required) == required;
		}
	}

	/**
	 * Queries whether the active Vulkan physical device supports linear filtering on the given depth format.
	 */
	public static boolean supportsDepthLinearFilter(GpuFormat format) {
		VulkanDevice dev = vkDevice();
		if (dev == null) {
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties props = VkFormatProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceFormatProperties(dev.vkDevice().getPhysicalDevice(), VulkanConst.toVk(format), props);
			int required = VK12.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT
				| VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT
				| VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
			return (props.optimalTilingFeatures() & required) == required;
		}
	}

	public static boolean supportsBlit(GpuFormat format) {
		VulkanDevice dev = vkDevice();
		if (dev == null) {
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties props = VkFormatProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceFormatProperties(dev.vkDevice().getPhysicalDevice(), VulkanConst.toVk(format), props);
			int required = VK12.VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK12.VK_FORMAT_FEATURE_BLIT_DST_BIT;
			return (props.optimalTilingFeatures() & required) == required;
		}
	}

	public static boolean supportsLinearFilter(GpuFormat format) {
		VulkanDevice dev = vkDevice();
		if (dev == null) {
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties props = VkFormatProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceFormatProperties(dev.vkDevice().getPhysicalDevice(), VulkanConst.toVk(format), props);
			return (props.optimalTilingFeatures() & VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0;
		}
	}

	public static boolean supportsStorageImage(int vkFormat) {
		VulkanDevice dev = vkDevice();
		if (dev == null) {
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties props = VkFormatProperties.calloc(stack);
			VK12.vkGetPhysicalDeviceFormatProperties(dev.vkDevice().getPhysicalDevice(), vkFormat, props);
			return (props.optimalTilingFeatures() & VK12.VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0;
		}
	}
}
