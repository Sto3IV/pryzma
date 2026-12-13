package net.pryzma.shader.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.opengl.GlDevice;
import com.mojang.renderpearl.backend.opengl.GlProgram;
import com.mojang.renderpearl.backend.opengl.GlRenderPipeline;
import com.mojang.renderpearl.backend.opengl.VertexArray;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.pryzma.shader.vulkan.VulkanShaderProgram;
import net.pryzma.shader.vulkan.VulkanWorldRenderingPipeline;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.mixinterface.GlRenderPipelineAccess;
import net.pryzma.shader.pipeline.PrPipelines;
import net.pryzma.shader.pipeline.ShadedWorldRenderingPipeline;
import net.pryzma.shader.pipeline.WorldRenderingPipeline;
import net.pryzma.shader.pipeline.programs.PrBindings;
import net.pryzma.shader.pipeline.programs.ShaderKey;
import net.pryzma.shader.vertices.ImmediateState;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mixin(RenderSystem.class)
public abstract class MixinShaderManager_Overrides {
	@Unique
	private static final Set<RenderPipeline> missingShaders = new HashSet<>();
	@Unique
	private static final Map<CompiledRenderPipeline, Map<GlProgram, Map<List<VertexFormat>, FrontendRenderPipeline>>> pryzma$overrides = new IdentityHashMap<>();
	@Unique
	private static final Map<CompiledRenderPipeline, Map<VulkanShaderProgram, Map<List<VertexFormat>, FrontendRenderPipeline>>> pryzma$vkOverrides = new IdentityHashMap<>();

