package net.pryzma.shader.gl.sampler;

import net.pryzma.shader.gl.PrGl;
import net.pryzma.shader.gl.ShaderRenderSystem;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL45C;

public class SamplerLimits {
	private static SamplerLimits instance;
	private final int maxTextureUnits;
	private final int maxDrawBuffers;
	private final int maxShaderStorageUnits;

	private SamplerLimits() {
		boolean glActive;
		try {
			glActive = PrGl.isOpenGlActive();
		} catch (Throwable ignored) {
			glActive = false;
		}
		if (glActive) {
			this.maxTextureUnits = PrGl._getInteger(GL20C.GL_MAX_TEXTURE_IMAGE_UNITS);
			this.maxDrawBuffers = PrGl._getInteger(GL20C.GL_MAX_DRAW_BUFFERS);
			this.maxShaderStorageUnits = ShaderRenderSystem.supportsSSBO() ? PrGl._getInteger(GL45C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS) : 0;
		} else {
			this.maxTextureUnits = 32;
			this.maxDrawBuffers = 8;
			this.maxShaderStorageUnits = 0;
		}
	}

	public static SamplerLimits get() {
		if (instance == null) {
			instance = new SamplerLimits();
		}

		return instance;
	}

	public int getMaxTextureUnits() {
		return maxTextureUnits;
	}

	public int getMaxDrawBuffers() {
		return maxDrawBuffers;
	}

	public int getMaxShaderStorageUnits() {
		return maxShaderStorageUnits;
	}
}
