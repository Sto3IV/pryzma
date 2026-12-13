package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableSet;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.pryzma.shader.gl.state.FogMode;
import net.pryzma.shader.gl.uniform.DynamicLocationalUniformHolder;
import net.pryzma.shader.pipeline.transform.ShaderPrinter;
import net.pryzma.shader.pipeline.transform.TransformPatcher;
import net.pryzma.shader.shaderpack.programs.ComputeSource;
import net.pryzma.shader.shaderpack.properties.IndirectPointer;
import net.pryzma.shader.shaderpack.properties.PackRenderTargetDirectives;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import net.pryzma.shader.uniforms.CommonUniforms;
import net.pryzma.shader.uniforms.FrameUpdateNotifier;
import net.pryzma.shader.uniforms.custom.CustomUniforms;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;
import org.joml.Vector3i;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Compiles and dispatches an Iris {@code *.csh} compute shader natively on Vulkan 1.2
 * with full support for {@code PryzmaPackUniforms} UBO, sampled images (1D/2D/3D),
 * storage images ({@code image.*}, {@code colorimg0..15}, {@code shadowcolorimg0..7}),
 * and SSBOs ({@code bufferObject.*}, including indirect compute dispatch).
 */
public final class VulkanComputeProgram implements AutoCloseable {
	private final String name;
	private final VulkanWorldRenderingPipeline owner;
	private final TextureStage textureStage;
	private final Set<String> deactivatedStageOverrides;
	private final VulkanUniformBuffer uniformBuffer;
	private final List<VulkanSpvCompiler.ReflectedBinding> bindings;
	private final Map<String, Integer> ssboLogicalBindings;
	private final int localSizeX;
	private final int localSizeY;
	private final int localSizeZ;
	@Nullable
	private final Vector3i absoluteWorkGroups;
	@Nullable
	private final Vector2f relativeWorkGroups;
	@Nullable
	private final IndirectPointer indirectPointer;
	private final int[] writtenColorImages;

	private final VulkanDevice device;
	private final long shaderModule;
	private final long descriptorSetLayout;
	private final long pipelineLayout;
	private final long vkPipeline;
	private final boolean hasShadowRefs;
	private boolean closed;

	/**
	 * Lightweight rotating VkDescriptorPool shared by compute dispatches and graphics pipelines
	 * that bind STORAGE_IMAGE / STORAGE_BUFFER descriptors. Retired pools are recycled via
	 * {@link VulkanCommandEncoder#queueForDestroy} only after in-flight GPU submits finish.
	 */
	public static final class StorageDescriptorPool implements AutoCloseable {
		private static final int MAX_SETS = 512;
		private final VulkanDevice device;
		private final List<Long> freePools = new ArrayList<>();
		private long currentPool;
		private boolean closed;

		public StorageDescriptorPool(VulkanDevice device) {
			this.device = device;
		}

		public long allocateSet(long setLayout) {
			if (currentPool == 0L) {
				currentPool = acquirePool();
			}
			long set = tryAlloc(currentPool, setLayout);
			if (set != 0L) {
				return set;
			}
			long fullPool = currentPool;
			currentPool = 0L;
			device.createCommandEncoder().queueForDestroy(() -> {
				if (closed) {
					VK12.vkDestroyDescriptorPool(device.vkDevice(), fullPool, null);
				} else {
					VK12.vkResetDescriptorPool(device.vkDevice(), fullPool, 0);
					freePools.add(fullPool);
				}
			});
			currentPool = acquirePool();
			set = tryAlloc(currentPool, setLayout);
			if (set == 0L) {
				throw new IllegalStateException("Failed to allocate Vulkan storage/compute VkDescriptorSet");
			}
			return set;
		}

