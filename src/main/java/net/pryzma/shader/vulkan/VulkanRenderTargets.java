package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.pipeline.RenderTarget;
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
import net.pryzma.shader.gl.ShaderLimits;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.properties.PackRenderTargetDirectives;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2i;
import org.joml.Vector4f;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Manages Vulkan {@code colortex0..15} (main + alt ping-pong pairs) and
 * {@code depthtex0..2} (with depth-only {@code VkImageView}s for safe shader sampling).
 */
public final class VulkanRenderTargets implements AutoCloseable {
	public static final int MAX_TARGETS = ShaderLimits.MAX_COLOR_BUFFERS; // 16

	private final VulkanSamplerPool samplers;
	private final PackDirectives packDirectives;
	private final Map<Integer, PackRenderTargetDirectives.RenderTargetSettings> settingsMap;
	private final TargetEntry[] targets = new TargetEntry[MAX_TARGETS];

	private int width;
	private int height;
	private GpuTexture mainDepthTexture;
	private GpuTextureView mainDepthAttachmentView;
	private VulkanDepthOnlyView depthtex0View;
	private GpuTexture depthtex1Texture;
	private VulkanDepthOnlyView depthtex1View;
	private GpuTexture depthtex2Texture;
	private VulkanDepthOnlyView depthtex2View;

	private boolean usesTranslucentDepth;
	private boolean usesHandDepth;
	private boolean fullClearRequired = true;
	private boolean closed;

	private final Map<LayoutKey, RenderPassLayout> layoutCache = new HashMap<>();

	public static final class TargetEntry implements AutoCloseable {
		public final int index;
		public final InternalTextureFormat internalFormat;
		public final GpuFormat gpuFormat;
		public final boolean isInteger;
		public final boolean shouldClear;
		@Nullable
		public final Vector4f explicitClearColor;
		public final int width;
		public final int height;
		public final GpuTexture mainTexture;
		public final GpuTextureView mainView;
		public final GpuTexture altTexture;
		public final GpuTextureView altView;
		public final GpuSampler sampler;

		TargetEntry(
			int index,
			PackRenderTargetDirectives.RenderTargetSettings settings,
			int width,
			int height,
			VulkanSamplerPool samplers
		) {
			this.index = index;
			this.internalFormat = settings.getInternalFormat();
			this.gpuFormat = VulkanFormatMapper.toColorFormat(this.internalFormat);
			this.isInteger = this.internalFormat.getPixelFormat().isInteger();
			this.shouldClear = settings.shouldClear();
			this.explicitClearColor = settings.getClearColor().orElse(null);
			this.width = Math.max(1, width);
			this.height = Math.max(1, height);

			int usage = GpuTexture.USAGE_RENDER_ATTACHMENT
				| GpuTexture.USAGE_TEXTURE_BINDING
				| GpuTexture.USAGE_COPY_SRC
				| GpuTexture.USAGE_COPY_DST;
			GpuDevice device = RenderSystem.getDevice();
			this.mainTexture = device.createTexture(() -> "pryzma_vk_colortex" + index + "_main", usage, this.gpuFormat, this.width, this.height, 1, 1);
			this.mainView = device.createTextureView(this.mainTexture);
			this.altTexture = device.createTexture(() -> "pryzma_vk_colortex" + index + "_alt", usage, this.gpuFormat, this.width, this.height, 1, 1);
			this.altView = device.createTextureView(this.altTexture);
			this.sampler = this.isInteger ? samplers.nearestClamp : samplers.linearClamp;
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

	public VulkanRenderTargets(RenderTarget main, PackDirectives packDirectives, VulkanSamplerPool samplers) {
		this.samplers = samplers;
		this.packDirectives = packDirectives;
		this.settingsMap = packDirectives.getRenderTargetDirectives().getRenderTargetSettings();
		this.width = Math.max(1, main.width);
		this.height = Math.max(1, main.height);
		attachMainDepth(main);

		// Eagerly allocate colortex0..3 (core gbuffer targets)
		for (int i = 0; i < 4; i++) {
			getOrCreate(i);
		}
	}

	private void attachMainDepth(RenderTarget main) {
		closeDepthViews();
		this.mainDepthTexture = main.getDepthTexture();
		this.mainDepthAttachmentView = main.getDepthTextureView();
		this.depthtex0View = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.mainDepthTexture);

		GpuFormat depthFmt = this.mainDepthTexture.getFormat();
		int depthUsage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC;
		GpuDevice device = RenderSystem.getDevice();

		this.depthtex1Texture = device.createTexture(() -> "pryzma_vk_depthtex1", depthUsage, depthFmt, this.width, this.height, 1, 1);
		this.depthtex1View = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.depthtex1Texture);

