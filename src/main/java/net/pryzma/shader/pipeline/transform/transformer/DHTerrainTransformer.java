package net.pryzma.shader.pipeline.transform.transformer;

import io.github.douira.glsl_transformer.ast.node.Identifier;
import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.TypeQualifierPart;
import io.github.douira.glsl_transformer.ast.node.type.specifier.BuiltinNumericTypeSpecifier;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.transform.ASTInjectionPoint;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import io.github.douira.glsl_transformer.util.Type;
import net.pryzma.shader.gl.shader.ShaderType;
import net.pryzma.shader.pipeline.transform.parameter.DHParameters;
import net.pryzma.shader.pipeline.transform.parameter.Parameters;

import java.util.ArrayList;
import java.util.List;

import static net.pryzma.shader.pipeline.transform.transformer.CommonTransformer.addIfNotExists;

public class DHTerrainTransformer {
	public static void transform(
		ASTParser t,
		TranslationUnit tree,
		Root root, Parameters parameters) {
		boolean gbufferFallback = parameters instanceof DHParameters dh && dh.gbufferFallback;
		boolean hasInterStage = parameters instanceof DHParameters dh && dh.hasInterStage;

		CommonTransformer.transform(t, tree, root, parameters, false);


		root.replaceExpressionMatches(t, CommonTransformer.glTextureMatrix0, "mat4(1.0)");
		root.replaceExpressionMatches(t, CommonTransformer.glTextureMatrix1, "mat4(1.0)");
		root.rename("gl_ProjectionMatrix", "iris_ProjectionMatrix");

		if (parameters.type.glShaderType == ShaderType.VERTEX) {
			// Alias of gl_MultiTexCoord1 on 1.15+ for OptiFine
			// See upstream issue #1149
			root.rename("gl_MultiTexCoord2", "gl_MultiTexCoord1");

			root.replaceReferenceExpressions(t, "gl_MultiTexCoord0",
				gbufferFallback ? "vec4(0.5, 0.5, 0.0, 1.0)" : "vec4(0.0, 0.0, 0.0, 1.0)");

			root.replaceReferenceExpressions(t, "gl_MultiTexCoord1",
				"vec4(_vert_tex_light_coord, 0.0, 1.0)");

			if (gbufferFallback) {
				CommonTransformer.patchMultiTexCoord3(t, tree, root, parameters);
			}

			// gl_MultiTexCoord0 and gl_MultiTexCoord1 are the only valid inputs (with
			// gl_MultiTexCoord2 and gl_MultiTexCoord3 as aliases), other texture
			// coordinates are not valid inputs.
			CommonTransformer.replaceGlMultiTexCoordBounded(t, root, 4, 7);
		}

		root.rename("gl_Color", "_vert_color");

		if (parameters.type.glShaderType == ShaderType.VERTEX) {
			root.replaceReferenceExpressions(t, "gl_Normal", "_vert_normal");

		}

		// TODO: Should probably add the normal matrix as a proper uniform that's
		// computed on the CPU-side of things
		root.replaceReferenceExpressions(t, "gl_NormalMatrix",
			"iris_NormalMatrix");
		tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
			"uniform mat3 iris_NormalMatrix;");

		tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
			"uniform mat4 iris_ModelViewMatrixInverse;");

		tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
			"uniform mat4 iris_ProjectionMatrixInverse;");

		// TODO: All of the transformed variants of the input matrices, preferably
		// computed on the CPU side...
		root.rename("gl_ModelViewMatrix", "iris_ModelViewMatrix");
		root.rename("gl_ModelViewMatrixInverse", "iris_ModelViewMatrixInverse");
		root.rename("gl_ProjectionMatrixInverse", "iris_ProjectionMatrixInverse");

		if (parameters.type.glShaderType == ShaderType.VERTEX) {
			// TODO: Vaporwave-Shaderpack expects that vertex positions will be aligned to
			// chunks.
			if (root.identifierIndex.has("ftransform")) {
				tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_FUNCTIONS,
					"vec4 ftransform() { return gl_ModelViewProjectionMatrix * gl_Vertex; }");
			}
			tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				"uniform mat4 iris_ProjectionMatrix;",
				"uniform mat4 iris_ModelViewMatrix;",
				// _draw_translation replaced with Chunks[_draw_id].offset.xyz
				"vec4 getVertexPosition() { return vec4(modelOffset + _vert_position, 1.0); }");
			root.replaceReferenceExpressions(t, "gl_Vertex", "getVertexPosition()");

			// inject here so that _vert_position is available to the above. (injections
			// inject in reverse order if performed piece-wise but in correct order if
			// performed as an array of injections)
			injectVertInit(t, tree, root, parameters, gbufferFallback, hasInterStage);
		} else {
			tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				"uniform mat4 iris_ModelViewMatrix;",
				"uniform mat4 iris_ProjectionMatrix;");
		}

		root.replaceReferenceExpressions(t, "gl_ModelViewProjectionMatrix",
			"(iris_ProjectionMatrix * iris_ModelViewMatrix)");

		if (parameters.type.glShaderType == ShaderType.FRAGMENT) {
			injectLodClip(t, tree, hasInterStage);
		}

		CommonTransformer.applyIntelHd4000Workaround(root);
	}

	/**
	 * Farlands LOD: fragments horizontally closer to the camera than {@code pryzma_LodClip} lie where vanilla terrain
	 * is drawn and are discarded with an 8x8 Bayer matrix stochastic dissolve across a 16-block transition band
	 * {@code [max(0, pryzma_LodClip - 16), pryzma_LodClip]}.
	 * When no geometry/tessellation stage is present, the exact camera-relative position is forwarded directly from
	 * the vertex stage (immune to Vulkan Y-flip, TAA jitter, and depth precision limits); otherwise it falls back
	 * to reconstructing from {@code gl_FragCoord}. A clip of 0 (the uniform's default) discards nothing.
	 */
	public static void injectLodClip(ASTParser t, TranslationUnit tree) {
		injectLodClip(t, tree, true);
	}

	public static void injectLodClip(ASTParser t, TranslationUnit tree, boolean hasInterStage) {
		if (!hasInterStage) {
			tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				"in vec3 pryzma_lodRelPos;",
				"uniform float pryzma_LodClip;",
				"""
				const float pryzma_Bayer8[64] = float[](
					0.0/64.0, 32.0/64.0,  8.0/64.0, 40.0/64.0,  2.0/64.0, 34.0/64.0, 10.0/64.0, 42.0/64.0,
					48.0/64.0, 16.0/64.0, 56.0/64.0, 24.0/64.0, 50.0/64.0, 18.0/64.0, 58.0/64.0, 26.0/64.0,
					12.0/64.0, 44.0/64.0,  4.0/64.0, 36.0/64.0, 14.0/64.0, 46.0/64.0,  6.0/64.0, 38.0/64.0,
					60.0/64.0, 28.0/64.0, 52.0/64.0, 20.0/64.0, 62.0/64.0, 30.0/64.0, 54.0/64.0, 22.0/64.0,
					 3.0/64.0, 35.0/64.0, 11.0/64.0, 43.0/64.0,  1.0/64.0, 33.0/64.0,  9.0/64.0, 41.0/64.0,
					51.0/64.0, 19.0/64.0, 59.0/64.0, 27.0/64.0, 49.0/64.0, 17.0/64.0, 57.0/64.0, 25.0/64.0,
					15.0/64.0, 47.0/64.0,  7.0/64.0, 39.0/64.0, 13.0/64.0, 45.0/64.0,  5.0/64.0, 37.0/64.0,
					63.0/64.0, 31.0/64.0, 55.0/64.0, 23.0/64.0, 61.0/64.0, 29.0/64.0, 53.0/64.0, 21.0/64.0
				);
				""");
			tree.prependMainFunctionBody(t,
				"""
				if (pryzma_LodClip > 0.0) {
					float pryzma_horiz = max(length(pryzma_lodRelPos.xz), abs(pryzma_lodRelPos.y));
					float pryzma_inner = max(0.0, pryzma_LodClip - 16.0);
					if (pryzma_horiz < pryzma_inner) {
						discard;
					} else if (pryzma_horiz < pryzma_LodClip) {
						float pryzma_blend = (pryzma_horiz - pryzma_inner) / 16.0;
						int pryzma_ditherIdx = (int(gl_FragCoord.x) & 7) + ((int(gl_FragCoord.y) & 7) * 8);
						if (pryzma_blend < pryzma_Bayer8[pryzma_ditherIdx]) {
							discard;
						}
					}
				}
				""");
			return;
		}

		tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
			"uniform float pryzma_LodClip;",
			"uniform vec2 pryzma_LodInvViewport;",
			"""
			const float pryzma_Bayer8[64] = float[](
				0.0/64.0, 32.0/64.0,  8.0/64.0, 40.0/64.0,  2.0/64.0, 34.0/64.0, 10.0/64.0, 42.0/64.0,
				48.0/64.0, 16.0/64.0, 56.0/64.0, 24.0/64.0, 50.0/64.0, 18.0/64.0, 58.0/64.0, 26.0/64.0,
				12.0/64.0, 44.0/64.0,  4.0/64.0, 36.0/64.0, 14.0/64.0, 46.0/64.0,  6.0/64.0, 38.0/64.0,
				60.0/64.0, 28.0/64.0, 52.0/64.0, 20.0/64.0, 62.0/64.0, 30.0/64.0, 54.0/64.0, 22.0/64.0,
				 3.0/64.0, 35.0/64.0, 11.0/64.0, 43.0/64.0,  1.0/64.0, 33.0/64.0,  9.0/64.0, 41.0/64.0,
				51.0/64.0, 19.0/64.0, 59.0/64.0, 27.0/64.0, 49.0/64.0, 17.0/64.0, 57.0/64.0, 25.0/64.0,
				15.0/64.0, 47.0/64.0,  7.0/64.0, 39.0/64.0, 13.0/64.0, 45.0/64.0,  5.0/64.0, 37.0/64.0,
				63.0/64.0, 31.0/64.0, 55.0/64.0, 23.0/64.0, 61.0/64.0, 29.0/64.0, 53.0/64.0, 21.0/64.0
			);
			""");
		tree.prependMainFunctionBody(t,
			"vec4 pryzma_lodPos = iris_ProjectionMatrixInverse * vec4(gl_FragCoord.xy * pryzma_LodInvViewport * 2.0 - 1.0, gl_FragCoord.z * 2.0 - 1.0, 1.0);",
			"pryzma_lodPos = iris_ModelViewMatrixInverse * (pryzma_lodPos / pryzma_lodPos.w);",
			"""
			if (pryzma_LodClip > 0.0) {
				float pryzma_horiz = max(length(pryzma_lodPos.xz), abs(pryzma_lodPos.y));
				float pryzma_inner = max(0.0, pryzma_LodClip - 16.0);
				if (pryzma_horiz < pryzma_inner) {
					discard;
				} else if (pryzma_horiz < pryzma_LodClip) {
					float pryzma_blend = (pryzma_horiz - pryzma_inner) / 16.0;
					int pryzma_ditherIdx = (int(gl_FragCoord.x) & 7) + ((int(gl_FragCoord.y) & 7) * 8);
					if (pryzma_blend < pryzma_Bayer8[pryzma_ditherIdx]) {
						discard;
					}
				}
			}
			""");
	}

	public static void injectVertInit(
		ASTParser t,
		TranslationUnit tree,
		Root root,
		Parameters parameters,
		boolean gbufferFallback,
		boolean hasInterStage) {
		Type entityType = null;
		Type tangentType = null;
		Type midBlockType = null;
		Type midTexType = null;
		if (gbufferFallback) {
			entityType = stripInputToGlobal(t, tree, root, "mc_Entity");
			tangentType = stripInputToGlobal(t, tree, root, "at_tangent");
			midBlockType = stripInputToGlobal(t, tree, root, "at_midBlock");
			midTexType = stripInputToGlobal(t, tree, root, "mc_midTexCoord");
		}

		List<String> decls = new ArrayList<>();
		decls.add("vec3 _vert_position;");
		decls.add("vec2 _vert_tex_light_coord;");
		decls.add("int dhMaterialId;");
		decls.add("vec4 _vert_color;");
		decls.add("vec3 _vert_normal;");
		decls.add("uniform float mircoOffset;");
		decls.add("uniform vec3 modelOffset;");
		decls.add("const vec3 irisNormals[6] = vec3[](vec3(0,-1,0),vec3(0,1,0),vec3(0,0,-1),vec3(0,0,1),vec3(-1,0,0),vec3(1,0,0));");
		if (!hasInterStage) {
			decls.add("out vec3 pryzma_lodRelPos;");
		}
		if (tangentType != null) {
			decls.add("const vec4 irisTangents[6] = vec4[](vec4(1,0,0,1),vec4(1,0,0,1),vec4(-1,0,0,1),vec4(1,0,0,1),vec4(0,0,1,1),vec4(0,0,-1,1));");
		}
		if (entityType != null) {
			decls.add("uniform int pryzma_LodWaterEntityId;");
			decls.add("uniform int pryzma_LodLavaEntityId;");
		}

		StringBuilder initFn = new StringBuilder();
		initFn.append("void _vert_init() {");
		initFn.append("    uint meta = vPosition.a;\n");
		initFn.append("    uint mirco = (meta & 0xFF00u) >> 8u;\n");
		initFn.append("    float mx = (mirco & 1u)!=0u ? mircoOffset : 0.0;\n");
		initFn.append("    mx = (mirco & 2u)!=0u ? -mx : mx;\n");
		initFn.append("    float my = (mirco & 4u)!=0u ? mircoOffset : 0.0;\n");
		initFn.append("    my = (mirco & 8u)!=0u ? -my : my;\n");
		initFn.append("    float mz = (mirco & 16u)!=0u ? mircoOffset : 0.0;\n");
		initFn.append("    mz = (mirco & 32u)!=0u ? -mz : mz;\n");
		initFn.append("    uint lights = meta & 0xFFu;\n");
		initFn.append("    _vert_position = (vPosition.xyz + vec3(mx, 0, mz));\n");
		initFn.append("    uint faceIdx = min(irisExtra.y, 5u);\n");
		initFn.append("    _vert_normal = irisNormals[faceIdx];\n");
		initFn.append("    dhMaterialId = int(irisExtra.x);\n");
		if (gbufferFallback) {
			initFn.append("    if (dhMaterialId == 12) { _vert_position.y -= 0.14; }\n");
		}
		initFn.append("    _vert_tex_light_coord = vec2((float(lights/16u)+0.5) / 16.0, (mod(float(lights), 16.0)+0.5) / 16.0);\n");
		initFn.append("    _vert_color = iris_color;\n");
		if (!hasInterStage) {
			initFn.append("    pryzma_lodRelPos = modelOffset + _vert_position;\n");
		}
		if (tangentType != null) {
			initFn.append("    at_tangent = ").append(swizzleVec4("irisTangents[faceIdx]", tangentType)).append(";\n");
		}
		if (midBlockType != null) {
			initFn.append("    at_midBlock = ").append(swizzleVec4("vec4(0.0)", midBlockType)).append(";\n");
		}
		if (midTexType != null) {
			initFn.append("    mc_midTexCoord = ").append(swizzleVec4("vec4(0.5, 0.5, 0.0, 1.0)", midTexType)).append(";\n");
		}
		if (entityType != null) {
			initFn.append("    int pr_entId = (dhMaterialId == 12) ? pryzma_LodWaterEntityId : ((dhMaterialId == 6) ? pryzma_LodLavaEntityId : -1);\n");
			initFn.append("    ivec4 pr_ent = ivec4(pr_entId, -1, 0, 1);\n");
			initFn.append("    mc_Entity = ").append(castFromIvec4("pr_ent", entityType)).append(";\n");
		}
		initFn.append("}");
		decls.add(initFn.toString());

		tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_FUNCTIONS, decls.toArray(String[]::new));
		addIfNotExists(root, t, tree, "iris_color", Type.F32VEC4, StorageQualifier.StorageType.IN);
		addIfNotExists(root, t, tree, "vPosition", Type.U32VEC4, StorageQualifier.StorageType.IN);
		addIfNotExists(root, t, tree, "irisExtra", Type.U32VEC4, StorageQualifier.StorageType.IN);
		tree.prependMainFunctionBody(t, "_vert_init();");
	}

	private static Type stripInputToGlobal(ASTParser t, TranslationUnit tree, Root root, String name) {
		Type foundType = null;
		List<DeclarationExternalDeclaration> toRemove = new ArrayList<>();
		for (Identifier id : root.identifierIndex.get(name)) {
			TypeAndInitDeclaration initDeclaration = (TypeAndInitDeclaration) id.getAncestor(
				2, 0, TypeAndInitDeclaration.class::isInstance);
			if (initDeclaration == null) {
				continue;
			}
			DeclarationExternalDeclaration declaration = (DeclarationExternalDeclaration) initDeclaration.getAncestor(
				1, 0, DeclarationExternalDeclaration.class::isInstance);
			if (declaration == null) {
				continue;
			}
			if (initDeclaration.getType().getTypeSpecifier() instanceof BuiltinNumericTypeSpecifier numeric) {
				var qualifier = initDeclaration.getType().getTypeQualifier();
				boolean hasIn = false;
				if (qualifier != null) {
					for (TypeQualifierPart part : qualifier.getParts()) {
						if (part instanceof StorageQualifier sq
							&& (sq.storageType == StorageQualifier.StorageType.IN || sq.storageType == StorageQualifier.StorageType.ATTRIBUTE)) {
							hasIn = true;
							break;
						}
					}
				}
				if (hasIn) {
					foundType = numeric.type;
					toRemove.add(declaration);
				}
			}
		}

		for (DeclarationExternalDeclaration decl : toRemove) {
			decl.detachAndDelete();
		}

		if (foundType != null) {
			tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				glslTypeName(foundType) + " " + name + ";");
		}
		return foundType;
	}

	private static String glslTypeName(Type type) {
		return switch (type) {
			case FLOAT32 -> "float";
			case INT32 -> "int";
			case F32VEC2 -> "vec2";
			case F32VEC3 -> "vec3";
			case F32VEC4 -> "vec4";
			case I32VEC2 -> "ivec2";
			case I32VEC3 -> "ivec3";
			case I32VEC4 -> "ivec4";
			default -> throw new IllegalStateException("Unsupported LOD fallback attribute type: " + type.getCompactName());
		};
	}

	private static String castFromIvec4(String expr, Type target) {
		return switch (target) {
			case FLOAT32 -> "float(" + expr + ".x)";
			case INT32 -> expr + ".x";
			case F32VEC2 -> "vec2(" + expr + ".xy)";
			case F32VEC3 -> "vec3(" + expr + ".xyz)";
			case F32VEC4 -> "vec4(" + expr + ")";
			case I32VEC2 -> expr + ".xy";
			case I32VEC3 -> expr + ".xyz";
			case I32VEC4 -> expr;
			default -> throw new IllegalStateException("Unsupported mc_Entity type: " + target.getCompactName());
		};
	}

	private static String swizzleVec4(String expr, Type target) {
		return switch (target) {
			case FLOAT32 -> expr + ".x";
			case F32VEC2 -> expr + ".xy";
			case F32VEC3 -> expr + ".xyz";
			case F32VEC4 -> expr;
			default -> throw new IllegalStateException("Unsupported vec4 attribute type: " + target.getCompactName());
		};
	}
}
