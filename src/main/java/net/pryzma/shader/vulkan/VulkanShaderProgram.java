package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.BlendOp;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.pbr.texture.PBRTextureHolder;
import net.pryzma.shader.pbr.texture.PBRTextureManager;
import net.pryzma.shader.gl.blending.AlphaTest;
import net.pryzma.shader.gl.blending.BlendMode;
import net.pryzma.shader.gl.blending.BlendModeOverride;
import net.pryzma.shader.gl.blending.BufferBlendOverride;
import net.pryzma.shader.gl.uniform.DynamicLocationalUniformHolder;
import net.pryzma.shader.gl.uniform.UniformUpdateFrequency;
import net.pryzma.shader.pipeline.programs.ShaderKey;
import net.pryzma.shader.shaderpack.properties.PackRenderTargetDirectives;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import net.pryzma.shader.shadows.ShadowRenderer;
import net.pryzma.shader.shadows.ShadowRenderingState;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.custom.CustomUniforms;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Compiled Vulkan shader program (VS + FS SPIR-V, std140 UBO, reflected descriptor bindings,
 * and lazy {@link VulkanRenderPipeline} cache) shared by gbuffers, shadow, composite, deferred,
 * begin, prepare, shadowcomp, and final passes.
 */
public final class VulkanShaderProgram implements AutoCloseable {
	private static final Map<String, Integer> LEGACY_COLORTEX = Map.of(
		"gcolor", 0,
		"gdepth", 1,
		"gnormal", 2,
		"composite", 3,
		"gaux1", 4,
		"gaux2", 5,
		"gaux3", 6,
		"gaux4", 7
	);

	private final String name;
	private final VulkanWorldRenderingPipeline owner;
	private final String rawVertexGlsl;
	private final String rawFragmentGlsl;
	private final VulkanSpvCompiler.CompiledStage vertexStage;
	private final VulkanSpvCompiler.CompiledStage fragmentStage;
	private final VulkanUniformBuffer uniformBuffer;
	private final List<VulkanSpvCompiler.ReflectedBinding> mergedBindings;
	private final List<CompiledRenderPipeline.CreateInfo.Uniform> createInfoUniforms;
	private final Map<String, Integer> ssboLogicalBindings;
	private final Int2IntMap descriptorTypeOverrides;
	private final boolean hasStorageBindings;
	private final Map<String, Integer> vsInputLocations;
	private final Map<Set<String>, CompiledVariant> specializedVariants = new HashMap<>();

	private record CompiledVariant(
		VulkanSpvCompiler.CompiledStage vertex,
		VulkanSpvCompiler.CompiledStage fragment,
		Map<String, Integer> vsInputLocations
	) implements AutoCloseable {
		@Override
		public void close() {
			vertex.close();
			fragment.close();
		}
	}

	private final int[] drawBuffers;
	private final boolean shadowPass;
	private final boolean fullscreenPass;
	private final boolean dhPass;
	private final boolean dhGbufferFallback;
	private final TextureStage textureStage;
	private final Set<String> deactivatedStageOverrides;
	@Nullable
	private final ShaderKey shaderKey;
	private final float alphaTestRef;
	@Nullable
	private final BlendModeOverride blendModeOverride;
	private final List<BufferBlendOverride> bufferBlendOverrides;
	private final boolean usesWaterShadow;
	private final boolean hasUvAttribute;
	private final boolean[] writesToBufferMask = new boolean[VulkanRenderTargets.MAX_TARGETS];

	private final Map<WorldPipelineKey, VulkanRenderPipeline> worldPipelines = new HashMap<>();
	private final Map<RenderPassLayout.Subpass, VulkanRenderPipeline> fullscreenPipelines = new HashMap<>();
	private final Map<DhPipelineKey, VulkanRenderPipeline> dhPipelines = new HashMap<>();

	private final Matrix4f scratchInvMv = new Matrix4f();
	private final Matrix3f scratchNormal = new Matrix3f();
	private final Matrix4f scratchInvProj = new Matrix4f();
	private final Vector3f scratchModelOffset = new Vector3f();
	private final Vector2f scratchInvViewport = new Vector2f();

	@Nullable
	private final VulkanUniformLayout.Member dhModelOffsetMember;
	@Nullable
	private final VulkanUniformLayout.Member dhModelViewMember;
	@Nullable
	private final VulkanUniformLayout.Member dhModelViewInvMember;
	@Nullable
	private final VulkanUniformLayout.Member dhProjectionMember;
	@Nullable
	private final VulkanUniformLayout.Member dhProjectionInvMember;
	@Nullable
	private final VulkanUniformLayout.Member dhNormalMatrixMember;
	@Nullable
	private final VulkanUniformLayout.Member dhMicroOffsetMember;
	@Nullable
	private final VulkanUniformLayout.Member dhWorldYOffsetMember;
	@Nullable
	private final VulkanUniformLayout.Member dhClipDistanceMember;
	@Nullable
	private final VulkanUniformLayout.Member dhLodClipMember;
	@Nullable
	private final VulkanUniformLayout.Member dhLodInvViewportMember;
	@Nullable
	private final VulkanUniformLayout.Member dhLodWaterEntityIdMember;
	@Nullable
	private final VulkanUniformLayout.Member dhLodLavaEntityIdMember;
	private boolean closed;

	private record DhPipelineKey(RenderPassLayout.Subpass subpass, boolean fluid, boolean wireframe) {
	}

	private record WorldPipelineKey(
		RenderPipeline vanilla,
		RenderPassLayout.Subpass subpass,
		List<VertexFormat> formats,
		boolean writeAlt
	) {
	}

	public VulkanShaderProgram(
		String name,
		VulkanWorldRenderingPipeline owner,
		String vertexGlsl,
		String fragmentGlsl,
		int[] drawBuffers,
		AlphaTest alphaTest,
		@Nullable BlendModeOverride blendModeOverride,
		@Nullable List<BufferBlendOverride> bufferBlendOverrides,
		boolean shadowPass,
		boolean fullscreenPass,
		TextureStage textureStage,
		ImmutableSet<Integer> flippedAtLeastOnceSnapshot,
		@Nullable ShaderKey shaderKey,
		@Nullable VertexFormat vertexFormatHint,
		Consumer<DynamicLocationalUniformHolder> uniformRegistrar,
		@Nullable CustomUniforms customUniforms
	) {
		this(
			name, owner, vertexGlsl, fragmentGlsl, drawBuffers, alphaTest, blendModeOverride, bufferBlendOverrides,
			shadowPass, fullscreenPass, false, false, textureStage, flippedAtLeastOnceSnapshot, shaderKey, vertexFormatHint,
			uniformRegistrar, customUniforms
		);
	}

	public VulkanShaderProgram(
		String name,
		VulkanWorldRenderingPipeline owner,
		String vertexGlsl,
		String fragmentGlsl,
		int[] drawBuffers,
		AlphaTest alphaTest,
		@Nullable BlendModeOverride blendModeOverride,
		@Nullable List<BufferBlendOverride> bufferBlendOverrides,
		boolean shadowPass,
		boolean fullscreenPass,
		boolean dhPass,
		TextureStage textureStage,
		ImmutableSet<Integer> flippedAtLeastOnceSnapshot,
		@Nullable ShaderKey shaderKey,
		@Nullable VertexFormat vertexFormatHint,
		Consumer<DynamicLocationalUniformHolder> uniformRegistrar,
		@Nullable CustomUniforms customUniforms
	) {
		this(
			name, owner, vertexGlsl, fragmentGlsl, drawBuffers, alphaTest, blendModeOverride, bufferBlendOverrides,
			shadowPass, fullscreenPass, dhPass, false, textureStage, flippedAtLeastOnceSnapshot, shaderKey, vertexFormatHint,
			uniformRegistrar, customUniforms
		);
	}