		private long acquirePool() {
			if (!freePools.isEmpty()) {
				return freePools.remove(freePools.size() - 1);
			}
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(5, stack);
				sizes.get(0).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(MAX_SETS * 4);
				sizes.get(1).type(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(MAX_SETS * 16);
				sizes.get(2).type(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(MAX_SETS * 8);
				sizes.get(3).type(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(MAX_SETS * 8);
				sizes.get(4).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(MAX_SETS * 2);

				VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default();
				info.maxSets(MAX_SETS);
				info.pPoolSizes(sizes);
				LongBuffer out = stack.callocLong(1);
				VulkanUtils.crashIfFailure(
					device,
					VK12.vkCreateDescriptorPool(device.vkDevice(), info, null, out),
					"Failed to create Pryzma storage VkDescriptorPool"
				);
				return out.get(0);
			}
		}

		private long tryAlloc(long pool, long setLayout) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkDescriptorSetAllocateInfo alloc = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default();
				alloc.descriptorPool(pool);
				alloc.pSetLayouts(stack.longs(setLayout));
				LongBuffer out = stack.callocLong(1);
				int res = VK12.vkAllocateDescriptorSets(device.vkDevice(), alloc, out);
				if (res == VK12.VK_SUCCESS) {
					return out.get(0);
				}
				return 0L;
			}
		}

		@Override
		public void close() {
			if (closed) {
				return;
			}
			closed = true;
			VulkanCommandEncoder encoder = device.createCommandEncoder();
			if (currentPool != 0L) {
				long p = currentPool;
				currentPool = 0L;
				encoder.queueForDestroy(() -> VK12.vkDestroyDescriptorPool(device.vkDevice(), p, null));
			}
			for (long p : freePools) {
				encoder.queueForDestroy(() -> VK12.vkDestroyDescriptorPool(device.vkDevice(), p, null));
			}
			freePools.clear();
		}
	}

