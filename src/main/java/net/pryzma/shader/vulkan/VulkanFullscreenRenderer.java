package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Ints;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.Minecraft;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.blending.AlphaTests;
import net.pryzma.shader.gl.blending.BlendModeOverride;
import net.pryzma.shader.gl.blending.BufferBlendOverride;
import net.pryzma.shader.gl.framebuffer.ViewportData;
import net.pryzma.shader.gl.state.FogMode;
import net.pryzma.shader.pipeline.transform.PatchShaderType;
import net.pryzma.shader.pipeline.transform.ShaderPrinter;
import net.pryzma.shader.pipeline.transform.TransformPatcher;
import net.pryzma.shader.shaderpack.programs.ComputeSource;
import net.pryzma.shader.shaderpack.programs.ProgramSource;
import net.pryzma.shader.shaderpack.properties.PackDirectives;
import net.pryzma.shader.shaderpack.properties.ProgramDirectives;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import net.pryzma.shader.targets.BufferFlipper;
import net.pryzma.shader.uniforms.CommonUniforms;
import net.pryzma.shader.uniforms.FrameUpdateNotifier;
import net.pryzma.shader.uniforms.custom.CustomUniforms;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Executes fullscreen shader stages ({@code begin}, {@code prepare}, {@code deferred},
 * {@code composite}, {@code shadowcomp}, and {@code final}) natively on Vulkan using a
 * single oversized triangle vertex buffer matching {@code CompositeTransformer}'s {@code Position} + {@code UV0} layout.
 */
public final class VulkanFullscreenRenderer implements AutoCloseable {
	private final VulkanWorldRenderingPipeline owner;
	private final GpuBuffer fullscreenQuad;
	private boolean closed;

