package net.pryzma.shader.mixin.texture.pbr;

import net.pryzma.shader.pbr.texture.PBRAtlasHolder;
import net.pryzma.shader.pbr.texture.PBRTextureManager;
import net.pryzma.shader.pbr.texture.TextureAtlasExtension;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public abstract class MixinTextureAtlas implements TextureAtlasExtension {
	@Shadow
	@Final
	private Identifier location;
	@Shadow
	@Nullable
	private TextureResources texture;
	@Unique
	private PBRAtlasHolder pbrHolder;

	@Inject(method = "upload", at = @At("TAIL"))
	private void pryzma$onTailUpload(SpriteLoader.Preparations preparations, CallbackInfo ci) {
		if (this.texture != null && this.texture.texture() != null) {
			PBRTextureManager.INSTANCE.registerVulkanAtlas(this.texture.texture(), (TextureAtlas) (Object) this);
		}
	}

	@Inject(method = "clearTextureData", at = @At("HEAD"))
	private void pryzma$onHeadClearTextureData(CallbackInfo ci) {
		PBRTextureManager.INSTANCE.unregisterVulkanAtlas((TextureAtlas) (Object) this);
	}

	@Inject(method = "cycleAnimationFrames()V", at = @At("TAIL"))
	private void pryzma$onTailCycleAnimationFrames(CallbackInfo ci) {
		if (pbrHolder != null) {
			pbrHolder.cycleAnimationFrames();
		}
	}

	@Override
	public PBRAtlasHolder getPBRHolder() {
		return pbrHolder;
	}

	@Override
	public PBRAtlasHolder getOrCreatePBRHolder() {
		if (pbrHolder == null) {
			pbrHolder = new PBRAtlasHolder();
		}
		return pbrHolder;
	}
}
