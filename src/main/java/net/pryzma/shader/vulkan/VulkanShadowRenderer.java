package net.pryzma.shader.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.ShaderRenderSystem;
import net.pryzma.shader.gui.option.ShaderVideoSettings;
import net.pryzma.shader.mixin.LevelRendererAccessor;
import net.pryzma.shader.mixin.ViewAreaAccessor;
import net.pryzma.shader.mixin.shadows.RotatingSectionStorageAccessor;
import net.pryzma.shader.pipeline.WorldRenderingPhase;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.properties.PackShadowDirectives;
import net.pryzma.shader.shaderpack.properties.ShadowCullState;
import net.pryzma.shader.shadows.CullingDataCache;
import net.pryzma.shader.shadows.ShadowMatrices;
import net.pryzma.shader.shadows.ShadowRenderer;
import net.pryzma.shader.shadows.ShadowSectionIndex;
import net.pryzma.shader.shadows.ShadowSectionOrder;
import net.pryzma.shader.shadows.frustum.BoxCuller;
import net.pryzma.shader.shadows.frustum.CullEverythingFrustum;
import net.pryzma.shader.shadows.frustum.FrustumHolder;
import net.pryzma.shader.shadows.frustum.ShadowFrustum;
import net.pryzma.shader.shadows.frustum.advanced.AdvancedShadowCullingFrustum;
import net.pryzma.shader.shadows.frustum.advanced.SafeZoneCullingFrustum;
import net.pryzma.shader.shadows.frustum.fallback.BoxCullingFrustum;
import net.pryzma.shader.shadows.frustum.fallback.NonCullingFrustum;
import net.pryzma.shader.uniforms.CameraUniforms;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.CelestialUniforms;
import org.jetbrains.annotations.Nullable;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Pure RenderPearl / Vulkan shadow pass renderer (zero raw OpenGL calls).
 * Drives {@code ShadowRenderer.ACTIVE/MODELVIEW/PROJECTION/RESOLUTION} so all
 * existing shadow matrix uniforms and {@code PrPipelines} shadow lookups work seamlessly.
 */
public final class VulkanShadowRenderer implements AutoCloseable {
	private final VulkanWorldRenderingPipeline pipeline;
	private final VulkanShadowRenderTargets targets;
	@Nullable
	private final VulkanFullscreenRenderer.CompositeStage shadowCompositeStage;

	private final float halfPlaneLength;
	private final float nearPlane;
	private final float farPlane;
	private final float voxelDistance;
	private final float renderDistanceMultiplier;
	private final float entityShadowDistanceMultiplier;
	private final int resolution;
	private final float intervalSize;
	@Nullable
	private final Float fov;
	private final ShadowCullState packCullingState;
	private final boolean shouldRenderTerrain;
	private final boolean shouldRenderTranslucent;
	private final boolean shouldRenderEntities;
	private final boolean shouldRenderPlayer;
	private final boolean playerShadowExplicitlyDisabled;
	private final boolean shouldRenderBlockEntities;
	private final boolean shouldRenderLightBlockEntities;
	private final float sunPathRotation;
	private final boolean endFlashShadows;

	private final RenderBuffers buffers;
	private final SubmitNodeStorage shadowSubmitStorage = new SubmitNodeStorage();
	private final FeatureRenderDispatcher featureRenderDispatcher;
	private FrustumHolder terrainFrustumHolder = new FrustumHolder();
	private FrustumHolder entityFrustumHolder = new FrustumHolder();

	private SectionRenderDispatcher.RenderSection[] shadowSections = new SectionRenderDispatcher.RenderSection[0];
	private int[] shadowSectionKeys = new int[0];
	private int[] shadowBucketStarts = new int[0];
	private RotatingSectionStorage<SectionRenderDispatcher.RenderSection> cachedShadowStorage;
	private SectionRenderDispatcher.RenderSection[] cachedSectionsByIndex = new SectionRenderDispatcher.RenderSection[0];
	private final List<BlockEntity> shadowBlockEntityPool = new ArrayList<>();
	private final List<Entity> shadowEntityPool = new ArrayList<>(64);
	private final CameraRenderState reusableCameraRenderState = new CameraRenderState();
	private final Comparator<Entity> entityTypeComparator = Comparator.comparingInt(entity -> entity.getType().hashCode());

	private int renderedShadowEntities;
	private int renderedShadowBlockEntities;
	private final String debugStringOverall;