	public VulkanComputeProgram(
		ComputeSource source,
		VulkanWorldRenderingPipeline owner,
		TextureStage stage,
		ImmutableSet<Integer> flippedAtLeastOnceSnapshot,
		FrameUpdateNotifier updateNotifier,
		CustomUniforms customUniforms
	) {
		this.name = source.getName();
		this.owner = owner;
		this.textureStage = stage;
		this.device = PrVk.device();
		this.absoluteWorkGroups = source.getWorkGroups();
		this.relativeWorkGroups = source.getWorkGroupRelative();
		this.indirectPointer = source.getIndirectPointer();

		if (flippedAtLeastOnceSnapshot != null && !flippedAtLeastOnceSnapshot.isEmpty()) {
			ImmutableSet.Builder<String> deactivated = ImmutableSet.builder();
			for (int buf : flippedAtLeastOnceSnapshot) {
				deactivated.add("colortex" + buf);
				if (buf >= 0 && buf < PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.size()) {
					deactivated.add(PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.get(buf));
				}
			}
			this.deactivatedStageOverrides = deactivated.build();
		} else {
			this.deactivatedStageOverrides = Set.of();
		}

		String patched = TransformPatcher.patchCompute(
			source.getName(),
			source.getSource().orElseThrow(),
			stage,
			owner.getTextureMap(),
			owner.getTextureOverrides(stage)
		);
		ShaderPrinter.printProgram(source.getName()).addSource(net.pryzma.shader.pipeline.transform.PatchShaderType.COMPUTE, patched).print();

		VulkanGlslTransformer.ComputeTransformResult tr = VulkanGlslTransformer.transformCompute(
			source.getName(), patched, owner.getImageFormatQualifiers()
		);
		this.ssboLogicalBindings = tr.ssboLogicalBindings();

		VulkanSpvCompiler.CompiledComputeStage compiled;
		try {
			compiled = VulkanSpvCompiler.compileCompute(source.getName() + ".csh", tr.computeGlsl450(), tr.boolUniformNames());
		} catch (com.mojang.renderpearl.util.ShaderCompileException e) {
			throw new net.pryzma.shader.gl.shader.ShaderCompileException(source.getName() + ".csh", e.getMessage());
		}

		try (compiled) {
			this.localSizeX = compiled.localSizeX();
			this.localSizeY = compiled.localSizeY();
			this.localSizeZ = compiled.localSizeZ();
			this.uniformBuffer = new VulkanUniformBuffer(compiled.packUniformLayout());
			tr.uniformDefaultValues().forEach(this.uniformBuffer::applyDefaultValue);

			Consumer<DynamicLocationalUniformHolder> registrar = uniforms ->
				CommonUniforms.addCommonUniforms(uniforms, owner.getPack().getIdMap(), owner.getPackDirectives(), updateNotifier, FogMode.OFF);
			registrar.accept(this.uniformBuffer);
			if (customUniforms != null) {
				this.uniformBuffer.bindCustomUniforms(customUniforms, customUniforms.getFullUniformOrder());
			}

			List<VulkanSpvCompiler.ReflectedBinding> sorted = new ArrayList<>(compiled.bindings());
			sorted.sort(Comparator.comparingInt(VulkanSpvCompiler.ReflectedBinding::binding));
			this.bindings = List.copyOf(sorted);

			boolean shadowRef = false;
			List<Integer> colorImgs = new ArrayList<>();
			for (VulkanSpvCompiler.ReflectedBinding b : this.bindings) {
				String bn = b.name();
				if (bn.startsWith("shadow") || bn.equals("watershadow")) {
					shadowRef = true;
				}
				if (b.kind() == VulkanSpvCompiler.BindingKind.STORAGE_IMAGE && bn.startsWith("colorimg")) {
					int idx = parseTrailingIndex(bn, "colorimg");
					if (idx >= 0 && idx < VulkanRenderTargets.MAX_TARGETS) {
						owner.getRenderTargets().getOrCreate(idx);
						colorImgs.add(idx);
					}
				}
			}
			this.hasShadowRefs = shadowRef;
			this.writtenColorImages = colorImgs.stream().mapToInt(Integer::intValue).toArray();

			try (MemoryStack stack = MemoryStack.stackPush()) {
				// 1. Shader module
				VkShaderModuleCreateInfo modInfo = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(compiled.spvBytes());
				LongBuffer out = stack.callocLong(1);
				VulkanUtils.crashIfFailure(
					device,
					VK12.vkCreateShaderModule(device.vkDevice(), modInfo, null, out),
					"Failed to create compute VkShaderModule for " + name
				);
				this.shaderModule = out.get(0);

				// 2. Descriptor set layout
				VkDescriptorSetLayoutBinding.Buffer vkBindings = VkDescriptorSetLayoutBinding.calloc(this.bindings.size(), stack);
				for (int i = 0; i < this.bindings.size(); i++) {
					VulkanSpvCompiler.ReflectedBinding b = this.bindings.get(i);
					vkBindings.get(i)
						.binding(b.binding())
						.descriptorType(b.kind().vkDescriptorType)
						.descriptorCount(1)
						.stageFlags(VK12.VK_SHADER_STAGE_COMPUTE_BIT);
				}
				VkDescriptorSetLayoutCreateInfo dslInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default();
				dslInfo.pBindings(vkBindings);
				VulkanUtils.crashIfFailure(
					device,
					VK12.vkCreateDescriptorSetLayout(device.vkDevice(), dslInfo, null, out),
					"Failed to create compute VkDescriptorSetLayout for " + name
				);
				this.descriptorSetLayout = out.get(0);

				// 3. Pipeline layout
				VkPipelineLayoutCreateInfo plInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default();
				plInfo.pSetLayouts(stack.longs(this.descriptorSetLayout));
				VulkanUtils.crashIfFailure(
					device,
					VK12.vkCreatePipelineLayout(device.vkDevice(), plInfo, null, out),
					"Failed to create compute VkPipelineLayout for " + name
				);
				this.pipelineLayout = out.get(0);

				// 4. Compute pipeline
				ByteBuffer entryName = stack.UTF8("main");
				VkPipelineShaderStageCreateInfo stageInfo = VkPipelineShaderStageCreateInfo.calloc(stack)
					.sType$Default()
					.stage(VK12.VK_SHADER_STAGE_COMPUTE_BIT)
					.module(this.shaderModule)
					.pName(entryName);
				VkComputePipelineCreateInfo.Buffer cpInfo = VkComputePipelineCreateInfo.calloc(1, stack);
				cpInfo.get(0)
					.sType$Default()
					.stage(stageInfo)
					.layout(this.pipelineLayout);
				VulkanUtils.crashIfFailure(
					device,
					VK12.vkCreateComputePipelines(device.vkDevice(), 0L, cpInfo, null, out),
					"Failed to create VkComputePipeline for " + name
				);
				this.vkPipeline = out.get(0);
			}
		}
	}

	public boolean hasShadowSamplers() {
		return hasShadowRefs;
	}

