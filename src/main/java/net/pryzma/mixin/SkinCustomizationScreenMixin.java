package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.SkinCustomizationScreen;
import net.minecraft.network.chat.Component;
import net.pryzma.gui.PrCapeScreen;

@Mixin(SkinCustomizationScreen.class)
public abstract class SkinCustomizationScreenMixin extends OptionsSubScreen {
    protected SkinCustomizationScreenMixin(Screen lastScreen, Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("TAIL"))
    private void prAddCapeButton(CallbackInfo ci) {
        // Using OptionsList.addBig keeps the button cleanly aligned and scrollable at every GUI scale.
        if (this.list != null) {
            this.list.addBig(Button.builder(
                    Component.translatable("pr.options.skinCustomisation.ofCape"),
                    btn -> this.minecraft.gui.setScreen(new PrCapeScreen(this)))
                    .build());
        }
    }
}
