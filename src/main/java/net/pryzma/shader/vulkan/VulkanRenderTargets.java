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
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.pryzma.shader.gl.ShaderLimits;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.properties.PackRenderTargetDirectives;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2i;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Manages Vulkan {@code colortex0..15} (main + alt ping-pong pairs) and
 * {@code depthtex0..2} (with depth-only {@code VkImageView}s for safe shader sampling).
 */
public final class VulkanRenderTargets implements AutoCloseable {
	public static final int MAX_TARGETS = ShaderLimits.MAX_COLOR_BUFFERS; // 16

	private final VulkanSamplerPool samplers;
	private final PackDirectives packDirectives;
	private final Map<Integer, PackRenderTargetDirectives.RenderTargetSettings> settingsMap;
	private final Set<Integer> mipmappedTargets = new HashSet<>();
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

	@Nullable
	private GpuTexture dhDepthTex0Texture;
	@Nullable
	private GpuTextureView dhDepthTex0AttachmentView;
	@Nullable
	private VulkanDepthOnlyView dhDepthTex0View;
	@Nullable
	private GpuTexture dhDepthTex1Texture;
	@Nullable
	private VulkanDepthOnlyView dhDepthTex1View;
	private boolean dhDepthActive;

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
		public final int mipLevels;
		public final boolean linearBlitSupported;
		public final GpuTexture mainTexture;
		public final GpuTextureView mainView;
		public final GpuTextureView mainAttachmentView;
		public final GpuTexture altTexture;
		public final GpuTextureView altView;
		public final GpuTextureView altAttachmentView;
		public final GpuSampler baseSampler;
		public final GpuSampler mipmapSampler;
		private boolean mainMipmapValid;
		private boolean altMipmapValid;

		TargetEntry(
			int index,
			PackRenderTargetDirectives.RenderTargetSettings settings,
			int width,
			int height,
			boolean wantMipmaps,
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
			boolean canBlit = wantMipmaps && PrVk.supportsBlit(this.gpuFormat);
			int maxDim = Math.max(this.width, this.height);
			this.mipLevels = canBlit ? (32 - Integer.numberOfLeadingZeros(maxDim)) : 1;
			this.linearBlitSupported = !this.isInteger && PrVk.supportsLinearFilter(this.gpuFormat);

			int usage = GpuTexture.USAGE_RENDER_ATTACHMENT
				| GpuTexture.USAGE_TEXTURE_BINDING
				| GpuTexture.USAGE_COPY_SRC
				| GpuTexture.USAGE_COPY_DST;
			GpuDevice device = RenderSystem.getDevice();
			PrVk.requestStorageUsage(true);
			try {
				this.mainTexture = device.createTexture(() -> "pryzma_vk_colortex" + index + "_main", usage, this.gpuFormat, this.width, this.height, 1, this.mipLevels);
				this.altTexture = device.createTexture(() -> "pryzma_vk_colortex" + index + "_alt", usage, this.gpuFormat, this.width, this.height, 1, this.mipLevels);
			} finally {
				PrVk.requestStorageUsage(false);
			}
			this.mainView = device.createTextureView(this.mainTexture);
			this.altView = device.createTextureView(this.altTexture);
			this.baseSampler = this.isInteger ? samplers.nearestClamp : samplers.linearClamp;
			if (this.mipLevels > 1) {
				this.mainAttachmentView = device.createTextureView(this.mainTexture, 0, 1);
				this.altAttachmentView = device.createTextureView(this.altTexture, 0, 1);
				this.mipmapSampler = this.linearBlitSupported ? samplers.linearMipmapClamp : samplers.nearestMipmapClamp;
			} else {
				this.mainAttachmentView = this.mainView;
				this.altAttachmentView = this.altView;
				this.mipmapSampler = this.baseSampler;
			}
		}

		public GpuTexture texture(boolean alt) {
			return alt ? altTexture : mainTexture;
		}

		/** Single-mip (level 0) view safe for VkFramebuffer color attachments and storage image binding. */
		public GpuTextureView view(boolean alt) {
			return alt ? altAttachmentView : mainAttachmentView;
		}

