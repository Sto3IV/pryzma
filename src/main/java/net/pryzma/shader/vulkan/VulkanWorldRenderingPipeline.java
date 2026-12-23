package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Ints;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.dimension.DimensionType;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gui.option.ShaderVideoSettings;
import net.pryzma.shader.gl.buffer.BuiltShaderStorageInfo;
import net.pryzma.shader.shaderpack.ImageInformation;
import net.pryzma.shader.shaderpack.materialmap.BlockMaterialMapping;
import net.pryzma.shader.shaderpack.materialmap.WorldRenderingSettings;
import net.pryzma.shader.features.FeatureFlags;
import net.pryzma.shader.gl.blending.AlphaTest;
import net.pryzma.shader.gl.blending.BlendModeOverride;
import net.pryzma.shader.gl.blending.BufferBlendOverride;
import net.pryzma.shader.gl.state.FogMode;
import net.pryzma.shader.gl.state.ShaderAttributeInputs;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.helpers.OptionalBoolean;
import net.pryzma.shader.helpers.Tri;
import net.pryzma.shader.layer.GbufferPrograms;
import net.pryzma.shader.mixin.LevelRendererAccessor;
import net.pryzma.shader.pathways.HorizonRenderer;
import net.pryzma.shader.pipeline.WorldRenderingPhase;
import net.pryzma.shader.pipeline.WorldRenderingPipeline;
import net.pryzma.shader.pipeline.fallback.ShaderSynthesizer;
import net.pryzma.shader.pipeline.programs.ShaderKey;
import net.pryzma.shader.pipeline.transform.PatchShaderType;
import net.pryzma.shader.pipeline.transform.ShaderPrinter;
import net.pryzma.shader.pipeline.transform.TransformPatcher;
import net.pryzma.shader.shaderpack.ShaderPack;
import net.pryzma.shader.shaderpack.loading.ProgramArrayId;
import net.pryzma.shader.shaderpack.loading.ProgramId;
import net.pryzma.shader.shaderpack.programs.ComputeSource;
import net.pryzma.shader.shaderpack.programs.ProgramFallbackResolver;
import net.pryzma.shader.shaderpack.programs.ProgramSet;
import net.pryzma.shader.shaderpack.programs.ProgramSource;
import net.pryzma.shader.shaderpack.properties.CloudSetting;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.properties.PackRenderTargetDirectives;
import net.pryzma.shader.shaderpack.properties.PackShadowDirectives;
import net.pryzma.shader.shaderpack.properties.ParticleRenderingSettings;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import net.pryzma.shader.targets.BufferFlipper;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.CommonUniforms;
import net.pryzma.shader.uniforms.FrameUpdateNotifier;
import net.pryzma.shader.uniforms.VanillaUniforms;
import net.pryzma.shader.uniforms.builtin.BuiltinReplacementUniforms;
import net.pryzma.shader.uniforms.custom.CustomUniforms;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Native Vulkan implementation of {@link WorldRenderingPipeline} for Minecraft 26.4 RenderPearl.
 * Keeps the OpenGL {@code ShadedWorldRenderingPipeline} completely untouched while executing
 * shadow, gbuffers, begin, prepare, deferred, composite, shadowcomp, and final stages via SPIR-V.
 */
public final class VulkanWorldRenderingPipeline implements WorldRenderingPipeline {
	@Nullable
	private static volatile GpuTextureView activeAlbedoView;

	private final ShaderPack pack;
	private final ProgramSet programSet;
	private final PackDirectives packDirectives;
	private final PackShadowDirectives shadowDirectives;
	private final ProgramFallbackResolver resolver;
	private final FrameUpdateNotifier updateNotifier;
	private final CustomUniforms customUniforms;
	private final Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> customTextureMap;

	private final VulkanSamplerPool samplers;
	private final VulkanTextureHelper textures;
	private final VulkanRenderTargets renderTargets;
	@Nullable
	private VulkanShadowRenderTargets shadowRenderTargets;
	private final VulkanComputeProgram.StorageDescriptorPool storageDescriptorPool;
	private final List<VulkanStorageImage> customImages = new ArrayList<>();
	private final List<VulkanStorageImage> clearableCustomImages = new ArrayList<>();
	private final Map<String, VulkanStorageImage> customImagesByName = new java.util.HashMap<>();
	private final Map<String, VulkanStorageImage> customImagesBySampler = new java.util.HashMap<>();
	private final Map<String, String> imageFormatQualifiers = new java.util.HashMap<>();
	private final Int2ObjectMap<VulkanStorageBuffer> storageBuffers = new Int2ObjectOpenHashMap<>();
	private final VulkanStorageBuffer dummyStorageBuffer;
	private final VulkanFullscreenRenderer fullscreenRenderer;

	private final VulkanComputeProgram[] setupComputes;
	private final VulkanComputeProgram[] shadowComputes;
	private final VulkanFullscreenRenderer.CompositeStage beginStage;
	private final VulkanFullscreenRenderer.CompositeStage prepareStage;
	private final VulkanFullscreenRenderer.CompositeStage deferredStage;
	private final VulkanFullscreenRenderer.CompositeStage compositeStage;
	@Nullable
	private final VulkanFullscreenRenderer.CompositeStage shadowCompStage;
	@Nullable
	private final VulkanShaderProgram finalProgram;
	private final ImmutableSet<Integer> finalMipmappedBuffers;
	private final int totalComputePrograms;
	@Nullable
	private final VulkanShadowRenderer shadowRenderer;
	private final HorizonRenderer horizonRenderer;
	private boolean needsSetupRun = true;

