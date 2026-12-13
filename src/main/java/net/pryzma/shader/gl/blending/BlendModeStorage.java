package net.pryzma.shader.gl.blending;

import net.pryzma.shader.gl.PrGl;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import net.pryzma.shader.gl.GlStateManagerAccessor;
import net.pryzma.shader.gl.ShaderRenderSystem;

public class BlendModeStorage {
	private static final boolean[] originalBlendEnable = new boolean[8];
	private static BlendMode originalBlend;
	private static boolean blendLocked;
	private static boolean blendUnknown;

	public static boolean isBlendLocked() {
		return blendLocked;
	}

	public static boolean isBlendUnknown() {
		return blendUnknown;
	}

	public static void overrideBlend(BlendMode override) {
		if (!blendLocked) {
			// Only save the previous state if the blend mode wasn't already locked
			GlStateManager.BlendState blendState = GlStateManagerAccessor.getBLEND();

			boolean[] current = PrGl.state().blendEnable;
			System.arraycopy(current, 0, originalBlendEnable, 0, Math.min(current.length, originalBlendEnable.length));
			originalBlend = new BlendMode(blendState.srcRgb, blendState.dstRgb, blendState.srcAlpha, blendState.dstAlpha);
		}

		blendLocked = false;

		if (override == null) {
			ShaderRenderSystem.disableBlend();
		} else {
			ShaderRenderSystem.enableBlend();
			PrGl._blendFuncSeparate(override.srcRgb(), override.dstRgb(), override.srcAlpha(), override.dstAlpha());
			blendUnknown = false;
		}

		blendLocked = true;
	}

	public static void overrideBufferBlend(int index, BlendMode override) {
		if (!blendLocked) {
			// Only save the previous state if the blend mode wasn't already locked
			GlStateManager.BlendState blendState = GlStateManagerAccessor.getBLEND();

			boolean[] current = PrGl.state().blendEnable;
			System.arraycopy(current, 0, originalBlendEnable, 0, Math.min(current.length, originalBlendEnable.length));
			originalBlend = new BlendMode(blendState.srcRgb, blendState.dstRgb, blendState.srcAlpha, blendState.dstAlpha);
		}

		blendLocked = false;

		if (override == null) {
			ShaderRenderSystem.disableBufferBlend(index);
		} else {
			ShaderRenderSystem.enableBufferBlend(index);
			ShaderRenderSystem.blendFuncSeparatei(index, override.srcRgb(), override.dstRgb(), override.srcAlpha(), override.dstAlpha());
		}

		blendUnknown = true;
		blendLocked = true;
	}

	public static void deferBlendModeToggle(int index, boolean enabled) {
		originalBlendEnable[index] = enabled;
	}

	public static void deferBlendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
		originalBlend = new BlendMode(srcRgb, dstRgb, srcAlpha, dstAlpha);
	}

	public static void restoreBlend() {
		if (!blendLocked && !blendUnknown) {
			return;
		}

		blendLocked = false;

		for (int i = 0; i < originalBlendEnable.length; i++) {
			if (originalBlendEnable[i]) {
				PrGl._enableBlend(i);
			} else {
				PrGl._disableBlend(i);
			}
		}

		if (originalBlend != null) {
			PrGl._blendFuncSeparate(originalBlend.srcRgb(), originalBlend.dstRgb(),
				originalBlend.srcAlpha(), originalBlend.dstAlpha());
		}
		blendUnknown = false;
	}
}
