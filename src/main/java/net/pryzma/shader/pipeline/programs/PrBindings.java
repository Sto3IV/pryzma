package net.pryzma.shader.pipeline.programs;

import net.pryzma.shader.gl.PrGl;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.renderer.BindGroupLayouts;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL31C;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PrBindings {
	public static final int RESOURCE_COUNT = 32;

	public static final int ALBEDO_TEXTURE = 0;
	public static final int OVERLAY_TEXTURE = 1;
	public static final int LIGHTMAP_TEXTURE = 2;
	public static final int AUX_TEXTURE = 3;

	public static final int DYNAMIC_TRANSFORMS = 0;
	public static final int CLOUD_INFO = 1;
	public static final int PROJECTION = 2;
	public static final int GLOBALS = 3;
	public static final int FOG = 4;
	public static final int LIGHTING = 5;
	public static final int PUSH_CONSTANTS = 6;
	public static final int CHUNK_SECTION = 7;
	public static final int SODIUM_GLOBALS = 0;

	private PrBindings() {
	}

	private static final class CanonicalHolder {
		static final List<CompiledRenderPipeline.CreateInfo.Uniform> UNIFORMS;
		static final Object2IntMap<String> INDICES;

		static {
			Map<String, BindGroupLayout.UniformDescription> merged = new LinkedHashMap<>();
			addLayout(merged, BindGroupLayouts.SAMPLER0_SAMPLER1_SAMPLER2);
			addLayout(merged, BindGroupLayouts.CLOUD_INFO);
			addLayout(merged, BindGroupLayouts.DYNAMIC_TRANSFORMS);
			addLayout(merged, BindGroupLayouts.TERRAIN_INFO);
			addLayout(merged, BindGroupLayouts.CHUNK_SECTION);
			addLayout(merged, BindGroupLayouts.PROJECTION);
			addLayout(merged, BindGroupLayouts.GLOBALS);
			addLayout(merged, BindGroupLayouts.FOG);
			addLayout(merged, BindGroupLayouts.LIGHTING);
			addLayout(merged, BindGroupLayouts.SKY_OCCLUDER_INFO);
			addLayout(merged, BindGroupLayouts.SKY_SAMPLER);
			addLayout(merged, BindGroupLayouts.CLOUDS_SAMPLER);
			addLayout(merged, BindGroupLayouts.WATER_MASK_SAMPLER);
			addLayout(merged, BindGroupLayouts.GLINT_SAMPLER);
			addLayout(merged, BindGroupLayouts.DISSOLVE_MASK_SAMPLER);

			List<CompiledRenderPipeline.CreateInfo.Uniform> list = new ArrayList<>(merged.size());
			Object2IntOpenHashMap<String> indices = new Object2IntOpenHashMap<>(merged.size());
			indices.defaultReturnValue(-1);
			int binding = 0;
			for (BindGroupLayout.UniformDescription desc : merged.values()) {
				list.add(new CompiledRenderPipeline.CreateInfo.Uniform(desc.name(), -1, binding, desc.type(), desc.gpuFormat()));
				indices.put(desc.name(), binding);
				binding++;
			}
			UNIFORMS = List.copyOf(list);
			INDICES = Object2IntMaps.unmodifiable(indices);
		}

		private static void addLayout(Map<String, BindGroupLayout.UniformDescription> merged, BindGroupLayout layout) {
			for (BindGroupLayout.UniformDescription desc : layout.uniforms()) {
				merged.putIfAbsent(desc.name(), desc);
			}
		}
	}

	public static List<CompiledRenderPipeline.CreateInfo.Uniform> canonicalUniforms() {
		return CanonicalHolder.UNIFORMS;
	}

	public static Object2IntMap<String> canonicalUniformIndices() {
		return CanonicalHolder.INDICES;
	}

	public static void apply(int program) {
		if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL20C.GL_FALSE) {
			return;
		}

		bindUniformBlocks(program, DYNAMIC_TRANSFORMS, "iris_DynamicTransforms", "iris_TerrainUniform", "DynamicTransforms", "TerrainUniform");
		bindUniformBlocks(program, CLOUD_INFO, "iris_CloudInfo", "CloudInfo");
		bindUniformBlocks(program, PROJECTION, "iris_Projection", "Projection");
		bindUniformBlocks(program, GLOBALS, "iris_Globals", "Globals");
		bindUniformBlocks(program, FOG, "iris_Fog", "Fog");
		bindUniformBlocks(program, LIGHTING, "iris_Lighting", "Lighting");
		bindUniformBlocks(program, PUSH_CONSTANTS, "iris_SodiumPushConstants");
		bindUniformBlocks(program, CHUNK_SECTION, "iris_ChunkSection", "ChunkSection");
		bindUniformBlocks(program, SODIUM_GLOBALS, "u_Globals");

		int previousProgram = GL20C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
		PrGl._glUseProgram(program);
		try {
			bindSamplers(program, ALBEDO_TEXTURE, "tex", "texture", "gtexture", "u_MainSampler", "Sampler0", "u_BlockTex");
			bindSamplers(program, OVERLAY_TEXTURE, "iris_overlay", "Sampler1");
			bindSamplers(program, LIGHTMAP_TEXTURE, "lightmap", "Sampler2", "u_LightTex");
			bindSamplers(program, AUX_TEXTURE, "CloudFaces", "u_SectionTimeInfo", "TerrainVertexBuffer");
		} finally {
			PrGl._glUseProgram(previousProgram);
		}
	}

	private static void bindUniformBlocks(int program, int binding, String... names) {
		for (String name : names) {
			int index = GL31C.glGetUniformBlockIndex(program, name);
			if (index != GL31C.GL_INVALID_INDEX) {
				GL31C.glUniformBlockBinding(program, index, binding);
			}
		}
	}

	private static void bindSamplers(int program, int binding, String... names) {
		for (String name : names) {
			int location = PrGl._glGetUniformLocation(program, name);
			if (location >= 0) {
				PrGl._glUniform1i(location, binding);
			}
		}
	}
}