	public void dispatch(float width, float height, ImmutableSet<Integer> colorFlipped, ImmutableSet<Integer> shadowFlipped) {
		if (closed) {
			return;
		}
		VulkanCommandEncoder encoder = PrVk.encoder();
		if (encoder == null) {
			return;
		}

		uniformBuffer.update(owner.getFrameCounter(), owner.getTickCounter());
		GpuBufferSlice packUboSlice = uniformBuffer.upload(encoder.transientMemory());

		long descSet = owner.getStorageDescriptorPool().allocateSet(this.descriptorSetLayout);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (!bindings.isEmpty()) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(bindings.size(), stack);
				for (int i = 0; i < bindings.size(); i++) {
					VulkanSpvCompiler.ReflectedBinding b = bindings.get(i);
					VkWriteDescriptorSet w = writes.get(i).sType$Default();
					w.dstSet(descSet);
					w.dstBinding(b.binding());
					w.dstArrayElement(0);
					w.descriptorCount(1);
					w.descriptorType(b.kind().vkDescriptorType);

					switch (b.kind()) {
						case UNIFORM_BUFFER -> {
							GpuBufferSlice slice = "PryzmaPackUniforms".equals(b.name()) ? packUboSlice : owner.getDummyUboSlice();
							VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
							bi.buffer(((VulkanGpuBuffer) slice.buffer()).vkBuffer()).offset(slice.offset()).range(slice.length());
							w.pBufferInfo(bi);
						}
						case COMBINED_IMAGE_SAMPLER -> {
							TextureViewAndSampler pair = resolveSampler(b, colorFlipped, shadowFlipped);
							VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
							ii.sampler(((VulkanGpuSampler) pair.sampler()).vkSampler())
								.imageView(((VulkanGpuTextureView) pair.view()).vkImageView())
								.imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
							w.pImageInfo(ii);
						}
						case STORAGE_IMAGE -> {
							long imgView = owner.resolveStorageImageView(b.name(), colorFlipped, shadowFlipped);
							VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
							ii.sampler(0L)
								.imageView(imgView)
								.imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
							w.pImageInfo(ii);
						}
						case STORAGE_BUFFER -> {
							int idx = ssboLogicalBindings.getOrDefault(b.name(), 0);
							VulkanStorageBuffer ssbo = owner.getStorageBufferOrDummy(idx);
							VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
							bi.buffer(ssbo.vkBuffer()).offset(0L).range(ssbo.size());
							w.pBufferInfo(bi);
						}
						default -> {
						}
					}
				}
				VK12.vkUpdateDescriptorSets(device.vkDevice(), writes, null);
			}

			VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
			VK12.vkCmdBindPipeline(cmd, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.vkPipeline);
			VK12.vkCmdBindDescriptorSets(cmd, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayout, 0, stack.longs(descSet), null);

