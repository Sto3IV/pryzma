package net.pryzma.shader.pbr.loader;

import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.NotNull;

public interface PBRTextureLoader<T> {
	void load(T texture, ResourceManager resourceManager, PBRTextureConsumer pbrTextureConsumer);

	interface PBRTextureConsumer {
		void acceptNormalTexture(@NotNull TextureHandle texture);

		void acceptSpecularTexture(@NotNull TextureHandle texture);
	}
}