	private final ImmutableSet<Integer> flippedBeforeShadow;
	private final ImmutableSet<Integer> flippedAfterPrepare;
	private final ImmutableSet<Integer> flippedAfterTranslucent;
	private final ImmutableSet<Integer> flippedFinal;
	private final ImmutableSet<Integer> shadowFlippedFinal;
	private final IntList buffersToClear;

	private final EnumMap<ShaderKey, VulkanShaderProgram> shaderPrograms = new EnumMap<>(ShaderKey.class);
	private final GpuBuffer dummyUboBuffer;
	private final GpuBuffer dummyTexelBuffer;

	private final boolean shouldRenderUnderwaterOverlay;
	private final boolean shouldRenderVignette;
	private final boolean shouldWriteRainAndSnowToDepthBuffer;
	private final boolean oldLighting;
	private final CloudSetting cloudSetting;
	private final boolean shouldRenderSun;
	private final boolean shouldRenderWeather;
	private final boolean shouldRenderWeatherParticles;
	private final boolean shouldRenderMoon;
	private final boolean shouldRenderStars;
	private final boolean shouldRenderSkyDisc;
	private final boolean skipAllRendering;
	private final boolean frustumCulling;
	private final boolean occlusionCulling;
	private final ParticleRenderingSettings particleRenderingSettings;
	private final float sunPathRotation;
	private final OptionalInt forcedShadowRenderDistanceChunks;

	private boolean initializedBlockIds;
	private boolean isRenderingWorld;
	private boolean isMainBound = true;
	private boolean isBeforeTranslucent = true;
	private WorldRenderingPhase phase = WorldRenderingPhase.NONE;
	@Nullable
	private WorldRenderingPhase overridePhase;
	private long frameCounter = 0L;
	private boolean destroyed;

