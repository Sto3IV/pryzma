package net.pryzma.shader.mixin;

import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gl.state.GlBindingCache;
import net.pryzma.shader.pipeline.WorldRenderingPipeline;
import net.pryzma.shader.uniforms.CapturedRenderingState;
import net.pryzma.shader.uniforms.SystemTimeUniforms;
import net.minecraft.util.Util;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.resources.model.ModelManager;
import org.lwjgl.opengl.GL11C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public class MixinGameRenderer {
	@Inject(method = "update", at = @At("HEAD"))
	private void pryzma$startFrame(DeltaTracker deltaTracker, CallbackInfo ci) {
		CapturedRenderingState.INSTANCE.setRealTickDelta(deltaTracker.getGameTimeDeltaPartialTick(true));
		SystemTimeUniforms.COUNTER.beginFrame();
		SystemTimeUniforms.TIMER.beginFrame(Util.getNanos());
		GlBindingCache.INSTANCE.invalidate();
	}

	@Inject(method = "<init>", at = @At("TAIL"))
	private void pryzma$logSystem(Minecraft minecraft, FirstPersonHandsAndItemsRenderer handsRenderer, ModelManager modelManager, ItemModelResolver itemModelResolver, CallbackInfo ci) {
		PryzmaShaders.logger.info("Hardware information:");
		PryzmaShaders.logger.info("CPU: " + System.getProperty("os.arch"));
		if (net.pryzma.shader.gl.PrGl.isOpenGlActive()) {
			PryzmaShaders.logger.info("GPU: " + GL11C.glGetString(GL11C.GL_RENDERER) + " (Supports OpenGL " + GL11C.glGetString(GL11C.GL_VERSION) + ")");
		} else {
			var info = com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo();
			PryzmaShaders.logger.info("GPU: " + info.name() + " (" + info.backendName() + " " + info.driverInfo() + ")");
		}
		PryzmaShaders.logger.info("OS: " + System.getProperty("os.name") + " (" + System.getProperty("os.version") + ")");
	}

	@Inject(method = "renderItemInHand", at = @At("HEAD"))
	private void pryzma$beginVanillaHandScope(CallbackInfo ci) {
		if (!PryzmaShaders.isPackInUseQuick()) {
			net.pryzma.shader.debug.PrMeshDebug.setRenderingVanillaHand(true);
		}
	}

	@Inject(method = "renderItemInHand", at = @At("RETURN"))
	private void pryzma$endVanillaHandScope(CallbackInfo ci) {
		net.pryzma.shader.debug.PrMeshDebug.setRenderingVanillaHand(false);
	}

	@Redirect(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V"))
	private void pryzma$disableVanillaHandRendering(FirstPersonHandsAndItemsRenderer instance, float frameInterp, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state) {
		if (PryzmaShaders.isPackInUseQuick()) {
			return;
		}
		instance.submitHandsWithItems(frameInterp, poseStack, submitNodeCollector, playerState, state);
	}

	@Inject(method = "renderLevel", at = @At("TAIL"))
	private void pryzma$runColorSpace(CallbackInfo ci) {
		PryzmaShaders.getPipelineManager().getPipeline().ifPresent(WorldRenderingPipeline::finalizeGameRendering);
	}

	@Inject(method = "useImprovedTransparency", at = @At("HEAD"), cancellable = true)
	private void pryzma$disableImprovedTransparency(CallbackInfoReturnable<Boolean> cir) {
		if (PryzmaShaders.isPackInUseQuick()) {
			cir.setReturnValue(false);
		}
	}
}
