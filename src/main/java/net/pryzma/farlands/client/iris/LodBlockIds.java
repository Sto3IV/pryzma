package net.pryzma.farlands.client.iris;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.pryzma.shader.shaderpack.IdMap;
import net.pryzma.shader.shaderpack.materialmap.BlockEntry;
import net.pryzma.shader.shaderpack.materialmap.NamespacedId;

import java.util.List;

/**
 * Resolves shaderpack {@code block.properties} entity IDs for water and lava so GBuffer-fallback
 * Farlands LOD shaders receive the pack's native material IDs (water waves, reflections, lava glow).
 */
final class LodBlockIds {
	private LodBlockIds() {
	}

	static int[] resolveWaterAndLava(IdMap idMap) {
		int waterId = -1;
		int lavaId = -1;
		if (idMap == null || idMap.getBlockProperties() == null) {
			return new int[]{waterId, lavaId};
		}
		for (Int2ObjectMap.Entry<List<BlockEntry>> entry : idMap.getBlockProperties().int2ObjectEntrySet()) {
			int id = entry.getIntKey();
			List<BlockEntry> blocks = entry.getValue();
			if (blocks == null) {
				continue;
			}
			for (BlockEntry block : blocks) {
				NamespacedId ns = block.id();
				if (ns == null || !"minecraft".equals(ns.getNamespace())) {
					continue;
				}
				String name = ns.getName();
				if (waterId == -1 && ("water".equals(name) || "flowing_water".equals(name))) {
					waterId = id;
				} else if (lavaId == -1 && ("lava".equals(name) || "flowing_lava".equals(name))) {
					lavaId = id;
				}
			}
			if (waterId != -1 && lavaId != -1) {
				break;
			}
		}
		return new int[]{waterId, lavaId};
	}
}
