package net.pryzma.shader.pipeline.transform.parameter;

import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.pryzma.shader.gl.texture.TextureType;
import net.pryzma.shader.helpers.Tri;
import net.pryzma.shader.pipeline.transform.Patch;
import net.pryzma.shader.shaderpack.texture.TextureStage;

import java.util.Objects;
import java.util.Set;

public class DHParameters extends Parameters {
	public final boolean gbufferFallback;
	public final boolean hasInterStage;

	public DHParameters(Patch patch, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap) {
		this(patch, textureMap, Set.of(), false, false);
	}

	public DHParameters(Patch patch, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap, Set<String> textureOverrides) {
		this(patch, textureMap, textureOverrides, false, false);
	}

	public DHParameters(
		Patch patch,
		Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
		Set<String> textureOverrides,
		boolean gbufferFallback,
		boolean hasInterStage
	) {
		super(patch, textureMap, textureOverrides);
		this.gbufferFallback = gbufferFallback;
		this.hasInterStage = hasInterStage;
	}

	@Override
	public TextureStage getTextureStage() {
		return TextureStage.GBUFFERS_AND_SHADOW;
	}

	@Override
	public int hashCode() {
		final int prime = 31;
		int result = super.hashCode();
		result = prime * result + Boolean.hashCode(gbufferFallback);
		result = prime * result + Boolean.hashCode(hasInterStage);
		return result;
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj)
			return true;
		if (!super.equals(obj))
			return false;
		if (getClass() != obj.getClass())
			return false;
		DHParameters other = (DHParameters) obj;
		return gbufferFallback == other.gbufferFallback && hasInterStage == other.hasInterStage;
	}
}