		this.depthtex2Texture = device.createTexture(() -> "pryzma_vk_depthtex2", depthUsage, depthFmt, this.width, this.height, 1, 1);
		this.depthtex2View = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.depthtex2Texture);
	}

	private void closeDepthViews() {
		if (depthtex0View != null) {
			depthtex0View.close();
			depthtex0View = null;
		}
		if (depthtex1View != null) {
			depthtex1View.close();
			depthtex1View = null;
		}
		if (depthtex1Texture != null) {
			depthtex1Texture.close();
			depthtex1Texture = null;
		}
		if (depthtex2View != null) {
			depthtex2View.close();
			depthtex2View = null;
		}
		if (depthtex2Texture != null) {
			depthtex2Texture.close();
			depthtex2Texture = null;
		}
	}

	public boolean resizeIfNeeded(RenderTarget main) {
		int newW = Math.max(1, main.width);
		int newH = Math.max(1, main.height);
		boolean depthChanged = main.getDepthTexture() != this.mainDepthTexture;
		boolean sizeChanged = newW != this.width || newH != this.height;

		if (!depthChanged && !sizeChanged) {
			return false;
		}

		this.width = newW;
		this.height = newH;
		attachMainDepth(main);

		if (sizeChanged) {
			for (int i = 0; i < MAX_TARGETS; i++) {
				if (targets[i] != null) {
					targets[i].close();
					targets[i] = createEntry(i);
				}
			}
			fullClearRequired = true;
		}
		return sizeChanged;
	}

	private TargetEntry createEntry(int index) {
		PackRenderTargetDirectives.RenderTargetSettings settings = settingsMap.get(index);
		if (settings == null) {
			settings = new PackRenderTargetDirectives.RenderTargetSettings();
		}
		Vector2i dims = packDirectives.getTextureScaleOverride(index, this.width, this.height);
		return new TargetEntry(index, settings, dims.x, dims.y, samplers);
	}

	public TargetEntry getOrCreate(int index) {
		if (index < 0 || index >= MAX_TARGETS) {
			throw new IllegalArgumentException("Invalid colortex index: " + index);
		}
		if (targets[index] == null) {
			targets[index] = createEntry(index);
			fullClearRequired = true;
		}
		return targets[index];
	}

	@Nullable
	public TargetEntry get(int index) {
		if (index < 0 || index >= MAX_TARGETS) {
			return null;
		}
		return targets[index];
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public GpuTexture getMainDepthTexture() {
		return mainDepthTexture;
	}

	public GpuTextureView getMainDepthAttachmentView() {
		return mainDepthAttachmentView;
	}

	public TextureViewAndSampler getDepthTex0Sampled() {
		return new TextureViewAndSampler(depthtex0View, samplers.nearestClamp);
	}

	public TextureViewAndSampler getDepthTex1Sampled() {
		usesTranslucentDepth = true;
		return new TextureViewAndSampler(depthtex1View, samplers.nearestClamp);
	}

	public TextureViewAndSampler getDepthTex2Sampled() {
		usesHandDepth = true;
		return new TextureViewAndSampler(depthtex2View, samplers.nearestClamp);
	}

	public void copyPreTranslucentDepth() {
		if (!usesTranslucentDepth || mainDepthTexture == null || depthtex1Texture == null) {
			return;
		}
		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
			mainDepthTexture, depthtex1Texture, 0, 0, 0, 0, 0, width, height
		);
	}

	public void copyPreHandDepth() {
		if (!usesHandDepth || mainDepthTexture == null || depthtex2Texture == null) {
			return;
		}
		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
			mainDepthTexture, depthtex2Texture, 0, 0, 0, 0, 0, width, height
		);
	}

	public void clearColorTargets(Vector4f fogColor) {
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		boolean full = this.fullClearRequired;
		this.fullClearRequired = false;
		Vector4f zero = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);

		for (int i = 0; i < MAX_TARGETS; i++) {
			TargetEntry entry = targets[i];
			if (entry == null) {
				continue;
			}
			if (!full && !entry.shouldClear) {
				continue;
			}
			Vector4f color;
			if (entry.explicitClearColor != null) {
				color = entry.explicitClearColor;
			} else if (i == 0) {
				color = fogColor;
			} else {
				color = zero;
			}
			encoder.clearColorTexture(entry.mainTexture, color);
			encoder.clearColorTexture(entry.altTexture, color);
		}
	}

	public RenderPassLayout getOrCreateLayout(int[] drawBuffers, boolean withDepth) {
		GpuFormat[] colorFormats = new GpuFormat[drawBuffers.length];
		for (int i = 0; i < drawBuffers.length; i++) {
			colorFormats[i] = getOrCreate(drawBuffers[i]).gpuFormat;
		}
		GpuFormat depthFmt = withDepth ? mainDepthTexture.getFormat() : null;
		return getOrCreateLayoutByFormats(colorFormats, depthFmt);
	}

	public RenderPassLayout getOrCreateLayoutByFormats(GpuFormat[] colorFormats, @Nullable GpuFormat depthFormat) {
		LayoutKey key = new LayoutKey(colorFormats.clone(), depthFormat);
		return layoutCache.computeIfAbsent(key, k -> {
			RenderPassLayout.Builder builder = RenderPassLayout.builder("pryzma_vk_pass_" + colorFormats.length + (depthFormat != null ? "_d" : ""));
			RenderPassLayout.Builder.Subpass subpass = builder.withSubpass("main");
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
		closeDepthViews();
		for (int i = 0; i < MAX_TARGETS; i++) {
			if (targets[i] != null) {
				targets[i].close();
				targets[i] = null;
			}
		}
		layoutCache.clear();
	}
}