	public VulkanWorldRenderingPipeline(ProgramSet programSet) {
		long initStartNs = System.nanoTime();
		int cacheHitsBefore = VulkanSpirvCache.getSessionHits();
		int cacheMissesBefore = VulkanSpirvCache.getSessionMisses();

		ShaderPrinter.resetPrintState();
		this.programSet = programSet;
		this.pack = programSet.getPack();
		this.packDirectives = programSet.getPackDirectives();
		this.shadowDirectives = packDirectives.getShadowDirectives();
		this.resolver = new ProgramFallbackResolver(programSet);
		this.updateNotifier = new FrameUpdateNotifier();
		this.customTextureMap = packDirectives.getTextureMap();

		this.shouldRenderUnderwaterOverlay = packDirectives.underwaterOverlay();
		this.shouldRenderVignette = packDirectives.vignette();
		this.shouldWriteRainAndSnowToDepthBuffer = packDirectives.rainDepth();
		this.oldLighting = packDirectives.isOldLighting();
		this.cloudSetting = packDirectives.getCloudSetting();
		this.shouldRenderSun = packDirectives.shouldRenderSun();
		this.shouldRenderWeather = packDirectives.shouldRenderWeather();
		this.shouldRenderWeatherParticles = packDirectives.shouldRenderWeatherParticles();
		this.shouldRenderMoon = packDirectives.shouldRenderMoon();
		this.shouldRenderStars = packDirectives.shouldRenderStars();
		this.shouldRenderSkyDisc = packDirectives.shouldRenderSkyDisc();
		this.skipAllRendering = packDirectives.skipAllRendering();
		this.frustumCulling = packDirectives.shouldUseFrustumCulling();
		this.occlusionCulling = packDirectives.shouldUseOcclusionCulling();
		this.sunPathRotation = packDirectives.getSunPathRotation();

		if (packDirectives.getParticleRenderingSettings() != ParticleRenderingSettings.UNSET) {
			this.particleRenderingSettings = packDirectives.getParticleRenderingSettings();
		} else if (programSet.getComposite(ProgramArrayId.Deferred).length > 0 && !packDirectives.shouldUseSeparateEntityDraws()) {
			this.particleRenderingSettings = ParticleRenderingSettings.AFTER;
		} else {
			this.particleRenderingSettings = ParticleRenderingSettings.MIXED;
		}

		if (shadowDirectives.isDistanceRenderMulExplicit()) {
			if (shadowDirectives.getDistanceRenderMul() >= 0.0) {
				forcedShadowRenderDistanceChunks = OptionalInt.of(((int) (shadowDirectives.getDistance() * shadowDirectives.getDistanceRenderMul()) + 15) / 16);
			} else {
				forcedShadowRenderDistanceChunks = OptionalInt.of(-1);
			}
		} else {
			forcedShadowRenderDistanceChunks = OptionalInt.empty();
		}

		ByteBuffer zeroBuf = MemoryUtil.memCalloc(512);
		try {
			this.dummyUboBuffer = RenderSystem.getDevice().createBuffer(
				() -> "pryzma_vk_dummy_ubo", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, zeroBuf
			);
			zeroBuf.rewind();
			this.dummyTexelBuffer = RenderSystem.getDevice().createBuffer(
				() -> "pryzma_vk_dummy_texel", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST, zeroBuf
			);
		} finally {
			MemoryUtil.memFree(zeroBuf);
		}

		this.samplers = new VulkanSamplerPool();
		this.textures = new VulkanTextureHelper(
			samplers,
			packDirectives,
			pack.getCustomTextureDataMap(),
			pack.getExtendedCustomTextureDataMap(),
			pack.getCustomNoiseTexture()
		);

		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		Set<Integer> mipmappedTargets = collectMipmappedTargets(programSet);
		this.renderTargets = new VulkanRenderTargets(main, packDirectives, samplers, mipmappedTargets);
		this.buffersToClear = packDirectives.getRenderTargetDirectives().getBuffersToBeCleared();
		this.storageDescriptorPool = new VulkanComputeProgram.StorageDescriptorPool(PrVk.device());
		this.dummyStorageBuffer = new VulkanStorageBuffer(-1, new BuiltShaderStorageInfo(256L, false, 0.0f, 0.0f, null), 1, 1);

		// Allocate custom storage images (image.*) and SSBOs (bufferObject.*)
		for (ImageInformation info : pack.getExtendedCustomImages()) {
			VulkanStorageImage img = VulkanStorageImage.createCustomImage(info, main.width, main.height, textures.getProxyBackingTexture());
			customImages.add(img);
			customImagesByName.put(info.name(), img);
			if (info.samplerName() != null && !info.samplerName().isEmpty()) {
				customImagesBySampler.put(info.samplerName(), img);
			}
			if (img.shouldClear()) {
				clearableCustomImages.add(img);
			}
			imageFormatQualifiers.put(info.name(), VulkanGlslTransformer.glslImageFormatQualifier(info.internalTextureFormat()));
		}
		Map<Integer, PackRenderTargetDirectives.RenderTargetSettings> rtSettings = packDirectives.getRenderTargetDirectives().getRenderTargetSettings();
		for (int i = 0; i < VulkanRenderTargets.MAX_TARGETS; i++) {
			PackRenderTargetDirectives.RenderTargetSettings st = rtSettings.get(i);
			if (st != null) {
				imageFormatQualifiers.put("colorimg" + i, VulkanGlslTransformer.glslImageFormatQualifier(st.getInternalFormat()));
			}
		}
		shadowDirectives.getColorSamplingSettings().forEach((idx, st) -> {
			if (st != null) {
				imageFormatQualifiers.put("shadowcolorimg" + idx, VulkanGlslTransformer.glslImageFormatQualifier(st.getFormat()));
			}
		});
		if (!pack.getBufferObjects().isEmpty()) {
			pack.getBufferObjects().forEach((idx, info) -> {
				if (info != null) {
					storageBuffers.put(idx, new VulkanStorageBuffer(idx, info, main.width, main.height));
				}
			});
		}

		this.customUniforms = pack.customUniforms.build(
			holder -> CommonUniforms.addNonDynamicUniforms(holder, pack.getIdMap(), packDirectives, this.updateNotifier)
		);

		this.fullscreenRenderer = new VulkanFullscreenRenderer(this);

		if (shadowDirectives.isShadowEnabled() == OptionalBoolean.TRUE) {
			getOrCreateShadowRenderTargets();
		}

		BufferFlipper flipper = new BufferFlipper();
		this.beginStage = new VulkanFullscreenRenderer.CompositeStage(
			fullscreenRenderer, this, packDirectives,
			programSet.getComposite(ProgramArrayId.Begin),
			programSet.getCompute(ProgramArrayId.Begin),
			flipper, TextureStage.BEGIN, packDirectives.getExplicitFlips("begin_pre"),
			updateNotifier, customUniforms, false
		);
		this.flippedBeforeShadow = flipper.snapshot();

		this.prepareStage = new VulkanFullscreenRenderer.CompositeStage(
			fullscreenRenderer, this, packDirectives,
			programSet.getComposite(ProgramArrayId.Prepare),
			programSet.getCompute(ProgramArrayId.Prepare),
			flipper, TextureStage.PREPARE, packDirectives.getExplicitFlips("prepare_pre"),
			updateNotifier, customUniforms, false
		);
		this.flippedAfterPrepare = flipper.snapshot();

		this.deferredStage = new VulkanFullscreenRenderer.CompositeStage(
			fullscreenRenderer, this, packDirectives,
			programSet.getComposite(ProgramArrayId.Deferred),
			programSet.getCompute(ProgramArrayId.Deferred),
			flipper, TextureStage.DEFERRED, packDirectives.getExplicitFlips("deferred_pre"),
			updateNotifier, customUniforms, false
		);
		this.flippedAfterTranslucent = flipper.snapshot();

		this.compositeStage = new VulkanFullscreenRenderer.CompositeStage(
			fullscreenRenderer, this, packDirectives,
			programSet.getComposite(ProgramArrayId.Composite),
			programSet.getCompute(ProgramArrayId.Composite),
			flipper, TextureStage.COMPOSITE_AND_FINAL, packDirectives.getExplicitFlips("composite_pre"),
			updateNotifier, customUniforms, false
		);
		this.flippedFinal = flipper.snapshot();

		Optional<ProgramSource> finalSrc = programSet.get(ProgramId.Final);
		this.finalMipmappedBuffers = finalSrc.map(s -> s.getDirectives().getMipmappedBuffers()).orElse(ImmutableSet.of());
		this.finalProgram = fullscreenRenderer.compileFinalProgram(
			finalSrc.orElse(null),
			compositeStage.getFlippedAtLeastOnceFinal(),
			updateNotifier,
			customUniforms
		);

		this.setupComputes = compileStandaloneComputes(programSet.getSetup(), TextureStage.SETUP);
		this.shadowComputes = compileStandaloneComputes(programSet.getShadowCompute(), TextureStage.GBUFFERS_AND_SHADOW);

		// Determine if shadows are actually used by any fullscreen, compute, or gbuffer shader
		boolean packUsesShadows = this.shadowRenderTargets != null
			|| beginStage.hasShadowSamplers()
			|| prepareStage.hasShadowSamplers()
			|| deferredStage.hasShadowSamplers()
			|| compositeStage.hasShadowSamplers()
			|| (finalProgram != null && finalProgram.hasShadowSamplers())
			|| shadowComputes.length > 0
			|| hasAnyComputeShadowSampler(setupComputes)
			|| resolver.resolve(ProgramId.Shadow).isPresent()
			|| resolver.resolve(ProgramId.ShadowSolid).isPresent();

		if (packUsesShadows && shadowDirectives.isShadowEnabled() != OptionalBoolean.FALSE) {
			getOrCreateShadowRenderTargets();
			BufferFlipper shadowFlipper = new BufferFlipper();
			this.shadowCompStage = new VulkanFullscreenRenderer.CompositeStage(
				fullscreenRenderer, this, packDirectives,
				programSet.getComposite(ProgramArrayId.ShadowComposite),
				programSet.getCompute(ProgramArrayId.ShadowComposite),
				shadowFlipper, TextureStage.SHADOWCOMP, packDirectives.getExplicitFlips("shadowcomp_pre"),
				updateNotifier, customUniforms, true
			);
			this.shadowFlippedFinal = shadowFlipper.snapshot();
			this.shadowRenderer = new VulkanShadowRenderer(this, packDirectives, this.shadowRenderTargets, this.shadowCompStage);
		} else {
			this.shadowCompStage = null;
			this.shadowFlippedFinal = ImmutableSet.of();
			this.shadowRenderer = null;
		}

		this.totalComputePrograms = setupComputes.length
			+ shadowComputes.length
			+ beginStage.getComputeCount()
			+ prepareStage.getComputeCount()
			+ deferredStage.getComputeCount()
			+ compositeStage.getComputeCount()
			+ (shadowCompStage != null ? shadowCompStage.getComputeCount() : 0);

		this.horizonRenderer = new HorizonRenderer();

		WorldRenderingSettings.INSTANCE.setEntityIds(pack.getIdMap().getEntityIdMap());
		WorldRenderingSettings.INSTANCE.setItemIds(pack.getIdMap().getItemIdMap());
		WorldRenderingSettings.INSTANCE.setAmbientOcclusionLevel(packDirectives.getAmbientOcclusionLevel());
		WorldRenderingSettings.INSTANCE.setDisableDirectionalShading(shouldDisableDirectionalShading());
		WorldRenderingSettings.INSTANCE.setUseSeparateAo(packDirectives.shouldUseSeparateAo());
		WorldRenderingSettings.INSTANCE.setVoxelizeLightBlocks(packDirectives.shouldVoxelizeLightBlocks());
		WorldRenderingSettings.INSTANCE.setSeparateEntityDraws(packDirectives.shouldUseSeparateEntityDraws());
		WorldRenderingSettings.INSTANCE.setUseExtendedVertexFormat(true);

		long initMs = (System.nanoTime() - initStartNs) / 1_000_000L;
		int hits = VulkanSpirvCache.getSessionHits() - cacheHitsBefore;
		int misses = VulkanSpirvCache.getSessionMisses() - cacheMissesBefore;
		PryzmaShaders.logger.info(
			"[Vulkan] Initialized VulkanWorldRenderingPipeline in {} ms (SPIR-V cache: hits={}, misses={}, shadows={}, mipmaps={}, computes={}, customImages={}, ssbos={})",
			initMs, hits, misses, this.shadowRenderer != null, mipmappedTargets.size(), totalComputePrograms, customImages.size(), storageBuffers.size()
		);
	}

