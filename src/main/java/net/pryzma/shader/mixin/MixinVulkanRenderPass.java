package net.pryzma.shader.mixin;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.pryzma.shader.vulkan.VulkanRenderPassExt;
import net.pryzma.shader.vulkan.VulkanRenderPipelineExt;
import net.pryzma.shader.vulkan.VulkanRenderTargets;
import net.pryzma.shader.vulkan.VulkanShaderProgram;
import net.pryzma.shader.vulkan.VulkanShadowRenderTargets;
import net.pryzma.shader.vulkan.VulkanWorldRenderingPipeline;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkSubpassBeginInfo;
import org.lwjgl.vulkan.VkSubpassEndInfoKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Enables dynamic {@code VkRenderPass} retargeting (switching between arbitrary
 * {@code colortex0..15} MRT sets and shadow attachments with {@code LOAD/STORE}) and
 * automatic Pryzma shader descriptor population inside RenderPearl's {@link VulkanRenderPass}.
 */
@Mixin(VulkanRenderPass.class)
public abstract class MixinVulkanRenderPass implements VulkanRenderPassExt {
	@Shadow
	@Final
	private VulkanDevice device;

	@Shadow
	@Final
	private VulkanCommandEncoder encoder;

	@Shadow
	@Final
	private VkCommandBuffer commandBuffer;

	@Shadow
	@Final
	private RenderPass.@Nullable RenderArea renderArea;

	@Shadow
	@Final
	private int outputWidth;

	@Shadow
	@Final
	private int outputHeight;

	@Shadow
	protected @Nullable VulkanRenderPipeline pipeline;

	@Shadow
	private boolean anyDescriptorDirty;

	@Shadow
	@Final
	protected ReferenceList<@Nullable Object> uniforms;

	@Shadow
	public abstract void setViewport(int x, int y, int width, int height);

	@Shadow
	public abstract void enableScissor(int x, int y, int width, int height);

	@Unique
	@Nullable
	private Map<String, Object> pryzma$frontendUniforms;

	@Unique
	@Nullable
	private ImmutableSet<Integer> pryzma$fsColorFlipped;

	@Unique
	@Nullable
	private ImmutableSet<Integer> pryzma$fsShadowFlipped;

	@Unique
	private boolean pryzma$retargeted;

	@Unique
	private boolean pryzma$activeShadow;

	@Unique
	@Nullable
	private ImmutableSet<Integer> pryzma$activeFlipped;

	@Unique
	@Nullable
	private int[] pryzma$activeDrawBuffers;

	@Unique
	private int pryzma$vpX;
	@Unique
	private int pryzma$vpY;
	@Unique
	private int pryzma$vpW;
	@Unique
	private int pryzma$vpH;
	@Unique
	private boolean pryzma$customScissor;
	@Unique
	private int pryzma$scX;
	@Unique
	private int pryzma$scY;
	@Unique
	private int pryzma$scW;
	@Unique
	private int pryzma$scH;
	@Unique
	private boolean pryzma$applyingInternalViewport;

	@Inject(method = "<init>", at = @At("TAIL"), remap = false)
	private void pryzma$initViewportState(CallbackInfo ci) {
		this.pryzma$vpX = 0;
		this.pryzma$vpY = 0;
		this.pryzma$vpW = this.outputWidth;
		this.pryzma$vpH = this.outputHeight;
		if (this.renderArea != null) {
			this.pryzma$scX = this.renderArea.x();
			this.pryzma$scY = this.renderArea.y();
			this.pryzma$scW = this.renderArea.width();
			this.pryzma$scH = this.renderArea.height();
		} else {
			this.pryzma$scX = 0;
			this.pryzma$scY = 0;
			this.pryzma$scW = this.outputWidth;
			this.pryzma$scH = this.outputHeight;
		}
	}

	@Inject(method = "setViewport", at = @At("HEAD"), remap = false)
	private void pryzma$trackViewport(int x, int y, int width, int height, CallbackInfo ci) {
		if (this.pryzma$applyingInternalViewport) {
			return;
		}
		this.pryzma$vpX = x;
		this.pryzma$vpY = y;
		this.pryzma$vpW = width;
		this.pryzma$vpH = height;
	}

	@Inject(method = "enableScissor", at = @At("HEAD"), remap = false)
	private void pryzma$trackScissor(int x, int y, int width, int height, CallbackInfo ci) {
		if (this.pryzma$applyingInternalViewport) {
			return;
		}
		this.pryzma$customScissor = true;
		this.pryzma$scX = x;
		this.pryzma$scY = y;
		this.pryzma$scW = width;
		this.pryzma$scH = height;
	}

	@Inject(method = "disableScissor", at = @At("HEAD"), remap = false)
	private void pryzma$trackDisableScissor(CallbackInfo ci) {
		if (this.pryzma$applyingInternalViewport) {
			return;
		}
		this.pryzma$customScissor = false;
	}