	@Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"), cancellable = true)
	private static void pryzma$redirectProgram(RenderPipeline renderPipeline, RenderPassLayout.Subpass subpass, CallbackInfoReturnable<CompiledRenderPipeline> cir) {
		if (renderPipeline == RenderPipelines.ANIMATE_SPRITE_BLIT || renderPipeline == RenderPipelines.ANIMATE_SPRITE_INTERPOLATE) {
			return;
		}
		if (cir.getReturnValue() == null) {
			return;
		}

		WorldRenderingPipeline pipeline = PryzmaShaders.getPipelineManager().getPipelineNullable();

		if (pipeline instanceof ShadedWorldRenderingPipeline shadedPipeline && shadedPipeline.shouldOverrideShaders() && !ImmediateState.bypass) {
			ShaderKey shaderKey = PrPipelines.getPipeline(shadedPipeline, renderPipeline);
			GlProgram program = shaderKey == null ? null : shadedPipeline.getShaderMap().getShader(shaderKey);

			var old2 = (FrontendRenderPipeline) cir.getReturnValue();
			var oldProgram = (GlRenderPipeline) old2.backendRenderPipeline();

			if (program != null) {
				GlDevice device = (GlDevice) ((GpuDeviceAccessor) RenderSystem.getDevice()).getBackend();
				List<VertexFormat> vertexFormats = new ArrayList<>(renderPipeline.getVertexFormatBindings());
				FrontendRenderPipeline cached = pryzma$overrides
					.computeIfAbsent(old2, unused -> new IdentityHashMap<>())
					.computeIfAbsent(program, unused -> new HashMap<>())
					.get(vertexFormats);
				if (cached != null) {
					cir.setReturnValue(cached);
					return;
				}

				CompiledRenderPipeline.CreateInfo createInfo = pryzma$createInfo(((GlRenderPipelineAccess) oldProgram).getCreateInfo(), program, vertexFormats);
				VertexArray vertexArray = VertexArray.createSource(GL.getCapabilities(), new HashSet<>()).apply(program, createInfo);
				FrontendRenderPipeline replacement = new FrontendRenderPipeline(old2.name(), new GlRenderPipeline(device, createInfo, program, vertexArray),
					old2.usedVertexBufferSlots(), PrBindings.canonicalUniformIndices(), old2.uniforms(), old2.colorTargetStates(), old2.wantsDepthTexture(), old2.pushConstantSize(), old2.subpass());
				pryzma$overrides.get(old2).get(program).put(vertexFormats, replacement);
				cir.setReturnValue(replacement);
			} else if (missingShaders.add(renderPipeline)) {
				if (renderPipeline.getLocation().getNamespace().equals("minecraft")) {
					PryzmaShaders.logger.fatal("Missing program " + renderPipeline.getLocation() + " in override list. This is likely a Pryzma bug!", new Throwable());
				} else {
					PryzmaShaders.logger.error("Missing program " + renderPipeline.getLocation() + " in override list. This is not a critical problem, but it could lead to weird rendering.", new Throwable());
				}
			}
		} else if (pipeline instanceof VulkanWorldRenderingPipeline vkPipeline && vkPipeline.shouldOverrideShaders() && !ImmediateState.bypass) {
			ShaderKey shaderKey = PrPipelines.getPipeline(vkPipeline, renderPipeline);
			VulkanShaderProgram program = shaderKey == null ? null : vkPipeline.getOrCompileShader(shaderKey);

			if (program != null) {
				var old2 = (FrontendRenderPipeline) cir.getReturnValue();
				List<VertexFormat> vertexFormats = new ArrayList<>(renderPipeline.getVertexFormatBindings());
				FrontendRenderPipeline cached = pryzma$vkOverrides
					.computeIfAbsent(old2, unused -> new IdentityHashMap<>())
					.computeIfAbsent(program, unused -> new HashMap<>())
					.get(vertexFormats);
				if (cached != null && !cached.isClosed()) {
					cir.setReturnValue(cached);
					return;
				}

				RenderPassLayout targetLayout = program.isShadowPass()
					? vkPipeline.getOrCreateShadowRenderTargets().getOrCreateLayout(program.getDrawBuffers(), true)
					: vkPipeline.getRenderTargets().getOrCreateLayout(program.getDrawBuffers(), true);

				VulkanRenderPipeline vkRenderPipeline = program.getOrCompileWorldPipeline(
					renderPipeline, targetLayout.subpass(0), vertexFormats, false
				);
				FrontendRenderPipeline replacement = new FrontendRenderPipeline(
					old2.name(),
					vkRenderPipeline,
					old2.usedVertexBufferSlots(),
					old2.uniformIndices(),
					old2.uniforms(),
					old2.colorTargetStates(),
					old2.wantsDepthTexture(),
					old2.pushConstantSize(),
					old2.subpass()
				);
				pryzma$vkOverrides.get(old2).get(program).put(vertexFormats, replacement);
				cir.setReturnValue(replacement);
			} else if (missingShaders.add(renderPipeline)) {
				if (renderPipeline.getLocation().getNamespace().equals("minecraft")) {
					PryzmaShaders.logger.fatal("Missing Vulkan program " + renderPipeline.getLocation() + " in override list. This is likely a Pryzma bug!", new Throwable());
				} else {
					PryzmaShaders.logger.error("Missing Vulkan program " + renderPipeline.getLocation() + " in override list.", new Throwable());
				}
			}
		}
	}

	@Unique
	private static CompiledRenderPipeline.CreateInfo pryzma$createInfo(CompiledRenderPipeline.CreateInfo original, GlProgram program, List<VertexFormat> vertexFormats) {
		List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers = new ArrayList<>();
		List<CompiledRenderPipeline.CreateInfo.AttribBinding> attribBindings = new ArrayList<>();

		for (int slot = 0; slot < vertexFormats.size(); slot++) {
			VertexFormat format = vertexFormats.get(slot);
			if (format == null) {
				continue;
			}

			vertexBuffers.add(new CompiledRenderPipeline.CreateInfo.VertexBuffer(slot, format.getVertexSize(), format.getStepRate()));
			for (var element : format.getElements()) {
				int location = GL33C.glGetAttribLocation(program.getProgramId(), "iris_" + element.name());
				if (location == -1) {
					location = GL33C.glGetAttribLocation(program.getProgramId(), element.name());
				}

				if (location != -1) {
					attribBindings.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(slot, location, element.offset(), element.format()));
				}
			}
		}

		return new CompiledRenderPipeline.CreateInfo(original.name(), original.shaders(), vertexBuffers, attribBindings, PrBindings.canonicalUniforms(),
			original.pushConstantsSize(), original.depthStencilState(), original.polygonMode(), original.cull(), original.colorTargetStates(), original.primitiveTopology(), original.subpass());
	}
}