	public VulkanShaderProgram(
		String name,
		VulkanWorldRenderingPipeline owner,
		String vertexGlsl,
		String fragmentGlsl,
		int[] drawBuffers,
		AlphaTest alphaTest,
		@Nullable BlendModeOverride blendModeOverride,
		@Nullable List<BufferBlendOverride> bufferBlendOverrides,
		boolean shadowPass,
		boolean fullscreenPass,
		boolean dhPass,
		boolean dhGbufferFallback,
		TextureStage textureStage,
		ImmutableSet<Integer> flippedAtLeastOnceSnapshot,
		@Nullable ShaderKey shaderKey,
		@Nullable VertexFormat vertexFormatHint,
		Consumer<DynamicLocationalUniformHolder> uniformRegistrar,
		@Nullable CustomUniforms customUniforms
	) {
		this.name = name;
		this.owner = owner;
		this.rawVertexGlsl = vertexGlsl;
		this.rawFragmentGlsl = fragmentGlsl;
		this.drawBuffers = drawBuffers != null ? drawBuffers.clone() : new int[]{0};
		for (int buf : this.drawBuffers) {
			if (buf >= 0 && buf < writesToBufferMask.length) {
				writesToBufferMask[buf] = true;
			}
		}
		this.shadowPass = shadowPass;
		this.fullscreenPass = fullscreenPass;
		this.dhPass = dhPass;
		this.dhGbufferFallback = dhPass && dhGbufferFallback;
		this.textureStage = textureStage;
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
		this.shaderKey = shaderKey;
		this.alphaTestRef = alphaTest != null ? alphaTest.reference() : 0.0f;
		this.blendModeOverride = blendModeOverride;
		this.bufferBlendOverrides = bufferBlendOverrides != null ? List.copyOf(bufferBlendOverrides) : List.of();
		this.hasUvAttribute = !dhPass && (shaderKey == null || shaderKey.getVertexFormat().contains("UV0"));

		Set<String> availableAttrs = null;
		if (dhPass) {
			availableAttrs = Set.of("vPosition", "iris_color", "irisExtra");
		} else if (vertexFormatHint != null) {
			availableAttrs = new java.util.HashSet<>();
			for (VertexFormatElement el : vertexFormatHint.getElements()) {
				availableAttrs.add(el.name());
				availableAttrs.add("iris_" + el.name());
			}
		}
		VulkanGlslTransformer.TransformResult transformed = VulkanGlslTransformer.transform(
			name, vertexGlsl, fragmentGlsl, availableAttrs, owner.getImageFormatQualifiers()
		);
		this.ssboLogicalBindings = transformed.ssboLogicalBindings();
		try {
			this.vertexStage = VulkanSpvCompiler.compile(name + ".vsh", transformed.vertexGlsl450(), ShaderType.VERTEX, transformed.boolUniformNames(), false);
		} catch (com.mojang.renderpearl.util.ShaderCompileException e) {
			throw new net.pryzma.shader.gl.shader.ShaderCompileException(name + ".vsh", e.getMessage());
		}
		try {
			this.fragmentStage = VulkanSpvCompiler.compile(name + ".fsh", transformed.fragmentGlsl450(), ShaderType.FRAGMENT, transformed.boolUniformNames(), false);
		} catch (com.mojang.renderpearl.util.ShaderCompileException e) {
			this.vertexStage.close();
			throw new net.pryzma.shader.gl.shader.ShaderCompileException(name + ".fsh", e.getMessage());
		} catch (RuntimeException e) {
			this.vertexStage.close();
			throw e;
		}

		VulkanUniformLayout mergedLayout = VulkanUniformLayout.merge(
			vertexStage.packUniformLayout(), fragmentStage.packUniformLayout()
		);
		this.uniformBuffer = new VulkanUniformBuffer(mergedLayout);
		transformed.uniformDefaultValues().forEach(this.uniformBuffer::applyDefaultValue);

		// Register standard + custom uniforms (per-draw inverse/normal matrices are written fresh in prepareDescriptors)
		if (uniformRegistrar != null) {
			uniformRegistrar.accept(this.uniformBuffer);
		}
		if (customUniforms != null) {
			this.uniformBuffer.bindCustomUniforms(customUniforms, customUniforms.getFullUniformOrder());
		}

		// Merge reflected bindings by binding index
		Map<Integer, VulkanSpvCompiler.ReflectedBinding> byBinding = new LinkedHashMap<>();
		for (VulkanSpvCompiler.ReflectedBinding b : vertexStage.bindings()) {
			byBinding.putIfAbsent(b.binding(), b);
		}
		for (VulkanSpvCompiler.ReflectedBinding b : fragmentStage.bindings()) {
			byBinding.putIfAbsent(b.binding(), b);
		}
		this.mergedBindings = new ArrayList<>(byBinding.values());
		this.mergedBindings.sort(Comparator.comparingInt(VulkanSpvCompiler.ReflectedBinding::binding));

		boolean waterShadow = false;
		Int2IntMap typeOverrides = new Int2IntOpenHashMap();
		List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>(mergedBindings.size());
		for (VulkanSpvCompiler.ReflectedBinding b : mergedBindings) {
			if ("watershadow".equals(b.name())) {
				waterShadow = true;
			}
			UniformType rpType = b.uniformType();
			if (rpType == null) {
				// Storage image or SSBO: pass placeholder UBO to RenderPearl and override descriptorType in MixinVulkanRenderPipeline
				rpType = UniformType.UNIFORM_BUFFER;
				typeOverrides.put(b.binding(), b.kind().vkDescriptorType);
			}
			uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
				b.name(), -1, b.binding(), rpType, b.texelFormat()
			));
		}
		this.usesWaterShadow = waterShadow;
		this.descriptorTypeOverrides = typeOverrides;
		this.hasStorageBindings = !typeOverrides.isEmpty();
		this.createInfoUniforms = List.copyOf(uniforms);

		this.vsInputLocations = new HashMap<>();
		for (VulkanSpvCompiler.ReflectedStageInput in : vertexStage.inputs()) {
			this.vsInputLocations.put(in.name(), in.location());
		}

		if (dhPass) {
			this.dhModelOffsetMember = mergedLayout.member("modelOffset");
			this.dhModelViewMember = mergedLayout.member("iris_ModelViewMatrix");
			this.dhModelViewInvMember = mergedLayout.member("iris_ModelViewMatrixInverse");
			this.dhProjectionMember = mergedLayout.member("iris_ProjectionMatrix");
			this.dhProjectionInvMember = mergedLayout.member("iris_ProjectionMatrixInverse");
			this.dhNormalMatrixMember = mergedLayout.member("iris_NormalMatrix");
			this.dhMicroOffsetMember = mergedLayout.member("mircoOffset");
			this.dhWorldYOffsetMember = mergedLayout.member("worldYOffset");
			this.dhClipDistanceMember = mergedLayout.member("clipDistance");
			this.dhLodClipMember = mergedLayout.member("pryzma_LodClip");
			this.dhLodInvViewportMember = mergedLayout.member("pryzma_LodInvViewport");
			this.dhLodWaterEntityIdMember = mergedLayout.member("pryzma_LodWaterEntityId");
			this.dhLodLavaEntityIdMember = mergedLayout.member("pryzma_LodLavaEntityId");
		} else {
			this.dhModelOffsetMember = null;
			this.dhModelViewMember = null;
			this.dhModelViewInvMember = null;
			this.dhProjectionMember = null;
			this.dhProjectionInvMember = null;
			this.dhNormalMatrixMember = null;
			this.dhMicroOffsetMember = null;
			this.dhWorldYOffsetMember = null;
			this.dhClipDistanceMember = null;
			this.dhLodClipMember = null;
			this.dhLodInvViewportMember = null;
			this.dhLodWaterEntityIdMember = null;
			this.dhLodLavaEntityIdMember = null;
		}
	}

	public String getName() {
		return name;
	}

	public VulkanWorldRenderingPipeline getOwner() {
		return owner;
	}

	public int[] getDrawBuffers() {
		return drawBuffers;
	}

	public boolean isShadowPass() {
		return shadowPass;
	}

	public boolean isFullscreenPass() {
		return fullscreenPass;
	}

	public boolean isDhPass() {
		return dhPass;
	}

	public boolean hasStorageBindings() {
		return hasStorageBindings;
	}

	public boolean hasShadowSamplers() {
		for (VulkanSpvCompiler.ReflectedBinding b : mergedBindings) {
			if (b.uniformType() == UniformType.COMBINED_IMAGE_SAMPLER) {
				String n = b.name();
				if (n.startsWith("shadow") || n.equals("watershadow")) {
					return true;
				}
			}
		}
		return false;
	}

	public VulkanRenderPipeline getOrCompileWorldPipeline(
		RenderPipeline vanilla,
		RenderPassLayout.Subpass targetSubpass,
		List<VertexFormat> vertexFormats,
		boolean writeAlt
	) {
		List<VertexFormat> keyFormats = java.util.Collections.unmodifiableList(new ArrayList<>(vertexFormats));
		WorldPipelineKey key = new WorldPipelineKey(vanilla, targetSubpass, keyFormats, writeAlt);
		VulkanRenderPipeline existing = worldPipelines.get(key);
		if (existing != null && !existing.isClosed()) {
			return existing;
		}

		// Collect the exact vertex attributes supplied by this vanilla RenderPipeline
		Set<String> presentAttrs = new java.util.HashSet<>();
		for (VertexFormat format : vertexFormats) {
			if (format == null) continue;
			for (VertexFormatElement el : format.getElements()) {
				presentAttrs.add(el.name());
				presentAttrs.add("iris_" + el.name());
			}
		}

		// If the base SPIR-V VS declares any input attribute absent from this RenderPipeline's VertexFormat,
		// specialize a SPIR-V variant with those inputs neutralized to constants (Vulkan requires every VS input to be bound).
		VulkanSpvCompiler.CompiledStage useVs = this.vertexStage;
		VulkanSpvCompiler.CompiledStage useFs = this.fragmentStage;
		Map<String, Integer> useInputs = this.vsInputLocations;

		boolean missingAnyInput = false;
		for (String requiredAttr : this.vsInputLocations.keySet()) {
			if (!presentAttrs.contains(requiredAttr)) {
				missingAnyInput = true;
				break;
			}
		}
		if (missingAnyInput) {
			Set<String> attrKey = Set.copyOf(presentAttrs);
			CompiledVariant variant = specializedVariants.computeIfAbsent(attrKey, attrs -> {
				VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
					name + "_spec", rawVertexGlsl, rawFragmentGlsl, attrs, owner.getImageFormatQualifiers()
				);
				try {
					VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(name + "_spec.vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), false);
					VulkanSpvCompiler.CompiledStage f;
					try {
						f = VulkanSpvCompiler.compile(name + "_spec.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), false);
					} catch (Throwable e) {
						v.close();
						throw e;
					}
					Map<String, Integer> locs = new HashMap<>();
					for (VulkanSpvCompiler.ReflectedStageInput in : v.inputs()) {
						locs.put(in.name(), in.location());
					}
					return new CompiledVariant(v, f, locs);
				} catch (com.mojang.renderpearl.util.ShaderCompileException e) {
					throw new net.pryzma.shader.gl.shader.ShaderCompileException(name + "_spec", e.getMessage());
				}
			});
			useVs = variant.vertex();
			useFs = variant.fragment();
			useInputs = variant.vsInputLocations();
		}

		List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers = new ArrayList<>();
		List<CompiledRenderPipeline.CreateInfo.AttribBinding> attribBindings = new ArrayList<>();
		for (int slot = 0; slot < vertexFormats.size(); slot++) {
			VertexFormat format = vertexFormats.get(slot);
			if (format == null) {
				continue;
			}
			vertexBuffers.add(new CompiledRenderPipeline.CreateInfo.VertexBuffer(slot, format.getVertexSize(), format.getStepRate()));
			for (VertexFormatElement el : format.getElements()) {
				Integer loc = useInputs.get("iris_" + el.name());
				if (loc == null) {
					loc = useInputs.get(el.name());
				}
				if (loc != null) {
					attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(slot, loc, el.offset(), el.format()));
				}
			}
		}

		DepthStencilState depthState;
		if (shadowPass) {
			// Shadow pass renders in Forward-Z [0..1]
			depthState = new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true);
		} else {
			depthState = vanilla.getDepthStencilState();
		}

		boolean cull = !shadowPass && vanilla.isCull();
		List<ColorTargetState> colorStates = buildColorTargetStates(vanilla, targetSubpass.colorAttachments().size());

		CompiledRenderPipeline.CreateInfo createInfo = new CompiledRenderPipeline.CreateInfo(
			"pryzma_vk_" + name + "_" + vanilla.getLocation().getPath(),
			List.of(useVs.module(), useFs.module()),
			vertexBuffers,
			attribBindings,
			createInfoUniforms,
			0,
			depthState,
			vanilla.getPolygonMode() != null ? vanilla.getPolygonMode() : PolygonMode.FILL,
			cull,
			colorStates,
			vanilla.getPrimitiveTopology(),
			targetSubpass
		);

		VulkanRenderPipeline compiled;
		PrVk.setDescriptorTypeOverrides(hasStorageBindings ? descriptorTypeOverrides : null);
		try {
			compiled = VulkanRenderPipeline.compile(PrVk.device(), createInfo);
		} finally {
			PrVk.setDescriptorTypeOverrides(null);
		}
		VulkanRenderPipelineExt ext = (VulkanRenderPipelineExt) (Object) compiled;
		ext.pryzma$setShaderProgram(this);
		ext.pryzma$setWriteAlt(writeAlt);
		worldPipelines.put(key, compiled);
		return compiled;
	}

	public VulkanRenderPipeline getOrCompileFullscreenPipeline(RenderPassLayout.Subpass targetSubpass, boolean isFinal) {
		VulkanRenderPipeline existing = fullscreenPipelines.get(targetSubpass);
		if (existing != null && !existing.isClosed()) {
			return existing;
		}

		// Fullscreen triangle vertex buffer: vec3 Position (offset 0), vec2 UV0 (offset 12), stride 20
		List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers = List.of(
			new CompiledRenderPipeline.CreateInfo.VertexBuffer(0, 20, 0)
		);
		List<CompiledRenderPipeline.CreateInfo.AttribBinding> attribBindings = new ArrayList<>();
		Integer posLoc = vsInputLocations.getOrDefault("Position", vsInputLocations.get("iris_Position"));
		if (posLoc != null) {
			attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(0, posLoc, 0, GpuFormat.RGB32_FLOAT));
		}
		Integer uvLoc = vsInputLocations.getOrDefault("UV0", vsInputLocations.get("iris_UV0"));
		if (uvLoc != null) {
			attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(0, uvLoc, 12, GpuFormat.RG32_FLOAT));
		}

		int colorCount = targetSubpass.colorAttachments().size();
		List<ColorTargetState> colorStates = buildFullscreenColorStates(colorCount, isFinal);

		CompiledRenderPipeline.CreateInfo createInfo = new CompiledRenderPipeline.CreateInfo(
			"pryzma_vk_fs_" + name,
			List.of(vertexStage.module(), fragmentStage.module()),
			vertexBuffers,
			attribBindings,
			createInfoUniforms,
			0,
			null,
			PolygonMode.FILL,
			false,
			colorStates,
			PrimitiveTopology.TRIANGLES,
			targetSubpass
		);

		VulkanRenderPipeline compiled;
		PrVk.setDescriptorTypeOverrides(hasStorageBindings ? descriptorTypeOverrides : null);
		try {
			compiled = VulkanRenderPipeline.compile(PrVk.device(), createInfo);
		} finally {
			PrVk.setDescriptorTypeOverrides(null);
		}
		VulkanRenderPipelineExt ext = (VulkanRenderPipelineExt) (Object) compiled;
		ext.pryzma$setShaderProgram(this);
		ext.pryzma$setWriteAlt(false);
		this.fullscreenPipelines.put(targetSubpass, compiled);
		return compiled;
	}

	/**
	 * Compiles or returns a cached Vulkan graphics pipeline for Distant Horizons / Farlands LOD
	 * 16-byte vertices ({@code vPosition} RGBA16_UINT@0, {@code iris_color} RGBA8_UNORM@8,
	 * {@code irisExtra} RGBA8_UINT@12) with Reverse-Z depth testing.
	 */
	public VulkanRenderPipeline getOrCompileDhPipeline(RenderPassLayout.Subpass targetSubpass, boolean fluid) {
		return getOrCompileDhPipeline(targetSubpass, fluid, false);
	}

	public VulkanRenderPipeline getOrCompileDhPipeline(RenderPassLayout.Subpass targetSubpass, boolean fluid, boolean wireframe) {
		DhPipelineKey key = new DhPipelineKey(targetSubpass, fluid, wireframe);
		VulkanRenderPipeline existing = dhPipelines.get(key);
		if (existing != null && !existing.isClosed()) {
			return existing;
		}

		List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers = List.of(
			new CompiledRenderPipeline.CreateInfo.VertexBuffer(0, 16, 0)
		);
		List<CompiledRenderPipeline.CreateInfo.AttribBinding> attribBindings = new ArrayList<>(3);
		Integer posLoc = vsInputLocations.get("vPosition");
		if (posLoc != null) {
			attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(0, posLoc, 0, GpuFormat.RGBA16_UINT));
		}
		Integer colorLoc = vsInputLocations.get("iris_color");
		if (colorLoc != null) {
			attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(0, colorLoc, 8, GpuFormat.RGBA8_UNORM));
		}
		Integer extraLoc = vsInputLocations.get("irisExtra");
		if (extraLoc != null) {
			attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(0, extraLoc, 12, GpuFormat.RGBA8_UINT));
		}

		int colorCount = targetSubpass.colorAttachments().size();
		List<ColorTargetState> colorStates = buildDhColorStates(colorCount, fluid);
		DepthStencilState depthState = new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true);

		CompiledRenderPipeline.CreateInfo createInfo = new CompiledRenderPipeline.CreateInfo(
			"pryzma_vk_dh_" + name + (fluid ? "_fluid" : "_solid") + (wireframe ? "_wf" : ""),
			List.of(vertexStage.module(), fragmentStage.module()),
			vertexBuffers,
			attribBindings,
			createInfoUniforms,
			0,
			depthState,
			wireframe ? PolygonMode.WIREFRAME : PolygonMode.FILL,
			!fluid,
			colorStates,
			PrimitiveTopology.TRIANGLES,
			targetSubpass
		);

		VulkanRenderPipeline compiled;
		PrVk.setDescriptorTypeOverrides(hasStorageBindings ? descriptorTypeOverrides : null);
		try {
			compiled = VulkanRenderPipeline.compile(PrVk.device(), createInfo);
		} finally {
			PrVk.setDescriptorTypeOverrides(null);
		}
		VulkanRenderPipelineExt ext = (VulkanRenderPipelineExt) (Object) compiled;
		ext.pryzma$setShaderProgram(this);
		ext.pryzma$setWriteAlt(false);
		dhPipelines.put(key, compiled);
		return compiled;
	}

	private List<ColorTargetState> buildDhColorStates(int attachmentCount, boolean fluid) {
		Optional<BlendFunction> baseBlend;
		if (blendModeOverride != null) {
			BlendMode bm = blendModeOverride.getBlendMode();
			baseBlend = bm == null ? Optional.empty() : Optional.of(toBlendFunction(bm));
		} else if (fluid) {
			baseBlend = Optional.of(BlendFunction.TRANSLUCENT);
		} else {
			baseBlend = Optional.empty();
		}

		List<ColorTargetState> states = new ArrayList<>(attachmentCount);
		for (int i = 0; i < attachmentCount; i++) {
			Optional<BlendFunction> blendForSlot = baseBlend;
			for (BufferBlendOverride ov : bufferBlendOverrides) {
				if (ov.getDrawBuffer() == i) {
					BlendMode bm = ov.getBlendMode();
					blendForSlot = bm == null ? Optional.empty() : Optional.of(toBlendFunction(bm));
					break;
				}
			}
			if (isTargetInteger(i)) {
				blendForSlot = Optional.empty();
			}
			states.add(new ColorTargetState(blendForSlot, ColorTargetState.WRITE_ALL));
		}
		return states;
	}

	public void prepareDhPassUniforms(
		Matrix4fc projection,
		Matrix4fc modelView,
		float nearPlane,
		int vpWidth,
		int vpHeight,
		long frameCounter,
		int tickCounter
	) {
		prepareDhPassUniforms(projection, modelView, nearPlane, 0.0F, -1, -1, vpWidth, vpHeight, frameCounter, tickCounter);
	}

	public void prepareDhPassUniforms(
		Matrix4fc projection,
		Matrix4fc modelView,
		float nearPlane,
		float lodClip,
		int waterEntityId,
		int lavaEntityId,
		int vpWidth,
		int vpHeight,
		long frameCounter,
		int tickCounter
	) {
		CapturedRenderingState.INSTANCE.setCurrentAlphaTest(this.alphaTestRef);
		uniformBuffer.update(frameCounter, tickCounter);

		if (dhModelViewMember != null) {
			uniformBuffer.writeMatrix4f(dhModelViewMember, modelView);
		}
		if (dhModelViewInvMember != null || dhNormalMatrixMember != null) {
			modelView.invert(scratchInvMv);
			if (dhModelViewInvMember != null) {
				uniformBuffer.writeMatrix4f(dhModelViewInvMember, scratchInvMv);
			}
			if (dhNormalMatrixMember != null) {
				uniformBuffer.writeMatrix3f(dhNormalMatrixMember, scratchInvMv.transpose3x3(scratchNormal));
			}
		}
		if (dhProjectionMember != null) {
			uniformBuffer.writeMatrix4f(dhProjectionMember, projection);
		}
		if (dhProjectionInvMember != null) {
			projection.invert(scratchInvProj);
			uniformBuffer.writeMatrix4f(dhProjectionInvMember, scratchInvProj);
		}
		if (dhMicroOffsetMember != null) {
			uniformBuffer.writeFloat(dhMicroOffsetMember, 0.01F);
		}
		if (dhWorldYOffsetMember != null) {
			uniformBuffer.writeFloat(dhWorldYOffsetMember, -2048.0F);
		}
		if (dhClipDistanceMember != null) {
			uniformBuffer.writeFloat(dhClipDistanceMember, nearPlane);
		}
		if (dhLodClipMember != null) {
			uniformBuffer.writeFloat(dhLodClipMember, lodClip);
		}
		if (dhLodInvViewportMember != null) {
			scratchInvViewport.set(1.0F / Math.max(1, vpWidth), 1.0F / Math.max(1, vpHeight));
			uniformBuffer.writeVec2f(dhLodInvViewportMember, scratchInvViewport);
		}
		if (dhLodWaterEntityIdMember != null) {
			uniformBuffer.writeInt(dhLodWaterEntityIdMember, waterEntityId);
		}
		if (dhLodLavaEntityIdMember != null) {
			uniformBuffer.writeInt(dhLodLavaEntityIdMember, lavaEntityId);
		}
	}

	public void setDhModelOffset(float x, float y, float z) {
		if (dhModelOffsetMember != null) {
			scratchModelOffset.set(x, y, z);
			uniformBuffer.writeVec3f(dhModelOffsetMember, scratchModelOffset);
		}
	}

	private List<ColorTargetState> buildColorTargetStates(RenderPipeline vanilla, int attachmentCount) {
		Optional<BlendFunction> baseBlend;
		if (blendModeOverride != null) {
			BlendMode bm = blendModeOverride.getBlendMode();
			baseBlend = bm == null ? Optional.empty() : Optional.of(toBlendFunction(bm));
		} else {
			List<ColorTargetState> vanillaTargets = vanilla.getColorTargetStates();
			if (!vanillaTargets.isEmpty() && vanillaTargets.getFirst() != null) {
				baseBlend = vanillaTargets.getFirst().blendFunction();
			} else {
				baseBlend = Optional.empty();
			}
		}

		int baseMask = ColorTargetState.WRITE_ALL;
		if (!vanilla.getColorTargetStates().isEmpty() && vanilla.getColorTargetStates().getFirst() != null) {
			baseMask = vanilla.getColorTargetStates().getFirst().writeMask();
		}

		List<ColorTargetState> states = new ArrayList<>(attachmentCount);
		for (int i = 0; i < attachmentCount; i++) {
			Optional<BlendFunction> blendForSlot = baseBlend;
			for (BufferBlendOverride ov : bufferBlendOverrides) {
				if (ov.getDrawBuffer() == i) {
					BlendMode bm = ov.getBlendMode();
					blendForSlot = bm == null ? Optional.empty() : Optional.of(toBlendFunction(bm));
					break;
				}
			}
			// Vulkan forbids blending on integer color attachments
			if (isTargetInteger(i)) {
				blendForSlot = Optional.empty();
			}
			states.add(new ColorTargetState(blendForSlot, baseMask));
		}
		return states;
	}

	private List<ColorTargetState> buildFullscreenColorStates(int attachmentCount, boolean isFinal) {
		Optional<BlendFunction> baseBlend = Optional.empty();
		if (blendModeOverride != null && blendModeOverride.getBlendMode() != null) {
			baseBlend = Optional.of(toBlendFunction(blendModeOverride.getBlendMode()));
		}
		List<ColorTargetState> states = new ArrayList<>(attachmentCount);
		for (int i = 0; i < attachmentCount; i++) {
			Optional<BlendFunction> blendForSlot = baseBlend;
			if (!isFinal) {
				for (BufferBlendOverride ov : bufferBlendOverrides) {
					if (ov.getDrawBuffer() == i) {
						BlendMode bm = ov.getBlendMode();
						blendForSlot = bm == null ? Optional.empty() : Optional.of(toBlendFunction(bm));
						break;
					}
				}
				if (isTargetInteger(i)) {
					blendForSlot = Optional.empty();
				}
			}
			states.add(new ColorTargetState(blendForSlot, ColorTargetState.WRITE_ALL));
		}
		return states;
	}

	private boolean isTargetInteger(int drawBufferSlot) {
		if (drawBufferSlot < 0 || drawBufferSlot >= drawBuffers.length) {
			return false;
		}
		int idx = drawBuffers[drawBufferSlot];
		if (shadowPass) {
			VulkanShadowRenderTargets srt = owner.getShadowRenderTargets();
			if (srt != null && idx >= 0 && idx < VulkanShadowRenderTargets.MAX_SHADOW_COLOR) {
				return srt.getOrCreateColor(idx).isInteger;
			}
			return false;
		}
		if (idx >= 0 && idx < VulkanRenderTargets.MAX_TARGETS) {
			VulkanRenderTargets.TargetEntry entry = owner.getRenderTargets().get(idx);
			return entry != null && entry.isInteger;
		}
		return false;
	}

	private static BlendFunction toBlendFunction(BlendMode bm) {
		return new BlendFunction(
			toBlendFactor(bm.srcRgb()),
			toBlendFactor(bm.dstRgb()),
			BlendOp.ADD,
			toBlendFactor(bm.srcAlpha()),
			toBlendFactor(bm.dstAlpha()),
			BlendOp.ADD
		);
	}

	private static BlendFactor toBlendFactor(int glFactor) {
		return switch (glFactor) {
			case GL11C.GL_ZERO -> BlendFactor.ZERO;
			case GL11C.GL_ONE -> BlendFactor.ONE;
			case GL11C.GL_SRC_COLOR -> BlendFactor.SRC_COLOR;
			case GL11C.GL_ONE_MINUS_SRC_COLOR -> BlendFactor.ONE_MINUS_SRC_COLOR;
			case GL11C.GL_DST_COLOR -> BlendFactor.DST_COLOR;
			case GL11C.GL_ONE_MINUS_DST_COLOR -> BlendFactor.ONE_MINUS_DST_COLOR;
			case GL11C.GL_SRC_ALPHA -> BlendFactor.SRC_ALPHA;
			case GL11C.GL_ONE_MINUS_SRC_ALPHA -> BlendFactor.ONE_MINUS_SRC_ALPHA;
			case GL11C.GL_DST_ALPHA -> BlendFactor.DST_ALPHA;
			case GL11C.GL_ONE_MINUS_DST_ALPHA -> BlendFactor.ONE_MINUS_DST_ALPHA;
			case GL11C.GL_SRC_ALPHA_SATURATE -> BlendFactor.SRC_ALPHA_SATURATE;
			case GL14C.GL_CONSTANT_COLOR -> BlendFactor.CONSTANT_COLOR;
			case GL14C.GL_ONE_MINUS_CONSTANT_COLOR -> BlendFactor.ONE_MINUS_CONSTANT_COLOR;
			case GL14C.GL_CONSTANT_ALPHA -> BlendFactor.CONSTANT_ALPHA;
			case GL14C.GL_ONE_MINUS_CONSTANT_ALPHA -> BlendFactor.ONE_MINUS_CONSTANT_ALPHA;
			default -> BlendFactor.ONE;
		};
	}

	/**
	 * Updates and binds descriptors directly when this graphics program includes STORAGE_IMAGE or STORAGE_BUFFER
	 * bindings (e.g. Photon {@code shadow.vsh} voxelization into {@code uimage3D voxel_img}).
	 */
	public void pushDescriptorsWithStorage(
		VulkanDevice device,
		VulkanCommandEncoder encoder,
		VkCommandBuffer commandBuffer,
		VulkanRenderPipeline vkPipeline,
		@Nullable Map<String, Object> frontendUniforms,
		ImmutableSet<Integer> colorFlipped,
		ImmutableSet<Integer> shadowFlipped,
		boolean writeAltForWorld
	) {
		GpuBufferSlice packUboSlice = updateAndUploadPackUniforms(encoder);
		long descSet = owner.getStorageDescriptorPool().allocateSet(vkPipeline.descriptorSetLayout());
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (!mergedBindings.isEmpty()) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(mergedBindings.size(), stack);
				for (int i = 0; i < mergedBindings.size(); i++) {
					VulkanSpvCompiler.ReflectedBinding b = mergedBindings.get(i);
					VkWriteDescriptorSet w = writes.get(i).sType$Default();
					w.dstSet(descSet);
					w.dstBinding(b.binding());
					w.dstArrayElement(0);
					w.descriptorCount(1);
					w.descriptorType(b.kind().vkDescriptorType);

					switch (b.kind()) {
						case UNIFORM_BUFFER -> {
							GpuBufferSlice slice = (GpuBufferSlice) resolveUbo(b.name(), packUboSlice, frontendUniforms);
							VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
							bi.buffer(((VulkanGpuBuffer) slice.buffer()).vkBuffer()).offset(slice.offset()).range(slice.length());
							w.pBufferInfo(bi);
						}
						case COMBINED_IMAGE_SAMPLER -> {
							TextureViewAndSampler pair = resolveSampler(b, frontendUniforms, colorFlipped, shadowFlipped, writeAltForWorld);
							VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
							ii.sampler(((VulkanGpuSampler) pair.sampler()).vkSampler())
								.imageView(((VulkanGpuTextureView) pair.view()).vkImageView())
								.imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
							w.pImageInfo(ii);
						}
						case TEXEL_BUFFER -> {
							Object val = frontendUniforms != null ? frontendUniforms.get(stripIrisPrefix(b.name())) : null;
							if (val == null && frontendUniforms != null) {
								val = frontendUniforms.get(b.name());
							}
							GpuBufferSlice slice = val instanceof GpuBufferSlice g ? g : owner.getDummyTexelBufferSlice();
							LongBuffer bvOut = stack.callocLong(1);
							VkBufferViewCreateInfo bvInfo = VkBufferViewCreateInfo.calloc(stack).sType$Default();
							bvInfo.buffer(((VulkanGpuBuffer) slice.buffer()).vkBuffer())
								.offset(slice.offset())
								.range(slice.length())
								.format(VulkanConst.toVk(b.texelFormat() != null ? b.texelFormat() : GpuFormat.RGBA32_UINT));
							VulkanUtils.crashIfFailure(device, VK12.vkCreateBufferView(device.vkDevice(), bvInfo, null, bvOut), "Failed to create VkBufferView");
							long bvHandle = bvOut.get(0);
							encoder.queueForDestroy(() -> VK12.vkDestroyBufferView(device.vkDevice(), bvHandle, null));
							w.pTexelBufferView(bvOut);
						}
						case STORAGE_IMAGE -> {
							long imgView = owner.resolveStorageImageView(b.name(), colorFlipped, shadowFlipped);
							VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
							ii.sampler(0L).imageView(imgView).imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
							w.pImageInfo(ii);
						}
						case STORAGE_BUFFER -> {
							int idx = ssboLogicalBindings.getOrDefault(b.name(), 0);
							VulkanStorageBuffer ssbo = owner.getStorageBufferOrDummy(idx);
							VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
							bi.buffer(ssbo.vkBuffer()).offset(0L).range(ssbo.size());
							w.pBufferInfo(bi);
						}
					}
				}
				VK12.vkUpdateDescriptorSets(device.vkDevice(), writes, null);
			}
			VK12.vkCmdBindDescriptorSets(commandBuffer, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, vkPipeline.pipelineLayout(), 0, stack.longs(descSet), null);
		}
	}

	private GpuBufferSlice updateAndUploadPackUniforms(VulkanCommandEncoder encoder) {
		if (dhPass) {
			return uniformBuffer.upload(encoder.transientMemory());
		}
		CapturedRenderingState.INSTANCE.setCurrentAlphaTest(this.alphaTestRef);
		uniformBuffer.update(owner.getFrameCounter(), owner.getTickCounter());

		// Write fresh per-draw inverse/normal matrices AFTER uniformBuffer.update() so they are never clobbered
		if (!fullscreenPass) {
			VulkanUniformLayout.Member mvInv = uniformBuffer.layout().member("iris_ModelViewMatInverse");
			VulkanUniformLayout.Member norm = uniformBuffer.layout().member("iris_NormalMat");
			if (mvInv != null || norm != null) {
				Matrix4fc mv = RenderSystem.getModelViewMatrixCopy();
				mv.invert(scratchInvMv);
				if (mvInv != null) {
					uniformBuffer.writeMatrix4f(mvInv, scratchInvMv);
				}
				if (norm != null) {
					uniformBuffer.writeMatrix3f(norm, scratchInvMv.transpose3x3(scratchNormal));
				}
			}
			VulkanUniformLayout.Member projInv = uniformBuffer.layout().member("iris_ProjMatInverse");
			if (projInv != null) {
				Matrix4fc proj = ShadowRenderingState.areShadowsCurrentlyBeingRendered()
					? ShadowRenderer.PROJECTION
					: CapturedRenderingState.INSTANCE.getGbufferProjection();
				if (proj != null) {
					uniformBuffer.writeMatrix4f(projInv, proj.invert(scratchInvProj));
				}
			}
			VulkanUniformLayout.Member alphaMember = uniformBuffer.layout().member("iris_currentAlphaTest");
			if (alphaMember != null) {
				uniformBuffer.writeFloat(alphaMember, this.alphaTestRef);
			}
		}

		return uniformBuffer.upload(encoder.transientMemory());
	}

	/**
	 * Populates all descriptor slots in {@code passUniforms} right before Vulkan descriptor set update.
	 */
	public void prepareDescriptors(
		VulkanCommandEncoder encoder,
		ReferenceList<Object> passUniforms,
		@Nullable Map<String, Object> frontendUniforms,
		ImmutableSet<Integer> colorFlipped,
		ImmutableSet<Integer> shadowFlipped,
		boolean writeAltForWorld
	) {
		GpuBufferSlice packUboSlice = updateAndUploadPackUniforms(encoder);

		for (int i = 0; i < mergedBindings.size(); i++) {
			VulkanSpvCompiler.ReflectedBinding b = mergedBindings.get(i);
			int slot = b.binding();
			if (slot >= passUniforms.size()) {
				passUniforms.size(slot + 1);
			}

			switch (b.uniformType()) {
				case UNIFORM_BUFFER -> {
					Object val = resolveUbo(b.name(), packUboSlice, frontendUniforms);
					passUniforms.set(slot, val);
				}
				case TEXEL_BUFFER -> {
					Object val = frontendUniforms != null ? frontendUniforms.get(stripIrisPrefix(b.name())) : null;
					if (val == null && frontendUniforms != null) {
						val = frontendUniforms.get(b.name());
					}
					if (val == null) {
						val = owner.getDummyTexelBufferSlice();
					}
					passUniforms.set(slot, val);
				}
				case COMBINED_IMAGE_SAMPLER -> {
					TextureViewAndSampler tex = resolveSampler(b, frontendUniforms, colorFlipped, shadowFlipped, writeAltForWorld);
					passUniforms.set(slot, tex);
				}
				default -> {
				}
			}
		}
	}

	private Object resolveUbo(String name, GpuBufferSlice packUboSlice, @Nullable Map<String, Object> frontendUniforms) {
		if ("PryzmaPackUniforms".equals(name)) {
			return packUboSlice;
		}
		if (frontendUniforms != null) {
			Object direct = frontendUniforms.get(name);
			if (direct instanceof GpuBufferSlice) {
				return direct;
			}
			String stripped = stripIrisPrefix(name);
			Object strippedVal = frontendUniforms.get(stripped);
			if (strippedVal instanceof GpuBufferSlice) {
				return strippedVal;
			}
		}
		String stripped = stripIrisPrefix(name);
		GpuBufferSlice fallback = switch (stripped) {
			case "Projection" -> RenderSystem.getProjectionMatrixBuffer();
			case "Fog" -> RenderSystem.getShaderFog();
			case "Globals" -> {
				var g = RenderSystem.getGlobalSettingsUniform();
				yield g != null ? g.slice() : null;
			}
			case "Lighting" -> RenderSystem.getShaderLights();
			default -> null;
		};
		return fallback != null ? fallback : owner.getDummyUboSlice();
	}

	private TextureViewAndSampler resolveSampler(
		VulkanSpvCompiler.ReflectedBinding binding,
		@Nullable Map<String, Object> frontendUniforms,
		ImmutableSet<Integer> colorFlipped,
		ImmutableSet<Integer> shadowFlipped,
		boolean writeAltForWorld
	) {
		String n = binding.name();
		VulkanTextureHelper tex = owner.getTextures();

		// 0. Custom storage images exposed as samplers (e.g. voxel_sampler, light_sampler_a/b, radiosity_indirect)
		TextureViewAndSampler customImg = owner.getCustomImageSampler(n);
		if (customImg != null) {
			return customImg;
		}

		// 1. Custom textures override standard sampler names when declared for this stage
		//    (stage overrides for colortexN deactivate once colortexN has been flipped in this stage,
		//    matching ProgramSamplers.CustomTextureSamplerInterceptor)
		boolean stageOverrideActive = !deactivatedStageOverrides.contains(n);
		TextureViewAndSampler custom = tex.getCustomTexture(textureStage, n, stageOverrideActive);
		if (custom != null) {
			return custom;
		}

		// 2. Vanilla pass samplers (Sampler0/1/2, gtexture, lightmap, iris_overlay, glintTexture)
		// In gbuffers/shadow passes (!fullscreenPass), gcolor and colortex0 are legacy aliases for
		// the active albedo texture (Sampler0 / ALBEDO_TEXTURE_UNIT), matching ShaderSamplers.java.
		if (!fullscreenPass && !dhPass && ("gcolor".equals(n) || "colortex0".equals(n))) {
			if (!hasUvAttribute) {
				return tex.whitePixel;
			}
			Object s0 = frontendUniforms != null ? frontendUniforms.get("Sampler0") : null;
			return s0 instanceof TextureViewAndSampler pair ? pair : tex.whitePixel;
		}
		if (dhPass && ("gcolor".equals(n) || (dhGbufferFallback && "colortex0".equals(n)))) {
			return tex.whitePixel;
		}
		switch (n) {
			case "Sampler0", "gtexture", "tex", "texture" -> {
				if (!hasUvAttribute && !fullscreenPass) {
					return tex.whitePixel;
				}
				Object s0 = frontendUniforms != null ? frontendUniforms.get("Sampler0") : null;
				if (s0 instanceof TextureViewAndSampler pair) {
					return pair;
				}
				if (fullscreenPass) {
					return owner.getRenderTargets().getOrCreate(0).sampled(colorFlipped.contains(0));
				}
				return tex.whitePixel;
			}
			case "Sampler1", "iris_overlay" -> {
				Object s1 = frontendUniforms != null ? frontendUniforms.get("Sampler1") : null;
				return s1 instanceof TextureViewAndSampler pair ? pair : tex.whitePixel;
			}
			case "Sampler2", "lightmap" -> {
				Object s2 = frontendUniforms != null ? frontendUniforms.get("Sampler2") : null;
				if (s2 instanceof TextureViewAndSampler pair) {
					return pair;
				}
				GpuTextureView lm = Minecraft.getInstance().gameRenderer.lightmap();
				return lm != null ? new TextureViewAndSampler(lm, owner.getSamplers().linearClamp) : tex.whitePixel;
			}
			case "glintTexture" -> {
				return resolveGlintTexture(tex);
			}
			case "normals", "specular" -> {
				boolean isNormal = "normals".equals(n);
				if (dhPass) {
					return isNormal ? tex.flatNormalPixel : tex.zeroSpecularPixel;
				}
				if (!fullscreenPass) {
					Object s0 = frontendUniforms != null ? frontendUniforms.get("Sampler0") : null;
					if (s0 == null && frontendUniforms != null) {
						s0 = frontendUniforms.get("u_BlockTex");
					}
					GpuTextureView albedoView = null;
					com.mojang.renderpearl.api.textures.GpuSampler albedoSampler = owner.getSamplers().nearestClamp;
					if (s0 instanceof TextureViewAndSampler pair) {
						albedoView = pair.view();
						albedoSampler = pair.sampler();
					} else {
						albedoView = VulkanWorldRenderingPipeline.getActiveAlbedoView();
					}
					if (albedoView != null) {
						PBRTextureHolder holder = PBRTextureManager.INSTANCE.getOrLoadVulkanHolder(albedoView);
						if (holder != null) {
							TextureHandle handle = isNormal ? holder.normalTexture() : holder.specularTexture();
							if (handle != null && handle.textureView() != null) {
								return new TextureViewAndSampler(handle.textureView(), albedoSampler);
							}
						}
					}
				}
				return isNormal ? tex.flatNormalPixel : tex.zeroSpecularPixel;
			}
			case "noisetex" -> {
				return tex.noiseTexture;
			}
			case "WaterMaskSampler" -> {
				Object wm = frontendUniforms != null ? frontendUniforms.get("WaterMaskSampler") : null;
				return wm instanceof TextureViewAndSampler pair ? pair : tex.blackPixel;
			}
			default -> {
			}
		}

		// 3. Depth buffers (depthtex0..2, gdepthtex)
		if ("depthtex0".equals(n) || "gdepthtex".equals(n)) {
			if ((!fullscreenPass && !shadowPass && !dhPass) || dhGbufferFallback) {
				// Avoid Vulkan hazard sampling mainDepth while it is attached as active depth attachment
				return owner.isBeforeTranslucent() ? tex.depthZeroFallback : owner.getRenderTargets().getDepthTex1Sampled();
			}
			return owner.getRenderTargets().getDepthTex0Sampled();
		}
		if ("depthtex1".equals(n)) {
			return owner.getRenderTargets().getDepthTex1Sampled();
		}
		if ("depthtex2".equals(n)) {
			return owner.getRenderTargets().getDepthTex2Sampled();
		}

		// 4. Shadow depth samplers
		VulkanShadowRenderTargets srt = owner.getShadowRenderTargets();
		boolean canSampleShadow = srt != null && !shadowPass;
		if ("shadowtex0".equals(n) || "shadowtex0HW".equals(n) || "watershadow".equals(n)) {
			if (!canSampleShadow) {
				return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
			}
			return srt.getDepthSampled(0, binding.isShadowSampler());
		}
		if ("shadow".equals(n)) {
			if (!canSampleShadow) {
				return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
			}
			int depthIdx = usesWaterShadow ? 1 : 0;
			return srt.getDepthSampled(depthIdx, binding.isShadowSampler());
		}
		if ("shadowtex1".equals(n) || "shadowtex1HW".equals(n)) {
			if (!canSampleShadow) {
				return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
			}
			return srt.getDepthSampled(1, binding.isShadowSampler());
		}

		// 5. Shadow color samplers (shadowcolor, shadowcolor0..7)
		if ("shadowcolor".equals(n) || n.startsWith("shadowcolor")) {
			int idx = "shadowcolor".equals(n) ? 0 : parseTrailingIndex(n, "shadowcolor");
			if (idx >= 0 && idx < VulkanShadowRenderTargets.MAX_SHADOW_COLOR && srt != null) {
				boolean alt = shadowFlipped.contains(idx);
				if (shadowPass && idx < writesToBufferMask.length && writesToBufferMask[idx]) {
					alt = !alt;
				}
				return srt.getOrCreateColor(idx).sampled(alt);
			}
			return tex.whitePixel;
		}

		// 6. Color render targets (colortex0..15 + legacy aliases)
		int colortexIdx = parseColortexIndex(n);
		if (colortexIdx >= 0 && colortexIdx < VulkanRenderTargets.MAX_TARGETS) {
			if (!fullscreenPass && !shadowPass && !dhPass && colortexIdx < 4 && !hasUvAttribute) {
				return tex.whitePixel;
			}
			boolean alt = colorFlipped.contains(colortexIdx);
			if (!fullscreenPass && !shadowPass && writesToBufferMask[colortexIdx]) {
				// Prevent simultaneous read/write on the same attachment in Vulkan
				alt = !alt;
			}
			return owner.getRenderTargets().getOrCreate(colortexIdx).sampled(alt);
		}

		// 7. Distant Horizons / Farlands depth buffers (Reverse-Z) & shadow placeholders (Forward-Z)
		if ("dhDepthTex".equals(n) || "dhDepthTex0".equals(n)) {
			if (dhPass) {
				// dhDepthTex0 is currently attached as depth target; read pre-translucent copy or far-plane fallback
				TextureViewAndSampler dh1 = owner.getRenderTargets().getDhDepthTex1Sampled();
				return dh1 != null ? dh1 : tex.depthZeroFallback;
			}
			TextureViewAndSampler dh0 = owner.getRenderTargets().getDhDepthTex0Sampled();
			return dh0 != null ? dh0 : tex.depthZeroFallback;
		}
		if ("dhDepthTex1".equals(n)) {
			TextureViewAndSampler dh1 = owner.getRenderTargets().getDhDepthTex1Sampled();
			return dh1 != null ? dh1 : tex.depthZeroFallback;
		}
		if (n.startsWith("shadowtex0DH") || n.startsWith("shadowtex1DH")) {
			return binding.isShadowSampler() ? tex.depthOneCompareFallback : tex.depthOneFallback;
		}

		// 8. Any other frontend-bound sampler or safe fallback
		if (frontendUniforms != null) {
			Object other = frontendUniforms.get(n);
			if (other instanceof TextureViewAndSampler pair) {
				return pair;
			}
		}
		return binding.isShadowSampler() ? tex.depthOneCompareFallback
			: (binding.isDepthTexture() ? tex.depthOneFallback : tex.blackPixel);
	}

	private TextureViewAndSampler resolveGlintTexture(VulkanTextureHelper tex) {
		if (shaderKey != null && shaderKey.isGlint() && shaderKey.getVertexFormat().contains("UV1")) {
			var loc = (shaderKey == ShaderKey.ENTITIES_CUTOUT_GLINT_ARMOR
				|| shaderKey == ShaderKey.HAND_CUTOUT_GLINT_ARMOR
				|| shaderKey == ShaderKey.HAND_TRANSLUCENT_GLINT_ARMOR)
				? ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR
				: ItemFeatureRenderer.ENCHANTED_GLINT_ITEM;
			TextureHandle handle = Minecraft.getInstance().getTextureManager().getTexture(loc);
			if (handle != null && handle.textureView() != null && handle.sampler() != null) {
				return new TextureViewAndSampler(handle.textureView(), handle.sampler());
			}
		}
		return tex.whitePixel;
	}

	private static String stripIrisPrefix(String name) {
		return name.startsWith("iris_") ? name.substring(5) : name;
	}

	private static int parseColortexIndex(String name) {
		return parseColortexIndexStatic(name);
	}

	static int parseColortexIndexStatic(String name) {
		Integer legacy = LEGACY_COLORTEX.get(name);
		if (legacy != null) {
			return legacy;
		}
		if (name.startsWith("colortex")) {
			return parseTrailingIndex(name, "colortex");
		}
		return -1;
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
		for (VulkanRenderPipeline p : worldPipelines.values()) {
			if (!p.isClosed()) {
				p.close();
			}
		}
		worldPipelines.clear();
		for (VulkanRenderPipeline p : fullscreenPipelines.values()) {
			if (!p.isClosed()) {
				p.close();
			}
		}
		fullscreenPipelines.clear();
		for (VulkanRenderPipeline p : dhPipelines.values()) {
			if (!p.isClosed()) {
				p.close();
			}
		}
		dhPipelines.clear();
		for (CompiledVariant variant : specializedVariants.values()) {
			variant.close();
		}
		specializedVariants.clear();
		vertexStage.close();
		fragmentStage.close();
	}
}
