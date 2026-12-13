package net.pryzma.shader.vulkan;

import io.github.douira.glsl_transformer.ast.node.Identifier;
import io.github.douira.glsl_transformer.ast.node.Profile;
import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.Version;
import io.github.douira.glsl_transformer.ast.node.VersionStatement;
import io.github.douira.glsl_transformer.ast.node.declaration.Declaration;
import io.github.douira.glsl_transformer.ast.node.declaration.DeclarationMember;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionParameter;
import io.github.douira.glsl_transformer.ast.node.declaration.InterfaceBlockDeclaration;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.expression.Expression;
import io.github.douira.glsl_transformer.ast.node.expression.LiteralExpression;
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression;
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExtensionDirective;
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition;
import io.github.douira.glsl_transformer.ast.node.statement.CompoundStatement;
import io.github.douira.glsl_transformer.ast.node.statement.loop.ForLoopStatement;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.InterpolationQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.LayoutQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.LayoutQualifierPart;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.NamedLayoutQualifierPart;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier.StorageType;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.TypeQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.TypeQualifierPart;
import io.github.douira.glsl_transformer.ast.node.type.specifier.ArraySpecifier;
import io.github.douira.glsl_transformer.ast.node.type.specifier.BuiltinFixedTypeSpecifier;
import io.github.douira.glsl_transformer.ast.node.type.specifier.BuiltinFixedTypeSpecifier.BuiltinType.TypeKind;
import io.github.douira.glsl_transformer.ast.node.type.specifier.BuiltinNumericTypeSpecifier;
import io.github.douira.glsl_transformer.ast.node.type.specifier.TypeReference;
import io.github.douira.glsl_transformer.ast.node.type.specifier.TypeSpecifier;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructBody;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructDeclarator;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructMember;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructSpecifier;
import io.github.douira.glsl_transformer.ast.print.ASTPrinter;
import io.github.douira.glsl_transformer.ast.print.PrintType;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.query.RootSupplier;
import io.github.douira.glsl_transformer.ast.transform.ASTInjectionPoint;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import io.github.douira.glsl_transformer.ast.transform.EnumASTTransformer;
import io.github.douira.glsl_transformer.ast.transform.JobParameters;
import io.github.douira.glsl_transformer.ast.traversal.ASTListenerVisitor;
import io.github.douira.glsl_transformer.util.Type;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Converts already-patched Core Profile GLSL (output of {@code TransformPatcher} or {@code ShaderSynthesizer})
 * for a linked VS+FS pair into strict Vulkan 1.2 {@code #version 450 core} GLSL suitable for {@code shaderc}:
 * <ul>
 *   <li>Hoists all bare non-opaque uniforms across VS and FS into one identical {@code layout(std140, set=0, binding=0) uniform PryzmaPackUniforms} block.</li>
 *   <li>Assigns consistent {@code layout(set=0, binding=N)} to all vanilla UBO blocks and opaque samplers across VS and FS.</li>
 *   <li>Assigns explicit {@code layout(location=L)} to VS inputs, matched VS->FS varyings (and interface blocks), and FS color outputs.</li>
 *   <li>Rewrites {@code gl_VertexID -> gl_VertexIndex}, {@code gl_InstanceID -> gl_InstanceIndex}, and strips incompatible OpenGL-only extensions.</li>
 * </ul>
 */
public final class VulkanGlslTransformer {
	private enum Stage {
		VERTEX,
		FRAGMENT,
		COMPUTE
	}

	private static final Pattern VERSION_PATTERN = Pattern.compile("#version\\s+(\\d+)");

	private static final Set<String> UNSUPPORTED_GL_EXTENSIONS = Set.of(
		"GL_ARB_shader_texture_lod",
		"GL_ARB_explicit_attrib_location",
		"GL_ARB_explicit_uniform_location",
		"GL_ARB_shading_language_420pack",
		"GL_ARB_texture_gather",
		"GL_ARB_gpu_shader5",
		"GL_ARB_gpu_shader_fp64",
		"GL_ARB_conservative_depth",
		"GL_ARB_derivative_control",
		"GL_ARB_texture_query_lod",
		"GL_ARB_arrays_of_arrays",
		"GL_ARB_shader_bit_encoding",
		"GL_ARB_shader_image_load_store",
		"GL_ARB_shader_storage_buffer_object",
		"GL_ARB_shading_language_packing",
		"GL_ARB_separate_shader_objects",
		"GL_ARB_uniform_buffer_object",
		"GL_ARB_draw_instanced",
		"GL_ARB_texture_cube_map_array",
		"GL_ARB_enhanced_layouts",
		"GL_EXT_gpu_shader4",
		"GL_EXT_shader_texture_lod",
		"GL_EXT_texture_array",
		"GL_NV_shadow_samplers_cube"
	);

	public record TransformResult(
		String vertexGlsl450,
		String fragmentGlsl450,
		Set<String> boolUniformNames,
		Map<String, float[]> uniformDefaultValues,
		Map<String, Integer> descriptorBindings,
		Map<String, Integer> ssboLogicalBindings,
		Map<String, Integer> vertexInputLocations,
		boolean hasPackUniformBlock
	) {
	}

	public record ComputeTransformResult(
		String computeGlsl450,
		Set<String> boolUniformNames,
		Map<String, float[]> uniformDefaultValues,
		Map<String, Integer> descriptorBindings,
		Map<String, Integer> ssboLogicalBindings,
		boolean hasPackUniformBlock
	) {
	}

	private record BareUniformInfo(
		String name,
		String typeText,
		String arraySuffix,
		boolean scalarBool,
		@Nullable float[] defaultValue
	) {
	}

	private record VaryingInfo(
		String name,
		int location,
		int slots,
		boolean isFlat,
		boolean isInt
	) {
	}

	private VulkanGlslTransformer() {
	}

	public static TransformResult transform(
		String programName,
		String vertexGlsl,
		String fragmentGlsl,
		@Nullable Set<String> availableVertexAttributes
	) {
		return transform(programName, vertexGlsl, fragmentGlsl, availableVertexAttributes, null);
	}

	public static TransformResult transform(
		String programName,
		String vertexGlsl,
		String fragmentGlsl,
		@Nullable Set<String> availableVertexAttributes,
		@Nullable Map<String, String> imageFormatQualifiers
	) {
		TransformJobParams params = new TransformJobParams(programName, availableVertexAttributes, imageFormatQualifiers);
		EnumASTTransformer<TransformJobParams, Stage> ast = createAstTransformer();

		ast.setTransformation((trees, job) -> {
			TranslationUnit vs = trees.get(Stage.VERTEX);
			TranslationUnit fs = trees.get(Stage.FRAGMENT);

			// 1. Version, extensions, and built-in identifier fixes
			vs.getRoot().indexBuildSession(() -> prepareHeaderAndBuiltins(vs));
			fs.getRoot().indexBuildSession(() -> prepareHeaderAndBuiltins(fs));

			// 2. Collect & hoist bare non-opaque uniforms from BOTH stages into one identical std140 UBO
			Map<String, BareUniformInfo> bareUniforms = new LinkedHashMap<>();
			vs.getRoot().indexBuildSession(() -> collectAndRemoveBareUniforms(vs, bareUniforms, job));
			fs.getRoot().indexBuildSession(() -> collectAndRemoveBareUniforms(fs, bareUniforms, job));

			int nextBinding = 0;
			if (!bareUniforms.isEmpty()) {
				job.hasPackUniformBlock = true;
				job.descriptorBindings.put(VulkanUniformLayout.BLOCK_NAME, 0);
				nextBinding = 1;

				String uboDecl = buildPackUniformBlockGlsl(bareUniforms);
				vs.getRoot().indexBuildSession(() -> injectPackUboAndRewriteRefs(ast, vs, uboDecl, bareUniforms));
				fs.getRoot().indexBuildSession(() -> injectPackUboAndRewriteRefs(ast, fs, uboDecl, bareUniforms));
			}

			// 3. Assign consistent layout(set = 0, binding = N) to all other UBOs, SSBOs, samplers, and storage images
			Map<String, Integer> bindingMap = new LinkedHashMap<>(job.descriptorBindings);
			final int[] nb = {nextBinding};
			vs.getRoot().indexBuildSession(() -> nb[0] = assignDescriptorBindings(ast, vs, bindingMap, job, nb[0]));
			fs.getRoot().indexBuildSession(() -> nb[0] = assignDescriptorBindings(ast, fs, bindingMap, job, nb[0]));
			job.descriptorBindings.clear();
			job.descriptorBindings.putAll(bindingMap);

			// 4. Assign explicit layout(location = L) to VS inputs (neutralizing attributes absent from VertexFormat)
			vs.getRoot().indexBuildSession(() -> assignVertexInputs(ast, vs, job));

			// 5. Match & assign explicit layout(location = L) to VS outputs <-> FS inputs (variables + interface blocks)
			assignVaryings(ast, vs, fs);

			// 6. Ensure all FS color outputs have explicit layout(location = L)
			fs.getRoot().indexBuildSession(() -> assignFragmentOutputs(ast, fs));
		});

		Map<Stage, String> input = new java.util.EnumMap<>(Stage.class);
		input.put(Stage.VERTEX, sanitizePreParse(vertexGlsl));
		input.put(Stage.FRAGMENT, sanitizePreParse(fragmentGlsl));

		Map<Stage, String> out = ast.transform(input, params);
		return new TransformResult(
			out.get(Stage.VERTEX),
			out.get(Stage.FRAGMENT),
			Collections.unmodifiableSet(params.boolUniformNames),
			Collections.unmodifiableMap(params.uniformDefaultValues),
			Collections.unmodifiableMap(params.descriptorBindings),
			Collections.unmodifiableMap(params.ssboLogicalBindings),
			Collections.unmodifiableMap(params.vertexInputLocations),
			params.hasPackUniformBlock
		);
	}

	public static ComputeTransformResult transformCompute(
		String programName,
		String computeGlsl,
		@Nullable Map<String, String> imageFormatQualifiers
	) {
		TransformJobParams params = new TransformJobParams(programName, null, imageFormatQualifiers);
		EnumASTTransformer<TransformJobParams, Stage> ast = createAstTransformer();

		ast.setTransformation((trees, job) -> {
			TranslationUnit cs = trees.get(Stage.COMPUTE);

			cs.getRoot().indexBuildSession(() -> prepareHeaderAndBuiltins(cs));

			Map<String, BareUniformInfo> bareUniforms = new LinkedHashMap<>();
			cs.getRoot().indexBuildSession(() -> collectAndRemoveBareUniforms(cs, bareUniforms, job));

			int nextBinding = 0;
			if (!bareUniforms.isEmpty()) {
				job.hasPackUniformBlock = true;
				job.descriptorBindings.put(VulkanUniformLayout.BLOCK_NAME, 0);
				nextBinding = 1;

				String uboDecl = buildPackUniformBlockGlsl(bareUniforms);
				cs.getRoot().indexBuildSession(() -> injectPackUboAndRewriteRefs(ast, cs, uboDecl, bareUniforms));
			}

			Map<String, Integer> bindingMap = new LinkedHashMap<>(job.descriptorBindings);
			final int[] nb = {nextBinding};
			cs.getRoot().indexBuildSession(() -> nb[0] = assignDescriptorBindings(ast, cs, bindingMap, job, nb[0]));
			job.descriptorBindings.clear();
			job.descriptorBindings.putAll(bindingMap);
		});

		Map<Stage, String> input = new java.util.EnumMap<>(Stage.class);
		input.put(Stage.COMPUTE, sanitizePreParse(computeGlsl));

		Map<Stage, String> out = ast.transform(input, params);
		return new ComputeTransformResult(
			out.get(Stage.COMPUTE),
			Collections.unmodifiableSet(params.boolUniformNames),
			Collections.unmodifiableMap(params.uniformDefaultValues),
			Collections.unmodifiableMap(params.descriptorBindings),
			Collections.unmodifiableMap(params.ssboLogicalBindings),
			params.hasPackUniformBlock
		);
	}

	private static EnumASTTransformer<TransformJobParams, Stage> createAstTransformer() {
		return new EnumASTTransformer<>(Stage.class) {
			{
				setRootSupplier(RootSupplier.PREFIX_UNORDERED_ED_EXACT);
				setPrintType(PrintType.INDENTED);
			}

			@Override
			public TranslationUnit parseTranslationUnit(Root rootInstance, String input) {
				Matcher m = VERSION_PATTERN.matcher(input);
				if (m.find()) {
					int num = Integer.parseInt(m.group(1));
					getLexer().version = Version.fromNumber(Math.max(num, 330));
				} else {
					getLexer().version = Version.GLSL45;
				}
				return super.parseTranslationUnit(rootInstance, input);
			}
		};
	}

	public static String glslImageFormatQualifier(net.pryzma.shader.gl.texture.InternalTextureFormat fmt) {
		if (fmt == null) return "rgba8";
		return switch (fmt) {
			case RGBA32F, RGB32F -> "rgba32f";
			case RGBA16F, RGB16F, RGB9_E5 -> "rgba16f";
			case RG32F -> "rg32f";
			case RG16F -> "rg16f";
			case R11F_G11F_B10F -> "r11f_g11f_b10f";
			case R32F -> "r32f";
			case R16F -> "r16f";
			case RGBA16, RGB16 -> "rgba16";
			case RGB10_A2 -> "rgb10_a2";
			case RGBA, RGBA8, RGB8, RGBA2, RGBA4, R3_G3_B2, RGB5_A1, RGB565 -> "rgba8";
			case RG16 -> "rg16";
			case RG8 -> "rg8";
			case R16 -> "r16";
			case R8 -> "r8";
			case RGBA16_SNORM, RGB16_SNORM -> "rgba16_snorm";
			case RGBA8_SNORM, RGB8_SNORM -> "rgba8_snorm";
			case RG16_SNORM -> "rg16_snorm";
			case RG8_SNORM -> "rg8_snorm";
			case R16_SNORM -> "r16_snorm";
			case R8_SNORM -> "r8_snorm";
			case RGBA32I, RGB32I -> "rgba32i";
			case RGBA16I, RGB16I -> "rgba16i";
			case RGBA8I, RGB8I -> "rgba8i";
			case RG32I -> "rg32i";
			case RG16I -> "rg16i";
			case RG8I -> "rg8i";
			case R32I -> "r32i";
			case R16I -> "r16i";
			case R8I -> "r8i";
			case RGBA32UI, RGB32UI -> "rgba32ui";
			case RGBA16UI, RGB16UI -> "rgba16ui";
			case RGB10_A2UI -> "rgb10_a2ui";
			case RGBA8UI, RGB8UI -> "rgba8ui";
			case RG32UI -> "rg32ui";
			case RG16UI -> "rg16ui";
			case RG8UI -> "rg8ui";
			case R32UI -> "r32ui";
			case R16UI -> "r16ui";
			case R8UI -> "r8ui";
		};
	}

	private static String sanitizePreParse(String src) {
		// Ensure #version is present and >= 330 so glsl-transformer parses cleanly
		String trimmed = src.trim();
		if (!trimmed.startsWith("#version")) {
			return "#version 450 core\n" + src;
		}
		return src;
	}

	private static void prepareHeaderAndBuiltins(TranslationUnit tree) {
		VersionStatement vs = tree.getVersionStatement();
		if (vs != null) {
			vs.version = Version.GLSL45;
			vs.profile = Profile.CORE;
		}

		// Strip OpenGL-only #extension directives that shaderc rejects in Vulkan mode
		List<ExternalDeclaration> toRemove = new ArrayList<>();
		for (ExternalDeclaration ed : tree.getChildren()) {
			if (ed instanceof ExtensionDirective ext) {
				String extName = ext.getName();
				if (extName != null && (UNSUPPORTED_GL_EXTENSIONS.contains(extName)
					|| extName.startsWith("GL_ARB_")
					|| extName.startsWith("GL_NV_")
					|| extName.startsWith("GL_AMD_")
					|| extName.startsWith("GL_OES_")
					|| extName.startsWith("GL_ATI_"))) {
					toRemove.add(ed);
				}
			}
		}
		for (ExternalDeclaration ed : toRemove) {
			ed.detachAndDelete();
		}

		Root root = tree.getRoot();
		root.rename("gl_VertexID", "gl_VertexIndex");
		root.rename("gl_InstanceID", "gl_InstanceIndex");
		// Vulkan GLSL reserves 'sampler', 'samplerShadow', 'subpassInput', etc. as type keywords,
		// whereas OpenGL shaderpacks (e.g. Nostalgia) commonly use 'sampler' as a parameter name.
		root.rename("sampler", "pryzma_vk_sampler");
		root.rename("samplerShadow", "pryzma_vk_samplerShadow");
		root.rename("subpassInput", "pryzma_vk_subpassInput");
		root.rename("subpassInputMS", "pryzma_vk_subpassInputMS");
	}

	private static void collectAndRemoveBareUniforms(
		TranslationUnit tree,
		Map<String, BareUniformInfo> bareUniforms,
		TransformJobParams job
	) {
		List<ExternalDeclaration> toRemove = new ArrayList<>();
		for (ExternalDeclaration ed : List.copyOf(tree.getChildren())) {
			if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
			if (!(ded.getDeclaration() instanceof TypeAndInitDeclaration decl)) continue;

			TypeQualifier qual = decl.getType().getTypeQualifier();
			if (!hasStorageType(qual, StorageType.UNIFORM)) continue;

			TypeSpecifier spec = decl.getType().getTypeSpecifier();
			if (isOpaqueType(spec)) continue;

			String baseTypeText = ASTPrinter.printSimple(spec).trim();
			ArraySpecifier typeArray = spec.getArraySpecifier();
			String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
			// Strip trailing array suffix from baseTypeText if ASTPrinter included it
			if (!typeArraySuffix.isEmpty() && baseTypeText.endsWith(typeArraySuffix)) {
				baseTypeText = baseTypeText.substring(0, baseTypeText.length() - typeArraySuffix.length()).trim();
			}

			for (DeclarationMember member : decl.getMembers()) {
				String name = member.getName().getName();
				ArraySpecifier memArray = member.getArraySpecifier();
				String arraySuffix = typeArraySuffix + (memArray != null ? ASTPrinter.printSimple(memArray).trim() : "");
				boolean scalarBool = "bool".equals(baseTypeText) && arraySuffix.isEmpty();
				float[] defVal = tryParseNumericDefault(member.getInitializer());

				bareUniforms.putIfAbsent(name, new BareUniformInfo(name, baseTypeText, arraySuffix, scalarBool, defVal));
				if (scalarBool) {
					job.boolUniformNames.add(name);
				}
				if (defVal != null) {
					job.uniformDefaultValues.putIfAbsent(name, defVal);
				}
			}
			toRemove.add(ed);
		}
		for (ExternalDeclaration ed : toRemove) {
			ed.detachAndDelete();
		}
	}

	private static String buildPackUniformBlockGlsl(Map<String, BareUniformInfo> bareUniforms) {
		StringBuilder sb = new StringBuilder();
		sb.append("layout(std140, set = 0, binding = 0) uniform ")
			.append(VulkanUniformLayout.BLOCK_NAME)
			.append(" {\n");
		sb.append("    vec4 _pryzma_sentinel;\n");
		for (BareUniformInfo info : bareUniforms.values()) {
			String fieldType = info.scalarBool ? "uint" : info.typeText;
			sb.append("    ").append(fieldType).append(' ').append(info.name).append(info.arraySuffix).append(";\n");
		}
		sb.append("} ").append(VulkanUniformLayout.INSTANCE_NAME).append(";");
		return sb.toString();
	}

	private static void injectPackUboAndRewriteRefs(
		ASTParser parser,
		TranslationUnit tree,
		String uboDeclGlsl,
		Map<String, BareUniformInfo> bareUniforms
	) {
		Root root = tree.getRoot();
		Set<String> uniformNames = bareUniforms.keySet();

		// Walk the AST in exact lexical order with block-scoped shadowing so that:
		// - references BEFORE a local declaration of the same name still resolve to the uniform
		// - references INSIDE the local's own initializer (e.g. BSL deferred1.fsh: `float moonPhase = f(moonPhase);`)
		//   still resolve to the uniform
		// - references AFTER the declaration within its enclosing block resolve to the local variable
		List<ReferenceExpression> refsToRewrite = new ArrayList<>();
		Deque<Set<String>> scopes = new ArrayDeque<>();
		scopes.push(new HashSet<>()); // global scope

		new ASTListenerVisitor<Void>() {
			@Override
			public void enterFunctionDefinition(FunctionDefinition fn) {
				Set<String> fnScope = new HashSet<>();
				for (FunctionParameter param : fn.getFunctionPrototype().getChildren()) {
					if (param.getName() != null) {
						fnScope.add(param.getName().getName());
					}
				}
				scopes.push(fnScope);
			}

			@Override
			public void exitFunctionDefinition(FunctionDefinition fn) {
				scopes.pop();
			}

			@Override
			public void enterCompoundStatement(CompoundStatement node) {
				scopes.push(new HashSet<>());
			}

			@Override
			public void exitCompoundStatement(CompoundStatement node) {
				scopes.pop();
			}

			@Override
			public void enterForLoopStatement(ForLoopStatement node) {
				scopes.push(new HashSet<>());
			}

			@Override
			public void exitForLoopStatement(ForLoopStatement node) {
				scopes.pop();
			}

			@Override
			public void exitDeclarationMember(DeclarationMember dm) {
				if (scopes.size() > 1 && dm.getName() != null) {
					scopes.peek().add(dm.getName().getName());
				}
			}

			@Override
			public void enterReferenceExpression(ReferenceExpression ref) {
				String name = ref.getIdentifier().getName();
				if (!uniformNames.contains(name)) {
					return;
				}
				for (Set<String> scope : scopes) {
					if (scope.contains(name)) {
						return;
					}
				}
				refsToRewrite.add(ref);
			}
		}.startVisit(tree);

		// Rewrite references
		for (ReferenceExpression ref : refsToRewrite) {
			String name = ref.getIdentifier().getName();
			BareUniformInfo info = bareUniforms.get(name);
			String replacement = info.scalarBool
				? "(" + VulkanUniformLayout.INSTANCE_NAME + "." + name + " != 0u)"
				: VulkanUniformLayout.INSTANCE_NAME + "." + name;
			Expression expr = parser.parseExpression(root, replacement);
			ref.replaceByAndDelete(expr);
		}

		// Inject UBO block right before the first function definition (so any struct types declared earlier are visible)
		ExternalDeclaration uboNode = parser.parseExternalDeclaration(root, uboDeclGlsl);
		int insertIdx = findUboInsertionIndex(tree);
		tree.getChildren().add(insertIdx, uboNode);
	}

	private static int findUboInsertionIndex(TranslationUnit tree) {
		List<ExternalDeclaration> children = tree.getChildren();
		for (int i = 0; i < children.size(); i++) {
			ExternalDeclaration ed = children.get(i);
			if (ed instanceof FunctionDefinition) {
				return i;
			}
			// Also insert before any global variable initializer that might reference a uniform
			if (ed instanceof DeclarationExternalDeclaration ded
				&& ded.getDeclaration() instanceof TypeAndInitDeclaration decl) {
				TypeQualifier q = decl.getType().getTypeQualifier();
				if (hasStorageType(q, StorageType.UNIFORM) || hasStorageType(q, StorageType.IN) || hasStorageType(q, StorageType.OUT)) {
					continue;
				}
				boolean hasInit = false;
				for (DeclarationMember dm : decl.getMembers()) {
					if (dm.getInitializer() != null) {
						hasInit = true;
						break;
					}
				}
				if (hasInit) {
					return i;
				}
			}
		}
		return children.size();
	}

	private static int assignDescriptorBindings(
		ASTParser parser,
		TranslationUnit tree,
		Map<String, Integer> bindingMap,
		TransformJobParams job,
		int nextBinding
	) {
		Root root = tree.getRoot();
		List<ExternalDeclaration> toRemove = new ArrayList<>();
		List<ExternalDeclaration> replacements = new ArrayList<>();

		for (ExternalDeclaration ed : List.copyOf(tree.getChildren())) {
			if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
			Declaration decl = ded.getDeclaration();

			if (decl instanceof InterfaceBlockDeclaration block) {
				TypeQualifier qual = block.getTypeQualifier();
				boolean isUniform = hasStorageType(qual, StorageType.UNIFORM);
				boolean isBuffer = hasStorageType(qual, StorageType.BUFFER);
				if (!isUniform && !isBuffer) continue;

				String blockName = block.getBlockName().getName();
				if (VulkanUniformLayout.BLOCK_NAME.equals(blockName)) continue;

				if (isBuffer) {
					Integer origBinding = getLayoutInt(qual, "binding");
					job.ssboLogicalBindings.putIfAbsent(blockName, origBinding != null ? origBinding : 0);
				}

				int binding = bindingMap.computeIfAbsent(blockName, k -> -1);
				if (binding == -1) {
					binding = nextBinding++;
					bindingMap.put(blockName, binding);
				}
				setSetAndBinding(qual, 0, binding, isUniform ? "std140" : "std430", null);
			} else if (decl instanceof TypeAndInitDeclaration varDecl) {
				TypeQualifier qual = varDecl.getType().getTypeQualifier();
				if (!hasStorageType(qual, StorageType.UNIFORM)) continue;
				TypeSpecifier spec = varDecl.getType().getTypeSpecifier();
				if (!isOpaqueType(spec)) continue;
				boolean isImage = isImageType(spec);

				List<DeclarationMember> members = varDecl.getMembers();
				if (members.size() == 1) {
					String samplerName = members.get(0).getName().getName();
					int binding = bindingMap.computeIfAbsent(samplerName, k -> -1);
					if (binding == -1) {
						binding = nextBinding++;
						bindingMap.put(samplerName, binding);
					}
					String imgFmt = isImage ? resolveImageFormatQualifier(samplerName, spec, job.imageFormatQualifiers) : null;
					setSetAndBinding(qual, 0, binding, null, imgFmt);
				} else if (members.size() > 1) {
					// Split multi-declarator sampler/image lines so every resource gets its own unique Vulkan set=0, binding=N.
					String baseType = ASTPrinter.printSimple(spec).trim();
					ArraySpecifier typeArray = spec.getArraySpecifier();
					String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
					if (!typeArraySuffix.isEmpty() && baseType.endsWith(typeArraySuffix)) {
						baseType = baseType.substring(0, baseType.length() - typeArraySuffix.length()).trim();
					}
					toRemove.add(ed);
					for (DeclarationMember member : members) {
						String samplerName = member.getName().getName();
						int binding = bindingMap.computeIfAbsent(samplerName, k -> -1);
						if (binding == -1) {
							binding = nextBinding++;
							bindingMap.put(samplerName, binding);
						}
						String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
						String imgFmt = isImage ? resolveImageFormatQualifier(samplerName, spec, job.imageFormatQualifiers) : null;
						String fmtPart = imgFmt != null ? ", " + imgFmt : "";
						replacements.add(parser.parseExternalDeclaration(
							root,
							"layout(set = 0, binding = " + binding + fmtPart + ") uniform " + baseType + " " + samplerName + arr + ";"
						));
					}
				}
			}
		}

		for (ExternalDeclaration ed : toRemove) {
			ed.detachAndDelete();
		}
		if (!replacements.isEmpty()) {
			tree.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, replacements);
		}
		return nextBinding;
	}

	private static void assignVertexInputs(
		ASTParser parser,
		TranslationUnit vs,
		TransformJobParams job
	) {
		Root root = vs.getRoot();
		int nextLoc = 0;
		List<ExternalDeclaration> replacements = new ArrayList<>();
		List<ExternalDeclaration> toRemove = new ArrayList<>();

		for (ExternalDeclaration ed : List.copyOf(vs.getChildren())) {
			if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
			if (!(ded.getDeclaration() instanceof TypeAndInitDeclaration decl)) continue;

			TypeQualifier qual = decl.getType().getTypeQualifier();
			if (!hasStorageType(qual, StorageType.IN)) continue;

			TypeSpecifier spec = decl.getType().getTypeSpecifier();
			String baseType = ASTPrinter.printSimple(spec).trim();
			ArraySpecifier typeArray = spec.getArraySpecifier();
			String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
			if (!typeArraySuffix.isEmpty() && baseType.endsWith(typeArraySuffix)) {
				baseType = baseType.substring(0, baseType.length() - typeArraySuffix.length()).trim();
			}

			// Single member fast path when attribute is available
			if (decl.getMembers().size() == 1) {
				DeclarationMember member = decl.getMembers().get(0);
				String name = member.getName().getName();
				if (job.availableVertexAttributes == null || job.availableVertexAttributes.contains(name)) {
					int loc = nextLoc;
					int slots = estimateLocationSlots(spec, member.getArraySpecifier());
					nextLoc += slots;
					setLocation(qual, loc);
					job.vertexInputLocations.put(name, loc);
				} else {
					// Attribute is absent from this VertexFormat: convert to zero-initialized global
					String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
					String init = arr.isEmpty() ? " = " + zeroInitFor(baseType) : "";
					replacements.add(parser.parseExternalDeclaration(root, baseType + " " + name + arr + init + ";"));
					toRemove.add(ed);
				}
				continue;
			}

			// Multi-member in declaration: split into individual layout(location = N) in declarations
			toRemove.add(ed);
			for (DeclarationMember member : decl.getMembers()) {
				String name = member.getName().getName();
				String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
				if (job.availableVertexAttributes == null || job.availableVertexAttributes.contains(name)) {
					int loc = nextLoc;
					int slots = estimateLocationSlots(spec, member.getArraySpecifier());
					nextLoc += slots;
					job.vertexInputLocations.put(name, loc);
					replacements.add(parser.parseExternalDeclaration(root, "layout(location = " + loc + ") in " + baseType + " " + name + arr + ";"));
				} else {
					String init = arr.isEmpty() ? " = " + zeroInitFor(baseType) : "";
					replacements.add(parser.parseExternalDeclaration(root, baseType + " " + name + arr + init + ";"));
				}
			}
		}

		for (ExternalDeclaration ed : toRemove) {
			ed.detachAndDelete();
		}
		if (!replacements.isEmpty()) {
			vs.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, replacements);
		}
	}

	private static void assignVaryings(ASTParser parser, TranslationUnit vs, TranslationUnit fs) {
		Root vsRoot = vs.getRoot();
		Root fsRoot = fs.getRoot();
		Map<String, Integer> structSlots = collectStructSlots(vs, fs);

		// 1. Scan FS 'in' declarations first to know which names require 'flat'
		Set<String> fsFlatNames = new HashSet<>();
		Set<String> fsIntNames = new HashSet<>();
		for (ExternalDeclaration ed : fs.getChildren()) {
			if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
			if (ded.getDeclaration() instanceof TypeAndInitDeclaration decl) {
				TypeQualifier qual = decl.getType().getTypeQualifier();
				if (!hasStorageType(qual, StorageType.IN)) continue;
				boolean isFlat = hasFlatQualifier(qual);
				boolean isInt = isIntegerType(decl.getType().getTypeSpecifier());
				for (DeclarationMember member : decl.getMembers()) {
					String name = member.getName().getName();
					if (isFlat) fsFlatNames.add(name);
					if (isInt) fsIntNames.add(name);
				}
			}
		}

		final int[] nextLoc = {0};
		Map<String, VaryingInfo> vsVaryings = new LinkedHashMap<>();
		Map<String, Integer> vsBlockLocations = new LinkedHashMap<>();

		// 2. Assign locations to VS 'out' declarations and interface blocks
		vsRoot.indexBuildSession(() -> {
			List<ExternalDeclaration> vsToRemove = new ArrayList<>();
			List<ExternalDeclaration> vsReplacements = new ArrayList<>();

			for (ExternalDeclaration ed : List.copyOf(vs.getChildren())) {
				if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
				Declaration decl = ded.getDeclaration();

				if (decl instanceof InterfaceBlockDeclaration block) {
					TypeQualifier qual = block.getTypeQualifier();
					if (!hasStorageType(qual, StorageType.OUT)) continue;
					String blockName = block.getBlockName().getName();
					if ("gl_PerVertex".equals(blockName)) continue;

					int loc = nextLoc[0];
					int slots = estimateBlockSlots(block, structSlots);
					nextLoc[0] += slots;
					setLocation(qual, loc);
					vsBlockLocations.put(blockName, loc);
				} else if (decl instanceof TypeAndInitDeclaration varDecl) {
					TypeQualifier qual = varDecl.getType().getTypeQualifier();
					if (!hasStorageType(qual, StorageType.OUT)) continue;

					TypeSpecifier spec = varDecl.getType().getTypeSpecifier();
					boolean typeIsInt = isIntegerType(spec);
					boolean declFlat = hasFlatQualifier(qual);

					if (varDecl.getMembers().size() == 1) {
						DeclarationMember member = varDecl.getMembers().get(0);
						String name = member.getName().getName();
						if (name.startsWith("gl_")) continue;

						int loc = nextLoc[0];
						int slots = estimateLocationSlots(spec, member.getArraySpecifier(), structSlots);
						nextLoc[0] += slots;

						boolean needsFlat = declFlat || typeIsInt || fsFlatNames.contains(name) || fsIntNames.contains(name);
						setLocation(qual, loc);
						if (needsFlat && !declFlat) {
							addFlatQualifier(qual);
						}
						vsVaryings.put(name, new VaryingInfo(name, loc, slots, needsFlat, typeIsInt));
					} else {
						String baseType = ASTPrinter.printSimple(spec).trim();
						ArraySpecifier typeArray = spec.getArraySpecifier();
						String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
						if (!typeArraySuffix.isEmpty() && baseType.endsWith(typeArraySuffix)) {
							baseType = baseType.substring(0, baseType.length() - typeArraySuffix.length()).trim();
						}
						String extraQuals = collectNonLocationStorageQualifiers(qual, false);
						vsToRemove.add(ed);
						for (DeclarationMember member : varDecl.getMembers()) {
							String name = member.getName().getName();
							if (name.startsWith("gl_")) continue;
							int loc = nextLoc[0];
							int slots = estimateLocationSlots(spec, member.getArraySpecifier(), structSlots);
							nextLoc[0] += slots;
							boolean needsFlat = declFlat || typeIsInt || fsFlatNames.contains(name) || fsIntNames.contains(name);
							String flatPrefix = needsFlat ? "flat " : extraQuals;
							String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
							vsReplacements.add(parser.parseExternalDeclaration(vsRoot,
								"layout(location = " + loc + ") " + flatPrefix + "out " + baseType + " " + name + arr + ";"));
							vsVaryings.put(name, new VaryingInfo(name, loc, slots, needsFlat, typeIsInt));
						}
					}
				}
			}

			for (ExternalDeclaration ed : vsToRemove) {
				ed.detachAndDelete();
			}
			if (!vsReplacements.isEmpty()) {
				vs.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, vsReplacements);
			}
		});

		// 3. Match FS 'in' declarations and interface blocks to VS 'out' locations
		fsRoot.indexBuildSession(() -> {
			List<ExternalDeclaration> fsToRemove = new ArrayList<>();
			List<ExternalDeclaration> fsReplacements = new ArrayList<>();

			for (ExternalDeclaration ed : List.copyOf(fs.getChildren())) {
				if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
				Declaration decl = ded.getDeclaration();

				if (decl instanceof InterfaceBlockDeclaration block) {
					TypeQualifier qual = block.getTypeQualifier();
					if (!hasStorageType(qual, StorageType.IN)) continue;
					String blockName = block.getBlockName().getName();
					Integer loc = vsBlockLocations.get(blockName);
					if (loc != null) {
						setLocation(qual, loc);
					}
				} else if (decl instanceof TypeAndInitDeclaration varDecl) {
					TypeQualifier qual = varDecl.getType().getTypeQualifier();
					if (!hasStorageType(qual, StorageType.IN)) continue;

					TypeSpecifier spec = varDecl.getType().getTypeSpecifier();
					String baseType = ASTPrinter.printSimple(spec).trim();
					ArraySpecifier typeArray = spec.getArraySpecifier();
					String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
					if (!typeArraySuffix.isEmpty() && baseType.endsWith(typeArraySuffix)) {
						baseType = baseType.substring(0, baseType.length() - typeArraySuffix.length()).trim();
					}

					if (varDecl.getMembers().size() == 1) {
						DeclarationMember member = varDecl.getMembers().get(0);
						String name = member.getName().getName();
						if (name.startsWith("gl_")) continue;

						VaryingInfo info = vsVaryings.get(name);
						if (info != null) {
							setLocation(qual, info.location);
							if (info.isFlat && !hasFlatQualifier(qual)) {
								addFlatQualifier(qual);
							}
						} else {
							String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
							String init = arr.isEmpty() ? " = " + zeroInitFor(baseType) : "";
							fsReplacements.add(parser.parseExternalDeclaration(fsRoot, baseType + " " + name + arr + init + ";"));
							fsToRemove.add(ed);
						}
					} else {
						fsToRemove.add(ed);
						String extraQuals = collectNonLocationStorageQualifiers(qual, false);
						for (DeclarationMember member : varDecl.getMembers()) {
							String name = member.getName().getName();
							if (name.startsWith("gl_")) continue;
							String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
							VaryingInfo info = vsVaryings.get(name);
							if (info != null) {
								String flatPrefix = info.isFlat ? "flat " : extraQuals;
								fsReplacements.add(parser.parseExternalDeclaration(fsRoot,
									"layout(location = " + info.location + ") " + flatPrefix + "in " + baseType + " " + name + arr + ";"));
							} else {
								String init = arr.isEmpty() ? " = " + zeroInitFor(baseType) : "";
								fsReplacements.add(parser.parseExternalDeclaration(fsRoot, baseType + " " + name + arr + init + ";"));
							}
						}
					}
				}
			}

			for (ExternalDeclaration ed : fsToRemove) {
				ed.detachAndDelete();
			}
			if (!fsReplacements.isEmpty()) {
				fs.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, fsReplacements);
			}
		});
	}

	private static void assignFragmentOutputs(ASTParser parser, TranslationUnit fs) {
		Root root = fs.getRoot();
		Set<Integer> usedLocations = new HashSet<>();
		List<TypeQualifier> needsLocation = new ArrayList<>();
		List<ExternalDeclaration> toRemove = new ArrayList<>();
		List<ExternalDeclaration> multiDecls = new ArrayList<>();

		for (ExternalDeclaration ed : List.copyOf(fs.getChildren())) {
			if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
			if (!(ded.getDeclaration() instanceof TypeAndInitDeclaration decl)) continue;

			TypeQualifier qual = decl.getType().getTypeQualifier();
			if (!hasStorageType(qual, StorageType.OUT)) continue;

			List<DeclarationMember> members = decl.getMembers();
			if (members.isEmpty()) continue;
			boolean isBuiltin = members.get(0).getName().getName().startsWith("gl_");
			if (isBuiltin) continue;

			if (members.size() > 1) {
				multiDecls.add(ed);
				continue;
			}

			Integer existing = getLocation(qual);
			if (existing != null) {
				usedLocations.add(existing);
			} else {
				needsLocation.add(qual);
			}
		}

		int nextLoc = 0;
		for (TypeQualifier qual : needsLocation) {
			while (usedLocations.contains(nextLoc)) {
				nextLoc++;
			}
			setLocation(qual, nextLoc);
			usedLocations.add(nextLoc);
			nextLoc++;
		}

		if (!multiDecls.isEmpty()) {
			List<ExternalDeclaration> replacements = new ArrayList<>();
			for (ExternalDeclaration ed : multiDecls) {
				TypeAndInitDeclaration decl = (TypeAndInitDeclaration) ((DeclarationExternalDeclaration) ed).getDeclaration();
				TypeSpecifier spec = decl.getType().getTypeSpecifier();
				String baseType = ASTPrinter.printSimple(spec).trim();
				ArraySpecifier typeArray = spec.getArraySpecifier();
				String typeArraySuffix = typeArray != null ? ASTPrinter.printSimple(typeArray).trim() : "";
				if (!typeArraySuffix.isEmpty() && baseType.endsWith(typeArraySuffix)) {
					baseType = baseType.substring(0, baseType.length() - typeArraySuffix.length()).trim();
				}
				toRemove.add(ed);
				for (DeclarationMember member : decl.getMembers()) {
					String name = member.getName().getName();
					if (name.startsWith("gl_")) continue;
					while (usedLocations.contains(nextLoc)) {
						nextLoc++;
					}
					String arr = typeArraySuffix + (member.getArraySpecifier() != null ? ASTPrinter.printSimple(member.getArraySpecifier()).trim() : "");
					replacements.add(parser.parseExternalDeclaration(
						root,
						"layout(location = " + nextLoc + ") out " + baseType + " " + name + arr + ";"
					));
					usedLocations.add(nextLoc);
					nextLoc++;
				}
			}
			for (ExternalDeclaration ed : toRemove) {
				ed.detachAndDelete();
			}
			if (!replacements.isEmpty()) {
				fs.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, replacements);
			}
		}
	}

	// --- Qualifier & type helpers ---

	private static boolean hasStorageType(@Nullable TypeQualifier qual, StorageType type) {
		if (qual == null) return false;
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof StorageQualifier sq && sq.storageType == type) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasFlatQualifier(@Nullable TypeQualifier qual) {
		if (qual == null) return false;
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof InterpolationQualifier iq
				&& iq.interpolationType == InterpolationQualifier.InterpolationType.FLAT) {
				return true;
			}
		}
		return false;
	}

	private static void addFlatQualifier(TypeQualifier qual) {
		qual.getParts().add(0, new InterpolationQualifier(InterpolationQualifier.InterpolationType.FLAT));
	}

	private static String collectNonLocationStorageQualifiers(TypeQualifier qual, boolean includeFlat) {
		StringBuilder sb = new StringBuilder();
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof InterpolationQualifier iq) {
				if (iq.interpolationType == InterpolationQualifier.InterpolationType.FLAT && !includeFlat) {
					continue;
				}
				sb.append(ASTPrinter.printSimple(iq)).append(' ');
			}
		}
		return sb.toString();
	}

	private static boolean isOpaqueType(TypeSpecifier spec) {
		if (spec instanceof BuiltinFixedTypeSpecifier fixed) {
			return fixed.type.kind == TypeKind.SAMPLER
				|| fixed.type.kind == TypeKind.IMAGE
				|| fixed.type.kind.name().contains("ATOMIC");
		}
		return false;
	}

	private static boolean isIntegerType(TypeSpecifier spec) {
		if (spec instanceof BuiltinNumericTypeSpecifier num) {
			Type.NumberType nt = num.type.getNumberType();
			return nt != Type.NumberType.FLOATING_POINT && nt != Type.NumberType.BOOLEAN;
		}
		return false;
	}

	private static Map<String, Integer> collectStructSlots(TranslationUnit... units) {
		Map<String, Integer> map = new HashMap<>();
		for (TranslationUnit unit : units) {
			if (unit == null) continue;
			for (ExternalDeclaration ed : unit.getChildren()) {
				if (!(ed instanceof DeclarationExternalDeclaration ded)) continue;
				if (ded.getDeclaration() instanceof TypeAndInitDeclaration decl) {
					TypeSpecifier spec = decl.getType().getTypeSpecifier();
					if (spec instanceof StructSpecifier ss && ss.getName() != null) {
						map.put(ss.getName().getName(), estimateStructBodySlots(ss.getStructBody(), map));
					}
				}
			}
		}
		return map;
	}

	private static int estimateStructBodySlots(@Nullable StructBody body, Map<String, Integer> structSlots) {
		if (body == null) return 1;
		int total = 0;
		for (StructMember sm : body.getMembers()) {
			TypeSpecifier spec = sm.getType().getTypeSpecifier();
			for (StructDeclarator decl : sm.getDeclarators()) {
				total += estimateLocationSlots(spec, decl.getArraySpecifier(), structSlots);
			}
		}
		return Math.max(1, total);
	}

	private static int estimateLocationSlots(TypeSpecifier spec, @Nullable ArraySpecifier memberArray) {
		return estimateLocationSlots(spec, memberArray, Map.of());
	}

	private static int estimateLocationSlots(TypeSpecifier spec, @Nullable ArraySpecifier memberArray, Map<String, Integer> structSlots) {
		int baseSlots = 1;
		if (spec instanceof BuiltinNumericTypeSpecifier num) {
			int[] dims = num.type.getDimensions();
			if (dims.length >= 2) {
				// Matrix: columns = dims[0]
				baseSlots = Math.max(1, dims[0]);
			}
		} else if (spec instanceof StructSpecifier ss) {
			baseSlots = estimateStructBodySlots(ss.getStructBody(), structSlots);
		} else if (spec instanceof TypeReference tr && tr.getReference() != null) {
			baseSlots = structSlots.getOrDefault(tr.getReference().getName(), 1);
		}
		int arrayMult = 1;
		arrayMult *= extractArrayLength(spec.getArraySpecifier());
		arrayMult *= extractArrayLength(memberArray);
		return baseSlots * arrayMult;
	}

	private static int estimateBlockSlots(InterfaceBlockDeclaration block, Map<String, Integer> structSlots) {
		return estimateStructBodySlots(block.getStructBody(), structSlots);
	}

	private static int extractArrayLength(@Nullable ArraySpecifier arraySpec) {
		if (arraySpec == null) return 1;
		int mult = 1;
		for (Expression dim : arraySpec.getChildren()) {
			if (dim instanceof LiteralExpression lit && lit.isInteger()) {
				mult *= Math.max(1, (int) lit.getInteger());
			}
		}
		return mult;
	}

	@Nullable
	private static Integer getLocation(TypeQualifier qual) {
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof LayoutQualifier lq) {
				for (LayoutQualifierPart lqp : lq.getParts()) {
					if (lqp instanceof NamedLayoutQualifierPart named
						&& "location".equals(named.getName().getName())
						&& named.getExpression() instanceof LiteralExpression lit
						&& lit.isInteger()) {
						return (int) lit.getInteger();
					}
				}
			}
		}
		return null;
	}

	private static void setLocation(TypeQualifier qual, int location) {
		LayoutQualifier existing = null;
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof LayoutQualifier lq) {
				existing = lq;
				break;
			}
		}
		NamedLayoutQualifierPart locPart = new NamedLayoutQualifierPart(
			new Identifier("location"),
			new LiteralExpression(Type.INT32, location)
		);
		if (existing == null) {
			qual.getParts().add(0, new LayoutQualifier(Stream.of(locPart)));
		} else {
			existing.getParts().removeIf(p -> p instanceof NamedLayoutQualifierPart n && "location".equals(n.getName().getName()));
			existing.getParts().add(0, locPart);
		}
	}

	private static boolean isImageType(TypeSpecifier spec) {
		return spec instanceof BuiltinFixedTypeSpecifier fixed && fixed.type.kind == TypeKind.IMAGE;
	}

	@Nullable
	private static String resolveImageFormatQualifier(
		String imageName,
		TypeSpecifier spec,
		@Nullable Map<String, String> imageFormatQualifiers
	) {
		if (imageFormatQualifiers != null) {
			String mapped = imageFormatQualifiers.get(imageName);
			if (mapped != null) {
				return mapped;
			}
		}
		String typeStr = ASTPrinter.printSimple(spec).trim();
		if (typeStr.startsWith("uimage")) {
			return "r32ui";
		}
		if (typeStr.startsWith("iimage")) {
			return "r32i";
		}
		return "rgba16f";
	}

	private static boolean hasImageFormatQualifier(LayoutQualifier lq) {
		for (LayoutQualifierPart p : lq.getParts()) {
			if (p instanceof NamedLayoutQualifierPart n && n.getExpression() == null) {
				String k = n.getName().getName();
				if (k.startsWith("rgba") || k.startsWith("rg") || k.startsWith("r8") || k.startsWith("r16")
					|| k.startsWith("r32") || k.startsWith("r11f") || k.startsWith("rgb10")) {
					return true;
				}
			}
		}
		return false;
	}

	@Nullable
	private static Integer getLayoutInt(TypeQualifier qual, String key) {
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof LayoutQualifier lq) {
				for (LayoutQualifierPart lqp : lq.getParts()) {
					if (lqp instanceof NamedLayoutQualifierPart named
						&& key.equals(named.getName().getName())
						&& named.getExpression() instanceof LiteralExpression lit
						&& lit.isInteger()) {
						return (int) lit.getInteger();
					}
				}
			}
		}
		return null;
	}

	private static void setSetAndBinding(
		TypeQualifier qual,
		int set,
		int binding,
		@Nullable String defaultPacking,
		@Nullable String defaultImageFormat
	) {
		LayoutQualifier existing = null;
		for (TypeQualifierPart part : qual.getParts()) {
			if (part instanceof LayoutQualifier lq) {
				existing = lq;
				break;
			}
		}
		NamedLayoutQualifierPart setPart = new NamedLayoutQualifierPart(new Identifier("set"), new LiteralExpression(Type.INT32, set));
		NamedLayoutQualifierPart bindPart = new NamedLayoutQualifierPart(new Identifier("binding"), new LiteralExpression(Type.INT32, binding));

		if (existing == null) {
			List<LayoutQualifierPart> parts = new ArrayList<>();
			if (defaultPacking != null) {
				parts.add(new NamedLayoutQualifierPart(new Identifier(defaultPacking)));
			}
			if (defaultImageFormat != null) {
				parts.add(new NamedLayoutQualifierPart(new Identifier(defaultImageFormat)));
			}
			parts.add(setPart);
			parts.add(bindPart);
			qual.getParts().add(0, new LayoutQualifier(parts.stream()));
		} else {
			existing.getParts().removeIf(p -> p instanceof NamedLayoutQualifierPart n
				&& ("set".equals(n.getName().getName()) || "binding".equals(n.getName().getName())));
			boolean hasPacking = false;
			for (LayoutQualifierPart p : existing.getParts()) {
				if (p instanceof NamedLayoutQualifierPart n) {
					String k = n.getName().getName();
					if ("std140".equals(k) || "std430".equals(k) || "shared".equals(k) || "packed".equals(k)) {
						hasPacking = true;
						break;
					}
				}
			}
			if (defaultPacking != null && !hasPacking) {
				existing.getParts().add(0, new NamedLayoutQualifierPart(new Identifier(defaultPacking)));
			}
			if (defaultImageFormat != null && !hasImageFormatQualifier(existing)) {
				existing.getParts().add(0, new NamedLayoutQualifierPart(new Identifier(defaultImageFormat)));
			}
			existing.getParts().add(setPart);
			existing.getParts().add(bindPart);
		}
	}

	private static String zeroInitFor(String glslType) {
		return switch (glslType) {
			case "float" -> "0.0";
			case "int" -> "0";
			case "uint" -> "0u";
			case "bool" -> "false";
			case "vec2" -> "vec2(0.0)";
			case "vec3" -> "vec3(0.0)";
			case "vec4" -> "vec4(0.0)";
			case "ivec2" -> "ivec2(0)";
			case "ivec3" -> "ivec3(0)";
			case "ivec4" -> "ivec4(0)";
			case "uvec2" -> "uvec2(0u)";
			case "uvec3" -> "uvec3(0u)";
			case "uvec4" -> "uvec4(0u)";
			case "mat2" -> "mat2(1.0)";
			case "mat3" -> "mat3(1.0)";
			case "mat4" -> "mat4(1.0)";
			default -> glslType + "(0)";
		};
	}

	@Nullable
	private static float[] tryParseNumericDefault(@Nullable io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode init) {
		if (init == null) return null;
		String text = ASTPrinter.printSimple(init).trim();
		if (text.equals("true")) return new float[]{1.0f};
		if (text.equals("false")) return new float[]{0.0f};
		try {
			String cleaned = text.endsWith("f") || text.endsWith("F") || text.endsWith("u") || text.endsWith("U")
				? text.substring(0, text.length() - 1)
				: text;
			return new float[]{Float.parseFloat(cleaned)};
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private static final class TransformJobParams implements JobParameters {
		final String programName;
		@Nullable
		final Set<String> availableVertexAttributes;
		@Nullable
		final Map<String, String> imageFormatQualifiers;
		final Set<String> boolUniformNames = new LinkedHashSet<>();
		final Map<String, float[]> uniformDefaultValues = new LinkedHashMap<>();
		final Map<String, Integer> descriptorBindings = new LinkedHashMap<>();
		final Map<String, Integer> ssboLogicalBindings = new LinkedHashMap<>();
		final Map<String, Integer> vertexInputLocations = new LinkedHashMap<>();
		boolean hasPackUniformBlock = false;

		TransformJobParams(
			String programName,
			@Nullable Set<String> availableVertexAttributes,
			@Nullable Map<String, String> imageFormatQualifiers
		) {
			this.programName = programName;
			this.availableVertexAttributes = availableVertexAttributes;
			this.imageFormatQualifiers = imageFormatQualifiers;
		}
	}
}
