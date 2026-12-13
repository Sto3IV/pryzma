package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.texture.CustomTextureData;
import net.pryzma.shader.shaderpack.texture.TextureFilteringData;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/**
 * Manages Vulkan fallback textures, procedural noise texture, and custom
 * shaderpack textures (PNG, Raw2D/1D/Rect, ResourceData, LightmapMarker).
 */
public final class VulkanTextureHelper implements AutoCloseable {
	private final VulkanSamplerPool samplers;
	private final List<AutoCloseable> ownedResources = new ArrayList<>();

	public final TextureViewAndSampler whitePixel;
	public final TextureViewAndSampler blackPixel;
	public final TextureViewAndSampler flatNormalPixel;
	public final TextureViewAndSampler zeroSpecularPixel;
	public final TextureViewAndSampler depthOneFallback;
	public final TextureViewAndSampler depthOneCompareFallback;
	public final TextureViewAndSampler depthZeroFallback;
	public final TextureViewAndSampler noiseTexture;
	private final VulkanGpuTexture proxyBackingTexture;

	private final EnumMap<TextureStage, Object2ObjectMap<String, Supplier<TextureViewAndSampler>>> stageCustomTextures = new EnumMap<>(TextureStage.class);
	private final Object2ObjectMap<String, Supplier<TextureViewAndSampler>> extendedCustomTextures = new Object2ObjectOpenHashMap<>();
	private boolean closed;

