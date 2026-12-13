package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableList;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import net.pryzma.shader.gl.blending.AlphaTests;
import net.pryzma.shader.gl.state.ShaderAttributeInputs;
import net.pryzma.shader.gl.texture.InternalTextureFormat;
import net.pryzma.shader.gl.uniform.UniformUpdateFrequency;
import net.pryzma.shader.helpers.StringPair;
import net.pryzma.shader.pipeline.transform.PatchShaderType;
import net.pryzma.shader.pipeline.transform.TransformPatcher;
import net.pryzma.shader.pipeline.transform.parameter.VanillaParameters;
import net.pryzma.shader.shaderpack.DimensionId;
import net.pryzma.shader.shaderpack.ImageInformation;
import net.pryzma.shader.shaderpack.ShaderPack;
import net.pryzma.shader.shaderpack.loading.ProgramArrayId;
import net.pryzma.shader.shaderpack.loading.ProgramId;
import net.pryzma.shader.shaderpack.programs.ComputeSource;
import net.pryzma.shader.shaderpack.programs.ProgramSet;
import net.pryzma.shader.shaderpack.programs.ProgramSource;
import net.pryzma.shader.shaderpack.texture.TextureStage;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Vulkan 1.2 GLSL 450 transformation, Shaderc SPIR-V compilation, SPIR-V validation,
 * Spvc std140 UBO offset reflection, and format promotion rules offline without a Vulkan device.
 */
class VulkanGlslCompilerTest {

