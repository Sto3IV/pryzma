package net.pryzma.shader.pbr.texture;

import net.pryzma.shader.gl.PrGl;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.mixin.texture.SpriteContentsAnimatedTextureAccessor;
import net.pryzma.shader.mixin.texture.SpriteContentsFrameInfoAccessor;
import net.pryzma.shader.mixin.texture.SpriteContentsTickerAccessor;
import net.pryzma.shader.pbr.loader.AtlasPBRLoader.PBRTextureAtlasSprite;
import net.pryzma.shader.pbr.util.TextureManipulationUtil;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteContents.FrameInfo;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class PBRAtlasTexture implements TextureHandle, PBRDumpable, AutoCloseable {
	protected final TextureAtlas atlasTexture;
	protected final PBRType type;
	protected final Identifier id;
	protected final Map<Identifier, PBRTextureAtlasSprite> texturesByName = new HashMap<>();
	protected final List<SpriteContents.AnimationState> animatedTextures = new ArrayList<>();
	protected int width;
	protected int height;
	protected int mipLevel;
	protected int glId = -1;
	@Nullable
	protected GpuTexture gpuTexture;
	@Nullable
	protected GpuTextureView gpuTextureView;
	@Nullable
	protected GpuSampler gpuSampler;

	public PBRAtlasTexture(TextureAtlas atlasTexture, PBRType type) {
		this.atlasTexture = atlasTexture;
		this.type = type;
		id = Identifier.fromNamespaceAndPath(atlasTexture.location().getNamespace(), atlasTexture.location().getPath().replace(".png", "") + type.getSuffix() + ".png");
	}

	public int getId() {
		if (glId == -1) {
			glId = PrGl._genTexture();
		}
		return glId;
	}

	public void bind() {
		PrGl._bindTexture(getId());
	}

	private static void prepareImage(int glId, int mipLevel, int width, int height) {
		PrGl._bindTexture(glId);
		for (int level = 0; level <= mipLevel; ++level) {
			PrGl._texImage2D(
				org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
				level,
				org.lwjgl.opengl.GL11C.GL_RGBA8,
				Math.max(1, width >> level),
				Math.max(1, height >> level),
				0,
				org.lwjgl.opengl.GL11C.GL_RGBA,
				org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE,
				(java.nio.ByteBuffer) null
			);
		}
	}

	public static void syncAnimation(SpriteContents.AnimationState source, SpriteContents.AnimationState target) {
		SpriteContentsTickerAccessor sourceAccessor = (SpriteContentsTickerAccessor) source;
		List<?> sourceFrames = ((SpriteContentsAnimatedTextureAccessor) sourceAccessor.getAnimationInfo()).getFrames();

		int ticks = 0;
		for (int f = 0; f < sourceAccessor.getFrame(); f++) {
			ticks += ((SpriteContentsFrameInfoAccessor) (Object) sourceFrames.get(f)).getTime();
		}

		SpriteContentsTickerAccessor targetAccessor = (SpriteContentsTickerAccessor) target;
		List<?> targetFrames = ((SpriteContentsAnimatedTextureAccessor) targetAccessor.getAnimationInfo()).getFrames();

		int cycleTime = 0;
		for (Object frame : targetFrames) {
			cycleTime += ((SpriteContentsFrameInfoAccessor) frame).getTime();
		}
		if (cycleTime > 0) {
			ticks %= cycleTime;
		}

		int targetFrame = 0;
		while (true) {
			int time = ((SpriteContentsFrameInfoAccessor) (Object) targetFrames.get(targetFrame)).getTime();
			if (ticks >= time) {
				targetFrame++;
				ticks -= time;
			} else {
				break;
			}
		}

		targetAccessor.setFrame(targetFrame);
		targetAccessor.setSubFrame(ticks + sourceAccessor.getSubFrame());
	}

	protected static void dumpSpriteNames(Path dir, String fileName, Map<Identifier, PBRTextureAtlasSprite> sprites) {
		Path path = dir.resolve(fileName + ".txt");
		try (BufferedWriter writer = Files.newBufferedWriter(path)) {
			for (Map.Entry<Identifier, PBRTextureAtlasSprite> entry : sprites.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
				PBRTextureAtlasSprite sprite = entry.getValue();
				writer.write(String.format(Locale.ROOT, "%s\tx=%d\ty=%d\tw=%d\th=%d%n", entry.getKey(), sprite.getX(), sprite.getY(), sprite.contents().width(), sprite.contents().height()));
			}
		} catch (IOException e) {
			PryzmaShaders.logger.warn("Failed to write file {}", path, e);
		}
	}

	public PBRType getType() {
		return type;
	}

	public Identifier getAtlasId() {
		return id;
	}

	public void addSprite(PBRTextureAtlasSprite sprite) {
		texturesByName.put(sprite.contents().name(), sprite);
	}

	@Nullable
	public PBRTextureAtlasSprite getSprite(Identifier id) {
		return texturesByName.get(id);
	}

	public void clear() {
		animatedTextures.forEach(SpriteContents.AnimationState::close);
		texturesByName.clear();
		animatedTextures.clear();
	}

	public void upload(int atlasWidth, int atlasHeight, int mipLevel) {
		width = atlasWidth;
		height = atlasHeight;
		this.mipLevel = mipLevel;

		if (!PrGl.isOpenGlActive()) {
			uploadRenderPearl(atlasWidth, atlasHeight, mipLevel);
		} else {
			int glId = getId();
			prepareImage(glId, mipLevel, atlasWidth, atlasHeight);
			TextureManipulationUtil.fillWithColor(glId, mipLevel, type.getDefaultValue());

			for (PBRTextureAtlasSprite sprite : texturesByName.values()) {
				try {
					uploadSprite(sprite);
				} catch (Throwable throwable) {
					CrashReport crashReport = CrashReport.forThrowable(throwable, "Stitching texture atlas");
					CrashReportCategory crashReportCategory = crashReport.addCategory("Texture being stitched together");
					crashReportCategory.setDetail("Atlas path", id);
					crashReportCategory.setDetail("Sprite", sprite);
					throw new ReportedException(crashReport);
				}
			}
		}

		PBRAtlasHolder pbrHolder = ((TextureAtlasExtension) atlasTexture).getOrCreatePBRHolder();

		switch (type) {
			case NORMAL:
				pbrHolder.setNormalAtlas(this);
				break;
			case SPECULAR:
				pbrHolder.setSpecularAtlas(this);
				break;
		}
	}

	private void uploadRenderPearl(int atlasWidth, int atlasHeight, int mipLevel) {
		closeRenderPearlResources();
		GpuDevice device = RenderSystem.getDevice();
		CommandEncoder encoder = device.createCommandEncoder();
		int mipCount = Math.max(1, mipLevel + 1);
		int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
		this.gpuTexture = device.createTexture(id::toString, usage, GpuFormat.RGBA8_UNORM, atlasWidth, atlasHeight, 1, mipCount);
		this.gpuTextureView = device.createTextureView(this.gpuTexture);
		this.gpuSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

		int def = type.getDefaultValue();
		byte defR = (byte) ((def >>> 24) & 0xFF);
		byte defG = (byte) ((def >>> 16) & 0xFF);
		byte defB = (byte) ((def >>> 8) & 0xFF);
		byte defA = (byte) (def & 0xFF);
		int defRgbaLE = (defR & 0xFF) | ((defG & 0xFF) << 8) | ((defB & 0xFF) << 16) | ((defA & 0xFF) << 24);

		for (int lvl = 0; lvl < mipCount; lvl++) {
			int mipAtlasW = Math.max(1, atlasWidth >> lvl);
			int mipAtlasH = Math.max(1, atlasHeight >> lvl);
			int pixelCount = mipAtlasW * mipAtlasH;
			ByteBuffer atlasBuf = MemoryUtil.memAlloc(pixelCount * 4);
			try {
				if (defRgbaLE == 0) {
					MemoryUtil.memSet(atlasBuf, 0);
				} else {
					var intView = atlasBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
					for (int i = 0; i < pixelCount; i++) {
						intView.put(i, defRgbaLE);
					}
				}

				for (PBRTextureAtlasSprite sprite : texturesByName.values()) {
					SpriteContents contents = sprite.contents();
					NativeImage[] byMip = contents.byMipLevel;
					if (byMip == null || lvl >= byMip.length || byMip[lvl] == null) {
						continue;
					}
					NativeImage img = byMip[lvl];
					int w = Math.max(1, contents.width() >> lvl);
					int h = Math.max(1, contents.height() >> lvl);
					int dx = sprite.getX() >> lvl;
					int dy = sprite.getY() >> lvl;
					if (w > img.getWidth() || h > img.getHeight() || dx < 0 || dy < 0 || dx + w > mipAtlasW || dy + h > mipAtlasH) {
						continue;
					}
					for (int y = 0; y < h; y++) {
						int rowBase = ((dy + y) * mipAtlasW + dx) * 4;
						for (int x = 0; x < w; x++) {
							int argb = img.getPixel(x, y);
							int dst = rowBase + x * 4;
							atlasBuf.put(dst, (byte) ((argb >>> 16) & 0xFF));
							atlasBuf.put(dst + 1, (byte) ((argb >>> 8) & 0xFF));
							atlasBuf.put(dst + 2, (byte) (argb & 0xFF));
							atlasBuf.put(dst + 3, (byte) ((argb >>> 24) & 0xFF));
						}
					}
				}

				atlasBuf.position(0).limit(pixelCount * 4);
				encoder.writeToTexture(this.gpuTexture, atlasBuf, lvl, 0, 0, 0, mipAtlasW, mipAtlasH);
			} finally {
				MemoryUtil.memFree(atlasBuf);
			}
		}
	}

	private void closeRenderPearlResources() {
		if (gpuTextureView != null) {
			gpuTextureView.close();
			gpuTextureView = null;
		}
		if (gpuTexture != null) {
			gpuTexture.close();
			gpuTexture = null;
		}
		gpuSampler = null;
	}

	public boolean tryUpload(int atlasWidth, int atlasHeight, int mipLevel) {
		try {
			upload(atlasWidth, atlasHeight, mipLevel);
			return true;
		} catch (Throwable t) {
			PryzmaShaders.logger.error("[PBR] Failed to upload PBR atlas " + id, t);
			return false;
		}
	}

	protected void uploadSprite(PBRTextureAtlasSprite sprite) {
		SpriteContents.AnimationState sourceTicker = ((net.pryzma.shader.pbr.SpriteContentsExtension) sprite.getBaseSprite().contents()).getCreatedTicker();
		SpriteContents.AnimationState targetTicker = ((net.pryzma.shader.pbr.SpriteContentsExtension) sprite.contents()).getCreatedTicker();
		if (sourceTicker != null && targetTicker != null) {
			animatedTextures.add(targetTicker);
			syncAnimation(sourceTicker, targetTicker);
			return;
		}

		if (getTexture() != null) {
			sprite.uploadFirstFrame(getTexture(), 0);
		}
	}

	public void cycleAnimationFrames() {
		if (!PrGl.isOpenGlActive()) {
			return;
		}
		bind();
		for (SpriteContents.AnimationState ticker : animatedTextures) {
			ticker.tick();
		}
	}

	@Override
	public void close() {
		closeRenderPearlResources();
		if (glId != -1) {
			if (PrGl.isOpenGlActive()) {
				PrGl._deleteTexture(glId);
			}
			glId = -1;
		}
		PBRAtlasHolder pbrHolder = ((TextureAtlasExtension) atlasTexture).getPBRHolder();
		if (pbrHolder != null) {
			switch (type) {
				case NORMAL:
					pbrHolder.setNormalAtlas(null);
					break;
				case SPECULAR:
					pbrHolder.setSpecularAtlas(null);
					break;
			}
		}
		clear();
	}

	@Override
	public void dumpContents(Identifier id, Path path) {
		String fileName = id.toDebugFileName();
		if (getTexture() != null) {
			try {
				TextureUtil.writeAsPNG(path, fileName, getTexture(), mipLevel, null);
			} catch (Exception e) {
				PryzmaShaders.logger.warn("Failed to dump PBR texture {}", id, e);
			}
		}
		dumpSpriteNames(path, fileName, texturesByName);
	}

	public GpuTexture getTexture() {
		return gpuTexture;
	}

	@Override
	public GpuTextureView textureView() {
		return gpuTextureView;
	}

	@Override
	public GpuSampler sampler() {
		return gpuSampler;
	}

	@Override
	public Identifier getDefaultDumpLocation() {
		return id;
	}
}
