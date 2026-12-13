package net.pryzma.shader.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Raises RenderPearl's soft 4-color-attachment cap in {@code RenderPassLayout.Builder.Subpass}
 * to 16 so multi-MRT Iris/OptiFine shaderpacks (which write up to 8 simultaneous {@code colortex}
 * targets per pass) can construct layouts without throwing.
 */
@Mixin(targets = "com.mojang.renderpearl.api.pipeline.RenderPassLayout$Builder$Subpass")
public class MixinRenderPassLayoutSubpass {
	@ModifyConstant(
		method = "withColorAttachment(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Builder$Attachment;I)Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Builder$Subpass;",
		constant = @Constant(intValue = 4),
		remap = false
	)
	private int pryzma$raiseMaxColorAttachments(int original) {
		return 16;
	}
}
