package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;

import java.util.OptionalDouble;

/**
 * Reusable pool of Vulkan samplers for render targets, shadow maps, noise,
 * and custom shaderpack textures.
 */
public final class VulkanSamplerPool implements AutoCloseable {
	public final GpuSampler linearClamp;
	public final GpuSampler nearestClamp;
	public final GpuSampler linearRepeat;
	public final GpuSampler nearestRepeat;
	public final GpuSampler linearMipmapClamp;
	public final GpuSampler nearestMipmapClamp;
	public final VulkanCompareSampler shadowCompareLinear;
	public final VulkanCompareSampler shadowCompareNearest;
	private boolean closed;

	public VulkanSamplerPool() {
		GpuDevice device = RenderSystem.getDevice();
		VulkanDevice vkDevice = PrVk.device();
		this.linearClamp = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.of(0.0));
		this.nearestClamp = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.of(0.0));
		this.linearRepeat = device.createSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.of(0.0));
		this.nearestRepeat = device.createSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.of(0.0));
		this.linearMipmapClamp = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
		this.nearestMipmapClamp = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
		this.shadowCompareLinear = new VulkanCompareSampler(vkDevice, FilterMode.LINEAR);
		this.shadowCompareNearest = new VulkanCompareSampler(vkDevice, FilterMode.NEAREST);
	}

	public GpuSampler get(boolean linear, boolean clamp) {
		if (clamp) {
			return linear ? linearClamp : nearestClamp;
		}
		return linear ? linearRepeat : nearestRepeat;
	}

	public GpuSampler getShadowDepth(boolean compare, boolean linear) {
		if (compare) {
			return linear ? shadowCompareLinear : shadowCompareNearest;
		}
		return linear ? linearClamp : nearestClamp;
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		linearClamp.close();
		nearestClamp.close();
		linearRepeat.close();
		nearestRepeat.close();
		linearMipmapClamp.close();
		nearestMipmapClamp.close();
		shadowCompareLinear.close();
		shadowCompareNearest.close();
	}
}