	public VulkanFullscreenRenderer(VulkanWorldRenderingPipeline owner) {
		this.owner = owner;
		// Standard [0,1]x[0,1] fullscreen quad (2 triangles = 6 vertices) matching OpenGL FullScreenQuadRenderer.
		// Essential for packs like Nostalgia whose VS rescales/offsets gl_Position.xy (VertexDownscaling, bloom_0).
		ByteBuffer vb = MemoryUtil.memAlloc(6 * 5 * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
		try {
			// Triangle 1: (0,0), (1,0), (1,1)
			vb.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
			vb.putFloat(1.0f).putFloat(0.0f).putFloat(0.0f).putFloat(1.0f).putFloat(0.0f);
			vb.putFloat(1.0f).putFloat(1.0f).putFloat(0.0f).putFloat(1.0f).putFloat(1.0f);
			// Triangle 2: (0,0), (1,1), (0,1)
			vb.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
			vb.putFloat(1.0f).putFloat(1.0f).putFloat(0.0f).putFloat(1.0f).putFloat(1.0f);
			vb.putFloat(0.0f).putFloat(1.0f).putFloat(0.0f).putFloat(0.0f).putFloat(1.0f);
			vb.flip();
			this.fullscreenQuad = RenderSystem.getDevice().createBuffer(
				() -> "pryzma_vk_fullscreen_quad",
				GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
				vb
			);
		} finally {
			MemoryUtil.memFree(vb);
		}
	}

	public static final class Pass implements AutoCloseable {
		final String name;
		@Nullable
		final VulkanShaderProgram program;
		final VulkanComputeProgram[] computes;
		final int[] drawBuffers;
		final ImmutableSet<Integer> stageReadsFromAlt;
		final ImmutableSet<Integer> mipmappedBuffers;
		final ViewportData viewportScale;
		final boolean isShadowComp;

		Pass(
			String name,
			@Nullable VulkanShaderProgram program,
			VulkanComputeProgram[] computes,
			int[] drawBuffers,
			ImmutableSet<Integer> stageReadsFromAlt,
			ImmutableSet<Integer> mipmappedBuffers,
			ViewportData viewportScale,
			boolean isShadowComp
		) {
			this.name = name;
			this.program = program;
			this.computes = computes != null ? computes : new VulkanComputeProgram[0];
			this.drawBuffers = drawBuffers;
			this.stageReadsFromAlt = stageReadsFromAlt;
			this.mipmappedBuffers = mipmappedBuffers != null ? mipmappedBuffers : ImmutableSet.of();
			this.viewportScale = viewportScale;
			this.isShadowComp = isShadowComp;
		}

		@Override
		public void close() {
			if (program != null) {
				program.close();
			}
			for (VulkanComputeProgram c : computes) {
				if (c != null) {
					c.close();
				}
			}
		}
	}

	public static final class CompositeStage implements AutoCloseable {
		private final VulkanFullscreenRenderer renderer;
		private final ImmutableList<Pass> passes;
		private final ImmutableSet<Integer> flippedAtLeastOnceFinal;
		private final boolean isShadowComp;
		private final int computeCount;

		public CompositeStage(
			VulkanFullscreenRenderer renderer,
			VulkanWorldRenderingPipeline owner,
			PackDirectives packDirectives,
			ProgramSource[] sources,
			@Nullable ComputeSource[][] computes,
			BufferFlipper bufferFlipper,
			TextureStage textureStage,
			ImmutableMap<Integer, Boolean> explicitPreFlips,
			FrameUpdateNotifier updateNotifier,
			CustomUniforms customUniforms,
			boolean isShadowComp
		) {
			this.renderer = renderer;
			this.isShadowComp = isShadowComp;

			explicitPreFlips.forEach((buffer, shouldFlip) -> {
				if (Boolean.TRUE.equals(shouldFlip)) {
					bufferFlipper.flip(buffer);
				}
			});

			ImmutableList.Builder<Pass> passBuilder = ImmutableList.builder();
			ImmutableSet.Builder<Integer> flippedOnceBuilder = ImmutableSet.builder();
			int totalComputes = 0;

			int maxLen = Math.max(sources != null ? sources.length : 0, computes != null ? computes.length : 0);
			for (int i = 0; i < maxLen; i++) {
				ProgramSource source = (sources != null && i < sources.length) ? sources[i] : null;
				ComputeSource[] passComputesSrc = (computes != null && i < computes.length) ? computes[i] : null;
				boolean hasFrag = source != null && source.isValid();
				boolean hasComp = false;
				if (passComputesSrc != null) {
					for (ComputeSource cs : passComputesSrc) {
						if (cs != null && cs.isValid()) {
							hasComp = true;
							break;
						}
					}
				}
				if (!hasFrag && !hasComp) {
					continue;
				}

				ImmutableSet<Integer> flipped = bufferFlipper.snapshot();
				ImmutableSet<Integer> flippedAtLeastOnceSnapshot = flippedOnceBuilder.build();

				List<VulkanComputeProgram> compiledComputes = new ArrayList<>();
				if (hasComp) {
					for (ComputeSource cs : passComputesSrc) {
						if (cs != null && cs.isValid()) {
							compiledComputes.add(new VulkanComputeProgram(
								cs, owner, textureStage, flippedAtLeastOnceSnapshot, updateNotifier, customUniforms
							));
							totalComputes++;
						}
					}
				}
				VulkanComputeProgram[] compArr = compiledComputes.toArray(new VulkanComputeProgram[0]);

				if (!hasFrag) {
					String cname = passComputesSrc[0] != null ? passComputesSrc[0].getName() : (textureStage.name().toLowerCase() + "_compute_" + i);
					passBuilder.add(new Pass(
						cname,
						null,
						compArr,
						new int[0],
						flipped,
						ImmutableSet.of(),
						null,
						isShadowComp
					));
					continue;
				}

				ProgramDirectives directives = source.getDirectives();
				int[] drawBuffers = directives.getDrawBuffers();
				if (drawBuffers == null || drawBuffers.length == 0) {
					drawBuffers = new int[]{0};
				}

				// Ensure every written render target exists before compiling the pass
				if (isShadowComp) {
					VulkanShadowRenderTargets srt = owner.getOrCreateShadowRenderTargets();
					for (int buf : drawBuffers) {
						srt.getOrCreateColor(buf);
					}
				} else {
					for (int buf : drawBuffers) {
						owner.getRenderTargets().getOrCreate(buf);
					}
				}

				VulkanShaderProgram program = compileCompositeProgram(
					owner, source, drawBuffers, textureStage, flippedAtLeastOnceSnapshot, updateNotifier, customUniforms, isShadowComp
				);

				ImmutableMap<Integer, Boolean> explicitFlips = directives.getExplicitFlips();
				for (int buffer : drawBuffers) {
					if (Boolean.FALSE.equals(explicitFlips.get(buffer))) {
						continue;
					}
					bufferFlipper.flip(buffer);
					flippedOnceBuilder.add(buffer);
				}
				explicitFlips.forEach((buffer, shouldFlip) -> {
					if (Boolean.TRUE.equals(shouldFlip)) {
						bufferFlipper.flip(buffer);
						flippedOnceBuilder.add(buffer);
					}
				});

				passBuilder.add(new Pass(
					source.getName(),
					program,
					compArr,
					drawBuffers,
					flipped,
					directives.getMipmappedBuffers(),
					directives.getViewportScale(),
					isShadowComp
				));
			}

			this.passes = passBuilder.build();
			this.flippedAtLeastOnceFinal = flippedOnceBuilder.build();
			this.computeCount = totalComputes;
		}

		public int getComputeCount() {
			return computeCount;
		}

		public boolean hasShadowSamplers() {
			for (Pass p : passes) {
				if (p.program != null && p.program.hasShadowSamplers()) {
					return true;
				}
				for (VulkanComputeProgram c : p.computes) {
					if (c.hasShadowSamplers()) {
						return true;
					}
				}
			}
			return false;
		}

		public ImmutableSet<Integer> getFlippedAtLeastOnceFinal() {
			return flippedAtLeastOnceFinal;
		}

		public void renderAll() {
			for (int i = 0; i < passes.size(); i++) {
				renderer.executeCompositePass(passes.get(i));
			}
		}

		@Override
		public void close() {
			for (Pass p : passes) {
				p.close();
			}
		}
	}

	private static VulkanShaderProgram compileCompositeProgram(
		VulkanWorldRenderingPipeline owner,
		ProgramSource source,
		int[] drawBuffers,
		TextureStage stage,
		ImmutableSet<Integer> flippedAtLeastOnceSnapshot,
		FrameUpdateNotifier updateNotifier,
		CustomUniforms customUniforms,
		boolean isShadowComp
	) {
		Map<PatchShaderType, String> transformed = TransformPatcher.patchComposite(
			source.getName(),
			source.getVertexSource().orElseThrow(RuntimeException::new),
			source.getGeometrySource().orElse(null),
			source.getFragmentSource().orElseThrow(RuntimeException::new),
			stage,
			owner.getTextureMap(),
			owner.getTextureOverrides(stage)
		);
		ShaderPrinter.printProgram(source.getName()).addSources(transformed).print();

		List<BufferBlendOverride> overrides = new ArrayList<>();
		source.getDirectives().getBufferBlendOverrides().forEach(info -> {
			int idx = Ints.indexOf(drawBuffers, info.index());
			if (idx > -1) {
				overrides.add(new BufferBlendOverride(idx, info.blendMode()));
			}
		});
		BlendModeOverride blendOverride = source.getDirectives().getBlendModeOverride().orElse(null);

		return new VulkanShaderProgram(
			source.getName(),
			owner,
			transformed.get(PatchShaderType.VERTEX),
			transformed.get(PatchShaderType.FRAGMENT),
			drawBuffers,
			AlphaTests.OFF,
			blendOverride,
			overrides,
			false,
			true,
			stage,
			flippedAtLeastOnceSnapshot,
			null,
			null,
			uniforms -> {
				CommonUniforms.addCommonUniforms(uniforms, owner.getPack().getIdMap(), owner.getPackDirectives(), updateNotifier, FogMode.OFF);
			},
			customUniforms
		);
	}

	@Nullable
	public VulkanShaderProgram compileFinalProgram(
		@Nullable ProgramSource source,
		ImmutableSet<Integer> flippedAtLeastOnceFinal,
		FrameUpdateNotifier updateNotifier,
		CustomUniforms customUniforms
	) {
		if (source == null || !source.isValid()) {
			return null;
		}
		return compileCompositeProgram(
			owner, source, new int[]{0}, TextureStage.COMPOSITE_AND_FINAL, flippedAtLeastOnceFinal, updateNotifier, customUniforms, false
		);
	}

	void executeCompositePass(Pass pass) {
		// 1. Dispatch any compute shaders attached to this pass index BEFORE the fragment pass (matches CompositeRenderer)
		if (pass.computes.length > 0) {
			float compW;
			float compH;
			ImmutableSet<Integer> cFlip;
			ImmutableSet<Integer> sFlip;
			if (pass.isShadowComp) {
				VulkanShadowRenderTargets srt = owner.getShadowRenderTargets();
				if (srt == null) {
					return;
				}
				compW = srt.getResolution();
				compH = srt.getResolution();
				cFlip = owner.getFlippedBeforeShadow();
				sFlip = pass.stageReadsFromAlt;
			} else {
				VulkanRenderTargets rts = owner.getRenderTargets();
				compW = rts.getWidth();
				compH = rts.getHeight();
				cFlip = pass.stageReadsFromAlt;
				sFlip = owner.getShadowFlipped();
			}
			for (VulkanComputeProgram compute : pass.computes) {
				compute.dispatch(compW, compH, cFlip, sFlip);
			}
			if (!pass.isShadowComp) {
				owner.getRenderTargets().invalidateAllMipmaps();
			}
		}

		if (pass.program == null) {
			return;
		}

		VulkanCommandEncoder vkEncoder = PrVk.encoder();
		RenderPassLayout layout;
		int passW;
		int passH;
		RenderPassDescriptor.Builder descBuilder;

		if (pass.isShadowComp) {
			VulkanShadowRenderTargets srt = owner.getShadowRenderTargets();
			if (srt == null) {
				return;
			}
			layout = srt.getOrCreateLayout(pass.drawBuffers, false);
			descBuilder = RenderPassDescriptor.builder(() -> "pryzma_vk_" + pass.name, layout);
			passW = srt.getResolution();
			passH = srt.getResolution();
			for (int buf : pass.drawBuffers) {
				// Composite writes to MAIN if flipped contains buf, else ALT
				boolean writeAlt = !pass.stageReadsFromAlt.contains(buf);
				descBuilder.withAttachment(srt.getOrCreateColor(buf).view(writeAlt));
			}
		} else {
			VulkanRenderTargets rts = owner.getRenderTargets();
			// Generate mipmaps on demand for any colortex requested by this pass BEFORE opening the VkRenderPass
			for (int mipBuf : pass.mipmappedBuffers) {
				rts.ensureMipmaps(mipBuf, pass.stageReadsFromAlt.contains(mipBuf));
			}
			layout = rts.getOrCreateLayout(pass.drawBuffers, false);
			descBuilder = RenderPassDescriptor.builder(() -> "pryzma_vk_" + pass.name, layout);
			VulkanRenderTargets.TargetEntry first = rts.getOrCreate(pass.drawBuffers[0]);
			passW = first.width;
			passH = first.height;
			for (int buf : pass.drawBuffers) {
				// Composite writes to MAIN if flipped contains buf, else ALT
				boolean writeAlt = !pass.stageReadsFromAlt.contains(buf);
				descBuilder.withAttachment(rts.getOrCreate(buf).view(writeAlt));
			}
		}

		RenderPassDescriptor descriptor = descBuilder.build(new RenderPass.RenderArea(0, 0, passW, passH));
		VulkanRenderPipeline vkPipeline = pass.program.getOrCompileFullscreenPipeline(layout.subpass(0), false);

		RenderPassBackend vkPass = vkEncoder.createRenderPass(descriptor);
		try {
			VulkanRenderPassExt ext = (VulkanRenderPassExt) vkPass;
			if (pass.isShadowComp) {
				ext.pryzma$setFullscreenContext(owner.getFlippedBeforeShadow(), pass.stageReadsFromAlt);
			} else {
				ext.pryzma$setFullscreenContext(pass.stageReadsFromAlt, owner.getShadowFlipped());
			}
			vkPass.setPipeline(vkPipeline);

			ViewportData vp = pass.viewportScale;
			if (vp != null && (vp.scale() != 1.0f || vp.viewportX() != 0.0f || vp.viewportY() != 0.0f)) {
				int vx = Math.max(0, (int) (passW * vp.viewportX()));
				int vy = Math.max(0, (int) (passH * vp.viewportY()));
				int vw = Math.max(1, Math.min(passW - vx, (int) (passW * vp.scale())));
				int vh = Math.max(1, Math.min(passH - vy, (int) (passH * vp.scale())));
				vkPass.setViewport(vx, vy, vw, vh);
				vkPass.enableScissor(vx, vy, vw, vh);
			}

			vkPass.setVertexBuffer(0, fullscreenQuad.slice());
			vkPass.draw(6, 1, 0, 0);
		} finally {
			vkEncoder.submitRenderPass();
		}

		if (!pass.isShadowComp) {
			VulkanRenderTargets rts = owner.getRenderTargets();
			for (int buf : pass.drawBuffers) {
				boolean writeAlt = !pass.stageReadsFromAlt.contains(buf);
				rts.invalidateMipmap(buf, writeAlt);
			}
		}
	}

	public void renderFinalPass(
		@Nullable VulkanShaderProgram finalProgram,
		ImmutableSet<Integer> finalMipmappedBuffers,
		ImmutableSet<Integer> finalFlipped,
		IntList buffersToClear
	) {
		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		GpuTexture mainColor = main.getColorTexture();
		GpuTextureView mainColorView = main.getColorTextureView();
		if (mainColor == null || mainColorView == null) {
			return;
		}

		if (finalProgram != null) {
			VulkanRenderTargets rts = owner.getRenderTargets();
			for (int mipBuf : finalMipmappedBuffers) {
				rts.ensureMipmaps(mipBuf, finalFlipped.contains(mipBuf));
			}
			VulkanCommandEncoder vkEncoder = PrVk.encoder();
			RenderPassLayout layout = rts.getOrCreateLayoutByFormats(
				new GpuFormat[]{mainColor.getFormat()}, null
			);
			RenderPassDescriptor.Builder descBuilder = RenderPassDescriptor.builder(() -> "pryzma_vk_final", layout);
			descBuilder.withAttachment(mainColorView);
			RenderPassDescriptor descriptor = descBuilder.build(new RenderPass.RenderArea(0, 0, main.width, main.height));
			VulkanRenderPipeline vkPipeline = finalProgram.getOrCompileFullscreenPipeline(layout.subpass(0), true);

			RenderPassBackend vkPass = vkEncoder.createRenderPass(descriptor);
			try {
				VulkanRenderPassExt ext = (VulkanRenderPassExt) vkPass;
				ext.pryzma$setFullscreenContext(finalFlipped, owner.getShadowFlipped());
				vkPass.setPipeline(vkPipeline);
				vkPass.setVertexBuffer(0, fullscreenQuad.slice());
				vkPass.draw(6, 1, 0, 0);
			} finally {
				vkEncoder.submitRenderPass();
			}
		} else {
			// Pack has no final.fsh: copy colortex0 directly into mainRenderTarget if format matches
			VulkanRenderTargets.TargetEntry col0 = owner.getRenderTargets().getOrCreate(0);
			GpuTexture src = col0.texture(finalFlipped.contains(0));
			if (src.getFormat() == mainColor.getFormat() && col0.width == main.width && col0.height == main.height) {
				RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
					src, mainColor, 0, 0, 0, 0, 0, main.width, main.height
				);
			}
		}

		// Swap persistent (non-cleared) flipped targets from alt back to main for next frame
		VulkanRenderTargets rts = owner.getRenderTargets();
		for (int targetIdx : finalFlipped) {
			if (buffersToClear.contains(targetIdx)) {
				continue;
			}
			VulkanRenderTargets.TargetEntry entry = rts.get(targetIdx);
			if (entry != null) {
				RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
					entry.altTexture, entry.mainTexture, 0, 0, 0, 0, 0, entry.width, entry.height
				);
			}
		}
		// Reset mipmap validity at frame end (matches OpenGL FinalPassRenderer.resetRenderTarget)
		// so next frame's passes never sample stale or unpopulated mip levels before ensureMipmaps().
		rts.invalidateAllMipmaps();
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		fullscreenQuad.close();
	}
}