		/**
		 * View + sampler for shader sampling. Only exposes the full mip chain and mipmap sampler
		 * when mipmaps for this side ({@code main}/{@code alt}) have actually been generated via
		 * {@link #ensureMipmaps}; otherwise clamps strictly to mip 0 (matching OpenGL's
		 * {@code GL_LINEAR} default before {@code setupMipmapping}).
		 */
		public TextureViewAndSampler sampled(boolean alt) {
			boolean mipValid = mipLevels > 1 && (alt ? altMipmapValid : mainMipmapValid);
			if (mipValid) {
				return new TextureViewAndSampler(alt ? altView : mainView, mipmapSampler);
			}
			return new TextureViewAndSampler(alt ? altAttachmentView : mainAttachmentView, baseSampler);
		}

		public void invalidateMipmap(boolean alt) {
			if (alt) {
				altMipmapValid = false;
			} else {
				mainMipmapValid = false;
			}
		}

		public void invalidateBothMipmaps() {
			mainMipmapValid = false;
			altMipmapValid = false;
		}

		@Override
		public void close() {
			if (mainAttachmentView != mainView) {
				mainAttachmentView.close();
			}
			mainView.close();
			mainTexture.close();
			if (altAttachmentView != altView) {
				altAttachmentView.close();
			}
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

	public VulkanRenderTargets(RenderTarget main, PackDirectives packDirectives, VulkanSamplerPool samplers, Set<Integer> mipmappedTargets) {
		this.samplers = samplers;
		this.packDirectives = packDirectives;
		this.settingsMap = packDirectives.getRenderTargetDirectives().getRenderTargetSettings();
		if (mipmappedTargets != null) {
			this.mipmappedTargets.addAll(mipmappedTargets);
		}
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
		closeDhDepthViews();
	}

	private void closeDhDepthViews() {
		if (dhDepthTex0View != null) {
			dhDepthTex0View.close();
			dhDepthTex0View = null;
		}
		if (dhDepthTex0AttachmentView != null) {
			dhDepthTex0AttachmentView.close();
			dhDepthTex0AttachmentView = null;
		}
		if (dhDepthTex0Texture != null) {
			dhDepthTex0Texture.close();
			dhDepthTex0Texture = null;
		}
		if (dhDepthTex1View != null) {
			dhDepthTex1View.close();
			dhDepthTex1View = null;
		}
		if (dhDepthTex1Texture != null) {
			dhDepthTex1Texture.close();
			dhDepthTex1Texture = null;
		}
	}

	public void setDhDepthActive(boolean active) {
		this.dhDepthActive = active;
	}

	public boolean isDhDepthActive() {
		return dhDepthActive && dhDepthTex0View != null && dhDepthTex1View != null;
	}

	public void ensureDhDepth() {
		if (dhDepthTex0Texture != null && dhDepthTex0Texture.getWidth(0) == this.width && dhDepthTex0Texture.getHeight(0) == this.height) {
			this.dhDepthActive = true;
			return;
		}
		closeDhDepthViews();
		GpuDevice device = RenderSystem.getDevice();
		int usage0 = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;
		int usage1 = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;

		this.dhDepthTex0Texture = device.createTexture(() -> "pryzma_vk_dh_depthtex0", usage0, GpuFormat.D32_FLOAT, this.width, this.height, 1, 1);
		this.dhDepthTex0AttachmentView = device.createTextureView(this.dhDepthTex0Texture);
		this.dhDepthTex0View = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.dhDepthTex0Texture);

		this.dhDepthTex1Texture = device.createTexture(() -> "pryzma_vk_dh_depthtex1", usage1, GpuFormat.D32_FLOAT, this.width, this.height, 1, 1);
		this.dhDepthTex1View = new VulkanDepthOnlyView(PrVk.device(), (VulkanGpuTexture) this.dhDepthTex1Texture);

		this.dhDepthActive = true;
		clearDhDepth();
	}

	public void clearDhDepth() {
		if (dhDepthTex0Texture == null) {
			return;
		}
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		encoder.clearDepthTexture(dhDepthTex0Texture, 0.0);
		if (dhDepthTex1Texture != null) {
			encoder.copyTextureToTexture(dhDepthTex0Texture, dhDepthTex1Texture, 0, 0, 0, 0, 0, width, height);
		}
	}

