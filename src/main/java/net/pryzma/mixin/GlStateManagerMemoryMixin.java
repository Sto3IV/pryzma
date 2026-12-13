package net.pryzma.mixin;

import java.nio.ByteBuffer;

import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.renderpearl.backend.opengl.GlStateManager;

import net.pryzma.perf.PrDebugTracker;

/**
 * GPU memory for the F3 screen: buffer and 2D texture storage allocated through GlStateManager,
 * which is every vanilla buffer and texture, the render regions and the shader render targets.
 * Render thread.
 */
@Mixin(GlStateManager.class)
abstract class GlStateManagerMemoryMixin {
    @Inject(method = "_glDeleteBuffers(I)V", at = @At("HEAD"))
    private static void prDeleteBuffer(int buffer, CallbackInfo ci) {
        PrDebugTracker.onBufferDeleted(buffer);
    }

    @Inject(method = "_deleteTexture(I)V", at = @At("HEAD"))
    private void prDeleteTexture(int texture, CallbackInfo ci) {
        PrDebugTracker.onTextureDeleted(texture);
    }
}
