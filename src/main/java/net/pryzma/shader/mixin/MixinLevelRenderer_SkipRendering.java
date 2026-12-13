package net.pryzma.shader.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.LevelRenderer;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.pipeline.ShadedWorldRenderingPipeline;

@Mixin(LevelRenderer.class)
public class MixinLevelRenderer_SkipRendering {
	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void pryzma$skipAllRendering(CallbackInfo ci) {
		var p = PryzmaShaders.getPipelineManager().getPipelineNullable();
		if ((p instanceof ShadedWorldRenderingPipeline sp && sp.skipAllRendering())
			|| (p instanceof net.pryzma.shader.vulkan.VulkanWorldRenderingPipeline vp && vp.skipAllRendering())) {
			ci.cancel();
		}
	}
}
