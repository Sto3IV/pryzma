package net.pryzma.shader.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.opengl.GlDevice;
import com.mojang.renderpearl.backend.opengl.GlProgram;
import com.mojang.renderpearl.backend.opengl.GlRenderPipeline;
import com.mojang.renderpearl.backend.opengl.VertexArray;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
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
import org.spongepowered.asm.mixin.injection.ModifyVariable;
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
	private static final Map<RenderPipeline, RenderPipeline> pryzma$toWireframe = new IdentityHashMap<>();
	@Unique
	private static final Map<RenderPipeline, RenderPipeline> pryzma$fromWireframe = new IdentityHashMap<>();

	@ModifyVariable(method = "getCompiledPipelineNullable", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private static RenderPipeline pryzma$applyWorldWireframe(RenderPipeline renderPipeline) {
		if (!net.pryzma.shader.debug.PrMeshDebug.isWorldMeshActive() || renderPipeline == null) {
			return renderPipeline;
		}
		if (renderPipeline.getPolygonMode() == PolygonMode.WIREFRAME || renderPipeline.getDepthStencilState() == null) {
			return renderPipeline;
		}
		if (renderPipeline == RenderPipelines.ANIMATE_SPRITE_BLIT || renderPipeline == RenderPipelines.ANIMATE_SPRITE_INTERPOLATE) {
			return renderPipeline;
		}
		PrimitiveTopology topology = renderPipeline.getPrimitiveTopology();
		if (topology != PrimitiveTopology.TRIANGLES
			&& topology != PrimitiveTopology.TRIANGLE_STRIP
			&& topology != PrimitiveTopology.TRIANGLE_FAN
			&& topology != PrimitiveTopology.QUADS) {
			return renderPipeline;
		}
		String path = renderPipeline.getLocation().getPath();
		if (path.startsWith("pipeline/")) {
			path = path.substring("pipeline/".length());
		}
		if ("sky_disc".equals(path) || "sunrise_sunset".equals(path) || "stars".equals(path)
			|| "celestial".equals(path) || "end_sky".equals(path) || "water_mask".equals(path)) {
			return renderPipeline;
		}
		RenderPipeline wf = pryzma$toWireframe.get(renderPipeline);
		if (wf == null) {
			wf = renderPipeline.toBuilder().withPolygonMode(PolygonMode.WIREFRAME).build();
			pryzma$toWireframe.put(renderPipeline, wf);
			pryzma$fromWireframe.put(wf, renderPipeline);
		}
		return wf;
	}

	@Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"), cancellable = true)
	private static void pryzma$redirectProgram(RenderPipeline renderPipeline, CallbackInfoReturnable<CompiledRenderPipeline> cir) {
		if (renderPipeline == RenderPipelines.ANIMATE_SPRITE_BLIT || renderPipeline == RenderPipelines.ANIMATE_SPRITE_INTERPOLATE) {
			return;
		}
		if (cir.getReturnValue() == null) {
			return;
		}

		// Mixin snapshots args before @ModifyVariable when the target method writes to slot 0; re-resolve explicitly.
		renderPipeline = pryzma$applyWorldWireframe(renderPipeline);
		RenderPipeline classifyTarget = pryzma$fromWireframe.getOrDefault(renderPipeline, renderPipeline);
		WorldRenderingPipeline pipeline = PryzmaShaders.getPipelineManager().getPipelineNullable();

		if (pipeline instanceof ShadedWorldRenderingPipeline shadedPipeline && shadedPipeline.shouldOverrideShaders() && !ImmediateState.bypass) {
			ShaderKey shaderKey = PrPipelines.getPipeline(shadedPipeline, classifyTarget);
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

				BackendRenderPipeline.CreateInfo createInfo = pryzma$createInfo(((GlRenderPipelineAccess) oldProgram).getCreateInfo(), program, vertexFormats);
				VertexArray vertexArray = VertexArray.createSource(GL.getCapabilities(), new HashSet<>()).apply(program, createInfo);
				FrontendRenderPipeline replacement = new FrontendRenderPipeline(old2.name(), new GlRenderPipeline(device, createInfo, program, vertexArray),
					vertexFormats, PrBindings.canonicalUniformIndices(), old2.uniforms(), old2.colorTargetStates(), old2.wantsDepthTexture(), old2.pushConstantSize());
				pryzma$overrides.get(old2).get(program).put(vertexFormats, replacement);
				cir.setReturnValue(replacement);
			} else if (missingShaders.add(classifyTarget)) {
				if (classifyTarget.getLocation().getNamespace().equals("minecraft")) {
					PryzmaShaders.logger.fatal("Missing program " + classifyTarget.getLocation() + " in override list. This is likely a Pryzma bug!", new Throwable());
				} else {
					PryzmaShaders.logger.error("Missing program " + classifyTarget.getLocation() + " in override list. This is not a critical problem, but it could lead to weird rendering.", new Throwable());
				}
			}
		}
	}

	@Unique
	private static BackendRenderPipeline.CreateInfo pryzma$createInfo(BackendRenderPipeline.CreateInfo original, GlProgram program, List<VertexFormat> vertexFormats) {
		List<BackendRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers = new ArrayList<>();
		List<BackendRenderPipeline.CreateInfo.AttribBinding> attribBindings = new ArrayList<>();

		for (int slot = 0; slot < vertexFormats.size(); slot++) {
			VertexFormat format = vertexFormats.get(slot);
			if (format == null) {
				continue;
			}

			vertexBuffers.add(new BackendRenderPipeline.CreateInfo.VertexBuffer(slot, format.getVertexSize(), format.getStepRate()));
			for (var element : format.getElements()) {
				int location = GL33C.glGetAttribLocation(program.getProgramId(), "iris_" + element.name());
				if (location == -1) {
					location = GL33C.glGetAttribLocation(program.getProgramId(), element.name());
				}

				if (location != -1) {
					attribBindings.add(new BackendRenderPipeline.CreateInfo.AttribBinding(slot, location, element.offset(), element.format()));
				}
			}
		}

		return new BackendRenderPipeline.CreateInfo(original.name(), original.shaders(), vertexBuffers, attribBindings, PrBindings.canonicalUniforms(),
			original.pushConstantsSize(), original.depthStencilState(), original.polygonMode(), original.cull(), original.colorTargetStates(), original.primitiveTopology());
	}
}
