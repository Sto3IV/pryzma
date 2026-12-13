package net.pryzma.shader.gl;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.opengl.GlDevice;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import net.pryzma.shader.gl.state.GlBindingCache;
import net.pryzma.shader.pbr.TextureInfoCache;
import net.pryzma.shader.vertices.ImmediateState;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector4fc;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL43C;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Facade over Minecraft 26.4's instance-based {@link GlStateManager} and direct LWJGL {@link GL33C} calls.
 * Caches the active {@link GlDevice} / {@link GlStateManager} by {@link GpuDevice} reference for zero-overhead hot-path access.
 */
public final class PrGl {
    private static GpuDevice cachedDevice;
    private static GlDevice cachedGlDevice;
    private static GlStateManager cachedStateManager;

    private PrGl() {
    }

    public static GlDevice glDevice() {
        GpuDevice dev = RenderSystem.getDevice();
        if (dev != cachedDevice) {
            cachedDevice = dev;
            if (dev instanceof FrontendGpuDevice fg && fg.backend instanceof GlDevice gd) {
                cachedGlDevice = gd;
                cachedStateManager = gd.stateManager;
            } else {
                cachedGlDevice = null;
                cachedStateManager = null;
            }
        }
        return cachedGlDevice;
    }

    public static boolean isOpenGlActive() {
        return glDevice() != null;
    }

    public static GlStateManager state() {
        if (cachedDevice != RenderSystem.getDevice() || cachedStateManager == null) {
            glDevice();
        }
        return cachedStateManager;
    }

    // --- State-tracked methods delegated to GlStateManager instance ---

    public static void _disableScissorTest() { state()._disableScissorTest(); }
    public static void _enableScissorTest() { state()._enableScissorTest(); }
    public static void _scissorBox(int x, int y, int width, int height) { GL33C.glScissor(x, y, width, height); }

    public static void _disableDepthTest() { state()._disableDepthTest(); }
    public static void _enableDepthTest() { state()._enableDepthTest(); }
    public static void _depthFunc(int func) { state()._depthFunc(func); }
    public static void _depthMask(boolean mask) { state()._depthMask(mask); }

    public static void _disableBlend() { state()._disableBlend(0); }
    public static void _disableBlend(int index) { state()._disableBlend(index); }
    public static void _enableBlend() { state()._enableBlend(0); }
    public static void _enableBlend(int index) { state()._enableBlend(index); }
    public static void _blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        state()._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }
    public static void _blendEquationSeparate(int modeRgb, int modeAlpha) {
        state()._blendEquationSeparate(modeRgb, modeAlpha);
    }
    public static void glBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        GL14C.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void _enableCull() { state()._enableCull(); }
    public static void _disableCull() { state()._disableCull(); }
    public static void _enablePolygonOffset() { state()._enablePolygonOffset(); }
    public static void _disablePolygonOffset() { state()._disablePolygonOffset(); }
    public static void _polygonOffset(float factor, float units) { state()._polygonOffset(factor, units); }

    public static void _activeTexture(int texture) { state()._activeTexture(texture); }
    public static int _genTexture() { return state()._genTexture(); }
    public static void _deleteTexture(int id) { state()._deleteTexture(id); }
    public static void _bindTexture(int id) { state()._bindTexture(id); }

    public static void _colorMask(boolean r, boolean g, boolean b, boolean a) {
        int mask = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0);
        state()._colorMask(mask);
    }
    public static void _colorMask(int writeMask) { state()._colorMask(writeMask); }
    public static void _colorMask(int index, int writeMask) { state()._colorMask(index, writeMask); }

    public static void _glBindFramebuffer(int target, int framebuffer) { state()._glBindFramebuffer(target, framebuffer); }
    public static void _glDeleteFramebuffers(int framebuffer) { state()._glDeleteFramebuffers(framebuffer); }
    public static int glGenFramebuffers() { return GL30C.glGenFramebuffers(); }
    public static void _glReadBuffer(int mode) { GL11C.glReadBuffer(mode); }

    public static void _clear(int mask) { GlStateManager._clear(mask); }
    public static void _clearBuffer(int index, Vector4fc clearColor) { GlStateManager._clearBuffer(index, clearColor); }
    public static void _clearBuffer(double clearDepth) { GlStateManager._clearBuffer(clearDepth); }
    public static void clearGlErrors() { GlStateManager.clearGlErrors(); }

    public static int _glGenBuffers() { return GlStateManager._glGenBuffers(); }
    public static void _glDeleteBuffers(int buffer) { GlStateManager._glDeleteBuffers(buffer); }
    public static void _glBindBuffer(int target, int buffer) { GL33C.glBindBuffer(target, buffer); }
    public static void _glBindVertexArray(int array) { GL33C.glBindVertexArray(array); }

    // --- Direct GL33C wrappers (removed from GlStateManager in MC 26.4) ---

    public static void _viewport(int x, int y, int width, int height) { GL11C.glViewport(x, y, width, height); }
    public static int _getInteger(int pname) { return GL11C.glGetInteger(pname); }
    public static String _getString(int name) { return GL11C.glGetString(name); }
    public static void _pixelStore(int pname, int param) { GL11C.glPixelStorei(pname, param); }

    public static void _texImage2D(int target, int level, int internalformat, int width, int height, int border,
                                   int format, int type, @Nullable ByteBuffer pixels) {
        GL11C.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
    }

    public static void _texImage2D(int target, int level, int internalformat, int width, int height, int border,
                                   int format, int type, @Nullable IntBuffer pixels) {
        GL11C.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
    }

    public static void _glUseProgram(int program) {
        if (GlBindingCache.INSTANCE.useProgram(program)) {
            GL20C.glUseProgram(program);
        }
        ImmediateState.usingTessellation = false;
    }

    public static int glCreateShader(int type) { return GL20C.glCreateShader(type); }
    public static void glShaderSource(int shader, String source) { state().glShaderSource(shader, source); }
    public static void glCompileShader(int shader) { GL20C.glCompileShader(shader); }
    public static int glGetShaderi(int shader, int pname) { return GL20C.glGetShaderi(shader, pname); }
    public static String glGetShaderInfoLog(int shader, int maxLength) { return GL20C.glGetShaderInfoLog(shader, maxLength); }
    public static void glDeleteShader(int shader) { GL20C.glDeleteShader(shader); }

    public static int glCreateProgram() { return GL20C.glCreateProgram(); }
    public static void glAttachShader(int program, int shader) { GL20C.glAttachShader(program, shader); }
    public static void glLinkProgram(int program) { GL20C.glLinkProgram(program); }
    public static int glGetProgrami(int program, int pname) { return GL20C.glGetProgrami(program, pname); }
    public static String glGetProgramInfoLog(int program, int maxLength) { return GL20C.glGetProgramInfoLog(program, maxLength); }
    public static void glDeleteProgram(int program) {
        GlBindingCache.INSTANCE.deleteProgram(program);
        GL20C.glDeleteProgram(program);
    }

    public static int _glGetUniformLocation(int program, CharSequence name) { return GL20C.glGetUniformLocation(program, name); }
    public static void _glBindAttribLocation(int program, int index, CharSequence name) { GL20C.glBindAttribLocation(program, index, name); }
    public static void _glUniform1i(int location, int value) { GL20C.glUniform1i(location, value); }
    public static void _drawElements(int mode, int count, int type, long indices) {
        if (mode == GL43C.GL_TRIANGLES && ImmediateState.usingTessellation) {
            GL43C.glDrawElements(GL43C.GL_PATCHES, count, type, indices);
            return;
        }
        GL11C.glDrawElements(mode, count, type, indices);
    }
}
