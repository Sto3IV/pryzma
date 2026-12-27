package net.pryzma.mixin;

import org.lwjgl.sdl.SDLVideo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;

/**
 * Preserves the player's saved windowed position and dimensions across Borderless &lt;-&gt; Exclusive Fullscreen
 * transitions and releases any bound SDL exclusive display mode when returning to Bordered windowed mode.
 */
@Mixin(Window.class)
abstract class WindowFullscreenMixin {
    @Shadow
    @Final
    private long handle;

    @Shadow
    private boolean fullscreen;

    @Shadow
    private boolean fullscreenRequested;

    // Windows SDL3 drops borderlessFullscreen and puts window borders back BEFORE SDL_SetWindowFullscreen(true)
    // actually fires, so the synchronous resize event happily overwrote our 960x540 window bounds with 3840x2160
    // and trapped Bordered mode at 4K desktop size. Watching that single boolean guard restore 960x540 to the pixel felt incredible.
    @WrapOperation(method = {"onMove", "onResize"}, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;isWindowFullscreen()Z"))
    private boolean prPreserveWindowedBoundsDuringTransition(Window instance, Operation<Boolean> original) {
        return this.fullscreen || this.fullscreenRequested || original.call(instance);
    }

    @Inject(method = "applyWindowed", at = @At("HEAD"))
    private void prReleaseExclusiveDisplayMode(CallbackInfoReturnable<Boolean> cir) {
        SDLVideo.SDL_SetWindowFullscreenMode(this.handle, null);
    }
}
