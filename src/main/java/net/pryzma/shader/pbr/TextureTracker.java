package net.pryzma.shader.pbr;

import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.ShaderRenderSystem;
import net.pryzma.shader.gl.state.StateUpdateNotifiers;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.pbr.texture.PBRAtlasTexture;
import net.pryzma.shader.pipeline.WorldRenderingPipeline;
import org.jetbrains.annotations.Nullable;

public class TextureTracker {
	public static final TextureTracker INSTANCE = new TextureTracker();

	private static Runnable bindTextureListener;

	static {
		StateUpdateNotifiers.bindTextureNotifier = listener -> bindTextureListener = listener;
	}

	private final Int2ObjectMap<Object> textures = new Int2ObjectOpenHashMap<>();
	private final int[] shaderTextures = new int[16];

	private boolean lockBindCallback;

	private TextureTracker() {
	}

	public static int getTextureId(Object texture) {
		if (texture == null) {
			return 0;
		}
		if (texture instanceof PBRAtlasTexture pbrAtlas) {
			return pbrAtlas.getId();
		}
		if (texture instanceof GlTexture glTex) {
			return glTex.glId();
		}
		if (texture instanceof TextureHandle handle) {
			var view = handle.textureView();
			if (view != null && view.texture() instanceof GlTexture glTex) {
				return glTex.glId();
			}
		}
		return 0;
	}

	public static int getTextureId(GpuTexture texture) {
		return texture instanceof GlTexture glTex ? glTex.glId() : 0;
	}

	public int getShaderTexture(int unit) {
		return unit >= 0 && unit < shaderTextures.length ? shaderTextures[unit] : 0;
	}

	public void trackTexture(int id, Object texture) {
		textures.put(id, texture);
	}

	@Nullable
	public Object getTexture(int id) {
		return textures.get(id);
	}

	public void onSetShaderTexture(int unit, int id) {
		if (unit >= 0 && unit < shaderTextures.length) {
			shaderTextures[unit] = id;
		}
		if (lockBindCallback) {
			return;
		}
		if (unit == 0) {
			lockBindCallback = true;
			if (bindTextureListener != null) {
				bindTextureListener.run();
			}
			WorldRenderingPipeline pipeline = PryzmaShaders.getPipelineManager().getPipelineNullable();
			if (pipeline != null) {
				pipeline.onSetShaderTexture(id);
			}
			// Reset texture state
			ShaderRenderSystem.bindTextureToUnit(TextureType.TEXTURE_2D.getGlType(), 0, id);
			lockBindCallback = false;
		}
	}

	public void onDeleteTexture(int id) {
		textures.remove(id);
	}
}
