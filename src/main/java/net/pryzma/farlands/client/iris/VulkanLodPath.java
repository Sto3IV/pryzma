package net.pryzma.farlands.client.iris;

import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Ints;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.pryzma.farlands.DistantHorizonsBridge;
import net.pryzma.farlands.Farlands;
import net.pryzma.farlands.FarlandsSettings;
import net.pryzma.farlands.client.ShaderPath;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.api.v0.ShaderApi;
import net.pryzma.shader.gl.blending.AlphaTest;
import net.pryzma.shader.gl.blending.AlphaTests;
import net.pryzma.shader.gl.blending.BlendModeOverride;
import net.pryzma.shader.gl.blending.BufferBlendOverride;
import net.pryzma.shader.gl.state.FogMode;
import net.pryzma.shader.pipeline.transform.PatchShaderType;
import net.pryzma.shader.pipeline.transform.ShaderPrinter;
import net.pryzma.shader.pipeline.transform.TransformPatcher;
import net.pryzma.shader.shaderpack.loading.ProgramId;
import net.pryzma.shader.shaderpack.programs.ProgramSource;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.CommonUniforms;
import net.pryzma.shader.uniforms.VanillaUniforms;
import net.pryzma.shader.uniforms.builtin.BuiltinReplacementUniforms;
import net.pryzma.shader.vulkan.PrVk;
import net.pryzma.shader.vulkan.VulkanRenderPassExt;
import net.pryzma.shader.vulkan.VulkanRenderTargets;
import net.pryzma.shader.vulkan.VulkanShaderProgram;
import net.pryzma.shader.vulkan.VulkanWorldRenderingPipeline;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Native Vulkan implementation of {@link ShaderPath} for Farlands LOD rendering
 * through shaderpack {@code dh_terrain} and {@code dh_water} programs via RenderPearl SPIR-V.
 */
public final class VulkanLodPath implements ShaderPath {
	private static final float LOD_NEAR_MAX = 16.0F;
	private static final float LOD_NEAR_SHARE = 0.2F;
	private static final long DELETE_DELAY_FRAMES = 4L;

	private record PendingBufferDelete(long frame, GpuBuffer buffer) {
	}

	private @Nullable VulkanWorldRenderingPipeline pipeline;
	private @Nullable VulkanShaderProgram solidProgram;
	private @Nullable VulkanShaderProgram fluidProgram;
	private boolean ownFluidProgram;
	private boolean gbufferFallback;
	private int waterEntityId = -1;
	private int lavaEntityId = -1;
	private boolean ready;

	private final Int2ObjectOpenHashMap<GpuBuffer> vertexBuffers = new Int2ObjectOpenHashMap<>();
	private final ArrayDeque<PendingBufferDelete> pendingDeletes = new ArrayDeque<>();
	private int nextBufferId = 1;
	private @Nullable GpuBuffer indexBuffer;
	private int indexQuads;
	private long frameCounter;

	private @Nullable RenderPassBackend activePass;
	private @Nullable VulkanShaderProgram activeProgram;
	private @Nullable ImmutableSet<Integer> activeColorFlipped;

	private Matrix4f projection = new Matrix4f();
	private Matrix4fc modelView = new Matrix4f();
	private boolean wasEnabled = FarlandsSettings.enabled;

	@Override
	public boolean active() {
		if (DistantHorizonsBridge.isDhActive() || !ShaderApi.getInstance().isShaderPackInUse()) {
			this.release();
			return false;
		}

		if (PryzmaShaders.getPipelineManager().getPipelineNullable() instanceof VulkanWorldRenderingPipeline vk && !vk.isDestroyed()) {
			if (vk != this.pipeline) {
				this.setup(vk);
			}
			return this.ready;
		} else {
			this.release();
			return false;
		}
	}

	@Override
	public boolean isGbufferFallback() {
		return this.ready && this.gbufferFallback;
	}

