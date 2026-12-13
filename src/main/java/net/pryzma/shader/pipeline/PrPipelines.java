package net.pryzma.shader.pipeline;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import it.unimi.dsi.fastutil.Function;
import net.pryzma.Pryzma;
import net.pryzma.shader.pathways.HandRenderer;
import net.pryzma.shader.pipeline.programs.ShaderKey;
import net.pryzma.shader.shadows.ShadowRenderingState;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static net.pryzma.shader.pipeline.programs.ShaderOverrides.isBlockEntities;

public class PrPipelines {
	private static final Map<RenderPipeline, Function<ShadedWorldRenderingPipeline, ShaderKey>> coreShaderMap = new ConcurrentHashMap<>();
	private static final Map<RenderPipeline, Function<ShadedWorldRenderingPipeline, ShaderKey>> coreShaderMapShadow = new ConcurrentHashMap<>();
	private static final Function<ShadedWorldRenderingPipeline, ShaderKey> FAKE_FUNCTION = p -> null;

	static {
		assignToMain(RenderPipelines.WATER_MASK, p -> ShaderKey.BASIC);
		assignToMain(RenderPipelines.GLINT, p -> ShaderKey.GLINT);
		assignToMain(RenderPipelines.LEASH, p -> ShaderKey.LEASH);

		assignToShadow(RenderPipelines.WATER_MASK, p -> ShaderKey.SHADOW_BASIC);
		assignToShadow(RenderPipelines.GLINT, p -> ShaderKey.SHADOW_ENTITIES_CUTOUT);
		assignToShadow(RenderPipelines.LEASH, p -> ShaderKey.SHADOW_LEASH);
	}

	private static String canonicalPipelineName(RenderPipeline shader) {
		String path = shader.getLocation().getPath();
		if (path.startsWith("pipeline/")) {
			path = path.substring("pipeline/".length());
		}
		if (path.startsWith("oit_depth_bounds_")) {
			path = path.substring("oit_depth_bounds_".length());
		} else if (path.startsWith("oit_transmittance_")) {
			path = path.substring("oit_transmittance_".length());
		} else if (path.startsWith("oit_accumulate_")) {
			path = path.substring("oit_accumulate_".length());
		}
		return path;
	}