	public VulkanShadowRenderer(
		VulkanWorldRenderingPipeline pipeline,
		PackDirectives directives,
		VulkanShadowRenderTargets targets,
		@Nullable VulkanFullscreenRenderer.CompositeStage shadowCompositeStage
	) {
		this.pipeline = pipeline;
		this.targets = targets;
		this.shadowCompositeStage = shadowCompositeStage;

		PackShadowDirectives sd = directives.getShadowDirectives();
		this.halfPlaneLength = sd.getDistance();
		this.nearPlane = sd.getNearPlane();
		this.farPlane = sd.getFarPlane();
		this.voxelDistance = sd.getVoxelDistance();
		this.renderDistanceMultiplier = sd.getDistanceRenderMul();
		this.entityShadowDistanceMultiplier = sd.getEntityShadowDistanceMul();
		this.resolution = sd.getResolution();
		this.intervalSize = sd.getIntervalSize();
		this.fov = sd.getFov();
		this.packCullingState = sd.getCullingState();
		this.shouldRenderTerrain = sd.shouldRenderTerrain();
		this.shouldRenderTranslucent = sd.shouldRenderTranslucent();
		this.shouldRenderEntities = sd.shouldRenderEntities();
		this.shouldRenderPlayer = sd.shouldRenderPlayer();
		this.playerShadowExplicitlyDisabled = sd.isPlayerShadowExplicitlyDisabled();
		this.shouldRenderBlockEntities = sd.shouldRenderBlockEntities();
		this.shouldRenderLightBlockEntities = sd.shouldRenderLightBlockEntities();
		this.sunPathRotation = directives.getSunPathRotation();
		this.endFlashShadows = directives.shouldUseEndFlashShadows();
		this.debugStringOverall = "half plane = " + halfPlaneLength + " meters @ " + resolution + "x" + resolution;

		int processors = Runtime.getRuntime().availableProcessors();
		this.buffers = new RenderBuffers(processors);
		Minecraft mc = Minecraft.getInstance();
		this.featureRenderDispatcher = new FeatureRenderDispatcher(
			this.buffers,
			mc.getModelManager(),
			mc.getAtlasManager(),
			mc.font,
			mc.gameRenderer.gameRenderState()
		);
	}