	@Override
	public void enabledChanged(boolean enabled) {
		if (enabled != this.wasEnabled) {
			this.wasEnabled = enabled;
			if (ShaderApi.getInstance().isShaderPackInUse()) {
				try {
					PryzmaShaders.reload();
				} catch (Exception e) {
					Farlands.LOG.warn("Could not reload the shader pack", e);
				}
			}
		}
	}

	private void setup(VulkanWorldRenderingPipeline vk) {
		this.release();
		this.pipeline = vk;
		Optional<ProgramSource> terrain = vk.getDHTerrainShader();
		if (terrain.isPresent()) {
			try {
				this.solidProgram = compileLodProgram("farlands_terrain", terrain.get(), vk, false);
				Optional<ProgramSource> water = vk.getDHWaterShader();
				if (water.isPresent()) {
					this.fluidProgram = compileLodProgram("farlands_water", water.get(), vk, false);
					this.ownFluidProgram = true;
				} else {
					this.fluidProgram = this.solidProgram;
					this.ownFluidProgram = false;
				}
				vk.getRenderTargets().ensureDhDepth();
				this.gbufferFallback = false;
				this.waterEntityId = -1;
				this.lavaEntityId = -1;
				this.ready = true;
			} catch (RuntimeException e) {
				Farlands.LOG.warn("[Vulkan] The shader pack's distant terrain programs could not be used", e);
				this.release();
				this.pipeline = vk;
				if (!vk.isDestroyed()) {
					vk.getRenderTargets().setDhDepthActive(false);
				}
			}
			return;
		}

		// GBuffer fallback for shaderpacks without dh_terrain (e.g. Nostalgia):
		// render LODs directly through the pack's own gbuffers_terrain / gbuffers_water into mainDepth.
		vk.getRenderTargets().setDhDepthActive(false);
		Optional<ProgramSource> fallbackTerrain = vk.resolveProgram(ProgramId.Terrain);
		if (fallbackTerrain.isEmpty() || fallbackTerrain.get().getVertexSource().isEmpty() || fallbackTerrain.get().getFragmentSource().isEmpty()) {
			return;
		}

		try {
			this.solidProgram = compileLodProgram("farlands_gbuf_terrain", fallbackTerrain.get(), vk, true);
			Optional<ProgramSource> fallbackWater = vk.resolveProgram(ProgramId.Water);
			if (fallbackWater.isPresent()
				&& fallbackWater.get() != fallbackTerrain.get()
				&& fallbackWater.get().getVertexSource().isPresent()
				&& fallbackWater.get().getFragmentSource().isPresent()) {
				this.fluidProgram = compileLodProgram("farlands_gbuf_water", fallbackWater.get(), vk, true);
				this.ownFluidProgram = true;
			} else {
				this.fluidProgram = this.solidProgram;
				this.ownFluidProgram = false;
			}
			int[] ids = LodBlockIds.resolveWaterAndLava(vk.getPack().getIdMap());
			this.waterEntityId = ids[0];
			this.lavaEntityId = ids[1];
			this.gbufferFallback = true;
			this.ready = true;
			Farlands.LOG.info(
				"[Vulkan] Enabled Farlands GBuffer fallback (no dh_terrain in pack; waterId={}, lavaId={})",
				this.waterEntityId, this.lavaEntityId
			);
		} catch (RuntimeException e) {
			Farlands.LOG.warn("[Vulkan] Farlands GBuffer fallback compilation failed; disabling distant terrain for this pack", e);
			this.release();
			this.pipeline = vk;
		}
	}

