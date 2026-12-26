package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;

@Mixin(HeaderAndFooterLayout.class)
public interface HeaderAndFooterLayoutAccessor {
    @Accessor("headerFrame")
    FrameLayout prGetHeaderFrame();

    @Accessor("contentsFrame")
    FrameLayout prGetContentsFrame();

    @Accessor("footerFrame")
    FrameLayout prGetFooterFrame();
}