	public void copyDhPreTranslucentDepth() {
		if (dhDepthTex0Texture == null || dhDepthTex1Texture == null) {
			return;
		}
		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
			dhDepthTex0Texture, dhDepthTex1Texture, 0, 0, 0, 0, 0, width, height
		);
	}

	@Nullable
	public GpuTextureView getDhDepthAttachmentView() {
		return dhDepthTex0AttachmentView;
	}

	@Nullable
	public TextureViewAndSampler getDhDepthTex0Sampled() {
		return (dhDepthActive && dhDepthTex0View != null) ? new TextureViewAndSampler(dhDepthTex0View, samplers.nearestClamp) : null;
	}

	@Nullable
	public TextureViewAndSampler getDhDepthTex1Sampled() {
		return (dhDepthActive && dhDepthTex1View != null) ? new TextureViewAndSampler(dhDepthTex1View, samplers.nearestClamp) : null;
	}

	public RenderPassLayout getOrCreateDhLayout(int[] drawBuffers) {
		GpuFormat[] colorFormats = new GpuFormat[drawBuffers.length];
		for (int i = 0; i < drawBuffers.length; i++) {
			colorFormats[i] = getOrCreate(drawBuffers[i]).gpuFormat;
		}
		return getOrCreateLayoutByFormats(colorFormats, GpuFormat.D32_FLOAT);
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
		return new TargetEntry(index, settings, dims.x, dims.y, mipmappedTargets.contains(index), samplers);
	}

	public void invalidateMipmap(int index, boolean alt) {
		TargetEntry entry = get(index);
		if (entry != null) {
			entry.invalidateMipmap(alt);
		}
	}

	public void invalidateAllMipmaps() {
		for (int i = 0; i < MAX_TARGETS; i++) {
			if (targets[i] != null) {
				targets[i].invalidateBothMipmaps();
			}
		}
	}

	/**
	 * Generates the full Vulkan mipmap chain ({@code 0 -> 1 -> ... -> mipLevels-1}) for {@code colortexN}
	 * via {@code vkCmdBlitImage} in {@code VK_IMAGE_LAYOUT_GENERAL}, guarded by per-level memory barriers.
	 * Must be called outside an active {@code VkRenderPass}.
	 */
	public void ensureMipmaps(int index, boolean alt) {
		TargetEntry entry = get(index);
		if (entry == null || entry.mipLevels <= 1) {
			return;
		}
		if (alt ? entry.altMipmapValid : entry.mainMipmapValid) {
			return;
		}
		if (alt) {
			entry.altMipmapValid = true;
		} else {
			entry.mainMipmapValid = true;
		}

		VulkanCommandEncoder vkEncoder = PrVk.encoder();
		if (vkEncoder == null) {
			return;
		}
		long vkImage = ((VulkanGpuTexture) entry.texture(alt)).vkImage();
		int filter = entry.linearBlitSupported ? VK12.VK_FILTER_LINEAR : VK12.VK_FILTER_NEAREST;

		VkCommandBuffer cmd = vkEncoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
			VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
			int mipW = entry.width;
			int mipH = entry.height;
			for (int level = 1; level < entry.mipLevels; level++) {
				int nextW = Math.max(1, mipW >> 1);
				int nextH = Math.max(1, mipH >> 1);

				VkImageBlit region = blit.get(0);
				region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1).baseArrayLayer(0).layerCount(1);
				region.srcOffsets(0).set(0, 0, 0);
				region.srcOffsets(1).set(mipW, mipH, 1);
				region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).baseArrayLayer(0).layerCount(1);
				region.dstOffsets(0).set(0, 0, 0);
				region.dstOffsets(1).set(nextW, nextH, 1);

				VK12.vkCmdBlitImage(
					cmd,
					vkImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
					vkImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
					blit,
					filter
				);
				VulkanCommandEncoder.memoryBarrier(cmd, stack);
				mipW = nextW;
				mipH = nextH;
			}
		}
		VK12.vkEndCommandBuffer(cmd);
		vkEncoder.execute(cmd);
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

	public void requestFullClear() {
		this.fullClearRequired = true;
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
			entry.invalidateBothMipmaps();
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