	private static Function<ShadedWorldRenderingPipeline, ShaderKey> classifyMain(RenderPipeline shader) {
		if (!"minecraft".equals(shader.getLocation().getNamespace())) {
			return FAKE_FUNCTION;
		}
		String name = canonicalPipelineName(shader);

		if (name.startsWith("terrain_")) {
			boolean multi = name.contains("_multi_draw");
			if (name.startsWith("terrain_solid")) {
				ShaderKey key = multi ? ShaderKey.TERRAIN_SOLID_MULTIDRAW : ShaderKey.TERRAIN_SOLID;
				return p -> key;
			} else if (name.startsWith("terrain_cutout")) {
				ShaderKey key = multi ? ShaderKey.TERRAIN_CUTOUT_MULTIDRAW : ShaderKey.TERRAIN_CUTOUT;
				return p -> key;
			} else if (name.startsWith("terrain_translucent")) {
				ShaderKey key = multi ? ShaderKey.TERRAIN_TRANSLUCENT_MULTIDRAW : ShaderKey.TERRAIN_TRANSLUCENT;
				return p -> key;
			}
			return FAKE_FUNCTION;
		}

		if (name.startsWith("block_")) {
			return switch (name) {
				case "block_solid" -> p -> ShaderKey.BLOCK_SOLID;
				case "block_cutout" -> p -> ShaderKey.BLOCK_CUTOUT;
				case "block_translucent" -> p -> ShaderKey.MOVING_BLOCK;
				default -> FAKE_FUNCTION;
			};
		}

		if (name.startsWith("entity_")) {
			return switch (name) {
				case "entity_solid" -> PrPipelines::getSolid;
				case "entity_solid_glint" -> p -> getGlint(ShaderKey.ENTITIES_SOLID_GLINT);
				case "entity_cutout", "entity_cutout_cull", "entity_cutout_dissolve",
					 "entity_armor_cutout_no_cull", "entity_armor_decal_cutout_no_cull",
					 "entity_wolf_armor_cracks" -> PrPipelines::getCutout;
				case "entity_armor_cutout_no_cull_glint" -> p -> getGlint(ShaderKey.ENTITIES_CUTOUT_GLINT_ARMOR);
				case "entity_translucent", "entity_translucent_cull", "entity_breeze_wind",
					 "entity_banner_pattern", "entity_shadow" -> PrPipelines::getTranslucent;
				case "entity_eyes" -> p -> ShaderKey.ENTITIES_EYES;
				case "entity_translucent_emissive" -> p -> ShaderKey.ENTITIES_EYES_TRANS;
				case "entity_energy_swirl", "entity_end_crystal_beam" -> p -> ShaderKey.ENTITIES_CUTOUT;
				default -> FAKE_FUNCTION;
			};
		}

		if (name.startsWith("item_")) {
			return switch (name) {
				case "item_cutout" -> PrPipelines::getCutout;
				case "item_translucent" -> PrPipelines::getTranslucent;
				case "item_cutout_glint" -> p -> getGlint(ShaderKey.ENTITIES_CUTOUT_GLINT);
				case "item_cutout_glint_special" -> p -> getGlint(ShaderKey.ENTITIES_CUTOUT_GLINT_SPECIAL);
				case "item_translucent_glint" -> p -> getGlint(ShaderKey.ENTITIES_TRANSLUCENT_GLINT);
				case "item_translucent_glint_special" -> p -> getGlint(ShaderKey.ENTITIES_TRANSLUCENT_GLINT_SPECIAL);
				default -> FAKE_FUNCTION;
			};
		}

		if (name.startsWith("text_")) {
			if (name.startsWith("text_gui")) {
				return FAKE_FUNCTION;
			}
			return name.contains("grayscale") ? PrPipelines::getTextIntensity : PrPipelines::getText;
		}

		if (name.startsWith("particles_")) {
			return switch (name) {
				case "particles_opaque" -> p -> ShaderKey.PARTICLES;
				case "particles_translucent" -> p -> ShaderKey.PARTICLES_TRANS;
				case "particles_weather" -> p -> ShaderKey.WEATHER;
				default -> FAKE_FUNCTION;
			};
		}

		if (name.startsWith("lines_")) {
			return p -> ShaderKey.LINES;
		}

		if (name.startsWith("beacon_beam")) {
			return p -> ShaderKey.BEACON;
		}

		if (name.startsWith("additive_visual_effect")) {
			return p -> ShaderKey.LIGHTNING;
		}

		return switch (name) {
			case "world_border" -> p -> ShaderKey.TEXTURED;
			case "crumbling" -> p -> ShaderKey.CRUMBLING;
			case "clouds", "clouds_flat" -> p -> ShaderKey.CLOUDS;
			case "end_portal", "end_gateway" -> p -> ShaderKey.BLOCK_ENTITY;
			case "sky_disc", "stars" -> p -> ShaderKey.SKY_BASIC;
			case "sunrise_sunset" -> p -> ShaderKey.SKY_BASIC_COLOR;
			case "celestial", "end_sky" -> p -> ShaderKey.SKY_TEXTURED;
			default -> FAKE_FUNCTION;
		};
	}