	public void renderShadows(LevelRendererAccessor levelRenderer, Camera playerCamera) {
		if (ShaderVideoSettings.getOverriddenShadowDistance(ShaderVideoSettings.shadowDistance) == 0) {
			return;
		}

		ShadowRenderer.RESOLUTION = resolution;
		Profiler.get().popPush("vk_shadows");
		ShadowRenderer.ACTIVE = true;

		ShadowRenderer.renderDistance = renderDistanceMultiplier < 0
			? ShaderVideoSettings.shadowDistance
			: (int) ((halfPlaneLength * renderDistanceMultiplier) / 16);

		shadowBlockEntityPool.clear();
		ShadowRenderer.visibleBlockEntities = shadowBlockEntityPool;

		PoseStack modelView = ShadowRenderer.createShadowModelView(sunPathRotation, intervalSize, nearPlane, farPlane, endFlashShadows);
		ShadowRenderer.MODELVIEW = new Matrix4f(modelView.last().pose());

		Matrix4f shadowProjection;
		if (this.fov != null) {
			shadowProjection = ShadowMatrices.createPerspectiveMatrix(this.fov);
		} else {
			float near = Mth.equal(nearPlane, -1.0f) ? -Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 : nearPlane;
			float far = Mth.equal(farPlane, -1.0f) ? Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 : farPlane;
			shadowProjection = ShadowMatrices.createOrthoMatrix(halfPlaneLength, near, far);
		}
		ShaderRenderSystem.setShadowProjection(shadowProjection);
		ShadowRenderer.PROJECTION = shadowProjection;

		if (levelRenderer instanceof CullingDataCache cache) {
			cache.saveState();
		}

		try {
			terrainFrustumHolder = createShadowFrustum(renderDistanceMultiplier, terrainFrustumHolder);
			ShadowRenderer.FRUSTUM = terrainFrustumHolder.getFrustum();

			Vector3d cameraPos = CameraUniforms.getUnshiftedCameraPosition();
			double cameraX = cameraPos.x();
			double cameraY = cameraPos.y();
			double cameraZ = cameraPos.z();
			terrainFrustumHolder.getFrustum().prepare(cameraX, cameraY, cameraZ);

			collectShadowSections(levelRenderer, terrainFrustumHolder.getFrustum(), ShadowRenderer.MODELVIEW, cameraX, cameraY, cameraZ);

			boolean hasTerrainSections = !levelRenderer.getVisibleSections().isEmpty();
			if (shouldRenderTerrain && hasTerrainSections) {
				renderShadowTerrain((LevelRenderer) levelRenderer, ChunkSectionLayerGroup.OPAQUE, false);
			}

			final float tickDelta = CapturedRenderingState.INSTANCE.getTickDelta();
			boolean hasEntityFrustum = false;
			if (entityShadowDistanceMultiplier == 1.0F || entityShadowDistanceMultiplier < 0.0F) {
				entityFrustumHolder.setInfo(terrainFrustumHolder.getFrustum(), terrainFrustumHolder.getDistanceInfo(), terrainFrustumHolder.getCullingInfo());
			} else {
				hasEntityFrustum = true;
				entityFrustumHolder = createShadowFrustum(renderDistanceMultiplier * entityShadowDistanceMultiplier, entityFrustumHolder);
			}
			Frustum entityShadowFrustum = entityFrustumHolder.getFrustum();
			entityShadowFrustum.prepare(cameraX, cameraY, cameraZ);

			EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
			this.reusableCameraRenderState.initialized = true;
			this.reusableCameraRenderState.pos = new net.minecraft.world.phys.Vec3(cameraX, cameraY, cameraZ);
			this.reusableCameraRenderState.blockPos = BlockPos.containing(cameraX, cameraY, cameraZ);
			this.reusableCameraRenderState.orientation.set(playerCamera.rotation());
			if (shouldRenderEntities) {
				renderedShadowEntities = renderEntities(dispatcher, shadowSubmitStorage, modelView, tickDelta, entityShadowFrustum, cameraX, cameraY, cameraZ);
			} else if (shouldRenderPlayer) {
				renderedShadowEntities = renderPlayerEntity(dispatcher, shadowSubmitStorage, modelView, tickDelta, entityShadowFrustum, cameraX, cameraY, cameraZ);
			} else {
				renderedShadowEntities = 0;
			}

			if (shouldRenderBlockEntities) {
				renderedShadowBlockEntities = renderBlockEntities(shadowSubmitStorage, modelView, cameraX, cameraY, cameraZ, tickDelta, hasEntityFrustum, false);
			} else if (shouldRenderLightBlockEntities) {
				renderedShadowBlockEntities = renderBlockEntities(shadowSubmitStorage, modelView, cameraX, cameraY, cameraZ, tickDelta, hasEntityFrustum, true);
			} else {
				renderedShadowBlockEntities = 0;
			}

			drawShadowFeatures(shadowSubmitStorage);

			// Snapshot pre-translucent shadow depth (shadowtex0 -> shadowtex1)
			targets.copyPreTranslucentDepth();

			if (shouldRenderTranslucent && hasTerrainSections) {
				renderShadowTerrain((LevelRenderer) levelRenderer, ChunkSectionLayerGroup.TRANSLUCENT, true);
			}
		} finally {
			ShaderRenderSystem.restorePlayerProjection();
			if (levelRenderer instanceof CullingDataCache cache) {
				cache.restoreState();
			}
			pipeline.setPhase(WorldRenderingPhase.NONE);
			ShadowRenderer.visibleBlockEntities = null;
			shadowBlockEntityPool.clear();
			ShadowRenderer.ACTIVE = false;
		}

		pipeline.dispatchShadowComputes(this.resolution);
		if (shadowCompositeStage != null) {
			shadowCompositeStage.renderAll();
		}
	}

