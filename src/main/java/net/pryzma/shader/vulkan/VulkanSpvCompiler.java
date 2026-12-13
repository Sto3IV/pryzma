package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.frontend.shaders.PipelineValidator;
import com.mojang.renderpearl.frontend.shaders.SPIRVModule;
import com.mojang.renderpearl.frontend.shaders.SpvUtil;
import com.mojang.renderpearl.util.ShaderCompileException;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compiles Vulkan 1.2 GLSL 450 shader stages into validated {@link SPIRVModule} binaries via LWJGL {@link Shaderc},
 * and reflects exact std140 UBO member offsets and descriptor bindings via SPIRV-Cross ({@link Spvc}).
 */
public final class VulkanSpvCompiler {
	private static final int SPV_DECORATION_LOCATION = 30;
	private static final int SPV_DECORATION_BINDING = 33;
	private static final int SPV_DECORATION_DESCRIPTOR_SET = 34;
	private static final int SPV_EXECUTION_MODEL_GL_COMPUTE = 5;
	private static final int SPV_EXECUTION_MODE_LOCAL_SIZE = 17;

	private static final int SPVC_RESOURCE_TYPE_UNIFORM_BUFFER = Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER;
	private static final int SPVC_RESOURCE_TYPE_STORAGE_BUFFER = Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER;
	private static final int SPVC_RESOURCE_TYPE_STAGE_INPUT = Spvc.SPVC_RESOURCE_TYPE_STAGE_INPUT;
	private static final int SPVC_RESOURCE_TYPE_STAGE_OUTPUT = Spvc.SPVC_RESOURCE_TYPE_STAGE_OUTPUT;
	private static final int SPVC_RESOURCE_TYPE_STORAGE_IMAGE = Spvc.SPVC_RESOURCE_TYPE_STORAGE_IMAGE;
	private static final int SPVC_RESOURCE_TYPE_SAMPLED_IMAGE = Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE;
	private static final int SPVC_RESOURCE_TYPE_SEPARATE_IMAGE = Spvc.SPVC_RESOURCE_TYPE_SEPARATE_IMAGE;

	public enum BindingKind {
		UNIFORM_BUFFER(6, UniformType.UNIFORM_BUFFER),
		COMBINED_IMAGE_SAMPLER(1, UniformType.COMBINED_IMAGE_SAMPLER),
		TEXEL_BUFFER(4, UniformType.TEXEL_BUFFER),
		STORAGE_IMAGE(3, null),
		STORAGE_BUFFER(7, null);

		public final int vkDescriptorType;
		public final UniformType renderPearlType;

		BindingKind(int vkDescriptorType, UniformType renderPearlType) {
			this.vkDescriptorType = vkDescriptorType;
			this.renderPearlType = renderPearlType;
		}
	}

	public record ReflectedBinding(
		String name,
		int set,
		int binding,
		BindingKind kind,
		UniformType uniformType,
		int spvDim,
		boolean isShadowSampler,
		boolean isDepthTexture,
		GpuFormat texelFormat
	) {
		public boolean isStorage() {
			return kind == BindingKind.STORAGE_IMAGE || kind == BindingKind.STORAGE_BUFFER;
		}
	}

	public record ReflectedStageInput(String name, int location, int baseType, int vectorSize) {
	}

	public record CompiledStage(
		SPIRVModule module,
		VulkanUniformLayout packUniformLayout,
		List<ReflectedBinding> bindings,
		List<ReflectedStageInput> inputs,
		List<ReflectedStageInput> outputs
	) implements AutoCloseable {
		@Override
		public void close() {
			module.close();
		}
	}

	public record CompiledComputeStage(
		ByteBuffer spvBytes,
		VulkanUniformLayout packUniformLayout,
		List<ReflectedBinding> bindings,
		int localSizeX,
		int localSizeY,
		int localSizeZ
	) implements AutoCloseable {
		@Override
		public void close() {
			MemoryUtil.memFree(spvBytes);
		}
	}

	private VulkanSpvCompiler() {
	}