	@Override
	public void pryzma$setFrontendUniforms(Map<String, Object> frontendUniforms) {
		this.pryzma$frontendUniforms = frontendUniforms;
	}

	@Override
	public void pryzma$markDescriptorsDirty() {
		this.anyDescriptorDirty = true;
	}

	@Override
	public void pryzma$setFullscreenContext(@Nullable ImmutableSet<Integer> colorFlipped, @Nullable ImmutableSet<Integer> shadowFlipped) {
		this.pryzma$fsColorFlipped = colorFlipped;
		this.pryzma$fsShadowFlipped = shadowFlipped;
	}

	@Inject(method = "setPipeline", at = @At("HEAD"), remap = false)
	private void pryzma$retargetIfNeeded(BackendRenderPipeline incoming, CallbackInfo ci) {
		if (!(incoming instanceof VulkanRenderPipeline vkPipeline)) {
			return;
		}
		VulkanRenderPipelineExt ext = (VulkanRenderPipelineExt) (Object) vkPipeline;
		VulkanShaderProgram program = ext.pryzma$getShaderProgram();

		if (program != null) {
			if (program.isFullscreenPass() || program.isDhPass()) {
				// Fullscreen and DH passes already opened the exact target VkRenderPass
				return;
			}
			boolean isShadow = program.isShadowPass();
			ImmutableSet<Integer> targetFlipped = isShadow ? ImmutableSet.of() : program.getOwner().getActiveWorldFlipped();
			int[] drawBuffers = program.getDrawBuffers();

			if (!this.pryzma$retargeted
				|| this.pryzma$activeShadow != isShadow
				|| !targetFlipped.equals(this.pryzma$activeFlipped)
				|| !Arrays.equals(this.pryzma$activeDrawBuffers, drawBuffers)) {
				pryzma$switchToProgramTargets(program, isShadow, targetFlipped, drawBuffers);
			}
		} else if (this.pryzma$retargeted) {
			// Returning to a vanilla pipeline within the same RenderPass -> restore mainRenderTarget
			pryzma$restoreMainTargets();
		}
	}

	@Inject(method = "pushDescriptors", at = @At("HEAD"), cancellable = true, remap = false)
	private void pryzma$populateVulkanShaderDescriptors(CallbackInfo ci) {
		if (this.pipeline == null) {
			return;
		}
		VulkanRenderPipelineExt ext = (VulkanRenderPipelineExt) (Object) this.pipeline;
		VulkanShaderProgram program = ext.pryzma$getShaderProgram();
		if (program == null) {
			return;
		}

		VulkanWorldRenderingPipeline owner = program.getOwner();
		ImmutableSet<Integer> colorFlipped = this.pryzma$fsColorFlipped != null
			? this.pryzma$fsColorFlipped
			: owner.getActiveWorldFlipped();
		ImmutableSet<Integer> shadowFlipped = this.pryzma$fsShadowFlipped != null
			? this.pryzma$fsShadowFlipped
			: owner.getShadowFlipped();

		if (program.hasStorageBindings()) {
			program.pushDescriptorsWithStorage(
				this.device,
				this.encoder,
				this.commandBuffer,
				this.pipeline,
				this.pryzma$frontendUniforms,
				colorFlipped,
				shadowFlipped,
				ext.pryzma$isWriteAlt()
			);
			this.anyDescriptorDirty = false;
			ci.cancel();
			return;
		}

		program.prepareDescriptors(
			this.encoder,
			this.uniforms,
			this.pryzma$frontendUniforms,
			colorFlipped,
			shadowFlipped,
			ext.pryzma$isWriteAlt()
		);
		this.anyDescriptorDirty = true;
	}

