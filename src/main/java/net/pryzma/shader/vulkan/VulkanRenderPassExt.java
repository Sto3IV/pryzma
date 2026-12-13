package net.pryzma.shader.vulkan;

import com.google.common.collect.ImmutableSet;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Mixin duck interface attached to {@code VulkanRenderPass} so
 * {@code FrontendRenderPass} shares its live uniform/sampler map
 * and fullscreen renderers pass their exact {@code BufferFlipper} snapshots.
 */
public interface VulkanRenderPassExt {
	void pryzma$setFrontendUniforms(Map<String, Object> frontendUniforms);

	void pryzma$markDescriptorsDirty();

	void pryzma$setFullscreenContext(@Nullable ImmutableSet<Integer> colorFlipped, @Nullable ImmutableSet<Integer> shadowFlipped);
}