	public static CompiledStage compile(
		String name,
		String glsl450Source,
		ShaderType stageType,
		Set<String> boolUniformNames,
		boolean validateSpirv
	) throws ShaderCompileException {
		int kind = stageType == ShaderType.FRAGMENT
			? Shaderc.shaderc_glsl_fragment_shader
			: Shaderc.shaderc_glsl_vertex_shader;
		ByteBuffer spvCopy = compileOrLoadSpirv(name, glsl450Source, kind);
		try {
			if (validateSpirv) {
				PipelineValidator.validateSPIRV(name, spvCopy, stageType);
			}
			ReflectionData refl = reflectSpirv(name, spvCopy, SpvUtil.executionModel(stageType), boolUniformNames);
			SPIRVModule module = new SPIRVModule(name, spvCopy, stageType, "main");
			spvCopy = null; // Ownership transferred to SPIRVModule
			return new CompiledStage(module, refl.packUniformLayout, refl.bindings, refl.inputs, refl.outputs);
		} finally {
			if (spvCopy != null) {
				MemoryUtil.memFree(spvCopy);
			}
		}
	}

	public static CompiledComputeStage compileCompute(
		String name,
		String glsl450Source,
		Set<String> boolUniformNames
	) throws ShaderCompileException {
		ByteBuffer spvCopy = compileOrLoadSpirv(name, glsl450Source, Shaderc.shaderc_glsl_compute_shader);
		try {
			ReflectionData refl = reflectSpirv(name, spvCopy, SPV_EXECUTION_MODEL_GL_COMPUTE, boolUniformNames);
			ByteBuffer owned = spvCopy;
			spvCopy = null;
			return new CompiledComputeStage(owned, refl.packUniformLayout, refl.bindings, refl.localSizeX, refl.localSizeY, refl.localSizeZ);
		} finally {
			if (spvCopy != null) {
				MemoryUtil.memFree(spvCopy);
			}
		}
	}

	private static ByteBuffer compileOrLoadSpirv(
		String name,
		String glsl450Source,
		int shadercKind
	) throws ShaderCompileException {
		String cacheKey = VulkanSpirvCache.computeKey(shadercKind, glsl450Source);
		ByteBuffer cached = VulkanSpirvCache.tryLoad(cacheKey);
		if (cached != null) {
			return cached;
		}

		long compiler = Shaderc.shaderc_compiler_initialize();
		if (compiler == 0L) {
			throw new ShaderCompileException("Failed to initialize shaderc compiler for " + name);
		}
		long options = Shaderc.shaderc_compile_options_initialize();
		ByteBuffer sourceBuf = MemoryUtil.memUTF8(glsl450Source, false);
		ByteBuffer fileNameBuf = MemoryUtil.memUTF8(name);
		ByteBuffer entryBuf = MemoryUtil.memUTF8("main");
		long result = 0L;
		ByteBuffer spvCopy = null;

		try {
			Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
			Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
			Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, false);
			Shaderc.shaderc_compile_options_set_preserve_bindings(options, true);
			Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_zero);

