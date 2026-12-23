package net.pryzma.shader.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.pryzma.PryzmaConfig;
import net.pryzma.render.PrTextureFilter;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.ShaderRenderSystem;
import net.pryzma.shader.pathways.HandRenderer;
import net.pryzma.shader.pipeline.WorldRenderingPhase;
import net.pryzma.shader.pipeline.WorldRenderingPipeline;
import net.pryzma.shader.shadows.frustum.fallback.NonCullingFrustum;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.ShaderTimeUniforms;
import net.pryzma.shader.vertices.ImmediateState;
import net.pryzma.shader.vulkan.PrVk;
import net.pryzma.shader.vulkan.VulkanTerrainSampler;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL43C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.OptionalDouble;

@Mixin(LevelRenderer.class)
public class MixinLevelRenderer {
	@Shadow
	private net.minecraft.client.renderer.ViewArea viewArea;
	@Shadow
	@Final
	private LevelTargetBundle targets;
	@Shadow
	@Final
	private LevelRenderState levelRenderState;

	// Celian: Wait, why did changing render distance in-world throw NPE in ChunkSectionLayer.pipeline()?
	// Ranni: RenderPipelines.<clinit> reads LevelRenderer.OIT_COEFFICIENT_COUNT before RenderPipelines finishes initializing. Eagerly calling ChunkSectionLayer.values() in static init freezes SOLID.pipeline to null. Lazy-init forever.
	@Unique
	private static ChunkSectionLayer[] pryzma$chunkLayers;