	public VulkanTextureHelper(
		VulkanSamplerPool samplers,
		PackDirectives directives,
		EnumMap<TextureStage, Object2ObjectMap<String, CustomTextureData>> customTextureDataMap,
		Object2ObjectMap<String, CustomTextureData> extendedCustomTextureDataMap,
		@Nullable CustomTextureData customNoiseTextureData
	) {
		this.samplers = samplers;

		this.whitePixel = createSolidRgba("pryzma_vk_white", (byte) 255, (byte) 255, (byte) 255, (byte) 255, samplers.nearestClamp);
		this.proxyBackingTexture = (VulkanGpuTexture) this.whitePixel.view().texture();
		this.blackPixel = createSolidRgba("pryzma_vk_black", (byte) 0, (byte) 0, (byte) 0, (byte) 0, samplers.nearestClamp);
		this.flatNormalPixel = createSolidRgba("pryzma_vk_flat_normal", (byte) 128, (byte) 128, (byte) 255, (byte) 255, samplers.nearestClamp);
		this.zeroSpecularPixel = createSolidRgba("pryzma_vk_zero_spec", (byte) 0, (byte) 0, (byte) 0, (byte) 0, samplers.nearestClamp);

		GpuTexture depthTex = RenderSystem.getDevice().createTexture(
			() -> "pryzma_vk_depth_one_fallback",
			GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
			GpuFormat.D32_FLOAT,
			1, 1, 1, 1
		);
		RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(depthTex, 1.0);
		VulkanDepthOnlyView depthView = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) depthTex);
		ownedResources.add(depthView);
		ownedResources.add(depthTex);
		this.depthOneFallback = new TextureViewAndSampler(depthView, samplers.nearestClamp);
		this.depthOneCompareFallback = new TextureViewAndSampler(depthView, samplers.shadowCompareNearest);

		// Reverse-Z depth fallback: cleared to 0.0 so DepthTransformer's (1.0 - texture(...)) reads 1.0 (far plane / sky)
		GpuTexture depthZeroTex = RenderSystem.getDevice().createTexture(
			() -> "pryzma_vk_depth_zero_fallback",
			GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
			GpuFormat.D32_FLOAT,
			1, 1, 1, 1
		);
		RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(depthZeroTex, 0.0);
		VulkanDepthOnlyView depthZeroView = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) depthZeroTex);
		ownedResources.add(depthZeroView);
		ownedResources.add(depthZeroTex);
		this.depthZeroFallback = new TextureViewAndSampler(depthZeroView, samplers.nearestClamp);

		if (customNoiseTextureData != null) {
			Supplier<TextureViewAndSampler> noiseSup = createCustomTexture("noisetex", customNoiseTextureData);
			this.noiseTexture = noiseSup != null ? noiseSup.get() : createProceduralNoise(directives.getNoiseTextureResolution());
		} else {
			this.noiseTexture = createProceduralNoise(directives.getNoiseTextureResolution());
		}

		customTextureDataMap.forEach((stage, map) -> {
			Object2ObjectMap<String, Supplier<TextureViewAndSampler>> stageMap = new Object2ObjectOpenHashMap<>();
			map.forEach((name, data) -> {
				Supplier<TextureViewAndSampler> sup = createCustomTexture(name, data);
				if (sup != null) {
					stageMap.put(name, sup);
				}
			});
			stageCustomTextures.put(stage, stageMap);
		});

		extendedCustomTextureDataMap.forEach((name, data) -> {
			Supplier<TextureViewAndSampler> sup = createCustomTexture(name, data);
			if (sup != null) {
				extendedCustomTextures.put(name, sup);
			}
		});
	}

	public VulkanGpuTexture getProxyBackingTexture() {
		return proxyBackingTexture;
	}

	@Nullable
	public TextureViewAndSampler getCustomTexture(TextureStage stage, String samplerName, boolean stageOverrideActive) {
		if (stageOverrideActive) {
			Object2ObjectMap<String, Supplier<TextureViewAndSampler>> stageMap = stageCustomTextures.get(stage);
			if (stageMap != null) {
				Supplier<TextureViewAndSampler> sup = stageMap.get(samplerName);
				if (sup != null) {
					return sup.get();
				}
			}
		}
		Supplier<TextureViewAndSampler> ext = extendedCustomTextures.get(samplerName);
		return ext != null ? ext.get() : null;
	}

	public java.util.Set<String> getStageOverrideNames(TextureStage stage) {
		Object2ObjectMap<String, Supplier<TextureViewAndSampler>> stageMap = stageCustomTextures.get(stage);
		return stageMap != null ? stageMap.keySet() : java.util.Collections.emptySet();
	}

	private TextureViewAndSampler createSolidRgba(String label, byte r, byte g, byte b, byte a, GpuSampler sampler) {
		GpuDevice device = RenderSystem.getDevice();
		GpuTexture tex = device.createTexture(
			() -> label,
			GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
			GpuFormat.RGBA8_UNORM,
			1, 1, 1, 1
		);
		ByteBuffer buf = MemoryUtil.memAlloc(4);
		try {
			buf.put(r).put(g).put(b).put(a).flip();
			device.createCommandEncoder().writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
		} finally {
			MemoryUtil.memFree(buf);
		}
		GpuTextureView view = device.createTextureView(tex);
		ownedResources.add(view);
		ownedResources.add(tex);
		return new TextureViewAndSampler(view, sampler);
	}

	private TextureViewAndSampler createProceduralNoise(int size) {
		int clampedSize = Math.max(1, size);
		GpuDevice device = RenderSystem.getDevice();
		GpuTexture tex = device.createTexture(
			() -> "pryzma_vk_noisetex",
			GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
			GpuFormat.RGBA8_UNORM,
			clampedSize, clampedSize, 1, 1
		);
		ByteBuffer buf = MemoryUtil.memAlloc(clampedSize * clampedSize * 4);
		try {
			Random random = new Random(0);
			// Match NativeImageBackedNoiseTexture loop order (x outer, y inner, RGBA little-endian)
			int[] pixels = new int[clampedSize * clampedSize];
			for (int x = 0; x < clampedSize; x++) {
				for (int y = 0; y < clampedSize; y++) {
					pixels[y * clampedSize + x] = random.nextInt() | (255 << 24);
				}
			}
			for (int argb : pixels) {
				buf.put((byte) (argb & 0xFF));
				buf.put((byte) ((argb >>> 8) & 0xFF));
				buf.put((byte) ((argb >>> 16) & 0xFF));
				buf.put((byte) ((argb >>> 24) & 0xFF));
			}
			buf.flip();
			device.createCommandEncoder().writeToTexture(tex, buf, 0, 0, 0, 0, clampedSize, clampedSize);
		} finally {
			MemoryUtil.memFree(buf);
		}
		GpuTextureView view = device.createTextureView(tex);
		ownedResources.add(view);
		ownedResources.add(tex);
		return new TextureViewAndSampler(view, samplers.linearRepeat);
	}

	@Nullable
	private Supplier<TextureViewAndSampler> createCustomTexture(String name, CustomTextureData data) {
		try {
			if (data instanceof CustomTextureData.PngData pngData) {
				TextureFilteringData filtering = pngData.getFilteringData();
				GpuSampler sampler = samplers.get(filtering.shouldBlur(), filtering.shouldClamp());
				byte[] bytes = pngData.getContent();
				ByteBuffer src = MemoryUtil.memAlloc(bytes.length);
				NativeImage image;
				try {
					src.put(bytes).flip();
					image = NativeImage.read(src);
				} finally {
					MemoryUtil.memFree(src);
				}
				try (image) {
					net.minecraft.client.renderer.texture.TextureResources res =
						net.minecraft.client.renderer.texture.TextureResources.from2dImage(() -> "pryzma_vk_custom_" + name, image, sampler);
					ownedResources.add(res::close);
					TextureViewAndSampler pair = new TextureViewAndSampler(res.textureView(), res.sampler());
					return () -> pair;
				}
			} else if (data instanceof CustomTextureData.LightmapMarker) {
				return () -> {
					GpuTextureView lmView = Minecraft.getInstance().gameRenderer.lightmap();
					return lmView != null ? new TextureViewAndSampler(lmView, samplers.linearClamp) : whitePixel;
				};
			} else if (data instanceof CustomTextureData.RawData2D raw2D) {
				return uploadRaw2D(name, raw2D.getSizeX(), raw2D.getSizeY(), raw2D.getInternalFormat(), raw2D.getContent(), raw2D.getFilteringData());
			} else if (data instanceof CustomTextureData.RawDataRect rawRect) {
				return uploadRaw2D(name, rawRect.getSizeX(), rawRect.getSizeY(), rawRect.getInternalFormat(), rawRect.getContent(), rawRect.getFilteringData());
			} else if (data instanceof CustomTextureData.RawData3D raw3D) {
				VulkanStorageImage img3d = VulkanStorageImage.createRaw3D(
					"pryzma_vk_raw3d_" + name,
					raw3D.getSizeX(),
					raw3D.getSizeY(),
					raw3D.getSizeZ(),
					raw3D.getInternalFormat(),
					raw3D.getPixelFormat(),
					raw3D.getPixelType(),
					raw3D.getContent(),
					proxyBackingTexture
				);
				ownedResources.add(img3d);
				TextureFilteringData filtering = raw3D.getFilteringData();
				GpuSampler sampler = samplers.get(!img3d.isInteger() && filtering.shouldBlur(), filtering.shouldClamp());
				TextureViewAndSampler pair = img3d.asSampled(sampler);
				return () -> pair;
			} else if (data instanceof CustomTextureData.RawData1D raw1D) {
				return uploadRaw2D(name, raw1D.getSizeX(), 1, raw1D.getInternalFormat(), raw1D.getContent(), raw1D.getFilteringData());
			} else if (data instanceof CustomTextureData.ResourceData resourceData) {
				Identifier id = Identifier.fromNamespaceAndPath(resourceData.getNamespace(), resourceData.getLocation());
				return () -> {
					TextureManager tm = Minecraft.getInstance().getTextureManager();
					TextureHandle handle = tm.getTexture(id);
					if (handle == null) {
						handle = tm.getTexture(MissingTextureAtlasSprite.getLocation());
					}
					if (handle != null && handle.textureView() != null && handle.sampler() != null) {
						return new TextureViewAndSampler(handle.textureView(), handle.sampler());
					}
					return whitePixel;
				};
			} else {
				PryzmaShaders.logger.warn("[Vulkan] Unsupported custom texture type for '{}': {}", name, data.getClass().getSimpleName());
				return () -> whitePixel;
			}
		} catch (IOException | RuntimeException e) {
			PryzmaShaders.logger.error("[Vulkan] Failed to upload custom texture '{}': {}", name, e.getMessage());
			return () -> whitePixel;
		}
	}

	private Supplier<TextureViewAndSampler> uploadRaw2D(
		String name, int width, int height, InternalTextureFormat internalFormat, byte[] content, TextureFilteringData filtering
	) {
		GpuFormat gpuFormat = VulkanFormatMapper.toColorFormat(internalFormat);
		boolean isInt = internalFormat != null && internalFormat.getPixelFormat().isInteger();
		GpuSampler sampler = samplers.get(!isInt && filtering.shouldBlur(), filtering.shouldClamp());
		int w = Math.max(1, width);
		int h = Math.max(1, height);
		int expectedBytes = w * h * gpuFormat.blockSize();

		GpuDevice device = RenderSystem.getDevice();
		GpuTexture tex = device.createTexture(
			() -> "pryzma_vk_raw_" + name,
			GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
			gpuFormat,
			w, h, 1, 1
		);
		ByteBuffer upload = MemoryUtil.memCalloc(expectedBytes);
		try {
			int copyLen = Math.min(content.length, expectedBytes);
			upload.put(content, 0, copyLen);
			upload.position(0).limit(expectedBytes);
			CommandEncoder encoder = device.createCommandEncoder();
			encoder.writeToTexture(tex, upload, 0, 0, 0, 0, w, h);
		} finally {
			MemoryUtil.memFree(upload);
		}
		GpuTextureView view = device.createTextureView(tex);
		ownedResources.add(view);
		ownedResources.add(tex);
		TextureViewAndSampler pair = new TextureViewAndSampler(view, sampler);
		return () -> pair;
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		for (AutoCloseable res : ownedResources) {
			try {
				res.close();
			} catch (Exception e) {
				PryzmaShaders.logger.warn("[Vulkan] Failed closing texture resource", e);
			}
		}
		ownedResources.clear();
	}
}
