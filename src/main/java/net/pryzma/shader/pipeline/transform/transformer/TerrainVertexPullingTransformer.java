package net.pryzma.shader.pipeline.transform.transformer;

import io.github.douira.glsl_transformer.ast.node.Identifier;
import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.TypeQualifierPart;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier.StorageType;
import io.github.douira.glsl_transformer.ast.node.type.specifier.BuiltinNumericTypeSpecifier;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.transform.ASTInjectionPoint;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import io.github.douira.glsl_transformer.util.Type;
import net.pryzma.shader.pipeline.transform.parameter.VanillaParameters;
import net.pryzma.shader.pipeline.transform.parameter.VanillaParameters.TerrainMode;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapts terrain vertex shaders to MC 26.4's vertex-pulling {@code TerrainVertexBuffer} format.
 * Replaces vertex attribute {@code in} declarations with global variables populated at the top
 * of {@code main()} by {@code pryzma_decodeTerrainVertex()}.
 */
public final class TerrainVertexPullingTransformer {
	private TerrainVertexPullingTransformer() {
	}

	public static void inject(
		ASTParser t,
		TranslationUnit tree,
		Root root,
		VanillaParameters parameters,
		boolean core) {
		if (parameters.terrainMode == TerrainMode.NONE) {
			return;
		}

		// Strip 'in'/'attribute' storage qualifiers from any existing vertex attribute declarations
		// in core or compat shaders, and ensure the base global variables exist.
		Type posType = stripOrDeclareGlobal(t, tree, root, "iris_Position", Type.F32VEC3, true);
		Type colType = stripOrDeclareGlobal(t, tree, root, "iris_Color", Type.F32VEC4, true);
		Type normType = stripOrDeclareGlobal(t, tree, root, "iris_Normal", Type.F32VEC3, true);
		Type uv0Type = stripOrDeclareGlobal(t, tree, root, "iris_UV0", Type.F32VEC2, true);
		Type uv2Type = stripOrDeclareGlobal(t, tree, root, "iris_UV2", core ? Type.F32VEC2 : Type.I32VEC2, true);

		Type entityType = stripOrDeclareGlobal(t, tree, root, "mc_Entity", null, false);
		Type midBlockType = stripOrDeclareGlobal(t, tree, root, "at_midBlock", null, false);
		Type midTexType = stripOrDeclareGlobal(t, tree, root, "mc_midTexCoord", null, false);
		Type tangentType = stripOrDeclareGlobal(t, tree, root, "at_tangent", null, false);

		String offsetsExpr = parameters.terrainMode == TerrainMode.MULTIDRAW
			? "BufferStartOffsets"
			: "iris_chunkSection.BufferStartOffsets";

		StringBuilder fn = new StringBuilder();
		fn.append("""
			void pryzma_decodeTerrainVertex() {
			    ivec2 pr_offsets = """).append(offsetsExpr).append("""
			;
			    int pr_faceID = gl_VertexID >> 2;
			    int pr_cornerID = gl_VertexID & 3;
			    int pr_startOffset = pr_offsets.x + pr_faceID * 2;

			    uvec4 pr_d1 = texelFetch(TerrainVertexBuffer, pr_startOffset);
			    uvec4 pr_d2 = texelFetch(TerrainVertexBuffer, pr_startOffset + 1);

			    int pr_posPacked = int(pr_d1.x);
			    uint pr_colorPacked = pr_d1.y;
			    int pr_bakedQuadIdx = int(pr_d2.y);

			    float pr_brightness = float((pr_d1.z >> (8u * uint(pr_cornerID))) & 0xFFu) / 255.0;

			    uint pr_lightWord = ((pr_cornerID >> 1) == 1) ? pr_d2.x : pr_d1.w;
			    uint pr_lightPair = (pr_lightWord >> (16u * (uint(pr_cornerID) & 1u))) & 0xFFFFu;
			    ivec2 pr_rawLight = ivec2(int(pr_lightPair & 0xFFu), int((pr_lightPair >> 8u) & 0xFFu));

			    int pr_bakedBase = pr_offsets.y + pr_bakedQuadIdx * 8;
			    int pr_bakedCorner = pr_bakedBase + pr_cornerID * 2;
			    vec4 pr_bd1 = uintBitsToFloat(texelFetch(TerrainVertexBuffer, pr_bakedCorner));
			    uvec4 pr_bd2 = texelFetch(TerrainVertexBuffer, pr_bakedCorner + 1);

			    vec3 pr_pos = pryzma_unpackTerrainPos(pr_posPacked) + pr_bd1.xyz;
			    vec4 pr_tint = pryzma_unpackUnorm4x8(pr_colorPacked);
			    vec4 pr_bakedCol = pryzma_unpackUnorm4x8(pr_bd2.y);
			    vec4 pr_col = vec4(pr_tint.yzw * pr_brightness, pr_tint.x) * pr_bakedCol;
			    vec2 pr_uv0 = vec2(pr_bd1.w, uintBitsToFloat(pr_bd2.x));

			    uvec4 pr_meta1 = texelFetch(TerrainVertexBuffer, pr_bakedBase + 3);
			    vec3 pr_norm = pryzma_unpackSnorm4x8(pr_meta1.z).xyz;
			""");

		fn.append("    iris_Position = pr_pos;\n");
		fn.append("    iris_Color = pr_col;\n");
		fn.append("    iris_Normal = pr_norm;\n");
		fn.append("    iris_UV0 = pr_uv0;\n");
		if (uv2Type == Type.I32VEC2) {
			fn.append("    iris_UV2 = pr_rawLight;\n");
		} else {
			fn.append("    iris_UV2 = vec2(pr_rawLight);\n");
		}

		if (entityType != null) {
			fn.append("""
				    int pr_entLow = int(pr_d2.z & 0xFFFFu);
				    if (pr_entLow >= 32768) pr_entLow -= 65536;
				    int pr_entHigh = int((pr_d2.z >> 16u) & 0xFFFFu);
				    if (pr_entHigh >= 32768) pr_entHigh -= 65536;
				    ivec4 pr_ent = ivec4(pr_entLow, pr_entHigh, 0, 1);
				""");
			fn.append("    mc_Entity = ").append(castFromIvec4("pr_ent", entityType)).append(";\n");
		}

		if (midBlockType != null) {
			fn.append("""
				    vec4 pr_midBlk = vec4(0.0);
				    if ((pr_d2.w & 0x80000000u) != 0u) {
				        vec3 pr_local = vec3(float(pr_d2.w & 0xFFu), float((pr_d2.w >> 8u) & 0xFFu), float((pr_d2.w >> 16u) & 0xFFu));
				        float pr_emiss = float((pr_d2.w >> 24u) & 0x7Fu);
				        pr_midBlk = vec4((pr_local + vec3(0.5) - pr_pos) * 64.0, pr_emiss);
				    }
				""");
			fn.append("    at_midBlock = ").append(swizzleVec4("pr_midBlk", midBlockType)).append(";\n");
		}

		if (midTexType != null) {
			fn.append("""
				    uvec4 pr_meta0 = texelFetch(TerrainVertexBuffer, pr_bakedBase + 1);
				    vec2 pr_midUv = vec2(uintBitsToFloat(pr_meta0.z), uintBitsToFloat(pr_meta0.w));
				""");
			fn.append("    mc_midTexCoord = ").append(expandVec2("pr_midUv", midTexType)).append(";\n");
		}

		if (tangentType != null) {
			fn.append("    vec4 pr_tan = pryzma_unpackSnorm4x8(pr_meta1.w);\n");
			fn.append("    at_tangent = ").append(swizzleVec4("pr_tan", tangentType)).append(";\n");
		}

		fn.append("}\n");

		tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
			"uniform usamplerBuffer TerrainVertexBuffer;");
		if (parameters.terrainMode == TerrainMode.MULTIDRAW) {
			tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				"in ivec2 BufferStartOffsets;");
		}
		tree.parseAndInjectNodes(t, ASTInjectionPoint.BEFORE_FUNCTIONS,
			"""
				vec3 pryzma_unpackTerrainPos(int pr_packed) {
				    return vec3((pr_packed & 0xFF) - 7, ((pr_packed >> 8) & 0xFF) - 7, ((pr_packed >> 16) & 0xFF) - 7) / 15.0;
				}
				""",
			"""
				vec4 pryzma_unpackUnorm4x8(uint pr_packed) {
				    return vec4(pr_packed & 0xFFu, (pr_packed >> 8u) & 0xFFu, (pr_packed >> 16u) & 0xFFu, (pr_packed >> 24u) & 0xFFu) / 255.0;
				}
				""",
			"""
				vec4 pryzma_unpackSnorm4x8(uint pr_packed) {
				    ivec4 b = ivec4(int(pr_packed & 0xFFu), int((pr_packed >> 8u) & 0xFFu), int((pr_packed >> 16u) & 0xFFu), int((pr_packed >> 24u) & 0xFFu));
				    b -= ivec4(greaterThanEqual(b, ivec4(128))) * 256;
				    return clamp(vec4(b) / 127.0, -1.0, 1.0);
				}
				""",
			fn.toString());
		tree.prependMainFunctionBody(t, "pryzma_decodeTerrainVertex();");
	}

	private static Type stripOrDeclareGlobal(
		ASTParser t,
		TranslationUnit tree,
		Root root,
		String name,
		Type defaultType,
		boolean alwaysDeclare) {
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
				boolean hasIn = false;
				var qualifier = initDeclaration.getType().getTypeQualifier();
				if (qualifier != null) {
					for (TypeQualifierPart part : qualifier.getParts()) {
						if (part instanceof StorageQualifier sq && (sq.storageType == StorageType.IN || sq.storageType == StorageType.ATTRIBUTE)) {
							hasIn = true;
							break;
						}
					}
				}
				if (hasIn || qualifier == null) {
					foundType = numeric.type;
					toRemove.add(declaration);
					break;
				}
			}
		}

		for (DeclarationExternalDeclaration decl : toRemove) {
			decl.detachAndDelete();
		}

		Type finalType = foundType != null ? foundType : (alwaysDeclare ? defaultType : null);
		if (finalType != null) {
			tree.parseAndInjectNode(t, ASTInjectionPoint.BEFORE_DECLARATIONS,
				glslTypeName(finalType) + " " + name + ";");
		}
		return finalType;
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
			default -> throw new IllegalStateException("Unsupported terrain attribute type: " + type.getCompactName());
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

	private static String expandVec2(String expr, Type target) {
		return switch (target) {
			case F32VEC2 -> expr;
			case F32VEC3 -> "vec3(" + expr + ", 0.0)";
			case F32VEC4 -> "vec4(" + expr + ", 0.0, 1.0)";
			default -> throw new IllegalStateException("Unsupported mc_midTexCoord type: " + target.getCompactName());
		};
	}
}
