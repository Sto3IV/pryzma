package net.pryzma.shader.gl.texture;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;

public class TextureUploadHelper {
	private TextureUploadHelper() {
		// no construction
	}

	public static void resetTextureUploadState() {
		// Ensure that the pixel storage mode is in a sane state and no RenderPearl PBO is bound,
		// otherwise glTexImage2D/3D with a client ByteBuffer interprets the pointer as a PBO offset.
		GL21C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
		GlStateManager._pixelStore(GL20C.GL_UNPACK_ROW_LENGTH, 0);
		GlStateManager._pixelStore(GL20C.GL_UNPACK_SKIP_ROWS, 0);
		GlStateManager._pixelStore(GL20C.GL_UNPACK_SKIP_PIXELS, 0);
		GlStateManager._pixelStore(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
		GlStateManager._pixelStore(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
		GlStateManager._pixelStore(GL20C.GL_UNPACK_ALIGNMENT, 1);
	}
}