	private static Set<Integer> collectMipmappedTargets(ProgramSet programSet) {
		Set<Integer> result = new java.util.HashSet<>();
		for (ProgramArrayId arrId : new ProgramArrayId[]{
			ProgramArrayId.Begin, ProgramArrayId.Prepare, ProgramArrayId.Deferred, ProgramArrayId.Composite
		}) {
			ProgramSource[] srcs = programSet.getComposite(arrId);
			if (srcs == null) continue;
			for (ProgramSource src : srcs) {
				if (src != null && src.isValid()) {
					result.addAll(src.getDirectives().getMipmappedBuffers());
				}
			}
		}
		programSet.get(ProgramId.Final).ifPresent(src -> result.addAll(src.getDirectives().getMipmappedBuffers()));
		return result;
	}

	private VulkanComputeProgram[] compileStandaloneComputes(@Nullable ComputeSource[] sources, TextureStage stage) {
		if (sources == null || sources.length == 0) {
			return new VulkanComputeProgram[0];
		}
		List<VulkanComputeProgram> list = new ArrayList<>();
		for (ComputeSource src : sources) {
			if (src != null && src.isValid()) {
				list.add(new VulkanComputeProgram(src, this, stage, ImmutableSet.of(), updateNotifier, customUniforms));
			}
		}
		return list.toArray(new VulkanComputeProgram[0]);
	}

	private static boolean hasAnyComputeShadowSampler(VulkanComputeProgram[] computes) {
		for (VulkanComputeProgram c : computes) {
			if (c.hasShadowSamplers()) {
				return true;
			}
		}
		return false;
	}

	public VulkanComputeProgram.StorageDescriptorPool getStorageDescriptorPool() {
		return storageDescriptorPool;
	}

	public Map<String, String> getImageFormatQualifiers() {
		return imageFormatQualifiers;
	}

	@Nullable
	public TextureViewAndSampler getCustomImageSampler(String samplerName) {
		VulkanStorageImage img = customImagesBySampler.get(samplerName);
		if (img == null) {
			return null;
		}
		return img.asSampled(img.isInteger() ? samplers.nearestClamp : samplers.linearClamp);
	}