	@Redirect(
		method = {"extractSectionDrawGroups", "prepareChunkRenders", "prepareChunkRendersIndirect"},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;values()[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"),
		require = 1
	)
	private static ChunkSectionLayer[] pryzma$cachedChunkSectionLayers() {
		ChunkSectionLayer[] layers = pryzma$chunkLayers;
		if (layers == null) {
			layers = ChunkSectionLayer.values();
			pryzma$chunkLayers = layers;
		}
		return layers;
	}

	@Unique
	private WorldRenderingPipeline pipeline;

	@Unique
	private GpuSampler pryzma$terrainSampler;

	@Unique
	private int pryzma$lastMinFilter = -1;

	@Unique
	private FilterMode pryzma$lastMagMode;

	@Unique
	private int pryzma$lastAniso = -1;

	@Unique
	private boolean pryzma$lastHasMips;

	@Unique
	private NonCullingFrustum overrideFrustum;

	@Unique
	private CameraRenderState currentCameraRenderState;


	@Inject(method = "repositionCamera", at = @At("HEAD"), cancellable = true)
	private void pryzma$guardRepositionCamera(CameraRenderState camera, CallbackInfo ci) {
		if (this.viewArea == null) {
			ci.cancel();
		}
	}

	@Inject(method = "blitSky", at = @At("HEAD"), cancellable = true)
	private void pryzma$skipBlitSkyWithShaders(CallbackInfo ci) {
		if (PryzmaShaders.isPackInUseQuick()) {
			ci.cancel();
		}
	}
	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void pryzma$setupPipeline(GraphicsResourceAllocator allocator, boolean tick,
									CameraRenderState cameraRenderState, GpuBufferSlice bufferSlice,
									boolean renderOutline, CallbackInfo ci) {
		if (this.viewArea == null) {
			ci.cancel();
			return;
		}
		if (!net.pryzma.shader.vulkan.PrVk.isShadersBackendSupported()) {
			pipeline = null;
			return;
		}
		ImmediateState.isRenderingLevel = true;
		this.currentCameraRenderState = cameraRenderState;
		ShaderTimeUniforms.updateTime();
		CapturedRenderingState.INSTANCE.setGbufferModelView(cameraRenderState.viewRotationMatrix);
		CapturedRenderingState.INSTANCE.setGbufferProjection(net.pryzma.shader.helpers.MatrixUtils.undoRevZ(cameraRenderState.projectionMatrix));
		CapturedRenderingState.INSTANCE.setTickDelta(cameraRenderState.cameraEntityPartialTicks);
		ClientLevel level = Minecraft.getInstance().level;
		float time = (float) (level != null ? level.getGameTime() : 0L) + cameraRenderState.cameraEntityPartialTicks;
		CapturedRenderingState.INSTANCE.setCloudTime(time * 0.03F);

		pipeline = PryzmaShaders.getPipelineManager().preparePipeline(PryzmaShaders.getCurrentDimension());

		if (pipeline.shouldDisableFrustumCulling()) {
			this.overrideFrustum = new NonCullingFrustum();
			this.overrideFrustum.prepare(cameraRenderState.pos.x, cameraRenderState.pos.y, cameraRenderState.pos.z);
			cameraRenderState.cullFrustum = overrideFrustum;
		} else {
			this.overrideFrustum = null;
		}

		if (net.pryzma.shader.gl.PrGl.isOpenGlActive()) {
			ShaderRenderSystem.backupAndDisableCullingState(pipeline.shouldDisableOcclusionCulling());

			if (PryzmaShaders.shouldActivateWireframe() && Minecraft.getInstance().isLocalServer()) {
				ShaderRenderSystem.setPolygonMode(GL43C.GL_LINE);
			}
		}

		pipeline.beginLevelRendering();
		pipeline.setPhase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "render", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;addMainPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Z)V"))
	private void pryzma$renderTerrainShadows(GraphicsResourceAllocator allocator, boolean tick,
											CameraRenderState cameraRenderState, GpuBufferSlice bufferSlice,
											boolean renderOutline, CallbackInfo ci) {
		if (pipeline == null) {
			return;
		}
		Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
		pipeline.renderShadows((LevelRendererAccessor) this, camera);
	}

	@WrapOperation(method = "executeSolid", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V"))
	private void pryzma$beginTerrainSolidLayer(ChunkSectionsToRender instance, ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas, ChunkSectionsToRender.ImprovedFogTextures improvedFog, boolean renderWireframeTerrain, boolean hasWaterMask, Operation<Void> original) {
		if (pipeline != null) {
			pipeline.setPhase(group == ChunkSectionLayerGroup.TRANSLUCENT ? WorldRenderingPhase.TERRAIN_TRANSLUCENT : WorldRenderingPhase.TERRAIN_SOLID);
		}
		sampler = pryzma$getTerrainSampler(sampler);
		original.call(instance, group, renderPass, sampler, atlas, improvedFog, renderWireframeTerrain, hasWaterMask);
		if (pipeline != null) {
			pipeline.setPhase(WorldRenderingPhase.NONE);
		}
	}

	@WrapOperation(method = "executeClassicTransparency", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V"))
	private void pryzma$beginTerrainTranslucentLayer(ChunkSectionsToRender instance, ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas, ChunkSectionsToRender.ImprovedFogTextures improvedFog, boolean renderWireframeTerrain, boolean hasWaterMask, Operation<Void> original) {
		if (pipeline != null) {
			pipeline.setPhase(group == ChunkSectionLayerGroup.TRANSLUCENT ? WorldRenderingPhase.TERRAIN_TRANSLUCENT : WorldRenderingPhase.TERRAIN_SOLID);
		}
		sampler = pryzma$getTerrainSampler(sampler);
		original.call(instance, group, renderPass, sampler, atlas, improvedFog, renderWireframeTerrain, hasWaterMask);
		if (pipeline != null) {
			pipeline.setPhase(WorldRenderingPhase.NONE);
		}
	}

	@WrapOperation(method = "executeOit", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderLayers([Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZLnet/minecraft/client/renderer/oit/OitStage;Z)V"))
	private void pryzma$beginTerrainOitLayer(ChunkSectionsToRender instance, ChunkSectionLayer[] layers, GpuSampler sampler, RenderPass renderPass, GpuTextureView atlas, GpuTextureView lightmap, ChunkSectionsToRender.ImprovedFogTextures improvedFog, boolean renderWireframeTerrain, OitStage oitStage, boolean hasWaterMask, Operation<Void> original) {
		if (pipeline != null) {
			pipeline.setPhase(WorldRenderingPhase.TERRAIN_TRANSLUCENT);
		}
		sampler = pryzma$getTerrainSampler(sampler);
		original.call(instance, layers, sampler, renderPass, atlas, lightmap, improvedFog, renderWireframeTerrain, oitStage, hasWaterMask);
		if (pipeline != null) {
			pipeline.setPhase(WorldRenderingPhase.NONE);
		}
	}

	// Do NOT touch magMode or try casting RenderSystem.getDevice() to VulkanDevice directly here.
	// RenderPearl wraps the device in FrontendGpuDevice, and vanilla 26.4.1 terrain.fsh needs LINEAR mag
	// for sampleRGSS while shaderpacks smear into Vaseline without NEAREST. Glad pixel-diffs caught both.
	@Unique
	private GpuSampler pryzma$getTerrainSampler(GpuSampler vanillaSampler) {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.client.Options opts = mc != null ? mc.options : null;
		boolean hasMips = opts != null && opts.mipmapLevels().get() > 0;
		boolean shadersActive = PryzmaShaders.isPackInUseQuick();
		FilterMode magMode = shadersActive ? FilterMode.NEAREST : FilterMode.LINEAR;
		int wantedAniso = PrTextureFilter.effectiveAnisotropy(opts);
		int wantedGlMinFilter = hasMips ? PrTextureFilter.minFilter() : GL11C.GL_NEAREST;

		if (pryzma$terrainSampler == null
			|| pryzma$lastMinFilter != wantedGlMinFilter
			|| pryzma$lastMagMode != magMode
			|| pryzma$lastAniso != wantedAniso
			|| pryzma$lastHasMips != hasMips) {
			if (pryzma$terrainSampler != null) {
				pryzma$terrainSampler.close();
			}
			boolean withinMipLinear = hasMips && PryzmaConfig.prMipmapType >= 2;
			boolean betweenMipLinear = hasMips && (PryzmaConfig.prMipmapType & 1) != 0;
			FilterMode minMode = withinMipLinear ? FilterMode.LINEAR : FilterMode.NEAREST;

			var device = RenderSystem.getDevice();
			VulkanDevice vkDevice = PrVk.vkDevice();
			if (vkDevice != null) {
				pryzma$terrainSampler = new VulkanTerrainSampler(
					vkDevice,
					minMode,
					magMode,
					betweenMipLinear,
					wantedAniso,
					hasMips
				);
			} else {
				pryzma$terrainSampler = device.createSampler(
					AddressMode.CLAMP_TO_EDGE,
					AddressMode.CLAMP_TO_EDGE,
					minMode,
					magMode,
					wantedAniso,
					hasMips ? OptionalDouble.empty() : OptionalDouble.of(0.0)
				);
				if (pryzma$terrainSampler instanceof GlSampler glSampler) {
					GL33C.glSamplerParameteri(glSampler.getId(), GL11C.GL_TEXTURE_MIN_FILTER, wantedGlMinFilter);
				}
			}
			pryzma$lastMinFilter = wantedGlMinFilter;
			pryzma$lastMagMode = magMode;
			pryzma$lastAniso = wantedAniso;
			pryzma$lastHasMips = hasMips;
		}
		return pryzma$terrainSampler;
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void pryzma$closeTerrainSampler(CallbackInfo ci) {
		if (pryzma$terrainSampler != null) {
			pryzma$terrainSampler.close();
			pryzma$terrainSampler = null;
			pryzma$lastMinFilter = -1;
			pryzma$lastMagMode = null;
			pryzma$lastAniso = -1;
		}
	}

	@WrapOperation(method = "lambda$addMainPass$0", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;executeSolid(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;Z)V"))
	private void pryzma$beforeExecuteSolid(LevelRenderer instance, ChunkSectionsToRender chunkSectionsToRender, ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, FeatureRenderDispatcher.PreparedFrame preparedFrame, RenderPass renderPass, boolean hasWaterMask, Operation<Void> original, @Local(ordinal = 0) LocalRef<RenderPass> pass) {
		if (pipeline != null && pipeline.hasDistantSolidWork()) {
			RenderTarget main = this.targets.main.get();
			renderPass.close();
			net.minecraft.util.profiling.Profiler.get().popPush("pryzma_distant_solid");
			pipeline.renderDistantSolid();
			RenderPass newPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
				() -> "main_solid_terrain", net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH, main.getColorTextureView(), java.util.Optional.empty(), main.getDepthTextureView(), java.util.OptionalDouble.empty());
			RenderSystem.bindDefaultUniforms(newPass);
			if (this.targets.waterMask != null && this.targets.waterMask.get() != null) {
				newPass.setUniform("WaterMaskSampler", this.targets.waterMask.get().getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			}
			pass.set(newPass);
			original.call(instance, chunkSectionsToRender, improvedFogTextures, preparedFrame, newPass, hasWaterMask);
			return;
		}
		original.call(instance, chunkSectionsToRender, improvedFogTextures, preparedFrame, renderPass, hasWaterMask);
	}

	@WrapOperation(method = "lambda$addMainPass$0", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;Z)V"))
	private void pryzma$beginTranslucents(LevelRenderer instance, ChunkSectionsToRender chunkSectionsToRender, ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, FeatureRenderDispatcher.PreparedFrame preparedFrame, RenderPass renderPass, boolean hasWaterMask, Operation<Void> original, @Local(ordinal = 0) LocalRef<RenderPass> pass) {
		if (pipeline == null || pipeline instanceof net.pryzma.shader.pipeline.VanillaRenderingPipeline) {
			original.call(instance, chunkSectionsToRender, improvedFogTextures, preparedFrame, renderPass, hasWaterMask);
			return;
		}
		RenderTarget main = this.targets.main.get();
		renderPass.close();

		net.pryzma.farlands.client.FarlandsClient farlands = net.pryzma.farlands.client.FarlandsClient.peek();
		boolean gbufferFallback = farlands != null && farlands.isGbufferFallbackMode();
		if (gbufferFallback) {
			net.minecraft.util.profiling.Profiler.get().popPush("pryzma_distant_solid_fallback");
			farlands.irisPhase(1);
		}

		Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
		CameraRenderState cameraRenderState = this.currentCameraRenderState != null ? this.currentCameraRenderState : this.levelRenderState.cameraRenderState;
		Matrix4f modelMatrix = cameraRenderState != null && cameraRenderState.viewRotationMatrix != null ? cameraRenderState.viewRotationMatrix : new Matrix4f();
		float tickDelta = cameraRenderState != null ? cameraRenderState.cameraEntityPartialTicks : 0.0f;

		pipeline.beginHand();
		HandRenderer.INSTANCE.renderSolid(modelMatrix, tickDelta, camera, cameraRenderState, Minecraft.getInstance().gameRenderer, pipeline);
		net.minecraft.util.profiling.Profiler.get().popPush("pryzma_pre_translucent");
		pipeline.beginTranslucents();

		RenderPass newPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
			() -> "main_translucent", net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH, main.getColorTextureView(), java.util.Optional.empty(), main.getDepthTextureView(), java.util.OptionalDouble.empty());
		RenderSystem.bindDefaultUniforms(newPass);
		if (this.targets.waterMask != null && this.targets.waterMask.get() != null) {
			newPass.setUniform("WaterMaskSampler", this.targets.waterMask.get().getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
		}
		pass.set(newPass);
		original.call(instance, chunkSectionsToRender, improvedFogTextures, preparedFrame, newPass, hasWaterMask);

		if (gbufferFallback) {
			newPass.close();
			net.minecraft.util.profiling.Profiler.get().popPush("pryzma_distant_water_fallback");
			farlands.irisPhase(2);
			RenderPass postWaterPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
				() -> "main_post_translucent", net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH, main.getColorTextureView(), java.util.Optional.empty(), main.getDepthTextureView(), java.util.OptionalDouble.empty());
			RenderSystem.bindDefaultUniforms(postWaterPass);
			if (this.targets.waterMask != null && this.targets.waterMask.get() != null) {
				postWaterPass.setUniform("WaterMaskSampler", this.targets.waterMask.get().getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			}
			pass.set(postWaterPass);
		}
	}

	@Inject(method = "render", at = @At(value = "RETURN"))
	private void pryzma$endLevelRender(GraphicsResourceAllocator allocator, boolean tick,
									CameraRenderState cameraRenderState, GpuBufferSlice bufferSlice,
									boolean renderOutline, CallbackInfo ci) {
		if (pipeline != null) {
			Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
			HandRenderer.INSTANCE.renderTranslucent(cameraRenderState.viewRotationMatrix, cameraRenderState.cameraEntityPartialTicks, camera, cameraRenderState, Minecraft.getInstance().gameRenderer, pipeline);
			net.minecraft.util.profiling.Profiler.get().popPush("pryzma_final");
			pipeline.finalizeLevelRendering();
			pipeline = null;
		}
		this.currentCameraRenderState = null;
		ImmediateState.isRenderingLevel = false;

		if (net.pryzma.shader.gl.PrGl.isOpenGlActive()) {
			ShaderRenderSystem.restoreCullingState();

			if (PryzmaShaders.shouldActivateWireframe() && Minecraft.getInstance().isLocalServer()) {
				ShaderRenderSystem.setPolygonMode(GL43C.GL_FILL);
			}
		}
	}
}
