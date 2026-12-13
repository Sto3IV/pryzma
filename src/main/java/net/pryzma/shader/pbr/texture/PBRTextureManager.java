package net.pryzma.shader.pbr.texture;

import net.pryzma.shader.gl.PrGl;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.state.StateUpdateNotifiers;
import net.pryzma.shader.gl.GlStateManagerAccessor;
import net.pryzma.shader.pbr.TextureTracker;
import net.pryzma.shader.pbr.loader.PBRTextureLoader;
import net.pryzma.shader.pbr.loader.PBRTextureLoader.PBRTextureConsumer;
import net.pryzma.shader.pbr.loader.PBRTextureLoaderRegistry;
import net.pryzma.shader.targets.backed.NativeImageBackedSingleColorTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

public class PBRTextureManager {
	public static final PBRTextureManager INSTANCE = new PBRTextureManager();


	private static Runnable normalTextureChangeListener;
	private static Runnable specularTextureChangeListener;

	static {
		StateUpdateNotifiers.normalTextureChangeNotifier = listener -> normalTextureChangeListener = listener;
		StateUpdateNotifiers.specularTextureChangeNotifier = listener -> specularTextureChangeListener = listener;
	}

	private final Int2ObjectMap<PBRTextureHolder> holders = new Int2ObjectOpenHashMap<>();
	private final Map<GpuTexture, TextureAtlas> vulkanAtlases = new IdentityHashMap<>();
	private final Map<TextureAtlas, PBRTextureHolder> vulkanAtlasHolders = new IdentityHashMap<>();
	private final java.util.Set<TextureAtlas> pendingVulkanLoads = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
	private final PBRTextureConsumerImpl consumer = new PBRTextureConsumerImpl();

	private NativeImageBackedSingleColorTexture defaultNormalTexture;
	private NativeImageBackedSingleColorTexture defaultSpecularTexture;
	// Not PBRTextureHolderImpl to directly reference fields
	private final PBRTextureHolder defaultHolder = new PBRTextureHolder() {
		@Override
		public @NotNull TextureHandle normalTexture() {
			return defaultNormalTexture;
		}

		@Override
		public @NotNull TextureHandle specularTexture() {
			return defaultSpecularTexture;
		}
	};

	private PBRTextureManager() {
	}

	private static void dumpTexture(PBRDumpable dumpable, Identifier id, Path path) {
		try {
			dumpable.dumpContents(id, path);
		} catch (IOException e) {
			PryzmaShaders.logger.error("Failed to dump texture {}", id, e);
		}
	}

	private static void closeTexture(TextureHandle texture) {
		try {
			if (texture instanceof AutoCloseable c) {
				c.close();
			} else if (texture instanceof TextureResources r) {
				r.close();
			}
		} catch (Exception e) {
			//
		}
	}

	public static void notifyPBRTexturesChanged() {
		if (normalTextureChangeListener != null) {
			normalTextureChangeListener.run();
		}

		if (specularTextureChangeListener != null) {
			specularTextureChangeListener.run();
		}
	}

	public void init() {
		defaultNormalTexture = new NativeImageBackedSingleColorTexture(PBRType.NORMAL.getDefaultValue());
		defaultSpecularTexture = new NativeImageBackedSingleColorTexture(PBRType.SPECULAR.getDefaultValue());
	}

	public PBRTextureHolder getHolder(int id) {
		PBRTextureHolder holder = holders.get(id);
		if (holder == null) {
			return defaultHolder;
		}
		return holder;
	}

