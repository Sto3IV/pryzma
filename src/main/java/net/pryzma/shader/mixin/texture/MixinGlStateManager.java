package net.pryzma.shader.mixin.texture;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import net.pryzma.shader.gl.ShaderRenderSystem;
import net.pryzma.shader.pbr.TextureInfoCache;
import net.pryzma.shader.pbr.TextureTracker;
import net.pryzma.shader.pbr.texture.PBRTextureManager;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

@Mixin(GlStateManager.class)
public class MixinGlStateManager {
	@Shadow
	public int activeTexture;

	@Inject(method = "_bindTexture(I)V", at = @At("HEAD"), remap = false)
	private void pryzma$resyncDesyncedTexture(int texture, CallbackInfo ci) {
		if (ShaderRenderSystem.consumeDesyncedTextureUnit(this.activeTexture)) {
			GL33C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
		}
	}

	@Inject(method = "_deleteTexture(I)V", at = @At("TAIL"), remap = false)
	private void pryzma$onDeleteTexture(int id, CallbackInfo ci) {
		pryzma$onDeleteTexture(id);
	}

	@Unique
	private static void pryzma$onDeleteTexture(int id) {
		TextureTracker.INSTANCE.onDeleteTexture(id);
		TextureInfoCache.INSTANCE.onDeleteTexture(id);
		PBRTextureManager.INSTANCE.onDeleteTexture(id);
	}
}
