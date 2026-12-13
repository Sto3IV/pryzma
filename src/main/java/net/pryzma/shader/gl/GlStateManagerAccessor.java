package net.pryzma.shader.gl;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import org.joml.Vector4i;

public final class GlStateManagerAccessor {
	private GlStateManagerAccessor() {}

	public static GlStateManager.TextureState[] getTEXTURES() {
		GlStateManager gsm = PrGl.state();
		return gsm != null ? gsm.TEXTURES : null;
	}

	public static GlStateManager.BlendState getBLEND() {
		GlStateManager gsm = PrGl.state();
		return gsm != null ? gsm.blend : null;
	}

	public static int getActiveTexture() {
		GlStateManager gsm = PrGl.state();
		return gsm != null ? gsm.activeTexture : 0;
	}

	public static int getBoundTexture(int unit) {
		GlStateManager.TextureState[] textures = getTEXTURES();
		if (textures != null && unit >= 0 && unit < textures.length && textures[unit] != null) {
			return textures[unit].binding;
		}
		return 0;
	}

	public static Vector4i getBlendFunc() {
		GlStateManager gsm = PrGl.state();
		if (gsm != null && gsm.blendEnable != null && gsm.blendEnable.length > 0 && gsm.blendEnable[0]) {
			GlStateManager.BlendState blend = gsm.blend;
			return new Vector4i(blend.srcRgb, blend.dstRgb, blend.srcAlpha, blend.dstAlpha);
		}
		return new Vector4i(0, 0, 0, 0);
	}
}