	@Unique
	private void pryzma$switchToProgramTargets(VulkanShaderProgram program, boolean isShadow, ImmutableSet<Integer> targetFlipped, int[] drawBuffers) {
		VulkanWorldRenderingPipeline owner = program.getOwner();
		RenderPassLayout layout;
		List<RenderPassDescriptor.Attachment> attachments = new ArrayList<>(drawBuffers.length + 1);
		int targetW;
		int targetH;

		if (isShadow) {
			VulkanShadowRenderTargets srt = owner.getOrCreateShadowRenderTargets();
			layout = srt.getOrCreateLayout(drawBuffers, true);
			targetW = srt.getResolution();
			targetH = srt.getResolution();
			for (int buf : drawBuffers) {
				attachments.add(new RenderPassDescriptor.Attachment(srt.getOrCreateColor(buf).view(false), true, true, null));
			}
			attachments.add(new RenderPassDescriptor.Attachment(srt.getDepthAttachmentView0(), true, true, null));
		} else {
			VulkanRenderTargets rts = owner.getRenderTargets();
			layout = rts.getOrCreateLayout(drawBuffers, true);
			targetW = rts.getWidth();
			targetH = rts.getHeight();
			for (int buf : drawBuffers) {
				attachments.add(new RenderPassDescriptor.Attachment(rts.getOrCreate(buf).view(targetFlipped.contains(buf)), true, true, null));
			}
			attachments.add(new RenderPassDescriptor.Attachment(rts.getMainDepthAttachmentView(), true, true, null));
		}

		pryzma$restartRenderPass(layout, attachments, targetW, targetH);

		this.pryzma$applyingInternalViewport = true;
		try {
			if (isShadow) {
				this.setViewport(0, 0, targetW, targetH);
				this.enableScissor(0, 0, targetW, targetH);
			} else {
				int vpW = Math.min(targetW, Math.max(1, this.pryzma$vpW));
				int vpH = Math.min(targetH, Math.max(1, this.pryzma$vpH));
				this.setViewport(Math.min(this.pryzma$vpX, targetW - vpW), Math.min(this.pryzma$vpY, targetH - vpH), vpW, vpH);
				if (this.pryzma$customScissor) {
					int scW = Math.min(targetW, Math.max(1, this.pryzma$scW));
					int scH = Math.min(targetH, Math.max(1, this.pryzma$scH));
					this.enableScissor(Math.min(this.pryzma$scX, targetW - scW), Math.min(this.pryzma$scY, targetH - scH), scW, scH);
				} else {
					this.enableScissor(0, 0, targetW, targetH);
				}
			}
		} finally {
			this.pryzma$applyingInternalViewport = false;
		}

		this.pryzma$retargeted = true;
		this.pryzma$activeShadow = isShadow;
		this.pryzma$activeFlipped = targetFlipped;
		this.pryzma$activeDrawBuffers = drawBuffers.clone();
	}

	@Unique
	private void pryzma$restoreMainTargets() {
		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		GpuTextureView colorView = main.getColorTextureView();
		GpuTextureView depthView = main.getDepthTextureView();
		if (colorView == null || depthView == null) {
			return;
		}
		List<RenderPassDescriptor.Attachment> attachments = List.of(
			new RenderPassDescriptor.Attachment(colorView, true, true, null),
			new RenderPassDescriptor.Attachment(depthView, true, true, null)
		);
		pryzma$restartRenderPass(RenderPassLayouts.COLOR_DEPTH, attachments, main.width, main.height);
		this.pryzma$applyingInternalViewport = true;
		try {
			this.setViewport(0, 0, main.width, main.height);
			this.enableScissor(0, 0, main.width, main.height);
		} finally {
			this.pryzma$applyingInternalViewport = false;
		}
		this.pryzma$retargeted = false;
		this.pryzma$activeDrawBuffers = null;
	}

	@Unique
	private void pryzma$restartRenderPass(RenderPassLayout layout, List<RenderPassDescriptor.Attachment> attachments, int width, int height) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSubpassEndInfoKHR endInfo = VkSubpassEndInfoKHR.calloc(stack).sType$Default();
			VK12.vkCmdEndRenderPass2(this.commandBuffer, endInfo);
			VulkanCommandEncoder.memoryBarrier(this.commandBuffer, stack);

			LongBuffer imageViews = stack.callocLong(attachments.size());
			for (int i = 0; i < attachments.size(); i++) {
				imageViews.put(i, ((VulkanGpuTextureView) attachments.get(i).textureView()).vkImageView());
			}

			long vkRenderPass = this.device.renderpassCache().getRenderPass(layout, attachments);
			VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack).sType$Default();
			fbInfo.renderPass(vkRenderPass);
			fbInfo.pAttachments(imageViews);
			fbInfo.width(width);
			fbInfo.height(height);
			fbInfo.layers(1);

			LongBuffer fbOut = stack.callocLong(1);
			VulkanUtils.crashIfFailure(
				this.device,
				VK12.vkCreateFramebuffer(this.device.vkDevice(), fbInfo, null, fbOut),
				"Failed to create retargeted Pryzma VkFramebuffer"
			);
			long framebuffer = fbOut.get(0);
			this.encoder.queueForDestroy(() -> VK12.vkDestroyFramebuffer(this.device.vkDevice(), framebuffer, null));

			VkRect2D area = VkRect2D.calloc(stack);
			area.offset().set(0, 0);
			area.extent().set(width, height);

			VkRenderPassBeginInfo beginInfo = VkRenderPassBeginInfo.calloc(stack).sType$Default();
			beginInfo.renderPass(vkRenderPass);
			beginInfo.framebuffer(framebuffer);
			beginInfo.renderArea(area);

			VkSubpassBeginInfo subpassBegin = VkSubpassBeginInfo.calloc(stack).sType$Default();
			subpassBegin.contents(VK12.VK_SUBPASS_CONTENTS_INLINE);
			VK12.vkCmdBeginRenderPass2(this.commandBuffer, beginInfo, subpassBegin);
		}
	}
}
