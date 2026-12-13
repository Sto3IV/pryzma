package net.pryzma.shader.targets.backed;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import net.pryzma.shader.gl.ShaderRenderSystem;
import net.pryzma.shader.gl.texture.TextureAccess;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.pbr.TextureTracker;
import net.pryzma.shader.shaderpack.texture.CustomTextureData;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.IntSupplier;

public class NativeImageBackedCustomTexture implements TextureHandle, TextureAccess, AutoCloseable {
	private final TextureResources resources;

	public NativeImageBackedCustomTexture(CustomTextureData.PngData textureData) throws IOException {
		boolean blur = textureData.getFilteringData().shouldBlur();
		boolean clamp = textureData.getFilteringData().shouldClamp();
		AddressMode addressMode = clamp ? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
		FilterMode filterMode = blur ? FilterMode.LINEAR : FilterMode.NEAREST;
		GpuSampler sampler = RenderSystem.getSamplerCache().getSampler(addressMode, addressMode, filterMode, filterMode, false);

		try (NativeImage image = create(textureData.getContent())) {
			this.resources = TextureResources.from2dImage(() -> "pryzma_custom_texture", image, sampler);
		}

		if (net.pryzma.shader.gl.PrGl.isOpenGlActive()) {
			int id = getId();
			int filter = blur ? GL11C.GL_LINEAR : GL11C.GL_NEAREST;
			int wrap = clamp ? GL13C.GL_CLAMP_TO_EDGE : GL11C.GL_REPEAT;

			// Celian: Wait, why did unblurred custom LUT PNGs still come out blurry?
			// Ranni: GlDevice allocates every texture with OpenGL's LINEAR mag default. Set both branches explicitly so GL stops guessing.
			ShaderRenderSystem.texParameteri(id, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
			ShaderRenderSystem.texParameteri(id, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
			ShaderRenderSystem.texParameteri(id, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, wrap);
			ShaderRenderSystem.texParameteri(id, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, wrap);
			ShaderRenderSystem.texParameteri(id, GL11C.GL_TEXTURE_2D, GL20C.GL_TEXTURE_MAX_LEVEL, 0);
		}
	}

	private static NativeImage create(byte[] content) throws IOException {
		ByteBuffer buffer = ByteBuffer.allocateDirect(content.length);
		buffer.put(content);
		buffer.flip();
		return NativeImage.read(buffer);
	}

	public int getId() {
		return TextureTracker.getTextureId(this);
	}

	public GpuTexture getTexture() {
		return resources.texture();
	}

	public TextureResources getResources() {
		return resources;
	}

	@Override
	public GpuTextureView textureView() {
		return resources.textureView();
	}

	@Override
	public GpuSampler sampler() {
		return resources.sampler();
	}

	@Override
	public TextureType getType() {
		return TextureType.TEXTURE_2D;
	}

	@Override
	public IntSupplier getTextureId() {
		return this::getId;
	}

	@Override
	public void close() {
		resources.close();
	}
}
