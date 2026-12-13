package net.pryzma.shader.targets.backed;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.util.ARGB;
import net.pryzma.shader.pbr.TextureTracker;

public class NativeImageBackedSingleColorTexture implements TextureHandle, AutoCloseable {
	private final TextureResources resources;

	public NativeImageBackedSingleColorTexture(int red, int green, int blue, int alpha) {
		try (NativeImage image = create(ARGB.toABGR(ARGB.color(alpha, red, green, blue)))) {
			this.resources = TextureResources.from2dImage(() -> "pryzma_single_color", image);
		}
	}

	public NativeImageBackedSingleColorTexture(int rgba) {
		this(rgba >> 24 & 0xFF, rgba >> 16 & 0xFF, rgba >> 8 & 0xFF, rgba & 0xFF);
	}

	private static NativeImage create(int color) {
		NativeImage image = new NativeImage(NativeImage.Format.RGBA, 1, 1, false);
		image.setPixelABGR(0, 0, color);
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
	public void close() {
		resources.close();
	}
}