	public PBRTextureHolder getOrLoadHolder(int id) {
		PBRTextureHolder holder = holders.get(id);
		if (holder == null) {
			holder = loadHolder(id);
			holders.put(id, holder);
		}
		return holder;
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	private PBRTextureHolder loadHolder(int id) {
		Object texture = TextureTracker.INSTANCE.getTexture(id);
		if (texture != null) {
			Class<?> clazz = texture.getClass();
			PBRTextureLoader loader = PBRTextureLoaderRegistry.INSTANCE.getLoader(clazz);
			if (loader != null) {
				int previousTextureBinding = GlStateManagerAccessor.getTEXTURES()[GlStateManagerAccessor.getActiveTexture()].binding;
				consumer.clear();
				try {
					loader.load(texture, Minecraft.getInstance().getResourceManager(), consumer);
					return consumer.toHolder();
				} catch (Exception e) {
					PryzmaShaders.logger.debug("Failed to load PBR textures for texture " + id, e);
				} finally {
					PrGl._bindTexture(previousTextureBinding);
				}
			}
		}
		return defaultHolder;
	}

	public void onDeleteTexture(int id) {
		PBRTextureHolder holder = holders.remove(id);
		if (holder != null) {
			closeHolder(holder);
		}
	}

	public void dumpTextures(Path path) {
		for (PBRTextureHolder holder : holders.values()) {
			if (holder != defaultHolder) {
				dumpHolder(holder, path);
			}
		}
	}

	private void dumpHolder(PBRTextureHolder holder, Path path) {
		TextureHandle normalTexture = holder.normalTexture();
		TextureHandle specularTexture = holder.specularTexture();
		if (normalTexture != defaultNormalTexture && normalTexture instanceof PBRDumpable dumpable) {
			dumpTexture(dumpable, dumpable.getDefaultDumpLocation(), path);
		}
		if (specularTexture != defaultSpecularTexture && specularTexture instanceof PBRDumpable dumpable) {
			dumpTexture(dumpable, dumpable.getDefaultDumpLocation(), path);
		}
	}

	public void registerVulkanAtlas(GpuTexture texture, TextureAtlas atlas) {
		if (texture == null || atlas == null) {
			return;
		}
		unregisterVulkanAtlas(atlas);
		vulkanAtlases.put(texture, atlas);
	}

	public void unregisterVulkanAtlas(TextureAtlas atlas) {
		if (atlas == null) {
			return;
		}
		vulkanAtlases.values().removeIf(a -> a == atlas);
		pendingVulkanLoads.remove(atlas);
		PBRTextureHolder old = vulkanAtlasHolders.remove(atlas);
		if (old != null && old != defaultHolder) {
			closeHolder(old);
		}
	}

	/**
	 * Returns the already-uploaded Vulkan LabPBR holder for {@code albedoView}, or queues the atlas
	 * for safe upload outside an active RenderPass (flushed by {@link #flushPendingVulkanLoads()}).
	 */
	@Nullable
	public PBRTextureHolder getOrLoadVulkanHolder(@Nullable GpuTextureView albedoView) {
		if (albedoView == null || albedoView.texture() == null) {
			return null;
		}
		TextureAtlas atlas = vulkanAtlases.get(albedoView.texture());
		if (atlas == null) {
			return null;
		}
		PBRTextureHolder cached = vulkanAtlasHolders.get(atlas);
		if (cached != null) {
			return cached == defaultHolder ? null : cached;
		}
		pendingVulkanLoads.add(atlas);
		return null;
	}

	/**
	 * Uploads any queued Vulkan PBR atlases outside an active RenderPass (called at frame start).
	 */
	@SuppressWarnings({"rawtypes", "unchecked"})
	public void flushPendingVulkanLoads() {
		if (pendingVulkanLoads.isEmpty()) {
			return;
		}
		TextureAtlas[] toLoad = pendingVulkanLoads.toArray(new TextureAtlas[0]);
		pendingVulkanLoads.clear();
		for (TextureAtlas atlas : toLoad) {
			if (vulkanAtlasHolders.containsKey(atlas)) {
				continue;
			}
			PBRTextureLoader loader = PBRTextureLoaderRegistry.INSTANCE.getLoader(atlas.getClass());
			if (loader == null) {
				vulkanAtlasHolders.put(atlas, defaultHolder);
				continue;
			}
			consumer.clear();
			try {
				loader.load(atlas, Minecraft.getInstance().getResourceManager(), consumer);
				PBRTextureHolder loaded = consumer.toHolder();
				vulkanAtlasHolders.put(atlas, loaded);
				if (loaded != defaultHolder) {
					boolean hasNorm = loaded.normalTexture() != defaultNormalTexture && loaded.normalTexture().textureView() != null;
					boolean hasSpec = loaded.specularTexture() != defaultSpecularTexture && loaded.specularTexture().textureView() != null;
					PryzmaShaders.logger.info("[Vulkan] Loaded LabPBR atlas for {} (normal={}, specular={})", atlas.location(), hasNorm, hasSpec);
				}
			} catch (Exception e) {
				PryzmaShaders.logger.error("[Vulkan] Failed to load PBR atlas for " + atlas.location(), e);
				vulkanAtlasHolders.put(atlas, defaultHolder);
			}
		}
	}

	public void clear() {
		for (PBRTextureHolder holder : holders.values()) {
			if (holder != defaultHolder) {
				closeHolder(holder);
			}
		}
		holders.clear();
		pendingVulkanLoads.clear();
		for (PBRTextureHolder holder : vulkanAtlasHolders.values()) {
			if (holder != defaultHolder) {
				closeHolder(holder);
			}
		}
		vulkanAtlasHolders.clear();
	}

	public void close() {
		clear();
		if (defaultNormalTexture != null) {
			defaultNormalTexture.close();
		}
		if (defaultSpecularTexture != null) {
			defaultSpecularTexture.close();
		}
	}

	private void closeHolder(PBRTextureHolder holder) {
		TextureHandle normalTexture = holder.normalTexture();
		TextureHandle specularTexture = holder.specularTexture();
		if (normalTexture != defaultNormalTexture) {
			closeTexture(normalTexture);
		}
		if (specularTexture != defaultSpecularTexture) {
			closeTexture(specularTexture);
		}
	}

	private record PBRTextureHolderImpl(TextureHandle normalTexture,
										TextureHandle specularTexture) implements PBRTextureHolder {
		@Override
		public @NotNull TextureHandle normalTexture() {
			return normalTexture;
		}

		@Override
		public @NotNull TextureHandle specularTexture() {
			return specularTexture;
		}
	}

	private class PBRTextureConsumerImpl implements PBRTextureConsumer {
		private TextureHandle normalTexture;
		private TextureHandle specularTexture;
		private boolean changed;

		@Override
		public void acceptNormalTexture(@NotNull TextureHandle texture) {
			normalTexture = texture;
			changed = true;
		}

		@Override
		public void acceptSpecularTexture(@NotNull TextureHandle texture) {
			specularTexture = texture;
			changed = true;
		}

		public void clear() {
			normalTexture = defaultNormalTexture;
			specularTexture = defaultSpecularTexture;
			changed = false;
		}

		public PBRTextureHolder toHolder() {
			if (changed) {
				return new PBRTextureHolderImpl(normalTexture, specularTexture);
			} else {
				return defaultHolder;
			}
		}
	}
}