			if (indirectPointer != null) {
				VulkanStorageBuffer indBuf = owner.getStorageBufferOrDummy(indirectPointer.buffer());
				VK12.vkCmdDispatchIndirect(cmd, indBuf.vkBuffer(), indirectPointer.offset());
			} else {
				int gx, gy, gz;
				if (absoluteWorkGroups != null) {
					gx = Math.max(1, absoluteWorkGroups.x);
					gy = Math.max(1, absoluteWorkGroups.y);
					gz = Math.max(1, absoluteWorkGroups.z);
				} else if (relativeWorkGroups != null) {
					gx = Math.max(1, (int) Math.ceil(Math.ceil(width * relativeWorkGroups.x) / localSizeX));
					gy = Math.max(1, (int) Math.ceil(Math.ceil(height * relativeWorkGroups.y) / localSizeY));
					gz = 1;
				} else {
					gx = Math.max(1, (int) Math.ceil(width / localSizeX));
					gy = Math.max(1, (int) Math.ceil(height / localSizeY));
					gz = 1;
				}
				VK12.vkCmdDispatch(cmd, gx, gy, gz);
			}
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
			VK12.vkEndCommandBuffer(cmd);
			encoder.execute(cmd);
		}

		for (int idx : writtenColorImages) {
			owner.getRenderTargets().invalidateMipmap(idx, colorFlipped.contains(idx));
		}
	}

	private TextureViewAndSampler resolveSampler(
		VulkanSpvCompiler.ReflectedBinding binding,
		ImmutableSet<Integer> colorFlipped,
		ImmutableSet<Integer> shadowFlipped
	) {
		String n = binding.name();
		VulkanTextureHelper tex = owner.getTextures();

		// 1. Custom storage images exposed as samplers (e.g. voxel_sampler, light_sampler_a, light_data_sampler)
		TextureViewAndSampler customImg = owner.getCustomImageSampler(n);
		if (customImg != null) {
			return customImg;
		}

		// 2. Stage / extended custom textures
		boolean stageOverrideActive = !deactivatedStageOverrides.contains(n);
		TextureViewAndSampler custom = tex.getCustomTexture(textureStage, n, stageOverrideActive);
		if (custom != null) {
			return custom;
		}

		if ("noisetex".equals(n)) {
			return tex.noiseTexture;
		}
		if ("depthtex0".equals(n) || "gdepthtex".equals(n)) {
			return owner.getRenderTargets().getDepthTex0Sampled();
		}
		if ("depthtex1".equals(n)) {
			return owner.getRenderTargets().getDepthTex1Sampled();
		}
		if ("depthtex2".equals(n)) {
			return owner.getRenderTargets().getDepthTex2Sampled();
		}
		if ("dhDepthTex".equals(n) || "dhDepthTex0".equals(n)) {
			TextureViewAndSampler dh0 = owner.getRenderTargets().getDhDepthTex0Sampled();
			return dh0 != null ? dh0 : tex.depthZeroFallback;
		}
		if ("dhDepthTex1".equals(n)) {
			TextureViewAndSampler dh1 = owner.getRenderTargets().getDhDepthTex1Sampled();
			return dh1 != null ? dh1 : tex.depthZeroFallback;
		}

		VulkanShadowRenderTargets srt = owner.getShadowRenderTargets();
		if ("shadowtex0".equals(n) || "shadowtex0HW".equals(n) || "watershadow".equals(n) || "shadow".equals(n) || n.startsWith("shadowtex0DH")) {
			if (srt == null || n.startsWith("shadowtex0DH")) {
				return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
			}
			return srt.getDepthSampled(0, binding.isShadowSampler());
		}
		if ("shadowtex1".equals(n) || "shadowtex1HW".equals(n) || n.startsWith("shadowtex1DH")) {
			if (srt == null || n.startsWith("shadowtex1DH")) {
				return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
			}
			return srt.getDepthSampled(1, binding.isShadowSampler());
		}
		if ("shadowcolor".equals(n) || n.startsWith("shadowcolor")) {
			int idx = "shadowcolor".equals(n) ? 0 : parseTrailingIndex(n, "shadowcolor");
			if (idx >= 0 && idx < VulkanShadowRenderTargets.MAX_SHADOW_COLOR && srt != null) {
				return srt.getOrCreateColor(idx).sampled(shadowFlipped.contains(idx));
			}
			return tex.whitePixel;
		}

		int colortexIdx = VulkanShaderProgram.parseColortexIndexStatic(n);
		if (colortexIdx >= 0 && colortexIdx < VulkanRenderTargets.MAX_TARGETS) {
			return owner.getRenderTargets().getOrCreate(colortexIdx).sampled(colorFlipped.contains(colortexIdx));
		}

		return binding.isShadowSampler() ? tex.depthOneCompareFallback
			: (binding.isDepthTexture() ? tex.depthOneFallback : tex.blackPixel);
	}

	private static int parseTrailingIndex(String name, String prefix) {
		String suffix = name.substring(prefix.length());
		if (suffix.isEmpty()) {
			return -1;
		}
		try {
			return Integer.parseInt(suffix);
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		VulkanCommandEncoder encoder = device.createCommandEncoder();
		if (vkPipeline != 0L) {
			encoder.queueForDestroy(() -> VK12.vkDestroyPipeline(device.vkDevice(), vkPipeline, null));
		}
		if (pipelineLayout != 0L) {
			encoder.queueForDestroy(() -> VK12.vkDestroyPipelineLayout(device.vkDevice(), pipelineLayout, null));
		}
		if (descriptorSetLayout != 0L) {
			encoder.queueForDestroy(() -> VK12.vkDestroyDescriptorSetLayout(device.vkDevice(), descriptorSetLayout, null));
		}
		if (shaderModule != 0L) {
			encoder.queueForDestroy(() -> VK12.vkDestroyShaderModule(device.vkDevice(), shaderModule, null));
		}
	}
}