	private static VulkanShaderProgram compileLodProgram(String name, ProgramSource source, VulkanWorldRenderingPipeline vk, boolean gbufferFallback) {
		Map<PatchShaderType, String> code = gbufferFallback
			? TransformPatcher.patchGbufferLod(
				name,
				source.getVertexSource().orElseThrow(),
				source.getTessControlSource().orElse(null),
				source.getTessEvalSource().orElse(null),
				source.getGeometrySource().orElse(null),
				source.getFragmentSource().orElseThrow(),
				vk.getTextureMap(),
				vk.getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW)
			)
			: TransformPatcher.patchDHTerrain(
				name,
				source.getVertexSource().orElseThrow(),
				source.getTessControlSource().orElse(null),
				source.getTessEvalSource().orElse(null),
				source.getGeometrySource().orElse(null),
				source.getFragmentSource().orElseThrow(),
				vk.getTextureMap(),
				vk.getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW)
			);
		ShaderPrinter.printProgram(name).addSources(code).print();

		int[] drawBuffers = source.getDirectives().getDrawBuffers();
		if (drawBuffers == null || drawBuffers.length == 0) {
			drawBuffers = new int[]{0};
		}
		for (int buf : drawBuffers) {
			vk.getRenderTargets().getOrCreate(buf);
		}

		AlphaTest alpha = source.getDirectives().getAlphaTestOverride().orElse(AlphaTests.OFF);
		BlendModeOverride blendOverride = source.getDirectives().getBlendModeOverride().orElse(null);
		List<BufferBlendOverride> overrides = new ArrayList<>();
		int[] finalDrawBuffers = drawBuffers;
		source.getDirectives().getBufferBlendOverrides().forEach(info -> {
			int idx = Ints.indexOf(finalDrawBuffers, info.index());
			if (idx > -1) {
				overrides.add(new BufferBlendOverride(idx, info.blendMode()));
			}
		});

		return new VulkanShaderProgram(
			name,
			vk,
			code.get(PatchShaderType.VERTEX),
			code.get(PatchShaderType.FRAGMENT),
			drawBuffers,
			alpha,
			blendOverride,
			overrides,
			false,
			false,
			true,
			gbufferFallback,
			TextureStage.GBUFFERS_AND_SHADOW,
			ImmutableSet.of(),
			null,
			null,
			uniforms -> {
				CommonUniforms.addCommonUniforms(uniforms, vk.getPack().getIdMap(), vk.getPackDirectives(), vk.getFrameUpdateNotifier(), FogMode.PER_VERTEX);
				BuiltinReplacementUniforms.addBuiltinReplacementUniforms(uniforms);
				VanillaUniforms.addVanillaUniforms(uniforms);
			},
			vk.getCustomUniforms()
		);
	}

	private void release() {
		if (this.solidProgram != null) {
			this.solidProgram.close();
		}
		if (this.fluidProgram != null && this.ownFluidProgram) {
			this.fluidProgram.close();
		}
		if (this.pipeline != null && !this.pipeline.isDestroyed()) {
			this.pipeline.getRenderTargets().setDhDepthActive(false);
		}
		this.solidProgram = null;
		this.fluidProgram = null;
		this.ownFluidProgram = false;
		this.gbufferFallback = false;
		this.waterEntityId = -1;
		this.lavaEntityId = -1;
		this.pipeline = null;
		this.ready = false;
		IrisState.gbufferFallback = false;
		IrisState.depthTex = 0;
		IrisState.depthTexNoTranslucent = 0;
	}

	@Override
	public void frame(float near, float far) {
		this.frameCounter++;
		this.flushPendingDeletes(false);

		Matrix4f g = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferProjection());
		if (this.gbufferFallback) {
			this.projection = g;
			this.modelView = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());
			IrisState.projection = new Matrix4f(this.projection);
			return;
		}
		float n = g.m32() / (g.m22() - 1.0F);
		float f = g.m32() / (g.m22() + 1.0F);
		if (Float.isFinite(n) && Float.isFinite(f) && n > 0.0F && f > n) {
			float lodNear = Math.max(n, Math.min(LOD_NEAR_MAX, LOD_NEAR_SHARE * Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F));
			boolean clip = lodNear > n && lodNear < f * 0.5F;
			if (clip) {
				g.m22((f + lodNear) / (lodNear - f));
				g.m32(2.0F * f * lodNear / (lodNear - f));
			}

			this.projection = g;
			IrisState.near = clip ? lodNear : n;
			IrisState.far = f;
		} else {
			this.projection = new Matrix4f().setPerspective(g.perspectiveFov(), g.m11() / g.m00(), near, far);
		}

		this.modelView = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());
		IrisState.projection = new Matrix4f(this.projection);
	}

	@Override
	public int[] upload(ByteBuffer data, int quads) {
		if (quads <= 0 || data == null || !data.hasRemaining()) {
			return new int[]{0, 0};
		}
		this.ensureIndices(quads);
		int id = this.nextBufferId++;
		if (this.nextBufferId <= 0) {
			this.nextBufferId = 1;
		}
		while (this.vertexBuffers.containsKey(id)) {
			id = this.nextBufferId++;
			if (this.nextBufferId <= 0) {
				this.nextBufferId = 1;
			}
		}
		int labelId = id;
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(
			() -> "pryzma_vk_dh_tile_" + labelId,
			GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
			data
		);
		this.vertexBuffers.put(id, buffer);
		return new int[]{id, id};
	}

	@Override
	public void delete(int vbo, int vao) {
		int id = vao != 0 ? vao : vbo;
		if (id != 0) {
			GpuBuffer buffer = this.vertexBuffers.remove(id);
			if (buffer != null) {
				this.pendingDeletes.add(new PendingBufferDelete(this.frameCounter, buffer));
			}
		}
	}

	private void flushPendingDeletes(boolean all) {
		while (!this.pendingDeletes.isEmpty() && (all || this.frameCounter - this.pendingDeletes.peekFirst().frame() > DELETE_DELAY_FRAMES)) {
			GpuBuffer buf = this.pendingDeletes.pollFirst().buffer();
			if (!buf.isClosed()) {
				buf.close();
			}
		}
	}

	private void ensureIndices(int quads) {
		if (quads > this.indexQuads || this.indexBuffer == null || this.indexBuffer.isClosed()) {
			int count = Math.max(quads, Math.max(4096, this.indexQuads * 2));
			ByteBuffer bytes = MemoryUtil.memAlloc(count * 6 * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
			try {
				for (int q = 0; q < count; q++) {
					int v = q * 4;
					bytes.putInt(v).putInt(v + 1).putInt(v + 2).putInt(v + 2).putInt(v + 3).putInt(v);
				}
				bytes.flip();
				if (this.indexBuffer != null && !this.indexBuffer.isClosed()) {
					this.pendingDeletes.add(new PendingBufferDelete(this.frameCounter, this.indexBuffer));
				}
				this.indexBuffer = RenderSystem.getDevice().createBuffer(
					() -> "pryzma_vk_dh_indices",
					GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
					bytes
				);
			} finally {
				MemoryUtil.memFree(bytes);
			}
			this.indexQuads = count;
		}
	}

	@Override
	public void begin(boolean fluid, float near) {
		if (!this.ready || this.pipeline == null || this.pipeline.isDestroyed()) {
			return;
		}
		VulkanShaderProgram program = fluid ? this.fluidProgram : this.solidProgram;
		if (program == null) {
			return;
		}

		VulkanRenderTargets rts = this.pipeline.getRenderTargets();
		if (!this.gbufferFallback) {
			rts.ensureDhDepth();
			if (!fluid) {
				rts.clearDhDepth();
			}
		}
		if (this.indexBuffer == null || this.indexBuffer.isClosed()) {
			this.ensureIndices(4096);
		}

		ImmutableSet<Integer> colorFlipped = fluid
			? this.pipeline.getFlippedAfterTranslucent()
			: this.pipeline.getFlippedAfterPrepare();
		int[] drawBuffers = program.getDrawBuffers();
		RenderPassLayout layout = this.gbufferFallback
			? rts.getOrCreateLayout(drawBuffers, true)
			: rts.getOrCreateDhLayout(drawBuffers);
		RenderPassDescriptor.Builder descBuilder = RenderPassDescriptor.builder(
			() -> this.gbufferFallback
				? (fluid ? "pryzma_vk_lod_gbuf_water" : "pryzma_vk_lod_gbuf_terrain")
				: (fluid ? "pryzma_vk_dh_water" : "pryzma_vk_dh_terrain"),
			layout
		);
		for (int buf : drawBuffers) {
			descBuilder.withAttachment(rts.getOrCreate(buf).view(colorFlipped.contains(buf)));
		}
		descBuilder.withAttachment(this.gbufferFallback ? rts.getMainDepthAttachmentView() : rts.getDhDepthAttachmentView());

		int passW = rts.getWidth();
		int passH = rts.getHeight();
		RenderPassDescriptor descriptor = descBuilder.build(new RenderPass.RenderArea(0, 0, passW, passH));
		VulkanRenderPipeline vkPipeline = program.getOrCompileDhPipeline(
			layout.subpass(0), fluid, net.pryzma.shader.PryzmaShaders.isWorldWireframeActive()
		);

		float lodClip = this.gbufferFallback
			? Math.max(16.0F, (Minecraft.getInstance().options.getEffectiveRenderDistance() - 1) * 16.0F)
			: 0.0F;
		program.prepareDhPassUniforms(
			this.projection,
			this.modelView,
			near,
			lodClip,
			this.gbufferFallback ? this.waterEntityId : -1,
			this.gbufferFallback ? this.lavaEntityId : -1,
			passW,
			passH,
			this.pipeline.getFrameCounter(),
			this.pipeline.getTickCounter()
		);

		VulkanCommandEncoder vkEncoder = PrVk.encoder();
		RenderPassBackend vkPass = vkEncoder.createRenderPass(descriptor);
		VulkanRenderPassExt ext = (VulkanRenderPassExt) vkPass;
		ext.pryzma$setFullscreenContext(colorFlipped, this.pipeline.getShadowFlipped());
		vkPass.setPipeline(vkPipeline);
		vkPass.setIndexBuffer(this.indexBuffer, IndexType.INT);

		this.activePass = vkPass;
		this.activeProgram = program;
		this.activeColorFlipped = colorFlipped;
	}

	@Override
	public void draw(boolean fluid, int vao, float x, float y, float z, int firstQuad, int quads) {
		if (quads <= 0 || this.activePass == null || this.activeProgram == null) {
			return;
		}
		GpuBuffer vb = this.vertexBuffers.get(vao);
		if (vb == null || vb.isClosed()) {
			return;
		}
		this.activeProgram.setDhModelOffset(x, y, z);
		((VulkanRenderPassExt) this.activePass).pryzma$markDescriptorsDirty();
		this.activePass.setVertexBuffer(0, vb.slice());
		this.activePass.drawIndexed(quads * 6, 1, 0, firstQuad * 4, 0);
	}

	@Override
	public void end(boolean fluid) {
		VulkanShaderProgram finishedProgram = this.activeProgram;
		ImmutableSet<Integer> finishedFlipped = this.activeColorFlipped;
		if (this.activePass != null) {
			this.activePass = null;
			this.activeProgram = null;
			this.activeColorFlipped = null;
			PrVk.encoder().submitRenderPass();
		}

		if (this.pipeline != null && !this.pipeline.isDestroyed()) {
			VulkanRenderTargets rts = this.pipeline.getRenderTargets();
			if (!this.gbufferFallback && !fluid) {
				rts.copyDhPreTranslucentDepth();
			}
			if (finishedProgram != null && finishedFlipped != null) {
				for (int buf : finishedProgram.getDrawBuffers()) {
					rts.invalidateMipmap(buf, finishedFlipped.contains(buf));
				}
			}
		}
	}

	@Override
	public void clear() {
		if (this.ready && !this.gbufferFallback && this.pipeline != null && !this.pipeline.isDestroyed()) {
			VulkanRenderTargets rts = this.pipeline.getRenderTargets();
			rts.ensureDhDepth();
			rts.clearDhDepth();
		}
	}

	@Override
	public void close() {
		this.release();
		for (GpuBuffer buf : this.vertexBuffers.values()) {
			if (buf != null && !buf.isClosed()) {
				buf.close();
			}
		}
		this.vertexBuffers.clear();
		this.flushPendingDeletes(true);
		if (this.indexBuffer != null && !this.indexBuffer.isClosed()) {
			this.indexBuffer.close();
		}
		this.indexBuffer = null;
		this.indexQuads = 0;
	}
}
