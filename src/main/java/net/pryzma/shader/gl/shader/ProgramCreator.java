// This file is based on upstream shader code by JellySquid, licensed under the LGPLv3 license.

package net.pryzma.shader.gl.shader;

import net.pryzma.shader.gl.GLDebug;
import net.pryzma.shader.gl.PrGl;
import net.pryzma.shader.gl.ShaderRenderSystem;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.KHRDebug;

public class ProgramCreator {
	private static final Logger LOGGER = LogManager.getLogger(ProgramCreator.class);

	public static int create(String name, GlShader... shaders) {
		int program = PrGl.glCreateProgram();

		PrGl._glBindAttribLocation(program, 11, "iris_Entity");
		PrGl._glBindAttribLocation(program, 11, "mc_Entity");
		PrGl._glBindAttribLocation(program, 12, "mc_midTexCoord");
		PrGl._glBindAttribLocation(program, 13, "at_tangent");
		PrGl._glBindAttribLocation(program, 14, "at_midBlock");

		PrGl._glBindAttribLocation(program, 0, "Position");
		PrGl._glBindAttribLocation(program, 1, "UV0");

		for (GlShader shader : shaders) {
			GLDebug.nameObject(KHRDebug.GL_SHADER, shader.getHandle(), shader.getName());

			PrGl.glAttachShader(program, shader.getHandle());
		}

		PrGl.glLinkProgram(program);

		GLDebug.nameObject(KHRDebug.GL_PROGRAM, program, name);

		//Always detach shaders according to https://www.khronos.org/opengl/wiki/Shader_Compilation#Cleanup
		for (GlShader shader : shaders) {
			ShaderRenderSystem.detachShader(program, shader.getHandle());
		}

		String log = ShaderRenderSystem.getProgramInfoLog(program);

		if (!log.isEmpty()) {
			LOGGER.warn("Program link log for " + name + ": " + log);
		}

		int result = PrGl.glGetProgrami(program, GL20C.GL_LINK_STATUS);

		if (result != GL20C.GL_TRUE) {
			throw new ShaderCompileException(name, log);
		}

		return program;
	}
}