	private static Function<ShadedWorldRenderingPipeline, ShaderKey> classifyShadow(RenderPipeline shader) {
		if (!"minecraft".equals(shader.getLocation().getNamespace())) {
			return FAKE_FUNCTION;
		}
		String name = canonicalPipelineName(shader);

		if (name.startsWith("terrain_")) {
			boolean multi = name.contains("_multi_draw");
			if (name.startsWith("terrain_solid") || name.startsWith("terrain_cutout")) {
				ShaderKey key = multi ? ShaderKey.SHADOW_TERRAIN_CUTOUT_MULTIDRAW : ShaderKey.SHADOW_TERRAIN_CUTOUT;
				return p -> key;
			} else if (name.startsWith("terrain_translucent")) {
				ShaderKey key = multi ? ShaderKey.SHADOW_TRANSLUCENT_MULTIDRAW : ShaderKey.SHADOW_TRANSLUCENT;
				return p -> key;
			}
			return FAKE_FUNCTION;
		}

		if (name.startsWith("block_")) {
			return switch (name) {
				case "block_solid", "block_cutout" -> p -> ShaderKey.SHADOW_BLOCK_CUTOUT;
				case "block_translucent" -> p -> ShaderKey.SHADOW_BLOCK_TRANSLUCENT;
				default -> FAKE_FUNCTION;
			};
		}

		if (name.startsWith("entity_")) {
			if ("entity_shadow".equals(name)) {
				return FAKE_FUNCTION;
			}
			return p -> ShaderKey.SHADOW_ENTITIES_CUTOUT;
		}

		if (name.startsWith("item_")) {
			return p -> ShaderKey.SHADOW_ENTITIES_CUTOUT;
		}

		if (name.startsWith("text_")) {
			if (name.startsWith("text_gui")) {
				return FAKE_FUNCTION;
			}
			return name.contains("grayscale") ? p -> ShaderKey.SHADOW_TEXT_INTENSITY : p -> ShaderKey.SHADOW_TEXT;
		}

		if (name.startsWith("particles_")) {
			if ("particles_opaque".equals(name) || "particles_translucent".equals(name)) {
				return p -> ShaderKey.SHADOW_PARTICLES;
			}
			return FAKE_FUNCTION;
		}

		if (name.startsWith("lines_")) {
			return p -> ShaderKey.SHADOW_LINES;
		}

		if (name.startsWith("beacon_beam")) {
			return p -> ShaderKey.SHADOW_BEACON_BEAM;
		}

		if (name.startsWith("additive_visual_effect")) {
			return p -> ShaderKey.SHADOW_LIGHTNING;
		}

		return switch (name) {
			case "crumbling" -> p -> ShaderKey.SHADOW_TEX;
			case "end_portal", "end_gateway" -> p -> ShaderKey.SHADOW_BLOCK;
			default -> FAKE_FUNCTION;
		};
	}

	private static ShaderKey getText(Object p) {
		ShadedWorldRenderingPipeline pipeline = (ShadedWorldRenderingPipeline) p;

		if (HandRenderer.INSTANCE.isActive()) {
			// In 1.21.11+, held map uses this.
			return (HandRenderer.INSTANCE.isRenderingSolid() ? ShaderKey.HAND_TEXT : ShaderKey.HAND_TEXT_TRANSLUCENT);
		} else if (isBlockEntities(pipeline)) {
			return (ShaderKey.TEXT_BE);
		} else {
			return (ShaderKey.TEXT);
		}
	}

	private static ShaderKey getTextIntensity(Object p) {
		ShadedWorldRenderingPipeline pipeline = (ShadedWorldRenderingPipeline) p;

		if (isBlockEntities(pipeline)) {
			return (ShaderKey.TEXT_INTENSITY_BE);
		} else {
			return (ShaderKey.TEXT_INTENSITY);
		}
	}

	private static void assignToMain(RenderPipeline pipeline, Function<ShadedWorldRenderingPipeline, ShaderKey> o) {
		if (coreShaderMap.containsKey(pipeline)) {
			Function<ShadedWorldRenderingPipeline, ShaderKey> current = coreShaderMap.get(pipeline);
			ShaderKey currentKey = current.apply(null);
			ShaderKey newKey = o.apply(null);
			if (currentKey != newKey) {
				Pryzma.LOGGER.warn("Pair already assigned: " + pipeline + " to " + currentKey + " -> " + newKey);
			}
		}

		coreShaderMap.put(pipeline, o);
	}

	private static void assignToShadow(RenderPipeline pipeline, Function<ShadedWorldRenderingPipeline, ShaderKey> o) {
		if (coreShaderMapShadow.containsKey(pipeline)) {
			Pryzma.LOGGER.warn("Pair already assigned: " + pipeline);
		}

		coreShaderMapShadow.put(pipeline, o);
	}

	private static ShaderKey getGlint(ShaderKey key) {
		if (!HandRenderer.INSTANCE.isActive()) {
			return key;
		}

		boolean solid = HandRenderer.INSTANCE.isRenderingSolid();
		return switch (key) {
			case ENTITIES_CUTOUT_GLINT_SPECIAL, ENTITIES_TRANSLUCENT_GLINT_SPECIAL ->
				solid ? ShaderKey.HAND_CUTOUT_GLINT_SPECIAL : ShaderKey.HAND_TRANSLUCENT_GLINT_SPECIAL;
			case ENTITIES_CUTOUT_GLINT_ARMOR ->
				solid ? ShaderKey.HAND_CUTOUT_GLINT_ARMOR : ShaderKey.HAND_TRANSLUCENT_GLINT_ARMOR;
			case ENTITIES_SOLID_GLINT -> solid ? ShaderKey.HAND_CUTOUT_GLINT : ShaderKey.HAND_TRANSLUCENT_GLINT;
			default -> solid ? ShaderKey.HAND_CUTOUT_GLINT_DIFFUSE : ShaderKey.HAND_TRANSLUCENT_GLINT_DIFFUSE;
		};
	}

