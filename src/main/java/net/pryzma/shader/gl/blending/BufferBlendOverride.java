package net.pryzma.shader.gl.blending;

public class BufferBlendOverride {
	private final int drawBuffer;
	private final BlendMode blendMode;

	public BufferBlendOverride(int drawBuffer, BlendMode blendMode) {
		this.drawBuffer = drawBuffer;
		this.blendMode = blendMode;
	}

	public int getDrawBuffer() {
		return this.drawBuffer;
	}

	public BlendMode getBlendMode() {
		return this.blendMode;
	}

	public void apply() {
		BlendModeStorage.overrideBufferBlend(this.drawBuffer, this.blendMode);
	}
}
