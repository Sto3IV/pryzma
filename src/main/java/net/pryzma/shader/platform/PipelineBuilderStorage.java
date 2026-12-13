package net.pryzma.shader.platform;

import com.mojang.blaze3d.pipeline.RenderPipeline;

public interface PipelineBuilderStorage {
	void copyPipelineShaderFrom(RenderPipeline pipeline);
}
