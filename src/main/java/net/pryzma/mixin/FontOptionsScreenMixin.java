package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.FontOptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;
import net.pryzma.gui.PrFontScreen;

/**
 * Adds a direct shortcut to Pryzma's system font picker inside vanilla's Font Settings screen
 * without replacing or overriding the vanilla screen itself.
 */
@Mixin(FontOptionsScreen.class)
abstract class FontOptionsScreenMixin extends OptionsSubScreen {
    FontOptionsScreenMixin(Screen lastScreen, Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("TAIL"))
    private void pryzma$addFontCustomizationShortcut(CallbackInfo ci) {
        if (this.list == null) {
            return;
        }
        // Vanilla's Font Settings screen only has two toggles; adding a single big shortcut keeps full mod compatibility.
        this.list.addBig(
                Button.builder(
                        Component.translatable("pr.options.fontCustomization"),
                        btn -> this.minecraft.gui.setScreen(new PrFontScreen(this))
                ).build()
        );
    }
}
