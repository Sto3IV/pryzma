package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.options.controls.KeyBindsList;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.pryzma.gui.PrKeyMappings;

@Mixin(KeyBindsList.class)
public abstract class KeyBindsListMixin {
    // Must stay static: JVM 25 rejects non-static @At("HEAD") on <init> before super() finishes,
    // and Controlling subclasses KeyBindsList anyway so one hook covers both screens cleanly.
    @Inject(method = "<init>", at = @At("HEAD"))
    private static void prEnsureCategoryOrderBeforeSort(KeyBindsScreen screen, Minecraft minecraft, CallbackInfo ci) {
        PrKeyMappings.ensureSecondPosition();
    }
}