			result = Shaderc.shaderc_compile_into_spv(compiler, sourceBuf, shadercKind, fileNameBuf, entryBuf, options);
			int status = Shaderc.shaderc_result_get_compilation_status(result);
			if (status != Shaderc.shaderc_compilation_status_success) {
				String err = Shaderc.shaderc_result_get_error_message(result);
				throw new ShaderCompileException("Shaderc compilation failed for " + name + ":\n" + err);
			}

			ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result);
			if (spirv == null || spirv.remaining() == 0) {
				throw new ShaderCompileException("Shaderc produced empty SPIR-V for " + name);
			}
			spvCopy = MemoryUtil.memCalloc(spirv.remaining());
			MemoryUtil.memCopy(spirv, spvCopy);
			VulkanSpirvCache.store(cacheKey, spvCopy);
			ByteBuffer out = spvCopy;
			spvCopy = null;
			return out;
		} finally {
			if (spvCopy != null) {
				MemoryUtil.memFree(spvCopy);
			}
			if (result != 0L) {
				Shaderc.shaderc_result_release(result);
			}
			Shaderc.shaderc_compile_options_release(options);
			Shaderc.shaderc_compiler_release(compiler);
			MemoryUtil.memFree(entryBuf);
			MemoryUtil.memFree(fileNameBuf);
			MemoryUtil.memFree(sourceBuf);
		}
	}

	private record ReflectionData(
		VulkanUniformLayout packUniformLayout,
		List<ReflectedBinding> bindings,
		List<ReflectedStageInput> inputs,
		List<ReflectedStageInput> outputs,
		int localSizeX,
		int localSizeY,
		int localSizeZ
	) {
	}

	private static ReflectionData reflectSpirv(
		String name,
		ByteBuffer spvBytes,
		int executionModel,
		Set<String> boolUniformNames
	) throws ShaderCompileException {
		IntBuffer spirvWords = spvBytes.asIntBuffer();
		long spvcCtx = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer ptrOut = stack.callocPointer(1);
			PointerBuffer countOut = stack.callocPointer(1);

			SpvUtil.throwIfError(Spvc.spvc_context_create(ptrOut), "spvc_context_create failed for " + name);
			spvcCtx = ptrOut.get(0);

			SpvUtil.throwIfError(Spvc.spvc_context_parse_spirv(spvcCtx, spirvWords, spirvWords.remaining(), ptrOut), "spvc_context_parse_spirv failed for " + name);
			long ir = ptrOut.get(0);

			SpvUtil.throwIfError(Spvc.spvc_context_create_compiler(spvcCtx, Spvc.SPVC_BACKEND_NONE, ir, Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, ptrOut), "spvc_context_create_compiler failed for " + name);
			long spvcCompiler = ptrOut.get(0);

			SpvUtil.throwIfError(Spvc.spvc_compiler_set_entry_point(spvcCompiler, "main", executionModel), "spvc_compiler_set_entry_point failed for " + name);
			SpvUtil.throwIfError(Spvc.spvc_compiler_create_shader_resources(spvcCompiler, ptrOut), "spvc_compiler_create_shader_resources failed for " + name);
			long resources = ptrOut.get(0);

			List<ReflectedBinding> bindings = new ArrayList<>();
			VulkanUniformLayout packLayout = VulkanUniformLayout.EMPTY;

			// 1. Uniform buffers
			SpvUtil.throwIfError(Spvc.spvc_resources_get_resource_list_for_type(resources, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, ptrOut, countOut), "Failed to reflect UBOs");
			int uboCount = (int) countOut.get(0);
			if (uboCount > 0) {
				SpvcReflectedResource.Buffer ubos = SpvcReflectedResource.create(ptrOut.get(0), uboCount);
				for (int i = 0; i < uboCount; i++) {
					SpvcReflectedResource res = ubos.get(i);
					String blockName = res.nameString();
					int set = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_DESCRIPTOR_SET);
					int binding = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_BINDING);
					bindings.add(new ReflectedBinding(blockName, set, binding, BindingKind.UNIFORM_BUFFER, UniformType.UNIFORM_BUFFER, Integer.MAX_VALUE, false, false, null));

					if (VulkanUniformLayout.BLOCK_NAME.equals(blockName)) {
						packLayout = reflectPackUboStruct(spvcCompiler, res.base_type_id(), boolUniformNames, stack);
					}
				}
			}

			// 2. Combined image samplers & texel buffers (usamplerBuffer may appear under SAMPLED_IMAGE or SEPARATE_IMAGE)
			for (int resType : new int[]{SPVC_RESOURCE_TYPE_SAMPLED_IMAGE, SPVC_RESOURCE_TYPE_SEPARATE_IMAGE}) {
				SpvUtil.throwIfError(Spvc.spvc_resources_get_resource_list_for_type(resources, resType, ptrOut, countOut), "Failed to reflect image resources");
				int sampCount = (int) countOut.get(0);
				if (sampCount > 0) {
					SpvcReflectedResource.Buffer samps = SpvcReflectedResource.create(ptrOut.get(0), sampCount);
					for (int i = 0; i < sampCount; i++) {
						SpvcReflectedResource res = samps.get(i);
						String sampName = res.nameString();
						int set = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_DESCRIPTOR_SET);
						int binding = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_BINDING);
						long typeHandle = Spvc.spvc_compiler_get_type_handle(spvcCompiler, res.type_id());
						int dim = Spvc.spvc_type_get_image_dimension(typeHandle);
						boolean isDepth = Spvc.spvc_type_get_image_is_depth(typeHandle);
						if (dim == 5) { // SpvDimBuffer -> UNIFORM_TEXEL_BUFFER
							bindings.add(new ReflectedBinding(sampName, set, binding, BindingKind.TEXEL_BUFFER, UniformType.TEXEL_BUFFER, dim, false, false, GpuFormat.RGBA32_UINT));
						} else if (resType == SPVC_RESOURCE_TYPE_SAMPLED_IMAGE) {
							bindings.add(new ReflectedBinding(sampName, set, binding, BindingKind.COMBINED_IMAGE_SAMPLER, UniformType.COMBINED_IMAGE_SAMPLER, dim, isDepth, isDepth, null));
						}
					}
				}
			}

			// 3. Storage images (image1D/2D/3D, uimage*, iimage*)
			SpvUtil.throwIfError(Spvc.spvc_resources_get_resource_list_for_type(resources, SPVC_RESOURCE_TYPE_STORAGE_IMAGE, ptrOut, countOut), "Failed to reflect storage images");
			int imgCount = (int) countOut.get(0);
			if (imgCount > 0) {
				SpvcReflectedResource.Buffer imgs = SpvcReflectedResource.create(ptrOut.get(0), imgCount);
				for (int i = 0; i < imgCount; i++) {
					SpvcReflectedResource res = imgs.get(i);
					String imgName = res.nameString();
					int set = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_DESCRIPTOR_SET);
					int binding = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_BINDING);
					long typeHandle = Spvc.spvc_compiler_get_type_handle(spvcCompiler, res.type_id());
					int dim = Spvc.spvc_type_get_image_dimension(typeHandle);
					bindings.add(new ReflectedBinding(imgName, set, binding, BindingKind.STORAGE_IMAGE, null, dim, false, false, null));
				}
			}

			// 4. Storage buffers (SSBOs)
			SpvUtil.throwIfError(Spvc.spvc_resources_get_resource_list_for_type(resources, SPVC_RESOURCE_TYPE_STORAGE_BUFFER, ptrOut, countOut), "Failed to reflect storage buffers");
			int ssboCount = (int) countOut.get(0);
			if (ssboCount > 0) {
				SpvcReflectedResource.Buffer ssbos = SpvcReflectedResource.create(ptrOut.get(0), ssboCount);
				for (int i = 0; i < ssboCount; i++) {
					SpvcReflectedResource res = ssbos.get(i);
					String ssboName = res.nameString();
					int set = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_DESCRIPTOR_SET);
					int binding = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_BINDING);
					bindings.add(new ReflectedBinding(ssboName, set, binding, BindingKind.STORAGE_BUFFER, null, Integer.MAX_VALUE, false, false, null));
				}
			}

			// 5. Stage inputs & outputs (not used for compute)
			List<ReflectedStageInput> inputs = executionModel == SPV_EXECUTION_MODEL_GL_COMPUTE
				? List.of()
				: reflectStageVariables(spvcCompiler, resources, SPVC_RESOURCE_TYPE_STAGE_INPUT, stack);
			List<ReflectedStageInput> outputs = executionModel == SPV_EXECUTION_MODEL_GL_COMPUTE
				? List.of()
				: reflectStageVariables(spvcCompiler, resources, SPVC_RESOURCE_TYPE_STAGE_OUTPUT, stack);

			int lsx = 1, lsy = 1, lsz = 1;
			if (executionModel == SPV_EXECUTION_MODEL_GL_COMPUTE) {
				lsx = Math.max(1, Spvc.spvc_compiler_get_execution_mode_argument_by_index(spvcCompiler, SPV_EXECUTION_MODE_LOCAL_SIZE, 0));
				lsy = Math.max(1, Spvc.spvc_compiler_get_execution_mode_argument_by_index(spvcCompiler, SPV_EXECUTION_MODE_LOCAL_SIZE, 1));
				lsz = Math.max(1, Spvc.spvc_compiler_get_execution_mode_argument_by_index(spvcCompiler, SPV_EXECUTION_MODE_LOCAL_SIZE, 2));
			}

			return new ReflectionData(packLayout, bindings, inputs, outputs, lsx, lsy, lsz);
		} finally {
			if (spvcCtx != 0L) {
				Spvc.spvc_context_destroy(spvcCtx);
			}
		}
	}

	private static VulkanUniformLayout reflectPackUboStruct(
		long spvcCompiler,
		int baseTypeId,
		Set<String> boolUniformNames,
		MemoryStack stack
	) throws ShaderCompileException {
		long structType = Spvc.spvc_compiler_get_type_handle(spvcCompiler, baseTypeId);
		PointerBuffer sizeOut = stack.callocPointer(1);
		IntBuffer intOut = stack.callocInt(1);

		SpvUtil.throwIfError(Spvc.spvc_compiler_get_declared_struct_size(spvcCompiler, structType, sizeOut), "Failed to get UBO struct size");
		int totalSize = (int) sizeOut.get(0);
		int memberCount = Spvc.spvc_type_get_num_member_types(structType);
		Map<String, VulkanUniformLayout.Member> members = new LinkedHashMap<>(memberCount);

		for (int i = 0; i < memberCount; i++) {
			String memberName = Spvc.spvc_compiler_get_member_name(spvcCompiler, baseTypeId, i);
			if (memberName == null || memberName.isEmpty()) {
				continue;
			}
			int memberTypeId = Spvc.spvc_type_get_member_type(structType, i);
			long memberType = Spvc.spvc_compiler_get_type_handle(spvcCompiler, memberTypeId);

			SpvUtil.throwIfError(Spvc.spvc_compiler_type_struct_member_offset(spvcCompiler, structType, i, intOut), "Failed to get member offset for " + memberName);
			int offset = intOut.get(0);

			SpvUtil.throwIfError(Spvc.spvc_compiler_get_declared_struct_member_size(spvcCompiler, structType, i, sizeOut), "Failed to get member size for " + memberName);
			int size = (int) sizeOut.get(0);

			int baseType = Spvc.spvc_type_get_basetype(memberType);
			int vectorSize = Spvc.spvc_type_get_vector_size(memberType);
			int columns = Spvc.spvc_type_get_columns(memberType);

			int matrixStride = 0;
			if (columns > 1) {
				int err = Spvc.spvc_compiler_type_struct_member_matrix_stride(spvcCompiler, structType, i, intOut);
				if (err == Spvc.SPVC_SUCCESS) {
					matrixStride = intOut.get(0);
				}
			}

			int arrayDims = Spvc.spvc_type_get_num_array_dimensions(memberType);
			int arrayLength = 0;
			int arrayStride = 0;
			if (arrayDims > 0) {
				arrayLength = Spvc.spvc_type_get_array_dimension(memberType, 0);
				int err = Spvc.spvc_compiler_type_struct_member_array_stride(spvcCompiler, structType, i, intOut);
				if (err == Spvc.SPVC_SUCCESS) {
					arrayStride = intOut.get(0);
				}
			}

			boolean wasBool = boolUniformNames != null && boolUniformNames.contains(memberName);
			members.put(memberName, new VulkanUniformLayout.Member(
				memberName, offset, size, baseType, vectorSize, columns, matrixStride, arrayLength, arrayStride, wasBool
			));
		}

		return new VulkanUniformLayout(totalSize, members);
	}

	private static List<ReflectedStageInput> reflectStageVariables(
		long spvcCompiler,
		long resources,
		int resourceType,
		MemoryStack stack
	) throws ShaderCompileException {
		PointerBuffer ptrOut = stack.callocPointer(1);
		PointerBuffer countOut = stack.callocPointer(1);
		SpvUtil.throwIfError(Spvc.spvc_resources_get_resource_list_for_type(resources, resourceType, ptrOut, countOut), "Failed to reflect stage variables");
		int count = (int) countOut.get(0);
		List<ReflectedStageInput> result = new ArrayList<>(count);
		if (count == 0) {
			return result;
		}
		SpvcReflectedResource.Buffer vars = SpvcReflectedResource.create(ptrOut.get(0), count);
		for (int i = 0; i < count; i++) {
			SpvcReflectedResource res = vars.get(i);
			String varName = res.nameString();
			int loc = Spvc.spvc_compiler_get_decoration(spvcCompiler, res.id(), SPV_DECORATION_LOCATION);
			long typeHandle = Spvc.spvc_compiler_get_type_handle(spvcCompiler, res.type_id());
			int baseType = Spvc.spvc_type_get_basetype(typeHandle);
			int vecSize = Spvc.spvc_type_get_vector_size(typeHandle);
			result.add(new ReflectedStageInput(varName, loc, baseType, vecSize));
		}
		return result;
	}
}
