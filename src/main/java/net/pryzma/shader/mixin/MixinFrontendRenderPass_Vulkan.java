package net.pryzma.shader.mixin;

import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.pryzma.shader.vulkan.VulkanRenderPassExt;
import net.pryzma.shader.vulkan.VulkanRenderPipelineExt;
import net.pryzma.shader.vulkan.VulkanWorldRenderingPipeline;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;
import java.util.HashMap;

@Mixin(FrontendRenderPass.class)
public class MixinFrontendRenderPass_Vulkan {
	@Shadow
	@Final
	private RenderPassBackend backend;

	@Shadow
	@Final
	protected HashMap<String, Object> uniforms;

	@Shadow
	@Nullable
	private FrontendRenderPipeline boundPipeline;

	@Inject(method = "<init>", at = @At("TAIL"), remap = false)
	private void pryzma$attachVulkanFrontendMap(CallbackInfo ci) {
		if (this.backend instanceof VulkanRenderPassExt vkPass) {
			vkPass.pryzma$setFrontendUniforms(this.uniforms);
		}
	}

	@Inject(method = "setUniform(Ljava/lang/String;Ljava/lang/Object;)V", at = @At("TAIL"), remap = false)
	private void pryzma$onSetUniform(String name, @Nullable Object value, CallbackInfo ci) {
		if (this.backend instanceof VulkanRenderPassExt vkPass) {
			vkPass.pryzma$markDescriptorsDirty();
			if (("Sampler0".equals(name) || "u_BlockTex".equals(name)) && value instanceof TextureViewAndSampler pair) {
				VulkanWorldRenderingPipeline.setActiveAlbedoView(pair.view());
			}
		}
	}

	@Inject(method = "validateDraw", at = @At("HEAD"), cancellable = true, remap = false)
	private void pryzma$skipVanillaValidationForVulkanShaders(
		Collection<String> dynamicUniforms, boolean dynamicVertexBuffer, boolean indexed, CallbackInfo ci
	) {
		if (this.boundPipeline != null
			&& this.boundPipeline.backendRenderPipeline() instanceof VulkanRenderPipelineExt ext
			&& ext.pryzma$getShaderProgram() != null) {
			ci.cancel();
		}
	}
}