	public long resolveStorageImageView(String imageName, ImmutableSet<Integer> colorFlipped, ImmutableSet<Integer> shadowFlipped) {
		VulkanStorageImage custom = customImagesByName.get(imageName);
		if (custom != null) {
			return custom.vkImageView();
		}
		if (imageName.startsWith("colorimg")) {
			try {
				int idx = Integer.parseInt(imageName.substring("colorimg".length()));
				if (idx >= 0 && idx < VulkanRenderTargets.MAX_TARGETS) {
					GpuTextureView v = renderTargets.getOrCreate(idx).view(colorFlipped.contains(idx));
					return ((VulkanGpuTextureView) v).vkImageView();
				}
			} catch (NumberFormatException ignored) {
			}
		}
		if (imageName.startsWith("shadowcolorimg") && shadowRenderTargets != null) {
			try {
				int idx = Integer.parseInt(imageName.substring("shadowcolorimg".length()));
				if (idx >= 0 && idx < VulkanShadowRenderTargets.MAX_SHADOW_COLOR) {
					GpuTextureView v = shadowRenderTargets.getOrCreateColor(idx).view(shadowFlipped.contains(idx));
					return ((VulkanGpuTextureView) v).vkImageView();
				}
			} catch (NumberFormatException ignored) {
			}
		}
		return ((VulkanGpuTextureView) textures.blackPixel.view()).vkImageView();
	}

	public VulkanStorageBuffer getStorageBufferOrDummy(int index) {
		VulkanStorageBuffer buf = storageBuffers.get(index);
		return buf != null ? buf : dummyStorageBuffer;
	}

	public void dispatchShadowComputes(int shadowResolution) {
		if (destroyed || shadowComputes.length == 0) {
			return;
		}
		for (VulkanComputeProgram c : shadowComputes) {
			c.dispatch(shadowResolution, shadowResolution, flippedBeforeShadow, shadowFlippedFinal);
		}
	}

	public static void setActiveAlbedoView(@Nullable GpuTextureView view) {
		activeAlbedoView = view;
	}

	@Nullable
	public static GpuTextureView getActiveAlbedoView() {
		return activeAlbedoView;
	}

	public ShaderPack getPack() {
		return pack;
	}

	public PackDirectives getPackDirectives() {
		return packDirectives;
	}

	public VulkanSamplerPool getSamplers() {
		return samplers;
	}

	public VulkanTextureHelper getTextures() {
		return textures;
	}

	public VulkanRenderTargets getRenderTargets() {
		return renderTargets;
	}

	@Nullable
	public VulkanShadowRenderTargets getShadowRenderTargets() {
		return shadowRenderTargets;
	}

	public VulkanShadowRenderTargets getOrCreateShadowRenderTargets() {
		if (this.shadowRenderTargets == null) {
			this.shadowRenderTargets = new VulkanShadowRenderTargets(shadowDirectives.getResolution(), shadowDirectives, samplers);
		}
		return this.shadowRenderTargets;
	}

	public GpuBufferSlice getDummyUboSlice() {
		return dummyUboBuffer.slice();
	}

	public GpuBufferSlice getDummyTexelBufferSlice() {
		return dummyTexelBuffer.slice();
	}

	public long getFrameCounter() {
		return frameCounter;
	}

	public int getTickCounter() {
		var level = Minecraft.getInstance().level;
		return level != null ? (int) level.getGameTime() : 0;
	}

	public boolean isBeforeTranslucent() {
		return isBeforeTranslucent;
	}

	public ImmutableSet<Integer> getFlippedBeforeShadow() {
		return flippedBeforeShadow;
	}

	public ImmutableSet<Integer> getActiveWorldFlipped() {
		return isBeforeTranslucent ? flippedAfterPrepare : flippedAfterTranslucent;
	}

	public ImmutableSet<Integer> getShadowFlipped() {
		return shadowFlippedFinal;
	}

	public boolean shouldOverrideShaders() {
		return !destroyed && isRenderingWorld && isMainBound;
	}

	public boolean isDestroyed() {
		return destroyed;
	}

	public Optional<ProgramSource> getDHTerrainShader() {
		return resolver.resolve(ProgramId.DhTerrain);
	}

	public Optional<ProgramSource> getDHWaterShader() {
		return resolver.resolve(ProgramId.DhWater);
	}

	public Optional<ProgramSource> resolveProgram(ProgramId id) {
		return resolver.resolve(id);
	}

	public CustomUniforms getCustomUniforms() {
		return customUniforms;
	}

	public ImmutableSet<Integer> getFlippedAfterPrepare() {
		return flippedAfterPrepare;
	}

	public ImmutableSet<Integer> getFlippedAfterTranslucent() {
		return flippedAfterTranslucent;
	}

	public boolean hasDistantSolidWork() {
		if (destroyed) {
			return false;
		}
		net.pryzma.farlands.client.FarlandsClient client = net.pryzma.farlands.client.FarlandsClient.peek();
		return client != null && client.hasShaderDistantWork() && !client.isGbufferFallbackMode();
	}

	public void renderDistantSolid() {
		if (destroyed) {
			return;
		}
		net.pryzma.farlands.client.FarlandsClient client = net.pryzma.farlands.client.FarlandsClient.peek();
		if (client != null) {
			client.irisPhase(1);
		}
	}

	public boolean skipAllRendering() {
		return skipAllRendering;
	}

	@Nullable
	public VulkanShaderProgram getOrCompileShader(ShaderKey key) {
		if (key == null || destroyed) {
			return null;
		}
		if (key.isShadow() && shadowRenderTargets == null) {
			return null;
		}
		VulkanShaderProgram existing = shaderPrograms.get(key);
		if (existing != null) {
			return existing;
		}
		VulkanShaderProgram compiled = compileShaderKey(key);
		shaderPrograms.put(key, compiled);
		return compiled;
	}

