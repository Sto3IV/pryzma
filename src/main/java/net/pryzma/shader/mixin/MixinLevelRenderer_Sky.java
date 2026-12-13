package net.pryzma.shader.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.level.material.FogType;
import net.pryzma.shader.PryzmaShaders;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkyRenderer.class)
public class MixinLevelRenderer_Sky {
	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void preRenderSky(SkyRenderState state, RenderPass renderPass, Vector4f fogColor, CallbackInfo ci) {
		if (PryzmaShaders.getCurrentPack().isEmpty()) {
			Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
			if (camera.getFogType() != FogType.NONE) {
				ci.cancel();
			}
		}
	}

	@Inject(method = "renderSkyOccluder", at = @At("HEAD"), cancellable = true)
	private void pryzma$skipSkyOccluderWithShaders(CallbackInfo ci) {
		if (PryzmaShaders.isPackInUseQuick()) {
			ci.cancel();
		}
	}
}
