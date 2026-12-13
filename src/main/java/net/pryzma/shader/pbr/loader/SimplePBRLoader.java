package net.pryzma.shader.pbr.loader;

import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureProvider2d;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.pryzma.shader.pbr.texture.PBRType;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

public class SimplePBRLoader implements PBRTextureLoader<Identifier> {
	@Override
	public void load(Identifier location, ResourceManager resourceManager, PBRTextureConsumer pbrTextureConsumer) {
		TextureHandle normalTexture = createPBRTexture(location, resourceManager, PBRType.NORMAL);
		TextureHandle specularTexture = createPBRTexture(location, resourceManager, PBRType.SPECULAR);

		if (normalTexture != null) {
			pbrTextureConsumer.acceptNormalTexture(normalTexture);
		}
		if (specularTexture != null) {
			pbrTextureConsumer.acceptSpecularTexture(specularTexture);
		}
	}

	@Nullable
	protected TextureHandle createPBRTexture(Identifier imageLocation, ResourceManager resourceManager, PBRType pbrType) {
		Identifier pbrImageLocation = imageLocation.withPath(pbrType::appendSuffix);
		try (TextureContents contents = TextureProvider2d.INSTANCE.prepareState(resourceManager, pbrImageLocation)) {
			return TextureProvider2d.INSTANCE.createTexture(contents, pbrImageLocation);
		} catch (IOException e) {
			return null;
		}
	}
}
