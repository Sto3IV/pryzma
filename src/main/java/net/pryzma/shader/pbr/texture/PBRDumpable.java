package net.pryzma.shader.pbr.texture;

import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.nio.file.Path;

public interface PBRDumpable {
	Identifier getDefaultDumpLocation();

	void dumpContents(Identifier id, Path path) throws IOException;
}