	private VulkanShaderProgram compileShaderKey(ShaderKey key) {
		Optional<ProgramSource> resolved = resolver.resolve(key.getProgram());
		boolean isShadow = key.isShadow();
		VertexFormat vertexFormat = key.getVertexFormat();
		VertexFormat formatHint = switch (key.getTerrainMode()) {
			case NONE -> vertexFormat;
			case MULTIDRAW -> DefaultVertexFormat.CHUNK_DATA_INSTANCED;
			case SEPARATE -> null;
		};

		if (resolved.isEmpty()) {
			ShaderAttributeInputs inputs = new ShaderAttributeInputs(
				vertexFormat, key.shouldIgnoreLightmap(), false, key.isGlint(), key.isText(), false
			);
			String vsh;
			String fsh;
			if (key == ShaderKey.CLOUDS && !isShadow) {
				// MC 26.4 clouds synthesize vertices in VS from gl_VertexID + CloudInfo/CloudFaces (no vertex buffer).
				String cloudVsh = "#version 120\nvarying vec4 pryzma_cloudColor;\nvoid main() {\n\tgl_Position = ftransform();\n\tpryzma_cloudColor = gl_Color;\n}\n";
				String cloudFsh = "#version 120\nvarying vec4 pryzma_cloudColor;\nvoid main() {\n\tgl_FragData[0] = pryzma_cloudColor;\n}\n";
				Map<PatchShaderType, String> cloudPatched = TransformPatcher.patchVanilla(
					key.getName() + "_fallback", cloudVsh, null, null, null, cloudFsh,
					key.getAlphaTest(), false, true, true, key.getTerrainMode(), inputs,
					customTextureMap, getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW)
				);
				vsh = cloudPatched.get(PatchShaderType.VERTEX);
				fsh = cloudPatched.get(PatchShaderType.FRAGMENT);
				formatHint = null;
			} else {
				boolean isLeash = vertexFormat == DefaultVertexFormat.POSITION_COLOR_LIGHTMAP;
				vsh = ShaderSynthesizer.vsh(true, key.getTerrainMode(), inputs, key.getFogMode(), key.hasDiffuseLighting(), isLeash);
				fsh = ShaderSynthesizer.fsh(inputs, key.getFogMode(), key.getAlphaTest(), key.isIntensity(), isLeash);
			}
			int[] drawBuffers = new int[]{0};
			if (isShadow) {
				getOrCreateShadowRenderTargets().getOrCreateColor(0);
			} else {
				renderTargets.getOrCreate(0);
			}
			return new VulkanShaderProgram(
				key.getName() + "_fallback",
				this,
				vsh,
				fsh,
				drawBuffers,
				key.getAlphaTest(),
				isShadow ? BlendModeOverride.OFF : null,
				List.of(),
				isShadow,
				false,
				TextureStage.GBUFFERS_AND_SHADOW,
				ImmutableSet.of(),
				key,
				formatHint,
				uniforms -> {
					CommonUniforms.addCommonUniforms(uniforms, pack.getIdMap(), packDirectives, updateNotifier, key.getFogMode());
					BuiltinReplacementUniforms.addBuiltinReplacementUniforms(uniforms);
					VanillaUniforms.addVanillaUniforms(uniforms);
				},
				null
			);
		}

		ProgramSource source = resolved.get();
		ProgramId programId = key.getProgram();
		AlphaTest alpha = source.getDirectives().getAlphaTestOverride().orElse(key.getAlphaTest());
		BlendModeOverride blendOverride = source.getDirectives().getBlendModeOverride().orElse(programId.getBlendModeOverride());
		boolean isLines = programId == ProgramId.Line && resolver.has(ProgramId.Line);
		ShaderAttributeInputs inputs = new ShaderAttributeInputs(
			vertexFormat, key.shouldIgnoreLightmap(), isLines, !isShadow && key.isGlint(), key.isText(), false
		);

