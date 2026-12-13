package net.pryzma.shader.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import net.pryzma.shader.vulkan.VulkanRenderPipelineExt;
import net.pryzma.shader.vulkan.VulkanShaderProgram;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(VulkanRenderPipeline.class)
public class MixinVulkanRenderPipeline implements VulkanRenderPipelineExt {
	@Unique
	@Nullable
	private VulkanShaderProgram pryzma$shaderProgram;

	@Unique
	private boolean pryzma$writeAlt;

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