	@Test
	void preservesUniformReferenceBeforeLocalShadowingDeclaration() throws Exception {
		String vs = """
			#version 330 core
			in vec3 Position;
			void main() {
			    gl_Position = vec4(Position, 1.0);
			}
			""";
		String fs = """
			#version 330 core
			uniform int moonPhase;
			uniform float frameTimeCounter;
			out vec4 outColor;
			void main() {
			    vec2 vals[8] = vec2[8](
			        vec2(0.1, 0.2), vec2(0.2, 0.3), vec2(0.3, 0.4), vec2(0.4, 0.5),
			        vec2(0.5, 0.6), vec2(0.6, 0.7), vec2(0.7, 0.8), vec2(0.8, 0.9)
			    );
			    // Uses uniform moonPhase BEFORE shadowing local and INSIDE the local's initializer (BSL deferred1.fsh pattern)
			    vec2 before = vals[moonPhase];
			    float after;
			    {
			        float moonPhase = smoothstep(vals[moonPhase].x, vals[moonPhase].y, frameTimeCounter);
			        after = moonPhase;
			    }
			    // Outer scope after inner block must resolve to uniform moonPhase again
			    float outerAgain = float(moonPhase) * 0.1;
			    outColor = vec4(before, after, outerAgain);
			}
			""";
		VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform("test_lexical_shadow", vs, fs, null);
		try (VulkanSpvCompiler.CompiledStage vsSpv = VulkanSpvCompiler.compile("lexical.vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
			 VulkanSpvCompiler.CompiledStage fsSpv = VulkanSpvCompiler.compile("lexical.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
			assertNotNull(vsSpv.module());
			assertNotNull(fsSpv.module());
			assertNotNull(fsSpv.packUniformLayout().member("moonPhase"));
		}
	}

	@Test
	void promotesAllThreeChannelFormatsToFourChannel() {
		for (InternalTextureFormat fmt : InternalTextureFormat.values()) {
			GpuFormat gpu = VulkanFormatMapper.mapStatic(fmt);
			assertNotNull(gpu, "Mapped format must not be null for " + fmt);
			String name = gpu.name();
			assertFalse(
				name.startsWith("RGB8") || name.startsWith("RGB16") || name.startsWith("RGB32"),
				"3-channel Vulkan format " + gpu + " is unsafe on AMD RDNA2/RADV (from " + fmt + ")"
			);
		}
		assertEquals(GpuFormat.RGBA8_UNORM, VulkanFormatMapper.mapStatic(InternalTextureFormat.RGB8));
		assertEquals(GpuFormat.RGBA16_FLOAT, VulkanFormatMapper.mapStatic(InternalTextureFormat.RGB16F));
		assertEquals(GpuFormat.RGBA32_FLOAT, VulkanFormatMapper.mapStatic(InternalTextureFormat.RGB32F));
	}

	@Test
	void splitsMultiDeclaratorSamplersIntoDistinctBindings() throws Exception {
		String vs = """
			#version 330 core
			in vec3 Position;
			in vec2 UV0;
			out vec2 uv;
			void main() {
			    uv = UV0;
			    gl_Position = vec4(Position * 2.0 - 1.0, 1.0);
			}
			""";
		String fs = """
			#version 330 core
			in vec2 uv;
			uniform sampler2D colortex0, colortex5, colortex8;
			uniform sampler2D depthtex0, depthtex1;
			out vec4 outColor;
			void main() {
			    outColor = texture(colortex0, uv) + texture(colortex5, uv) + texture(colortex8, uv)
			        + vec4(texture(depthtex0, uv).r, texture(depthtex1, uv).r, 0.0, 1.0);
			}
			""";
		VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform("test_multi_sampler", vs, fs, null);
		assertEquals(5, tr.descriptorBindings().size(), "All 5 samplers must receive distinct bindings: " + tr.descriptorBindings());
		assertEquals(5, Set.copyOf(tr.descriptorBindings().values()).size(), "Binding numbers must be unique: " + tr.descriptorBindings());
		try (VulkanSpvCompiler.CompiledStage vsSpv = VulkanSpvCompiler.compile("multi.vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
			 VulkanSpvCompiler.CompiledStage fsSpv = VulkanSpvCompiler.compile("multi.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
			long distinctBindings = fsSpv.bindings().stream().map(VulkanSpvCompiler.ReflectedBinding::binding).distinct().count();
			assertEquals(5L, distinctBindings, "Reflected SPIR-V bindings must be distinct");
		}
	}

	@Test
	void transformsCompilesValidatesAndReflectsComplexVertexAndFragmentShaders() throws Exception {
		String vs = """
			#version 330 core
			#extension GL_ARB_shader_texture_lod : enable
			#extension GL_ARB_explicit_attrib_location : enable

			layout(std140) uniform Projection {
			    mat4 ProjMat;
			};

			uniform usamplerBuffer TerrainVertexBuffer;
			uniform float frameTimeCounter;
			uniform bool isEyeInWater;
			uniform vec3 cameraPosition;
			uniform mat3 normalMatrix;
			uniform mat4 gbufferModelView;
			uniform vec4 fogColor = vec4(0.5);
			uniform float weights[3];

			in vec3 iris_Position;
			in vec4 iris_Color;
			in vec4 unusedAttrib;

			out vec4 vColor;
			out int vBlockId;
			out vec2 vUv;
			out float vsOnlyOut;

			float helper(float frameTimeCounter) {
			    // Local parameter shadows uniform frameTimeCounter
			    return frameTimeCounter * 2.0;
			}

			void main() {
			    uint raw = texelFetch(TerrainVertexBuffer, gl_VertexID).x;
			    vec3 p = iris_Position + cameraPosition + unusedAttrib.xyz;
			    float t = helper(1.5) + frameTimeCounter + (isEyeInWater ? 1.0 : 0.0) + weights[1];
			    vec3 n = normalMatrix * vec3(0.0, 1.0, 0.0);
			    vColor = iris_Color * fogColor + vec4(n, t);
			    vBlockId = int(raw & 255u) + gl_InstanceID;
			    vUv = vec2(0.5, 0.5);
			    vsOnlyOut = t;
			    gl_Position = ProjMat * (gbufferModelView * vec4(p, 1.0));
			}
			""";

		String fs = """
			#version 330 core
			#extension GL_ARB_shader_texture_lod : enable

			uniform sampler2D gtexture;
			uniform sampler2DShadow shadowtex0HW;
			uniform float frameTimeCounter;
			uniform bool isEyeInWater;
			uniform vec3 sunPosition;
			uniform vec4 fogColor;

			in vec4 vColor;
			in int vBlockId;
			in vec2 vUv;
			in vec3 fsOnlyIn;

			layout(location = 0) out vec4 iris_FragData0;
			layout(location = 1) out vec4 iris_FragData1;

			void main() {
			    vec4 tex = texture(gtexture, vUv);
			    float sh = texture(shadowtex0HW, vec3(vUv, 0.5));
			    vec3 s = sunPosition + fsOnlyIn;
			    float w = isEyeInWater ? 0.5 : 1.0;
			    iris_FragData0 = tex * vColor * sh * w + vec4(s * 0.001, float(vBlockId) * 0.001) + fogColor * frameTimeCounter;
			    iris_FragData1 = vec4(s, 1.0);
			}
			""";

		Set<String> availableAttrs = Set.of("iris_Position", "iris_Color");
		VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform("test_complex", vs, fs, availableAttrs);

		assertTrue(tr.hasPackUniformBlock());
		assertTrue(tr.boolUniformNames().contains("isEyeInWater"));
		assertEquals(2, tr.vertexInputLocations().size(), "unusedAttrib must be neutralized, leaving only iris_Position and iris_Color");
		assertTrue(tr.vertexGlsl450().contains("gl_VertexIndex"));
		assertTrue(tr.vertexGlsl450().contains("gl_InstanceIndex"));
		assertFalse(tr.vertexGlsl450().contains("gl_VertexID"));
		assertFalse(tr.vertexGlsl450().contains("GL_ARB_shader_texture_lod"));
		// Shadowing check: helper parameter must NOT be rewritten to _pryzma_u.frameTimeCounter
		assertTrue(tr.vertexGlsl450().contains("float helper(float frameTimeCounter)"), "Helper param must stay intact:\n" + tr.vertexGlsl450());

		try (VulkanSpvCompiler.CompiledStage vsSpv = VulkanSpvCompiler.compile("test_complex.vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
			 VulkanSpvCompiler.CompiledStage fsSpv = VulkanSpvCompiler.compile("test_complex.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {

			VulkanUniformLayout layout = VulkanUniformLayout.merge(vsSpv.packUniformLayout(), fsSpv.packUniformLayout());
			assertFalse(layout.isEmpty());
			assertNotNull(layout.member("frameTimeCounter"));
			assertNotNull(layout.member("isEyeInWater"));
			assertNotNull(layout.member("cameraPosition"));
			assertNotNull(layout.member("normalMatrix"));
			assertNotNull(layout.member("gbufferModelView"));
			assertNotNull(layout.member("sunPosition"));
			assertNotNull(layout.member("weights"));

			// Verify std140 reflected invariants directly from Spvc
			VulkanUniformLayout.Member camPos = layout.member("cameraPosition");
			assertEquals(0, camPos.offset() % 16, "vec3 in std140 must be 16-byte aligned");
			VulkanUniformLayout.Member weights = layout.member("weights");
			assertEquals(16, weights.arrayStride(), "float[3] in std140 must have 16-byte array stride");
			VulkanUniformLayout.Member normalMat = layout.member("normalMatrix");
			assertEquals(3, normalMat.columns());
			assertEquals(16, normalMat.matrixStride(), "mat3 column stride in std140 must be 16");

			// Verify reflected descriptor bindings match across stages
			Map<String, VulkanSpvCompiler.ReflectedBinding> vsBindings = vsSpv.bindings().stream()
				.collect(Collectors.toMap(VulkanSpvCompiler.ReflectedBinding::name, Function.identity()));
			Map<String, VulkanSpvCompiler.ReflectedBinding> fsBindings = fsSpv.bindings().stream()
				.collect(Collectors.toMap(VulkanSpvCompiler.ReflectedBinding::name, Function.identity()));

			assertEquals(0, vsBindings.get(VulkanUniformLayout.BLOCK_NAME).binding());
			assertEquals(0, fsBindings.get(VulkanUniformLayout.BLOCK_NAME).binding());
			assertEquals(UniformType.TEXEL_BUFFER, vsBindings.get("TerrainVertexBuffer").uniformType());
			assertNotNull(fsBindings.get("shadowtex0HW"), "Missing shadowtex0HW in fsBindings=" + fsBindings + "\nFS:\n" + tr.fragmentGlsl450());
			assertTrue(fsBindings.get("shadowtex0HW").isShadowSampler(), "sampler2DShadow must be reflected as depth/shadow sampler");

			// Verify CPU UBO packing via VulkanUniformBuffer
			VulkanUniformBuffer ubo = new VulkanUniformBuffer(layout);
			ubo.uniform1f(UniformUpdateFrequency.PER_FRAME, "frameTimeCounter", () -> 42.5f);
			ubo.uniform1b(UniformUpdateFrequency.PER_FRAME, "isEyeInWater", () -> true);
			ubo.uniform3f(UniformUpdateFrequency.PER_FRAME, "cameraPosition", () -> new Vector3f(10.0f, 64.0f, -20.0f));
			ubo.uniform4f(UniformUpdateFrequency.PER_FRAME, "fogColor", () -> new Vector4f(0.1f, 0.2f, 0.3f, 1.0f));
			ubo.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "gbufferModelView", () -> new Matrix4f().identity());
			ubo.uniformMatrix3(UniformUpdateFrequency.PER_FRAME, "normalMatrix", () -> new Matrix3f().identity());
			ubo.forceUpdateAll();

			ByteBuffer buf = ubo.cpuBuffer();
			assertEquals(42.5f, buf.getFloat(layout.member("frameTimeCounter").offset()), 1e-5f);
			assertEquals(1, buf.getInt(layout.member("isEyeInWater").offset()));
			assertEquals(10.0f, buf.getFloat(camPos.offset()), 1e-5f);
			assertEquals(64.0f, buf.getFloat(camPos.offset() + 4), 1e-5f);
			assertEquals(-20.0f, buf.getFloat(camPos.offset() + 8), 1e-5f);
			// mat3 identity diagonals at column strides of 16 bytes
			assertEquals(1.0f, buf.getFloat(normalMat.offset()), 1e-5f);
			assertEquals(1.0f, buf.getFloat(normalMat.offset() + 16 + 4), 1e-5f);
			assertEquals(1.0f, buf.getFloat(normalMat.offset() + 32 + 8), 1e-5f);
		}
	}

	@Test
	void cachesCompiledSpirvOnDiskAndReusesOnHit() throws Exception {
		Path tempDir = Files.createTempDirectory("pryzma-spv-cache-test");
		VulkanSpirvCache.setOverrideCacheDir(tempDir);
		VulkanSpirvCache.resetSessionStats();
		try {
			String vs = "#version 330 core\nin vec3 Position;\nvoid main() { gl_Position = vec4(Position, 1.0); }\n";
			String fs = "#version 330 core\nuniform float frameTimeCounter;\nout vec4 outColor;\nvoid main() { outColor = vec4(frameTimeCounter, 0.0, 0.0, 1.0); }\n";
			VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform("cache_test", vs, fs, null);

			try (VulkanSpvCompiler.CompiledStage first = VulkanSpvCompiler.compile("cache_test.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
				assertEquals(0, VulkanSpirvCache.getSessionHits());
				assertEquals(1, VulkanSpirvCache.getSessionMisses());
				assertNotNull(first.packUniformLayout().member("frameTimeCounter"));
			}
			try (VulkanSpvCompiler.CompiledStage second = VulkanSpvCompiler.compile("cache_test.fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
				assertEquals(1, VulkanSpirvCache.getSessionHits(), "Second compile of identical GLSL must hit disk cache");
				assertEquals(1, VulkanSpirvCache.getSessionMisses());
				assertNotNull(second.packUniformLayout().member("frameTimeCounter"));
			}
		} finally {
			VulkanSpirvCache.setOverrideCacheDir(null);
			try (var s = Files.list(tempDir)) {
				s.forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
			}
			Files.deleteIfExists(tempDir);
		}
	}

	@Test
	void transformsAndCompilesComputeShaderWithImagesAndSsbo() throws Exception {
		String csh = """
			#version 430
			layout(local_size_x = 16, local_size_y = 8, local_size_z = 1) in;
			writeonly uniform image3D light_img_a;
			uniform usampler3D voxel_sampler;
			layout(std430, binding = 2) buffer CounterBuf {
			    uint counts[];
			};
			uniform int frameCounter;
			void main() {
			    ivec3 p = ivec3(gl_GlobalInvocationID);
			    uint v = texelFetch(voxel_sampler, p, 0).r;
			    atomicAdd(counts[0], v + uint(frameCounter));
			    imageStore(light_img_a, p, vec4(float(v), 0.0, 0.0, 1.0));
			}
			""";
		VulkanGlslTransformer.ComputeTransformResult tr = VulkanGlslTransformer.transformCompute(
			"test_compute", csh, Map.of("light_img_a", "rgba16f")
		);
		assertEquals(2, tr.ssboLogicalBindings().get("CounterBuf"));
		assertTrue(tr.computeGlsl450().contains("rgba16f"), "Missing injected image format qualifier:\n" + tr.computeGlsl450());

		try (VulkanSpvCompiler.CompiledComputeStage compiled = VulkanSpvCompiler.compileCompute("test_compute.csh", tr.computeGlsl450(), tr.boolUniformNames())) {
			assertEquals(16, compiled.localSizeX());
			assertEquals(8, compiled.localSizeY());
			assertEquals(1, compiled.localSizeZ());
			assertNotNull(compiled.packUniformLayout().member("frameCounter"));
			Map<String, VulkanSpvCompiler.ReflectedBinding> byName = compiled.bindings().stream()
				.collect(Collectors.toMap(VulkanSpvCompiler.ReflectedBinding::name, Function.identity()));
			assertEquals(VulkanSpvCompiler.BindingKind.STORAGE_IMAGE, byName.get("light_img_a").kind());
			assertEquals(VulkanSpvCompiler.BindingKind.COMBINED_IMAGE_SAMPLER, byName.get("voxel_sampler").kind());
			assertEquals(VulkanSpvCompiler.BindingKind.STORAGE_BUFFER, byName.get("CounterBuf").kind());
		}
	}

	@Test
	void compilesRealShaderpacksToValidVulkanSpirv() throws Exception {
		Path packsDir = Path.of("run", "shaderpacks");
		if (!Files.isDirectory(packsDir)) {
			return;
		}

		ImmutableList<StringPair> defines = ImmutableList.of(
			new StringPair("MC_VERSION", "12604"),
			new StringPair("MC_MIPMAP_LEVEL", "4"),
			new StringPair("IRIS_VERSION", "11000"),
			new StringPair("MC_GL_VERSION", "460"),
			new StringPair("MC_GLSL_VERSION", "450"),
			new StringPair("MC_OS_WINDOWS", ""),
			new StringPair("MC_GL_VENDOR_AMD", ""),
			new StringPair("MC_GL_RENDERER_RADEON", ""),
			new StringPair("IS_IRIS", ""),
			new StringPair("IS_PRYZMA", ""),
			new StringPair("PRYZMA_VERSION", "20101"),
			new StringPair("MC_NORMAL_MAP", ""),
			new StringPair("MC_SPECULAR_MAP", ""),
			new StringPair("MC_RENDER_QUALITY", "1.0"),
			new StringPair("MC_SHADOW_QUALITY", "1.0"),
			new StringPair("MC_HAND_DEPTH", "0.125"),
			new StringPair("IRIS_FEATURE_CUSTOM_IMAGES", ""),
			new StringPair("IRIS_FEATURE_COMPUTE_SHADERS", ""),
			new StringPair("IRIS_FEATURE_SSBO", ""),
			new StringPair("IRIS_FEATURE_SEPARATE_HARDWARE_SAMPLERS", ""),
			new StringPair("IRIS_FEATURE_PER_BUFFER_BLENDING", ""),
			new StringPair("IRIS_FEATURE_HIGHER_SHADOWCOLOR", ""),
			new StringPair("IRIS_FEATURE_ENTITY_TRANSLUCENT", ""),
			new StringPair("IRIS_FEATURE_REVERSED_CULLING", ""),
			new StringPair("IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE", ""),
			new StringPair("IRIS_FEATURE_CAN_DISABLE_WEATHER", "")
		);

		String[] packNames = {"pryzma-test", "Nostalgia_v5.1.zip", "BSL_v10.1.8.zip", "ComplementaryUnbound_r5.10.zip", "photon_v1.4.zip"};
		List<String> failures = new ArrayList<>();
		int totalCompiled = 0;
		int totalComputeCompiled = 0;

		for (String packName : packNames) {
			Path packPath = packsDir.resolve(packName);
			if (!Files.exists(packPath)) continue;

			FileSystem zipFs = null;
			try {
				Path shadersRoot;
				boolean isZip = packName.endsWith(".zip");
				if (isZip) {
					zipFs = FileSystems.newFileSystem(packPath, getClass().getClassLoader());
					shadersRoot = zipFs.getPath("shaders");
				} else {
					shadersRoot = packPath.resolve("shaders");
				}
				ShaderPack pack = new ShaderPack(shadersRoot, Map.of(), defines, isZip);
				ProgramSet ps = pack.getProgramSet(DimensionId.OVERWORLD);

				Map<String, String> imageQualifiers = new java.util.HashMap<>();
				for (ImageInformation info : pack.getExtendedCustomImages()) {
					imageQualifiers.put(info.name(), VulkanGlslTransformer.glslImageFormatQualifier(info.internalTextureFormat()));
				}
				ps.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().forEach((idx, st) -> {
					if (st != null) {
						imageQualifiers.put("colorimg" + idx, VulkanGlslTransformer.glslImageFormatQualifier(st.getInternalFormat()));
					}
				});

				// Collect gbuffers + shadow (excluding Final and DH-specific programs which use patchDHTerrain)
				List<ProgramSource> gbufferPrograms = new ArrayList<>();
				for (ProgramId id : ProgramId.values()) {
					if (id == ProgramId.Final || id.name().startsWith("Dh")) continue;
					ps.get(id).ifPresent(src -> {
						if (src.isValid() && !src.getName().startsWith("dh_")
							&& gbufferPrograms.stream().noneMatch(e -> e.getName().equals(src.getName()))) {
							gbufferPrograms.add(src);
						}
					});
				}

				for (ProgramSource src : gbufferPrograms) {
					if (!src.isValid() || src.getVertexSource().isEmpty() || src.getFragmentSource().isEmpty()) continue;
					try {
						boolean isTerrain = src.getName().contains("terrain") || src.getName().contains("water") || src.getName().equals("shadow");
						ShaderAttributeInputs inputs = new ShaderAttributeInputs(true, true, true, true, true);
						Map<PatchShaderType, String> patched = TransformPatcher.patchVanilla(
							src.getName(),
							src.getVertexSource().get(),
							null, null, null,
							src.getFragmentSource().get(),
							AlphaTests.ONE_TENTH_ALPHA,
							src.getName().contains("line"),
							src.getName().contains("clouds"),
							true,
							isTerrain ? VanillaParameters.TerrainMode.SEPARATE : VanillaParameters.TerrainMode.NONE,
							inputs,
							Object2ObjectMaps.emptyMap(),
							Set.of()
						);
						VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
							packName + "/" + src.getName(),
							patched.get(PatchShaderType.VERTEX),
							patched.get(PatchShaderType.FRAGMENT),
							null,
							imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
							 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile(src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
							assertNotNull(v.module());
							assertNotNull(f.module());
							totalCompiled++;
						}
					} catch (Throwable t) {
						failures.add(packName + " [gbuf " + src.getName() + "]: " + t.getMessage());
					}
				}

				// Collect begin/prepare/deferred/composite/final
				List<ProgramSource> compositePrograms = new ArrayList<>();
				for (ProgramArrayId arrId : new ProgramArrayId[]{ProgramArrayId.Begin, ProgramArrayId.Prepare, ProgramArrayId.Deferred, ProgramArrayId.Composite, ProgramArrayId.ShadowComposite}) {
					for (ProgramSource s : ps.getComposite(arrId)) {
						if (s != null && s.isValid()) compositePrograms.add(s);
					}
				}
				ps.get(ProgramId.Final).ifPresent(s -> { if (s.isValid()) compositePrograms.add(s); });

				for (ProgramSource src : compositePrograms) {
					if (src.getVertexSource().isEmpty() || src.getFragmentSource().isEmpty()) continue;
					try {
						Map<PatchShaderType, String> patched = TransformPatcher.patchComposite(
							src.getName(),
							src.getVertexSource().get(),
							null,
							src.getFragmentSource().get(),
							TextureStage.COMPOSITE_AND_FINAL,
							Object2ObjectMaps.emptyMap(),
							Set.of()
						);
						VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
							packName + "/" + src.getName(),
							patched.get(PatchShaderType.VERTEX),
							patched.get(PatchShaderType.FRAGMENT),
							null,
							imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
							 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile(src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
							assertNotNull(v.module());
							assertNotNull(f.module());
							totalCompiled++;
						}
					} catch (Throwable t) {
						failures.add(packName + " [comp " + src.getName() + "]: " + t.getMessage());
					}
				}

				// Collect & compile ALL compute shaders (setup, shadowCompute, begin/prepare/deferred/composite/shadowcomp computes)
				List<ComputeSource> computePrograms = new ArrayList<>();
				for (ComputeSource cs : ps.getSetup()) {
					if (cs != null && cs.isValid()) computePrograms.add(cs);
				}
				for (ComputeSource cs : ps.getShadowCompute()) {
					if (cs != null && cs.isValid()) computePrograms.add(cs);
				}
				for (ProgramArrayId arrId : new ProgramArrayId[]{ProgramArrayId.Begin, ProgramArrayId.Prepare, ProgramArrayId.Deferred, ProgramArrayId.Composite, ProgramArrayId.ShadowComposite}) {
					ComputeSource[][] grid = ps.getCompute(arrId);
					if (grid == null) continue;
					for (ComputeSource[] row : grid) {
						if (row == null) continue;
						for (ComputeSource cs : row) {
							if (cs != null && cs.isValid()) computePrograms.add(cs);
						}
					}
				}
				for (ComputeSource cs : computePrograms) {
					try {
						String patched = TransformPatcher.patchCompute(
							cs.getName(), cs.getSource().orElseThrow(), TextureStage.COMPOSITE_AND_FINAL, Object2ObjectMaps.emptyMap(), Set.of()
						);
						VulkanGlslTransformer.ComputeTransformResult tr = VulkanGlslTransformer.transformCompute(
							packName + "/" + cs.getName(), patched, imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledComputeStage compiled = VulkanSpvCompiler.compileCompute(cs.getName() + ".csh", tr.computeGlsl450(), tr.boolUniformNames())) {
							assertTrue(compiled.localSizeX() >= 1);
							totalComputeCompiled++;
						}
					} catch (Throwable t) {
						failures.add(packName + " [csh " + cs.getName() + "]: " + t.getMessage());
					}
				}
			} finally {
				if (zipFs != null) {
					zipFs.close();
				}
			}
		}

		System.out.println("[VulkanGlslCompilerTest] Successfully compiled & validated " + totalCompiled + " graphics + " + totalComputeCompiled + " compute real shaderpack programs to Vulkan 1.2 SPIR-V (failures: " + failures.size() + ")");
		if (!failures.isEmpty()) {
			String summary = failures.stream().limit(15).collect(Collectors.joining("\n---\n"));
			fail("Failed to compile " + failures.size() + " shaderpack programs (succeeded: " + totalCompiled + "):\n" + summary);
		}
		assertTrue(totalCompiled > 0, "Expected at least one real shaderpack program compiled");
	}

	@Test
	void compilesComplementaryAndPhotonHeavyPresetsToValidVulkanSpirv() throws Exception {
		Path packsDir = Path.of("run", "shaderpacks");
		if (!Files.isDirectory(packsDir)) {
			return;
		}

		ImmutableList<StringPair> defines = ImmutableList.of(
			new StringPair("MC_VERSION", "12604"),
			new StringPair("MC_MIPMAP_LEVEL", "4"),
			new StringPair("IRIS_VERSION", "11000"),
			new StringPair("MC_GL_VERSION", "460"),
			new StringPair("MC_GLSL_VERSION", "450"),
			new StringPair("MC_OS_WINDOWS", ""),
			new StringPair("MC_GL_VENDOR_AMD", ""),
			new StringPair("MC_GL_RENDERER_RADEON", ""),
			new StringPair("IS_IRIS", ""),
			new StringPair("IS_PRYZMA", ""),
			new StringPair("PRYZMA_VERSION", "20101"),
			new StringPair("MC_NORMAL_MAP", ""),
			new StringPair("MC_SPECULAR_MAP", ""),
			new StringPair("MC_RENDER_QUALITY", "1.0"),
			new StringPair("MC_SHADOW_QUALITY", "1.0"),
			new StringPair("MC_HAND_DEPTH", "0.125"),
			new StringPair("IRIS_FEATURE_CUSTOM_IMAGES", ""),
			new StringPair("IRIS_FEATURE_COMPUTE_SHADERS", ""),
			new StringPair("IRIS_FEATURE_SSBO", ""),
			new StringPair("IRIS_FEATURE_SEPARATE_HARDWARE_SAMPLERS", ""),
			new StringPair("IRIS_FEATURE_PER_BUFFER_BLENDING", ""),
			new StringPair("IRIS_FEATURE_HIGHER_SHADOWCOLOR", ""),
			new StringPair("IRIS_FEATURE_ENTITY_TRANSLUCENT", ""),
			new StringPair("IRIS_FEATURE_REVERSED_CULLING", ""),
			new StringPair("IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE", ""),
			new StringPair("IRIS_FEATURE_CAN_DISABLE_WEATHER", "")
		);

		record PackPreset(String pack, String label, Map<String, String> opts) {}
		List<PackPreset> presets = List.of(
			new PackPreset("ComplementaryUnbound_r5.10.zip", "VERYHIGH", Map.of(
				"COLORED_LIGHTING", "192", "DETAIL_QUALITY", "3", "RAIN_PUDDLES", "2"
			)),
			new PackPreset("ComplementaryUnbound_r5.10.zip", "ULTRA", Map.of(
				"COLORED_LIGHTING", "256", "WORLD_SPACE_REFLECTIONS", "1", "ANISOTROPIC_FILTER", "8",
				"DETAIL_QUALITY", "3", "CLOUD_QUALITY", "3", "RAIN_PUDDLES", "2"
			)),
			new PackPreset("ComplementaryUnbound_r5.10.zip", "COMPLEMENTARY", Map.of(
				"SHADOW_QUALITY", "3", "LIGHTSHAFT_QUALI_DEFINE", "3",
				"COLORED_LIGHTING", "512", "WORLD_SPACE_REFLECTIONS", "1", "ANISOTROPIC_FILTER", "8",
				"DETAIL_QUALITY", "3", "CLOUD_QUALITY", "3", "RAIN_PUDDLES", "2"
			)),
			new PackPreset("photon_v1.4.zip", "ultra", Map.of(
				"COLORED_LIGHTS", "true", "WATER_CAUSTICS", "true", "AIR_FOG_COLORED_LIGHT_SHAFTS", "true"
			)),
			new PackPreset("BSL_v10.1.8.zip", "HIGH+MCBL", Map.of(
				"MULTICOLORED_BLOCKLIGHT", "true"
			))
		);

		List<String> failures = new ArrayList<>();
		int totalGfx = 0;
		int totalCsh = 0;

		for (PackPreset preset : presets) {
			Path packPath = packsDir.resolve(preset.pack());
			if (!Files.exists(packPath)) continue;

			try (FileSystem zipFs = FileSystems.newFileSystem(packPath, getClass().getClassLoader())) {
				ShaderPack pack = new ShaderPack(zipFs.getPath("shaders"), preset.opts(), defines, true);
				ProgramSet ps = pack.getProgramSet(DimensionId.OVERWORLD);

				Map<String, String> imageQualifiers = new java.util.HashMap<>();
				for (ImageInformation info : pack.getExtendedCustomImages()) {
					imageQualifiers.put(info.name(), VulkanGlslTransformer.glslImageFormatQualifier(info.internalTextureFormat()));
				}
				ps.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().forEach((idx, st) -> {
					if (st != null) {
						imageQualifiers.put("colorimg" + idx, VulkanGlslTransformer.glslImageFormatQualifier(st.getInternalFormat()));
					}
				});

				List<ProgramSource> gbufferPrograms = new ArrayList<>();
				for (ProgramId id : ProgramId.values()) {
					if (id == ProgramId.Final || id.name().startsWith("Dh")) continue;
					ps.get(id).ifPresent(src -> {
						if (src.isValid() && !src.getName().startsWith("dh_")
							&& gbufferPrograms.stream().noneMatch(e -> e.getName().equals(src.getName()))) {
							gbufferPrograms.add(src);
						}
					});
				}
				for (ProgramSource src : gbufferPrograms) {
					if (!src.isValid() || src.getVertexSource().isEmpty() || src.getFragmentSource().isEmpty()) continue;
					try {
						boolean isTerrain = src.getName().contains("terrain") || src.getName().contains("water") || src.getName().equals("shadow");
						ShaderAttributeInputs inputs = new ShaderAttributeInputs(true, true, true, true, true);
						Map<PatchShaderType, String> patched = TransformPatcher.patchVanilla(
							src.getName(), src.getVertexSource().get(), null, null, null, src.getFragmentSource().get(),
							AlphaTests.ONE_TENTH_ALPHA, src.getName().contains("line"), src.getName().contains("clouds"), true,
							isTerrain ? VanillaParameters.TerrainMode.SEPARATE : VanillaParameters.TerrainMode.NONE,
							inputs, Object2ObjectMaps.emptyMap(), Set.of()
						);
						VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
							preset.pack() + "/" + preset.label() + "/" + src.getName(),
							patched.get(PatchShaderType.VERTEX), patched.get(PatchShaderType.FRAGMENT), null, imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
							 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile(src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
							assertNotNull(v.module());
							assertNotNull(f.module());
							totalGfx++;
						}
					} catch (Throwable t) {
						failures.add(preset.pack() + "[" + preset.label() + " gbuf " + src.getName() + "]: " + t.getMessage());
					}
				}

				List<ProgramSource> compositePrograms = new ArrayList<>();
				for (ProgramArrayId arrId : new ProgramArrayId[]{ProgramArrayId.Begin, ProgramArrayId.Prepare, ProgramArrayId.Deferred, ProgramArrayId.Composite, ProgramArrayId.ShadowComposite}) {
					for (ProgramSource s : ps.getComposite(arrId)) {
						if (s != null && s.isValid()) compositePrograms.add(s);
					}
				}
				ps.get(ProgramId.Final).ifPresent(s -> { if (s.isValid()) compositePrograms.add(s); });
				for (ProgramSource src : compositePrograms) {
					if (src.getVertexSource().isEmpty() || src.getFragmentSource().isEmpty()) continue;
					try {
						Map<PatchShaderType, String> patched = TransformPatcher.patchComposite(
							src.getName(), src.getVertexSource().get(), null, src.getFragmentSource().get(),
							TextureStage.COMPOSITE_AND_FINAL, Object2ObjectMaps.emptyMap(), Set.of()
						);
						VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
							preset.pack() + "/" + preset.label() + "/" + src.getName(),
							patched.get(PatchShaderType.VERTEX), patched.get(PatchShaderType.FRAGMENT), null, imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
							 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile(src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
							assertNotNull(v.module());
							assertNotNull(f.module());
							totalGfx++;
						}
					} catch (Throwable t) {
						failures.add(preset.pack() + "[" + preset.label() + " comp " + src.getName() + "]: " + t.getMessage());
					}
				}

				List<ComputeSource> computePrograms = new ArrayList<>();
				for (ComputeSource cs : ps.getSetup()) {
					if (cs != null && cs.isValid()) computePrograms.add(cs);
				}
				for (ComputeSource cs : ps.getShadowCompute()) {
					if (cs != null && cs.isValid()) computePrograms.add(cs);
				}
				for (ProgramArrayId arrId : new ProgramArrayId[]{ProgramArrayId.Begin, ProgramArrayId.Prepare, ProgramArrayId.Deferred, ProgramArrayId.Composite, ProgramArrayId.ShadowComposite}) {
					ComputeSource[][] grid = ps.getCompute(arrId);
					if (grid == null) continue;
					for (ComputeSource[] row : grid) {
						if (row == null) continue;
						for (ComputeSource cs : row) {
							if (cs != null && cs.isValid()) computePrograms.add(cs);
						}
					}
				}
				for (ComputeSource cs : computePrograms) {
					try {
						String patched = TransformPatcher.patchCompute(
							cs.getName(), cs.getSource().orElseThrow(), TextureStage.COMPOSITE_AND_FINAL, Object2ObjectMaps.emptyMap(), Set.of()
						);
						VulkanGlslTransformer.ComputeTransformResult tr = VulkanGlslTransformer.transformCompute(
							preset.pack() + "/" + preset.label() + "/" + cs.getName(), patched, imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledComputeStage compiled = VulkanSpvCompiler.compileCompute(cs.getName() + ".csh", tr.computeGlsl450(), tr.boolUniformNames())) {
							assertTrue(compiled.localSizeX() >= 1);
							totalCsh++;
						}
					} catch (Throwable t) {
						failures.add(preset.pack() + "[" + preset.label() + " csh " + cs.getName() + "]: " + t.getMessage());
					}
				}
			}
		}

		System.out.println("[VulkanGlslCompilerTest] Heavy presets compiled: " + totalGfx + " graphics + " + totalCsh + " compute (failures: " + failures.size() + ")");
		if (!failures.isEmpty()) {
			String summary = failures.stream().limit(15).collect(Collectors.joining("\n---\n"));
			fail("Failed to compile " + failures.size() + " heavy-preset programs:\n" + summary);
		}
		assertTrue(totalCsh > 0, "Expected compute shaders from Complementary/Photon heavy presets");
	}

	@Test
	void compilesDistantHorizonsProgramsForAllRunShaderpacks() throws Exception {
		Path shaderpacksDir = Path.of("run", "shaderpacks");
		List<String> packs = List.of("ComplementaryUnbound_r5.10.zip", "photon_v1.4.zip", "BSL_v10.1.8.zip");
		List<String> failures = new ArrayList<>();
		int compiled = 0;

		for (String packName : packs) {
			Path zipPath = shaderpacksDir.resolve(packName);
			if (!Files.exists(zipPath)) {
				continue;
			}
			try (FileSystem fs = FileSystems.newFileSystem(zipPath, getClass().getClassLoader())) {
				Path root = fs.getPath("/");
				Path shadersRoot = root.resolve("shaders");
				if (!Files.exists(shadersRoot)) {
					try (var stream = Files.list(root)) {
						shadersRoot = stream
							.filter(p -> Files.isDirectory(p) && Files.exists(p.resolve("shaders")))
							.map(p -> p.resolve("shaders"))
							.findFirst()
							.orElse(shadersRoot);
					}
				}
				ImmutableList<StringPair> env = ImmutableList.of(
					new StringPair("MC_VERSION", "260400"),
					new StringPair("MC_OS_WINDOWS", ""),
					new StringPair("MC_GL_VERSION", "460"),
					new StringPair("MC_GLSL_VERSION", "460"),
					new StringPair("PRYZMA_VERSION", "20101"),
					new StringPair("MC_NORMAL_MAP", ""),
					new StringPair("MC_SPECULAR_MAP", ""),
					new StringPair("MC_RENDER_QUALITY", "1.0"),
					new StringPair("MC_SHADOW_QUALITY", "1.0"),
					new StringPair("MC_HAND_DEPTH", "0.125"),
					new StringPair("DISTANT_HORIZONS", "")
				);
				ShaderPack pack = new ShaderPack(shadersRoot, Map.of(), env, true);
				ProgramSet ps = pack.getProgramSet(DimensionId.OVERWORLD);

				Map<String, String> imageQualifiers = new java.util.HashMap<>();
				for (ImageInformation img : pack.getExtendedCustomImages()) {
					imageQualifiers.put(img.name(), VulkanGlslTransformer.glslImageFormatQualifier(img.internalTextureFormat()));
				}
				ps.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().forEach((idx, st) -> {
					if (st != null) {
						imageQualifiers.put("colorimg" + idx, VulkanGlslTransformer.glslImageFormatQualifier(st.getInternalFormat()));
					}
				});

				for (ProgramId id : new ProgramId[]{ProgramId.DhTerrain, ProgramId.DhWater}) {
					var opt = ps.get(id);
					if (opt.isEmpty() || !opt.get().isValid()) {
						continue;
					}
					ProgramSource src = opt.get();
					if (src.getVertexSource().isEmpty() || src.getFragmentSource().isEmpty()) {
						continue;
					}
					try {
						Map<PatchShaderType, String> patched = TransformPatcher.patchDHTerrain(
							src.getName(),
							src.getVertexSource().get(),
							src.getTessControlSource().orElse(null),
							src.getTessEvalSource().orElse(null),
							src.getGeometrySource().orElse(null),
							src.getFragmentSource().get(),
							Object2ObjectMaps.emptyMap(),
							Set.of()
						);
						VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
							packName + "/" + src.getName(),
							patched.get(PatchShaderType.VERTEX),
							patched.get(PatchShaderType.FRAGMENT),
							Set.of("vPosition", "iris_color", "irisExtra"),
							imageQualifiers
						);
						try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile(src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
							 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile(src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
							assertNotNull(v.module());
							assertNotNull(f.module());
							VulkanUniformLayout merged = VulkanUniformLayout.merge(v.packUniformLayout(), f.packUniformLayout());
							assertNotNull(merged.member("modelOffset"), "modelOffset UBO member missing in " + packName + "/" + src.getName());
							compiled++;
						}
					} catch (Throwable t) {
						failures.add(packName + "[" + src.getName() + "]: " + t.getMessage());
					}
				}
			}
		}

		System.out.println("[VulkanGlslCompilerTest] DH programs compiled & validated: " + compiled + " (failures: " + failures.size() + ")");
		if (!failures.isEmpty()) {
			fail("Failed to compile DH Vulkan programs:\n" + String.join("\n---\n", failures));
		}
		assertTrue(compiled >= 6, "Expected dh_terrain + dh_water for Complementary, Photon, and BSL, got " + compiled);
	}

	@Test
	void compilesGbufferFallbackLodProgramsForNostalgia() throws Exception {
		Path zipPath = Path.of("run", "shaderpacks", "Nostalgia_v5.1.zip");
		if (!Files.exists(zipPath)) {
			return;
		}
		List<String> failures = new ArrayList<>();
		int compiled = 0;

		try (FileSystem fs = FileSystems.newFileSystem(zipPath, getClass().getClassLoader())) {
			Path root = fs.getPath("/");
			Path shadersRoot = root.resolve("shaders");
			if (!Files.exists(shadersRoot)) {
				try (var stream = Files.list(root)) {
					shadersRoot = stream
						.filter(p -> Files.isDirectory(p) && Files.exists(p.resolve("shaders")))
						.map(p -> p.resolve("shaders"))
						.findFirst()
						.orElse(shadersRoot);
				}
			}
			ImmutableList<StringPair> env = ImmutableList.of(
				new StringPair("MC_VERSION", "260400"),
				new StringPair("MC_OS_WINDOWS", ""),
				new StringPair("MC_GL_VERSION", "460"),
				new StringPair("MC_GLSL_VERSION", "460"),
				new StringPair("PRYZMA_VERSION", "20101"),
				new StringPair("MC_NORMAL_MAP", ""),
				new StringPair("MC_SPECULAR_MAP", ""),
				new StringPair("MC_RENDER_QUALITY", "1.0"),
				new StringPair("MC_SHADOW_QUALITY", "1.0"),
				new StringPair("MC_HAND_DEPTH", "0.125"),
				new StringPair("DISTANT_HORIZONS", "")
			);
			ShaderPack pack = new ShaderPack(shadersRoot, Map.of(), env, true);
			ProgramSet ps = pack.getProgramSet(DimensionId.OVERWORLD);
			net.pryzma.shader.shaderpack.programs.ProgramFallbackResolver resolver =
				new net.pryzma.shader.shaderpack.programs.ProgramFallbackResolver(ps);

			assertTrue(resolver.resolve(ProgramId.DhTerrain).isEmpty(), "Nostalgia should not define dh_terrain");

			Map<String, String> imageQualifiers = new java.util.HashMap<>();
			for (ImageInformation img : pack.getExtendedCustomImages()) {
				imageQualifiers.put(img.name(), VulkanGlslTransformer.glslImageFormatQualifier(img.internalTextureFormat()));
			}
			ps.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().forEach((idx, st) -> {
				if (st != null) {
					imageQualifiers.put("colorimg" + idx, VulkanGlslTransformer.glslImageFormatQualifier(st.getInternalFormat()));
				}
			});

			for (ProgramId id : new ProgramId[]{ProgramId.Terrain, ProgramId.Water}) {
				ProgramSource src = resolver.resolve(id).orElseThrow(() -> new AssertionError("Missing " + id));
				try {
					Map<PatchShaderType, String> patched = TransformPatcher.patchGbufferLod(
						"farlands_gbuf_" + id.getSourceName(),
						src.getVertexSource().orElseThrow(),
						src.getTessControlSource().orElse(null),
						src.getTessEvalSource().orElse(null),
						src.getGeometrySource().orElse(null),
						src.getFragmentSource().orElseThrow(),
						Object2ObjectMaps.emptyMap(),
						Set.of()
					);
					VulkanGlslTransformer.TransformResult tr = VulkanGlslTransformer.transform(
						"Nostalgia/fallback_" + src.getName(),
						patched.get(PatchShaderType.VERTEX),
						patched.get(PatchShaderType.FRAGMENT),
						Set.of("vPosition", "iris_color", "irisExtra"),
						imageQualifiers
					);
					try (VulkanSpvCompiler.CompiledStage v = VulkanSpvCompiler.compile("gbuf_" + src.getName() + ".vsh", tr.vertexGlsl450(), ShaderType.VERTEX, tr.boolUniformNames(), true);
						 VulkanSpvCompiler.CompiledStage f = VulkanSpvCompiler.compile("gbuf_" + src.getName() + ".fsh", tr.fragmentGlsl450(), ShaderType.FRAGMENT, tr.boolUniformNames(), true)) {
						assertNotNull(v.module());
						assertNotNull(f.module());
						Set<String> allowedInputs = Set.of("vPosition", "iris_color", "irisExtra");
						for (VulkanSpvCompiler.ReflectedStageInput in : v.inputs()) {
							assertTrue(allowedInputs.contains(in.name()),
								"Unexpected vertex input '" + in.name() + "' in GBuffer fallback " + src.getName());
						}
						VulkanUniformLayout merged = VulkanUniformLayout.merge(v.packUniformLayout(), f.packUniformLayout());
						assertNotNull(merged.member("modelOffset"), "modelOffset missing in " + src.getName());
						assertNotNull(merged.member("pryzma_LodClip"), "pryzma_LodClip missing in " + src.getName());
						assertNotNull(merged.member("pryzma_LodWaterEntityId"), "pryzma_LodWaterEntityId missing in " + src.getName());
						compiled++;
					}
				} catch (Throwable t) {
					failures.add("Nostalgia[" + src.getName() + "]: " + t.getMessage());
				}
			}
		}

		System.out.println("[VulkanGlslCompilerTest] GBuffer-fallback LOD programs compiled & validated: " + compiled + " (failures: " + failures.size() + ")");
		if (!failures.isEmpty()) {
			fail("Failed to compile GBuffer-fallback LOD Vulkan programs:\n" + String.join("\n---\n", failures));
		}
		assertEquals(2, compiled, "Expected both gbuffers_terrain and gbuffers_water fallback LOD programs");
	}
}