		Map<PatchShaderType, String> transformed = TransformPatcher.patchVanilla(
			key.getName(),
			source.getVertexSource().orElseThrow(RuntimeException::new),
			source.getGeometrySource().orElse(null),
			null,
			null,
			source.getFragmentSource().orElseThrow(RuntimeException::new),
			alpha,
			isLines,
			key == ShaderKey.CLOUDS,
			true,
			key.getTerrainMode(),
			inputs,
			customTextureMap,
			getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW)
		);
		ShaderPrinter.printProgram(key.getName()).addSources(transformed).print();

		int[] drawBuffers;
		if (isShadow) {
			drawBuffers = source.getDirectives().hasUnknownDrawBuffers() ? new int[]{0, 1} : source.getDirectives().getDrawBuffers();
			if (drawBuffers == null || drawBuffers.length == 0) {
				drawBuffers = new int[]{0};
			}
			VulkanShadowRenderTargets srt = getOrCreateShadowRenderTargets();
			for (int buf : drawBuffers) {
				srt.getOrCreateColor(buf);
			}
		} else {
			drawBuffers = source.getDirectives().getDrawBuffers();
			if (drawBuffers == null || drawBuffers.length == 0) {
				drawBuffers = new int[]{0};
			}
			for (int buf : drawBuffers) {
				renderTargets.getOrCreate(buf);
			}
		}

		List<BufferBlendOverride> overrides = new ArrayList<>();
		int[] finalDrawBuffers = drawBuffers;
		source.getDirectives().getBufferBlendOverrides().forEach(info -> {
			int idx = Ints.indexOf(finalDrawBuffers, info.index());
			if (idx > -1) {
				overrides.add(new BufferBlendOverride(idx, info.blendMode()));
			}
		});

		return new VulkanShaderProgram(
			key.getName(),
			this,
			transformed.get(PatchShaderType.VERTEX),
			transformed.get(PatchShaderType.FRAGMENT),
			drawBuffers,
			alpha,
			blendOverride,
			overrides,
			isShadow,
			false,
			TextureStage.GBUFFERS_AND_SHADOW,
			ImmutableSet.of(),
			key,
			formatHint,
			uniforms -> {
				CommonUniforms.addCommonUniforms(uniforms, pack.getIdMap(), packDirectives, updateNotifier, FogMode.PER_VERTEX);
				BuiltinReplacementUniforms.addBuiltinReplacementUniforms(uniforms);
				VanillaUniforms.addVanillaUniforms(uniforms);
			},
			customUniforms
		);
	}

	private boolean lastMeshViewActive;

	@Override
	public void beginLevelRendering() {
		if (destroyed) {
			return;
		}
		net.pryzma.shader.pbr.texture.PBRTextureManager.INSTANCE.flushPendingVulkanLoads();
		isRenderingWorld = true;
		isMainBound = true;
		frameCounter++;

		if (!initializedBlockIds) {
			WorldRenderingSettings.INSTANCE.setBlockStateIds(
				BlockMaterialMapping.createBlockStateIdMap(pack.getIdMap().getBlockProperties(), pack.getIdMap().getTagEntries())
			);
			WorldRenderingSettings.INSTANCE.setBlockTypeIds(
				BlockMaterialMapping.createBlockTypeMap(pack.getIdMap().getBlockRenderTypeMap())
			);
			if (Minecraft.getInstance().levelExtractor != null) {
				Minecraft.getInstance().levelExtractor.allChanged();
			}
			initializedBlockIds = true;
		}

		if (shadowRenderTargets != null) {
			shadowRenderTargets.clearTargets();
		}

		updateNotifier.onNewFrame();
		customUniforms.update();

		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		if (renderTargets.resizeIfNeeded(main)) {
			for (VulkanStorageImage img : customImages) {
				img.resizeIfNeeded(main.width, main.height);
			}
			for (VulkanStorageBuffer buf : storageBuffers.values()) {
				buf.resizeIfNeeded(main.width, main.height);
			}
			needsSetupRun = true;
		}

		if (needsSetupRun) {
			needsSetupRun = false;
			for (VulkanComputeProgram setup : setupComputes) {
				setup.dispatch(main.width, main.height, flippedBeforeShadow, shadowFlippedFinal);
			}
		}

		for (VulkanStorageImage img : clearableCustomImages) {
			img.clear();
		}

		boolean meshNow = net.pryzma.shader.debug.PrMeshDebug.isMeshViewRequested();
		if (meshNow != this.lastMeshViewActive) {
			this.lastMeshViewActive = meshNow;
			renderTargets.requestFullClear();
		}

		Vector3d fog3 = CapturedRenderingState.INSTANCE.getFogColor();
		Vector4f fogColor = new Vector4f((float) fog3.x, (float) fog3.y, (float) fog3.z, 1.0F);
		renderTargets.clearColorTargets(fogColor);

		isBeforeTranslucent = true;
		beginStage.renderAll();

		setPhase(WorldRenderingPhase.SKY);
		var level = Minecraft.getInstance().level;
		if (level != null && shouldRenderSkyDisc) {
			DimensionType.Skybox skyType = level.dimensionType().skybox();
			if (skyType == DimensionType.Skybox.OVERWORLD || level.dimensionType().hasSkyLight()) {
				horizonRenderer.renderHorizon(
					CapturedRenderingState.INSTANCE.getGbufferModelView(),
					CapturedRenderingState.INSTANCE.getGbufferProjection(),
					fogColor
				);
			}
		}
	}

	@Override
	public void renderShadows(LevelRendererAccessor worldRenderer, Camera camera) {
		if (destroyed) {
			return;
		}
		if (shadowRenderer != null) {
			shadowRenderer.renderShadows(worldRenderer, camera);
		}
		renderTargets.invalidateAllMipmaps();
		prepareStage.renderAll();
	}

	@Override
	public void beginHand() {
		if (destroyed) {
			return;
		}
		renderTargets.copyPreHandDepth();
	}

	@Override
	public void beginTranslucents() {
		if (destroyed) {
			return;
		}
		setPhase(WorldRenderingPhase.NONE);
		isBeforeTranslucent = false;
		renderTargets.invalidateAllMipmaps();
		renderTargets.copyPreTranslucentDepth();
		deferredStage.renderAll();
		net.pryzma.farlands.client.FarlandsClient client = net.pryzma.farlands.client.FarlandsClient.peek();
		if (client != null && !client.isGbufferFallbackMode()) {
			client.irisPhase(2);
		}
	}

	@Override
	public void finalizeLevelRendering() {
		if (destroyed) {
			return;
		}
		isRenderingWorld = false;
		setPhase(WorldRenderingPhase.NONE);
		renderTargets.invalidateAllMipmaps();
		compositeStage.renderAll();
		fullscreenRenderer.renderFinalPass(finalProgram, finalMipmappedBuffers, flippedFinal, buffersToClear);
	}

	@Override
	public void finalizeGameRendering() {
		// No post-swapchain OpenGL color space conversion needed on Vulkan
	}

	@Override
	public void addDebugText(List<String> messages) {
		messages.add("");
		if (totalComputePrograms > 0 || !customImages.isEmpty()) {
			messages.add("[" + PryzmaShaders.MODNAME + "] Backend: Native Vulkan SPIR-V (compute=" + totalComputePrograms + ", images=" + customImages.size() + ")");
		} else {
			messages.add("[" + PryzmaShaders.MODNAME + "] Backend: Native Vulkan SPIR-V");
		}
		if (shadowRenderer != null) {
			shadowRenderer.addDebugText(messages);
		} else {
			messages.add("[" + PryzmaShaders.MODNAME + "] Shadow Maps (Vulkan): not used by shader pack");
		}
	}

	@Override
	public OptionalInt getForcedShadowRenderDistanceChunksForDisplay() {
		return forcedShadowRenderDistanceChunks;
	}

	@Override
	public Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> getTextureMap() {
		return customTextureMap;
	}

	@Override
	public Set<String> getTextureOverrides(TextureStage stage) {
		return textures.getStageOverrideNames(stage);
	}

	@Override
	public WorldRenderingPhase getPhase() {
		return overridePhase != null ? overridePhase : phase;
	}

	@Override
	public void setPhase(WorldRenderingPhase phase) {
		if (this.phase == phase) {
			return;
		}
		this.phase = phase;
		GbufferPrograms.runPhaseChangeNotifier();
	}

	@Override
	public void setOverridePhase(WorldRenderingPhase phase) {
		this.overridePhase = phase;
		GbufferPrograms.runPhaseChangeNotifier();
	}

	@Override
	public int getCurrentNormalTexture() {
		return 0;
	}

	@Override
	public int getCurrentSpecularTexture() {
		return 0;
	}

	@Override
	public void onSetShaderTexture(int id) {
	}

	@Override
	public void onSetAlbedoTex(GpuTextureView view) {
		activeAlbedoView = view;
	}

	@Override
	public FrameUpdateNotifier getFrameUpdateNotifier() {
		return updateNotifier;
	}

	@Override
	public boolean shouldDisableVanillaEntityShadows() {
		return shadowRenderer != null && ShaderVideoSettings.getOverriddenShadowDistance(ShaderVideoSettings.shadowDistance) > 0;
	}

	@Override
	public boolean shouldDisableDirectionalShading() {
		return !oldLighting;
	}

	@Override
	public boolean shouldDisableFrustumCulling() {
		return !frustumCulling;
	}

	@Override
	public boolean shouldDisableOcclusionCulling() {
		return !occlusionCulling;
	}

	@Override
	public CloudSetting getCloudSetting() {
		return cloudSetting;
	}

	@Override
	public boolean shouldRenderUnderwaterOverlay() {
		return shouldRenderUnderwaterOverlay;
	}

	@Override
	public boolean shouldRenderVignette() {
		return shouldRenderVignette;
	}

	@Override
	public boolean shouldRenderSun() {
		return shouldRenderSun;
	}

	@Override
	public boolean shouldRenderWeather() {
		return shouldRenderWeather;
	}

	@Override
	public boolean shouldRenderWeatherParticles() {
		return shouldRenderWeatherParticles;
	}

	@Override
	public boolean shouldRenderMoon() {
		return shouldRenderMoon;
	}

	@Override
	public boolean shouldRenderStars() {
		return shouldRenderStars;
	}

	@Override
	public boolean shouldRenderSkyDisc() {
		return shouldRenderSkyDisc;
	}

	@Override
	public boolean shouldWriteRainAndSnowToDepthBuffer() {
		return shouldWriteRainAndSnowToDepthBuffer;
	}

	@Override
	public ParticleRenderingSettings getParticleRenderingSettings() {
		return particleRenderingSettings;
	}

	@Override
	public boolean allowConcurrentCompute() {
		return false;
	}

	@Override
	public boolean hasFeature(FeatureFlags flag) {
		return flag.isUsable() && pack.hasFeature(flag);
	}

	@Override
	public float getSunPathRotation() {
		return sunPathRotation;
	}

	@Override
	public void setIsMainBound(boolean mainBound) {
		this.isMainBound = mainBound;
	}

	@Override
	public void destroy() {
		if (destroyed) {
			return;
		}
		destroyed = true;
		activeAlbedoView = null;

		for (VulkanShaderProgram prog : shaderPrograms.values()) {
			prog.close();
		}
		shaderPrograms.clear();

		if (finalProgram != null) {
			finalProgram.close();
		}
		if (shadowCompStage != null) {
			shadowCompStage.close();
		}
		if (shadowRenderer != null) {
			shadowRenderer.close();
		}
		for (VulkanComputeProgram c : setupComputes) {
			c.close();
		}
		for (VulkanComputeProgram c : shadowComputes) {
			c.close();
		}
		beginStage.close();
		prepareStage.close();
		deferredStage.close();
		compositeStage.close();
		fullscreenRenderer.close();
		horizonRenderer.destroy();

		for (VulkanStorageImage img : customImages) {
			img.close();
		}
		customImages.clear();
		clearableCustomImages.clear();
		customImagesByName.clear();
		customImagesBySampler.clear();
		for (VulkanStorageBuffer buf : storageBuffers.values()) {
			buf.close();
		}
		storageBuffers.clear();
		dummyStorageBuffer.close();
		storageDescriptorPool.close();

		if (shadowRenderTargets != null) {
			shadowRenderTargets.close();
			shadowRenderTargets = null;
		}
		renderTargets.close();
		textures.close();
		samplers.close();
		dummyUboBuffer.close();
		dummyTexelBuffer.close();
	}
}
