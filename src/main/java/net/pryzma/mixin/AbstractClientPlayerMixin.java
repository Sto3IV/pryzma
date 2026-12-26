package net.pryzma.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.PlayerSkin;
import net.pryzma.player.CapeUtils;

/**
 * Delegates cape resolution to {@link CapeUtils}: when OptiFine Capes is ON, OptiFine capes take
 * priority over vanilla capes; when OFF, vanilla Mojang capes remain untouched.
 */
@Mixin(AbstractClientPlayer.class)
abstract class AbstractClientPlayerMixin {
    @ModifyReturnValue(method = "getSkin", at = @At("RETURN"))
    private PlayerSkin prShowCapes(PlayerSkin skin) {
        return CapeUtils.patchPlayerSkin(((AbstractClientPlayer) (Object) this).getGameProfile(), skin);
    }
}
