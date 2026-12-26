package net.pryzma.mixin;

import java.util.List;
import java.util.Map;

import com.mojang.datafixers.util.Pair;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.providers.GlyphProviderDefinition;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.pryzma.font.PrSystemFontDefinition;
import net.pryzma.render.PrFontUtils;

@Mixin(FontManager.class)
abstract class FontManagerMixin {
    @ModifyVariable(method = "loadResourceStack", at = @At("HEAD"), argsOnly = true)
    private static List<Resource> pryzma$filterCustomFontResources(List<Resource> resources) {
        return PrFontUtils.filterCustomFontResources(resources);
    }

    @Inject(method = "loadResourceStack", at = @At("RETURN"))
    private static void pryzma$appendSystemFont(
            List<Resource> resourceStack,
            Identifier fontName,
            CallbackInfoReturnable<List<Pair<FontManager.BuilderId, GlyphProviderDefinition.Conditional>>> cir
    ) {
        if (!Minecraft.DEFAULT_FONT.equals(fontName)) {
            return;
        }
        // FontManager reverses builderStack on apply(), so tail insertion gives the OS font top priority.
        // Tagging it UNIFORM=false lets vanilla FontSet drop it cleanly the instant Force Unicode flips on — zero fighting.
        cir.getReturnValue().add(Pair.of(
                new FontManager.BuilderId(fontName, "pryzma:system_font", 0),
                new GlyphProviderDefinition.Conditional(
                        PrSystemFontDefinition.INSTANCE,
                        new FontOption.Filter(Map.of(FontOption.UNIFORM, false))
                )
        ));
    }
}
