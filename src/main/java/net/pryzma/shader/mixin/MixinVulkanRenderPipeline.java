package net.pryzma.shader.mixin;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import net.pryzma.shader.vulkan.PrVk;
import net.pryzma.shader.vulkan.VulkanRenderPipelineExt;
import net.pryzma.shader.vulkan.VulkanShaderProgram;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(VulkanRenderPipeline.class)
public class MixinVulkanRenderPipeline implements VulkanRenderPipelineExt {
	@Unique
	@Nullable
	private VulkanShaderProgram pryzma$shaderProgram;

	@Unique
	private boolean pryzma$writeAlt;

	@Redirect(
		method = "compile",
		at = @At(
			value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/VkDescriptorSetLayoutBinding;binding(I)Lorg/lwjgl/vulkan/VkDescriptorSetLayoutBinding;"
		),
		remap = false
	)
	private static VkDescriptorSetLayoutBinding pryzma$overrideStorageDescriptorType(VkDescriptorSetLayoutBinding self, int bindingIndex) {
		self.binding(bindingIndex);
		Int2IntMap overrides = PrVk.getDescriptorTypeOverrides();
		if (overrides != null && overrides.containsKey(bindingIndex)) {
			self.descriptorType(overrides.get(bindingIndex));
		}
		return self;
	}

	@Override
	public @Nullable VulkanShaderProgram pryzma$getShaderProgram() {
		return this.pryzma$shaderProgram;
	}

	@Override
	public void pryzma$setShaderProgram(@Nullable VulkanShaderProgram program) {
		this.pryzma$shaderProgram = program;
	}

	@Override
	public boolean pryzma$isWriteAlt() {
		return this.pryzma$writeAlt;
	}

	@Override
	public void pryzma$setWriteAlt(boolean writeAlt) {
		this.pryzma$writeAlt = writeAlt;
	}
}
