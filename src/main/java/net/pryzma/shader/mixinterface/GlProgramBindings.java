package net.pryzma.shader.mixinterface;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;

import java.util.List;

public interface GlProgramBindings {
	void pryzma$setupBindings(List<CompiledRenderPipeline.CreateInfo.Uniform> descriptions, int pushConstantsSize);
}
