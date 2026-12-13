package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.pryzma.shader.gl.texture.DepthBufferFormat;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.shaderpack.properties.PackShadowDirectives;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector4f;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages Vulkan shadow depth textures ({@code shadowtex0}, {@code shadowtex1} in Forward-Z {@code D32_FLOAT})
 * and shadow color targets ({@code shadowcolor0..7}, main + alt pairs).
 */
public final class VulkanShadowRenderTargets implements AutoCloseable {
	public static final int MAX_SHADOW_COLOR = PackShadowDirectives.MAX_SHADOW_COLOR_BUFFERS_IRIS;

	private final int resolution;
	private final PackShadowDirectives directives;
	private final VulkanSamplerPool samplers;

	private final GpuTexture depthTexture0;
	private final GpuTextureView depthAttachmentView0;
	private final VulkanDepthOnlyView depthSampleView0;

	private final GpuTexture depthTexture1;
	private final VulkanDepthOnlyView depthSampleView1;

	private final ColorTarget[] colorTargets = new ColorTarget[MAX_SHADOW_COLOR];
	private final Map<LayoutKey, RenderPassLayout> layoutCache = new HashMap<>();

	private boolean translucentDepthUsed;
	private boolean fullClearRequired = true;
	private boolean closed;

	public static final class ColorTarget implements AutoCloseable {
		public final int index;
		public final InternalTextureFormat internalFormat;
		public final GpuFormat gpuFormat;
		public final boolean isInteger;
		public final boolean clear;
		public final Vector4f clearColor;
		public final boolean nearest;
		public final GpuTexture mainTexture;
		public final GpuTextureView mainView;
		public final GpuTexture altTexture;
		public final GpuTextureView altView;
		public final GpuSampler sampler;

		ColorTarget(int index, int resolution, @Nullable PackShadowDirectives.SamplingSettings settings, VulkanSamplerPool samplers) {
			this.index = index;
			this.internalFormat = settings != null ? settings.getFormat() : InternalTextureFormat.RGBA;
			this.gpuFormat = VulkanFormatMapper.toColorFormat(this.internalFormat);
			this.isInteger = this.internalFormat.getPixelFormat().isInteger();
			this.clear = settings == null || settings.getClear();
			this.clearColor = settings != null ? settings.getClearColor() : new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
			this.nearest = settings != null && settings.getNearest();

			int usage = GpuTexture.USAGE_RENDER_ATTACHMENT
				| GpuTexture.USAGE_TEXTURE_BINDING
				| GpuTexture.USAGE_COPY_SRC
				| GpuTexture.USAGE_COPY_DST;
			GpuDevice device = RenderSystem.getDevice();
			PrVk.requestStorageUsage(true);
			try {
				this.mainTexture = device.createTexture(() -> "pryzma_vk_shadowcolor" + index + "_main", usage, this.gpuFormat, resolution, resolution, 1, 1);
				this.altTexture = device.createTexture(() -> "pryzma_vk_shadowcolor" + index + "_alt", usage, this.gpuFormat, resolution, resolution, 1, 1);
			} finally {
				PrVk.requestStorageUsage(false);
			}
			this.mainView = device.createTextureView(this.mainTexture);
			this.altView = device.createTextureView(this.altTexture);
			this.sampler = (this.isInteger || this.nearest) ? samplers.nearestClamp : samplers.linearClamp;
		}

		public GpuTexture texture(boolean alt) {
			return alt ? altTexture : mainTexture;
		}

		public GpuTextureView view(boolean alt) {
			return alt ? altView : mainView;
		}

		public TextureViewAndSampler sampled(boolean alt) {
			return new TextureViewAndSampler(view(alt), sampler);
		}

		@Override
		public void close() {
			mainView.close();
			mainTexture.close();
			altView.close();
			altTexture.close();
		}
	}

