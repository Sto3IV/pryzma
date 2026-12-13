package net.pryzma.shader.targets.backed;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import net.pryzma.shader.gl.texture.TextureAccess;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.pbr.TextureTracker;

import java.util.Random;
import java.util.function.IntSupplier;

public class NativeImageBackedNoiseTexture implements TextureHandle, TextureAccess, AutoCloseable {
	private final TextureResources resources;

	public NativeImageBackedNoiseTexture(int size) {
		try (NativeImage image = create(size)) {
			this.resources = TextureResources.from2dImage(() -> "pryzma_noise_texture", image);
		}
	}

	private static NativeImage create(int size) {
		NativeImage image = new NativeImage(NativeImage.Format.RGBA, size, size, false);
		Random random = new Random(0);

		for (int x = 0; x < size; x++) {
			for (int y = 0; y < size; y++) {
				int color = random.nextInt() | (255 << 24);
				image.setPixel(x, y, color);
			}
		}

		return image;
	}

	public int getId() {
		return TextureTracker.getTextureId(this);
	}

	public GpuTexture getTexture() {
		return resources.texture();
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
