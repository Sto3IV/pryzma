package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.pryzma.shader.PryzmaShaders;

/**
 * Adds {@code F3 + R} as a conflict-free debug shortcut for reloading active shaders
 * (keeping plain {@code R} completely free for JEI and other recipe mods).
 */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "handleDebugKeys", at = @At("RETURN"), cancellable = true)
    private void prReloadShadersDebugKey(KeyEvent event, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && event.key() == InputConstants.KEY_R) {
            PryzmaShaders.reloadFromDebugHotkey(this.minecraft);
            cir.setReturnValue(true);
        }
    }
}