	private record LayoutKey(GpuFormat[] colorFormats, @Nullable GpuFormat depthFormat) {
		@Override
		public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof LayoutKey other)) return false;
			return depthFormat == other.depthFormat && Arrays.equals(colorFormats, other.colorFormats);
		}

		@Override
		public int hashCode() {
			return 31 * Arrays.hashCode(colorFormats) + (depthFormat != null ? depthFormat.hashCode() : 0);
		}
	}

	public VulkanShadowRenderTargets(int resolution, PackShadowDirectives directives, VulkanSamplerPool samplers) {
		this.resolution = Math.max(1, resolution);
		this.directives = directives;
		this.samplers = samplers;

		GpuDevice device = RenderSystem.getDevice();
		GpuFormat depthFormat = VulkanFormatMapper.toShadowDepthFormat(DepthBufferFormat.DEPTH32F);
		int depthUsage = GpuTexture.USAGE_RENDER_ATTACHMENT
			| GpuTexture.USAGE_TEXTURE_BINDING
			| GpuTexture.USAGE_COPY_SRC
			| GpuTexture.USAGE_COPY_DST;

		this.depthTexture0 = device.createTexture(() -> "pryzma_vk_shadowtex0", depthUsage, depthFormat, this.resolution, this.resolution, 1, 1);
		this.depthAttachmentView0 = device.createTextureView(this.depthTexture0);
		this.depthSampleView0 = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.depthTexture0);

		this.depthTexture1 = device.createTexture(() -> "pryzma_vk_shadowtex1", depthUsage, depthFormat, this.resolution, this.resolution, 1, 1);
		this.depthSampleView1 = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.depthTexture1);

		// Eagerly create shadowcolor0 and shadowcolor1 (standard OptiFine/Iris shadow targets)
		getOrCreateColor(0);
		getOrCreateColor(1);
	}

	public int getResolution() {
		return resolution;
	}

	public GpuTexture getDepthTexture0() {
		return depthTexture0;
	}

	public GpuTextureView getDepthAttachmentView0() {
		return depthAttachmentView0;
	}

	public ColorTarget getOrCreateColor(int index) {
		if (index < 0 || index >= MAX_SHADOW_COLOR) {
			throw new IllegalArgumentException("Invalid shadowcolor index: " + index);
		}
		if (colorTargets[index] == null) {
			Int2ObjectMap<PackShadowDirectives.SamplingSettings> map = directives.getColorSamplingSettings();
			colorTargets[index] = new ColorTarget(index, resolution, map.get(index), samplers);
			fullClearRequired = true;
		}
		return colorTargets[index];
	}

	public TextureViewAndSampler getDepthSampled(int index, boolean hardwareCompare) {
		if (index == 1) {
			translucentDepthUsed = true;
		}
		List<PackShadowDirectives.DepthSamplingSettings> depthSettings = directives.getDepthSamplingSettings();
		PackShadowDirectives.DepthSamplingSettings settings = index < depthSettings.size() ? depthSettings.get(index) : null;
		boolean linear = settings == null || !settings.getNearest();
		if (linear && !PrVk.supportsDepthLinearFilter(depthTexture0.getFormat())) {
			linear = false;
		}
		GpuSampler sampler = samplers.getShadowDepth(hardwareCompare, linear);
		VulkanDepthOnlyView view = index == 1 ? depthSampleView1 : depthSampleView0;
		return new TextureViewAndSampler(view, sampler);
	}

	public void clearTargets() {
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		// Forward-Z shadow pass clears depth to 1.0
		encoder.clearDepthTexture(depthTexture0, 1.0);
		encoder.clearDepthTexture(depthTexture1, 1.0);

		boolean full = this.fullClearRequired;
		this.fullClearRequired = false;
		for (int i = 0; i < MAX_SHADOW_COLOR; i++) {
			ColorTarget target = colorTargets[i];
			if (target == null) {
				continue;
			}
			if (!full && !target.clear) {
				continue;
			}
			encoder.clearColorTexture(target.mainTexture, target.clearColor);
			encoder.clearColorTexture(target.altTexture, target.clearColor);
		}
	}

	public void copyPreTranslucentDepth() {
		if (!translucentDepthUsed) {
			// Always copy if shadowtex1 might be read by deferred/composite shaders
		}
		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
			depthTexture0, depthTexture1, 0, 0, 0, 0, 0, resolution, resolution
		);
	}

	public RenderPassLayout getOrCreateLayout(int[] drawBuffers, boolean withDepth) {
		GpuFormat[] colorFormats = new GpuFormat[drawBuffers.length];
		for (int i = 0; i < drawBuffers.length; i++) {
			colorFormats[i] = getOrCreateColor(drawBuffers[i]).gpuFormat;
		}
		GpuFormat depthFmt = withDepth ? depthTexture0.getFormat() : null;
		LayoutKey key = new LayoutKey(colorFormats, depthFmt);
		return layoutCache.computeIfAbsent(key, k -> {
			RenderPassLayout.Builder builder = RenderPassLayout.builder("pryzma_vk_shadow_" + colorFormats.length + (depthFmt != null ? "_d" : ""));
			RenderPassLayout.Builder.Subpass subpass = builder.withSubpass("shadow");
			for (GpuFormat fmt : k.colorFormats) {
				RenderPassLayout.Builder.Attachment att = builder.withAttachment(fmt);
				subpass.withColorAttachment(att);
			}
			if (k.depthFormat != null) {
				RenderPassLayout.Builder.Attachment depthAtt = builder.withAttachment(k.depthFormat);
				subpass.withDepthAttachment(depthAtt);
			}
			return builder.build();
		});
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		depthSampleView0.close();
		depthAttachmentView0.close();
		depthTexture0.close();
		depthSampleView1.close();
		depthTexture1.close();
		for (int i = 0; i < MAX_SHADOW_COLOR; i++) {
			if (colorTargets[i] != null) {
				colorTargets[i].close();
				colorTargets[i] = null;
			}
		}
		layoutCache.clear();
	}
}