	private static ShaderKey getCutout(Object p) {
		ShadedWorldRenderingPipeline pipeline = (ShadedWorldRenderingPipeline) p;

		if (HandRenderer.INSTANCE.isActive()) {
			return (HandRenderer.INSTANCE.isRenderingSolid() ? ShaderKey.HAND_CUTOUT_DIFFUSE : ShaderKey.HAND_WATER_DIFFUSE);
		} else if (isBlockEntities(pipeline)) {
			return (ShaderKey.BLOCK_ENTITY_DIFFUSE);
		} else {
			return (ShaderKey.ENTITIES_CUTOUT_DIFFUSE);
		}
	}

	private static ShaderKey getSolid(Object p) {
		ShadedWorldRenderingPipeline pipeline = (ShadedWorldRenderingPipeline) p;

		if (HandRenderer.INSTANCE.isActive()) {
			return (HandRenderer.INSTANCE.isRenderingSolid() ? ShaderKey.HAND_CUTOUT : ShaderKey.HAND_TRANSLUCENT);
		} else if (isBlockEntities(pipeline)) {
			return (ShaderKey.BLOCK_ENTITY);
		} else {
			return (ShaderKey.ENTITIES_SOLID);
		}
	}

	private static ShaderKey getTranslucent(Object p) {
		ShadedWorldRenderingPipeline pipeline = (ShadedWorldRenderingPipeline) p;

		if (HandRenderer.INSTANCE.isActive()) {
			return (HandRenderer.INSTANCE.isRenderingSolid() ? ShaderKey.HAND_CUTOUT_DIFFUSE : ShaderKey.HAND_WATER_DIFFUSE);
		} else if (isBlockEntities(pipeline)) {
			return (ShaderKey.BE_TRANSLUCENT);
		} else {
			return (ShaderKey.ENTITIES_TRANSLUCENT);
		}
	}

	@Nullable
	public static ShaderKey getPipeline(ShadedWorldRenderingPipeline pipeline, RenderPipeline shader) {
		if (ShadowRenderingState.areShadowsCurrentlyBeingRendered()) {
			return coreShaderMapShadow.computeIfAbsent(shader, PrPipelines::classifyShadow).apply(pipeline);
		} else {
			return coreShaderMap.computeIfAbsent(shader, PrPipelines::classifyMain).apply(pipeline);
		}
	}

	public static void assignPipeline(RenderPipeline pipeline, ShaderKey programId) {
		if (coreShaderMap.containsKey(pipeline)) {
			throw new IllegalStateException("Shader already assigned: " + pipeline.getLocation() + ": " + programId);
		} else {
			coreShaderMap.put(pipeline, p -> programId);
		}
	}

	public static void assignPipelineShadow(RenderPipeline pipeline, ShaderKey programId) {
		if (coreShaderMapShadow.containsKey(pipeline)) {
			throw new IllegalStateException("Shadow shader already assigned: " + pipeline.getLocation() + ": " + programId);
		} else {
			coreShaderMapShadow.put(pipeline, p -> programId);
		}
	}

	public static void copyPipeline(RenderPipeline pipelineToCopy, RenderPipeline returnValue) {
		Function<ShadedWorldRenderingPipeline, ShaderKey> mainFn = coreShaderMap.computeIfAbsent(pipelineToCopy, PrPipelines::classifyMain);
		if (mainFn != FAKE_FUNCTION) {
			coreShaderMap.put(returnValue, mainFn);
		}

		Function<ShadedWorldRenderingPipeline, ShaderKey> shadowFn = coreShaderMapShadow.computeIfAbsent(pipelineToCopy, PrPipelines::classifyShadow);
		if (shadowFn != FAKE_FUNCTION) {
			coreShaderMapShadow.put(returnValue, shadowFn);
		}
	}
}