	private void renderShadowTerrain(LevelRenderer levelRenderer, ChunkSectionLayerGroup group, boolean translucent) {
		pipeline.setPhase(translucent ? WorldRenderingPhase.TERRAIN_TRANSLUCENT : WorldRenderingPhase.TERRAIN_SOLID);
		ChunkSectionsToRender sections = levelRenderer.isChunkRenderingUsingMultiDrawIndirect()
			? levelRenderer.prepareChunkRendersIndirect(ShadowRenderer.MODELVIEW, translucent)
			: levelRenderer.prepareChunkRenders(ShadowRenderer.MODELVIEW, translucent);
		Minecraft mc = Minecraft.getInstance();
		GpuSampler sampler = RenderSystem.getSamplerCache().getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, true);
		GpuTextureView atlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
		try (RenderPass renderPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
			() -> translucent ? "VkShadowTranslucentTerrain" : "VkShadowTerrain",
			targets.getOrCreateLayout(new int[]{0}, true),
			targets.getOrCreateColor(0).view(false),
			Optional.empty(),
			targets.getDepthAttachmentView0(),
			OptionalDouble.empty()
		)) {
			RenderSystem.bindDefaultUniforms(renderPass);
			sections.renderGroup(group, renderPass, sampler, atlas, null, false, false);
		}
		pipeline.setPhase(WorldRenderingPhase.NONE);
	}

	private void drawShadowFeatures(SubmitNodeStorage storage) {
		pipeline.setPhase(WorldRenderingPhase.ENTITIES);
		RenderSystem.getModelViewStack().pushMatrix();
		RenderSystem.getModelViewStack().identity();
		try (var frame = this.featureRenderDispatcher.prepareFrame(storage)) {
			if (!frame.isEmpty()) {
				try (RenderPass renderPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
					() -> "VkShadowEntities",
					targets.getOrCreateLayout(new int[]{0}, true),
					targets.getOrCreateColor(0).view(false),
					Optional.empty(),
					targets.getDepthAttachmentView0(),
					OptionalDouble.empty()
				)) {
					RenderSystem.bindDefaultUniforms(renderPass);
					FeatureRenderDispatcher.renderAllFeatures(renderPass, frame);
				}
			}
		} finally {
			RenderSystem.getModelViewStack().popMatrix();
			this.buffers.endFrame();
			pipeline.setPhase(WorldRenderingPhase.NONE);
		}
	}

	private FrustumHolder createShadowFrustum(float renderMultiplier, FrustumHolder holder) {
		String distanceInfo;
		String cullingInfo;
		if ((packCullingState == ShadowCullState.DISTANCE || packCullingState == ShadowCullState.DEFAULT) && fov != null) {
			double distance = halfPlaneLength * renderMultiplier;
			if (renderMultiplier < 0) {
				distance = ShaderVideoSettings.shadowDistance * 16;
			}
			distanceInfo = distance + " blocks";
			if (distance >= Minecraft.getInstance().options.getEffectiveRenderDistance() * 16) {
				holder.setInfo(new NonCullingFrustum(), distanceInfo, "Distance Culling disabled");
			} else if (distance == 0.0) {
				holder.setInfo(new CullEverythingFrustum(), distanceInfo, "no shadows rendered");
			} else {
				holder.setInfo(new BoxCullingFrustum(new BoxCuller(distance)), distanceInfo, "Box Culling");
			}
			return holder;
		}

		boolean isReversed = packCullingState == ShadowCullState.REVERSED;
		if (isReversed && renderMultiplier < 0) {
			renderMultiplier = 1.0f;
		}
		double distance = (isReversed ? voxelDistance : halfPlaneLength) * renderMultiplier;
		if (renderMultiplier < 0) {
			distance = ShaderVideoSettings.shadowDistance * 16;
		}

		BoxCuller boxCuller;
		if (distance >= Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 && !isReversed) {
			distanceInfo = "render distance = " + Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + " blocks";
			boxCuller = null;
		} else {
			distanceInfo = distance + " blocks";
			if (distance == 0.0 && !isReversed) {
				return holder.setInfo(new CullEverythingFrustum(), distanceInfo, "no shadows rendered");
			}
			boxCuller = new BoxCuller(distance);
		}

		cullingInfo = (isReversed ? "Safe Zone" : "Advanced") + " Frustum Culling enabled";
		Vector4f shadowLightPosition = new CelestialUniforms(sunPathRotation, endFlashShadows).getShadowLightPositionInWorldSpace();
		Vector3f lightDir = new Vector3f(shadowLightPosition.x(), shadowLightPosition.y(), shadowLightPosition.z()).normalize();
		Matrix4f projView = CapturedRenderingState.INSTANCE.getGbufferProjection()
			.mul(CapturedRenderingState.INSTANCE.getGbufferModelView(), new Matrix4f());

		if (isReversed) {
			return holder.setInfo(new SafeZoneCullingFrustum(projView, ShadowRenderer.PROJECTION, lightDir, boxCuller, new BoxCuller(halfPlaneLength * renderMultiplier)), distanceInfo, cullingInfo);
		}
		return holder.setInfo(new AdvancedShadowCullingFrustum(projView, ShadowRenderer.PROJECTION, lightDir, boxCuller), distanceInfo, cullingInfo);
	}

	private SectionRenderDispatcher.RenderSection[] getOrInitCachedSections(RotatingSectionStorage<SectionRenderDispatcher.RenderSection> storage) {
		int totalSections = storage.size();
		if (cachedShadowStorage != storage || cachedSectionsByIndex.length != totalSections) {
			cachedShadowStorage = storage;
			cachedSectionsByIndex = new SectionRenderDispatcher.RenderSection[totalSections];
			for (SectionRenderDispatcher.RenderSection section : storage) {
				if (section != null && section.index >= 0 && section.index < totalSections) {
					cachedSectionsByIndex[section.index] = section;
					ShadowSectionIndex.update(section.index, section.getSectionMesh());
				}
			}
		}
		return cachedSectionsByIndex;
	}

	private void collectShadowSections(LevelRendererAccessor levelRenderer, Frustum frustum, Matrix4f shadowModelView,
									   double cameraX, double cameraY, double cameraZ) {
		ObjectArrayList<SectionRenderDispatcher.RenderSection> visible = levelRenderer.getVisibleSections();
		visible.clear();
		ViewArea viewArea = levelRenderer.getViewArea();
		if (viewArea == null) {
			return;
		}
		RotatingSectionStorage<SectionRenderDispatcher.RenderSection> storage = ((ViewAreaAccessor) viewArea).pryzma$getSections();
		int totalSections = storage.size();
		if (totalSections == 0) {
			return;
		}
		if (shadowSections.length < totalSections) {
			shadowSections = new SectionRenderDispatcher.RenderSection[totalSections];
			shadowSectionKeys = new int[totalSections];
		}

		float zx = shadowModelView.m02();
		float zy = shadowModelView.m12();
		float zz = shadowModelView.m22();
		int count = 0;
		int minKey = Integer.MAX_VALUE;
		int maxKey = Integer.MIN_VALUE;

		final byte[] flags = ShadowSectionIndex.flags();
		final int flagsLen = flags.length;

		if (frustum instanceof ShadowFrustum shadowFrustum) {
			SectionRenderDispatcher.RenderSection[] byIndex = getOrInitCachedSections(storage);
			RotatingSectionStorageAccessor grid = (RotatingSectionStorageAccessor) storage;
			int sizeXZ = grid.pryzma$getSectionGridSizeXZ();
			int sizeY = grid.pryzma$getSectionGridSizeY();
			int minY = storage.minY();
			int radius = storage.radius();
			SectionPos center = storage.centerSectionPos();
			int minSx = center.x() - radius;
			int maxSx = center.x() + radius;
			int minSz = center.z() - radius;
			int maxSz = center.z() + radius;
			float minWorldY = minY * 16.0F;
			float maxWorldY = (minY + sizeY) * 16.0F;
			float baseOffsetX = (float) (8.0 - cameraX);
			float baseOffsetY = (float) (8.0 - cameraY);
			float baseOffsetZ = (float) (8.0 - cameraZ);

			for (int blockZ = minSz; blockZ <= maxSz; blockZ += 4) {
				int endZ = Math.min(blockZ + 3, maxSz);
				float bzMin = blockZ * 16.0F;
				float bzMax = (endZ + 1) * 16.0F;
				for (int blockX = minSx; blockX <= maxSx; blockX += 4) {
					int endX = Math.min(blockX + 3, maxSx);
					int blockState = shadowFrustum.testColumnVisibility(blockX * 16.0F, minWorldY, bzMin, (endX + 1) * 16.0F, maxWorldY, bzMax);
					if (blockState == FrustumIntersection.OUTSIDE) {
						continue;
					}
					for (int sz = blockZ; sz <= endZ; sz++) {
						float czMin = sz * 16.0F;
						float czMax = czMin + 16.0F;
						int gzBase = Math.floorMod(sz, sizeXZ) * sizeY * sizeXZ;
						for (int sx = blockX; sx <= endX; sx++) {
							float cxMin = sx * 16.0F;
							float cxMax = cxMin + 16.0F;
							int colState = blockState == FrustumIntersection.INSIDE
								? FrustumIntersection.INSIDE
								: shadowFrustum.testColumnVisibility(cxMin, minWorldY, czMin, cxMax, maxWorldY, czMax);
							if (colState == FrustumIntersection.OUTSIDE) {
								continue;
							}
							int idx = gzBase + Math.floorMod(sx, sizeXZ);
							float rx = cxMin + baseOffsetX;
							float rz = czMin + baseOffsetZ;
							for (int gy = 0; gy < sizeY; gy++, idx += sizeXZ) {
								if (idx < flagsLen && flags[idx] == 0) {
									continue;
								}
								SectionRenderDispatcher.RenderSection section = byIndex[idx];
								if (section == null) continue;
								SectionMesh mesh = section.getSectionMesh();
								if (mesh == null) continue;
								boolean geometry = mesh.hasRenderableLayers();
								List<BlockEntity> bes = mesh.getRenderableBlockEntities();
								if (!geometry && (bes == null || bes.isEmpty())) continue;
								float syMin = (minY + gy) * 16.0F;
								if (colState != FrustumIntersection.INSIDE && !shadowFrustum.isVisibleBounds(cxMin, syMin, czMin, cxMax, syMin + 16.0F, czMax)) {
									continue;
								}
								if (bes != null && !bes.isEmpty()) {
									ShadowRenderer.visibleBlockEntities.addAll(bes);
								}
								if (geometry) {
									float ry = syMin + baseOffsetY;
									int key = Mth.floor((zx * rx + zy * ry + zz * rz) * 0.0625F);
									shadowSections[count] = section;
									shadowSectionKeys[count] = key;
									count++;
									if (key < minKey) minKey = key;
									if (key > maxKey) maxKey = key;
								}
							}
						}
					}
				}
			}
		} else {
			for (SectionRenderDispatcher.RenderSection section : storage) {
				if (section == null) continue;
				int idx = section.index;
				if (idx >= 0 && idx < flagsLen && flags[idx] == 0) continue;
				SectionMesh mesh = section.getSectionMesh();
				if (mesh == null) continue;
				boolean geometry = mesh.hasRenderableLayers();
				List<BlockEntity> bes = mesh.getRenderableBlockEntities();
				if (!geometry && (bes == null || bes.isEmpty())) continue;
				AABB box = section.getBoundingBox();
				if (!frustum.isVisible(box)) continue;
				if (bes != null && !bes.isEmpty()) {
					ShadowRenderer.visibleBlockEntities.addAll(bes);
				}
				if (geometry) {
					float rx = (float) (box.minX + 8.0 - cameraX);
					float ry = (float) (box.minY + 8.0 - cameraY);
					float rz = (float) (box.minZ + 8.0 - cameraZ);
					int key = Mth.floor((zx * rx + zy * ry + zz * rz) * 0.0625F);
					shadowSections[count] = section;
					shadowSectionKeys[count] = key;
					count++;
					if (key < minKey) minKey = key;
					if (key > maxKey) maxKey = key;
				}
			}
		}

		if (count == 0) {
			return;
		}
		visible.size(count);
		Object[] out = visible.elements();
		shadowBucketStarts = ShadowSectionOrder.sortDescending(shadowSections, shadowSectionKeys, count, minKey, maxKey, shadowBucketStarts, out);
		Arrays.fill(shadowSections, 0, count, null);
	}

	private int renderEntities(EntityRenderDispatcher dispatcher, SubmitNodeStorage storage, PoseStack modelView, float tickDelta, Frustum frustum, double cameraX, double cameraY, double cameraZ) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = Objects.requireNonNull(mc.level);
		Entity localPlayer = mc.player;
		Entity camEntity = mc.getCameraEntity();
		List<Entity> rendered = this.shadowEntityPool;
		rendered.clear();
		for (Entity entity : level.entitiesForRendering()) {
			if (entity.isSpectator()) {
				continue;
			}
			if (entity == localPlayer && playerShadowExplicitlyDisabled) {
				continue;
			}
			boolean isSelf = (entity == localPlayer || entity == camEntity);
			if (!isSelf && !dispatcher.shouldRender(entity, frustum, cameraX, cameraY, cameraZ, tickDelta)) {
				continue;
			}
			rendered.add(entity);
		}
		if (rendered.isEmpty()) {
			return 0;
		}
		if (rendered.size() > 1) {
			rendered.sort(this.entityTypeComparator);
		}
		for (int i = 0, n = rendered.size(); i < n; i++) {
			Entity entity = rendered.get(i);
			float realTickDelta = level.tickRateManager().isEntityFrozen(entity) ? tickDelta : CapturedRenderingState.INSTANCE.getRealTickDelta();
			var state = dispatcher.extractEntity(entity, realTickDelta);
			dispatcher.submit(state, reusableCameraRenderState, state.x - cameraX, state.y - cameraY, state.z - cameraZ, modelView, storage);
		}
		int count = rendered.size();
		rendered.clear();
		return count;
	}

	private int renderPlayerEntity(EntityRenderDispatcher dispatcher, SubmitNodeStorage storage, PoseStack modelView, float tickDelta, Frustum frustum, double cameraX, double cameraY, double cameraZ) {
		Entity player = Minecraft.getInstance().player;
		ClientLevel level = Minecraft.getInstance().level;
		if (player == null || level == null || player.isSpectator()) {
			return 0;
		}
		int shadowEntities = 0;
		for (int i = 0; i < player.getPassengers().size(); i++) {
			Entity passenger = player.getPassengers().get(i);
			float realTickDelta = level.tickRateManager().isEntityFrozen(passenger) ? tickDelta : CapturedRenderingState.INSTANCE.getRealTickDelta();
			var state = dispatcher.extractEntity(passenger, realTickDelta);
			dispatcher.submit(state, reusableCameraRenderState, state.x - cameraX, state.y - cameraY, state.z - cameraZ, modelView, storage);
			shadowEntities++;
		}
		if (player.getVehicle() != null) {
			Entity vehicle = player.getVehicle();
			float realTickDelta = level.tickRateManager().isEntityFrozen(vehicle) ? tickDelta : CapturedRenderingState.INSTANCE.getRealTickDelta();
			var state = dispatcher.extractEntity(vehicle, realTickDelta);
			dispatcher.submit(state, reusableCameraRenderState, state.x - cameraX, state.y - cameraY, state.z - cameraZ, modelView, storage);
			shadowEntities++;
		}
		float realTickDelta = level.tickRateManager().isEntityFrozen(player) ? tickDelta : CapturedRenderingState.INSTANCE.getRealTickDelta();
		var state = dispatcher.extractEntity(player, realTickDelta);
		dispatcher.submit(state, reusableCameraRenderState, state.x - cameraX, state.y - cameraY, state.z - cameraZ, modelView, storage);
		return shadowEntities + 1;
	}

	private int renderBlockEntities(SubmitNodeStorage storage, PoseStack modelView, double cameraX, double cameraY, double cameraZ, float tickDelta, boolean hasEntityFrustum, boolean lightsOnly) {
		if (ShadowRenderer.visibleBlockEntities.isEmpty()) {
			return 0;
		}
		BoxCuller culler = null;
		if (hasEntityFrustum) {
			culler = new BoxCuller(halfPlaneLength * (renderDistanceMultiplier * entityShadowDistanceMultiplier));
			culler.setPosition(cameraX, cameraY, cameraZ);
		}
		var dispatcher = Minecraft.getInstance().getBlockEntityRenderDispatcher();
		int count = 0;
		for (BlockEntity entity : ShadowRenderer.visibleBlockEntities) {
			if (lightsOnly && entity.getBlockState().getLightEmission() == 0) {
				continue;
			}
			BlockPos pos = entity.getBlockPos();
			if (culler != null && culler.isCulled(pos.getX() - 1, pos.getY() - 1, pos.getZ() - 1, pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)) {
				continue;
			}
			var state = dispatcher.tryExtractRenderState(entity, tickDelta, null, false);
			if (state != null) {
				modelView.pushPose();
				modelView.translate(pos.getX() - cameraX, pos.getY() - cameraY, pos.getZ() - cameraZ);
				dispatcher.submit(state, modelView, storage, reusableCameraRenderState);
				modelView.popPose();
				count++;
			}
		}
		return count;
	}

	public void addDebugText(List<String> messages) {
		if (ShaderVideoSettings.getOverriddenShadowDistance(ShaderVideoSettings.shadowDistance) == 0) {
			messages.add("[" + PryzmaShaders.MODNAME + "] Shadow Maps (Vulkan): off, shadow distance 0");
			return;
		}
		messages.add("[" + PryzmaShaders.MODNAME + "] Shadow Maps (Vulkan): " + debugStringOverall);
		messages.add("[" + PryzmaShaders.MODNAME + "] E: " + renderedShadowEntities + " BE: " + renderedShadowBlockEntities);
	}

	@Override
	public void close() {
		this.featureRenderDispatcher.close();
	}
}
