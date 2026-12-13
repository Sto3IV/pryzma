package net.pryzma.shader.vulkan;

import org.jetbrains.annotations.Nullable;

/**
 * Mixin duck interface attached to {@code VulkanRenderPipeline} so
 * {@code VulkanRenderPass} identifies Pryzma shader programs in O(1).
 */
public interface VulkanRenderPipelineExt {
	@Nullable
	VulkanShaderProgram pryzma$getShaderProgram();

	void pryzma$setShaderProgram(@Nullable VulkanShaderProgram program);

	boolean pryzma$isWriteAlt();

	void pryzma$setWriteAlt(boolean writeAlt);
}
