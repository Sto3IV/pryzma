package net.pryzma.shader.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.gui.option.ShaderVideoSettings;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.debug.DebugGroupContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.text.CharacterIterator;
import java.text.StringCharacterIterator;
import java.util.List;
import java.util.Objects;

@Mixin(DebugScreenOverlay.class)
public abstract class MixinDebugScreenOverlay {
	@Unique
	private static final List<BufferPoolMXBean> pryzma$pools = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);

	@Unique
	private static final BufferPoolMXBean pryzma$directPool;

	static {
		BufferPoolMXBean found = null;

		for (BufferPoolMXBean pool : pryzma$pools) {
			if (pool.getName().equals("direct")) {
				found = pool;
				break;
			}
		}

		pryzma$directPool = Objects.requireNonNull(found);
	}

	@Unique
	private static String pryzma$humanReadableByteCountBin(long bytes) {
		long absB = bytes == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(bytes);
		if (absB < 1024) {
			return bytes + " B";
		}
		long value = absB;
		CharacterIterator ci = new StringCharacterIterator("KMGTPE");
		for (int i = 40; i >= 0 && absB > 0xfffccccccccccccL >> i; i -= 10) {
			value >>= 10;
			ci.next();
		}
		value *= Long.signum(bytes);
		return String.format("%.3f %ciB", value / 1024.0, ci.current());
	}

	@Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/debug/DebugColumn;newFrame()V", ordinal = 0))
	private void pryzma$onExtractLines(GuiGraphicsExtractor extractor, CallbackInfo ci,
									   @Local(ordinal = 0) DebugGroupContents leftPriority,
									   @Local(ordinal = 1) DebugGroupContents rightPriority) {
		List<String> right = rightPriority.lines();
		PryzmaShaders.getPipelineManager().getPipeline().ifPresent(pipeline -> pipeline.addDebugText(right));

		List<String> left = leftPriority.lines();
		left.add("[" + PryzmaShaders.MODNAME + "] Version: " + PryzmaShaders.getFormattedVersion());

		if (PryzmaShaders.getShaderConfig().areShadersEnabled()) {
			left.add("[" + PryzmaShaders.MODNAME + "] Shaderpack: " + PryzmaShaders.getCurrentPackName() + (PryzmaShaders.isFallback() ? " (fallback)" : ""));
			PryzmaShaders.getCurrentPack().ifPresent(pack -> left.add("[" + PryzmaShaders.MODNAME + "] " + pack.getProfileInfo()));
			left.add("[" + PryzmaShaders.MODNAME + "] Color space: " + ShaderVideoSettings.colorSpace.name());
		} else {
			left.add("[" + PryzmaShaders.MODNAME + "] Shaders are disabled");
		}
		left.add("Direct Buffers: +" + pryzma$humanReadableByteCountBin(pryzma$directPool.getMemoryUsed()));
	}
}
