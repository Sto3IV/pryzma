package net.pryzma.shader.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.util.Mth;
import net.pryzma.shader.PryzmaShaders;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Moves view bobbing, hurt tilt, and portal/nausea distortion from the projection matrix
 * into {@link CameraRenderState#viewRotationMatrix} whenever a shaderpack is active.
 * <p>
 * In MC 26.3, {@link GameRenderer#renderLevel()} multiplies these effects into a local copy of
 * {@code cameraRenderState.projectionMatrix} passed to {@code RenderSystem.setProjectionMatrix},
 * leaving {@code cameraRenderState.projectionMatrix} and {@code viewRotationMatrix} untouched.
 * Without this mixin, vanilla chunks bob via the Projection UBO while Farlands LODs, TAA
 * reprojection, and composite passes read the un-bobbed captured matrices, causing the foreground
 * terrain to jitter independently from distant terrain and post-processing.
 */
@Mixin(GameRenderer.class)
public abstract class MixinModelViewBobbing {
	@Shadow
	@Final
	private GameRenderState gameRenderState;

	@Unique
	private Matrix4f pryzma$savedViewRotation;

	@Shadow
	protected abstract void bobView(CameraRenderState camera, PoseStack stack);

	@Shadow
	protected abstract void bobHurt(CameraRenderState camera, PoseStack stack);

	@WrapOperation(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
		),
		require = 1
	)
	private GpuBufferSlice pryzma$moveBobbingToModelView(
		ProjectionMatrixBuffer buffer,
		Matrix4f projectionMatrix,
		Operation<GpuBufferSlice> original
	) {
		if (!PryzmaShaders.isPackInUseQuick()) {
			this.pryzma$savedViewRotation = null;
			return original.call(buffer, projectionMatrix);
		}

		CameraRenderState camera = this.gameRenderState.levelRenderState.cameraRenderState;
		OptionsRenderState options = this.gameRenderState.optionsRenderState;
		PlayerRenderState player = this.gameRenderState.levelRenderState.playerRenderState;

		PoseStack stack = new PoseStack();
		this.bobHurt(camera, stack);
		if (options.bobView) {
			this.bobView(camera, stack);
		}

		Matrix4f effect = new Matrix4f(stack.last().pose());
		float screenEffectScale = options.screenEffectScale;
		float intensity = Math.max(player.portalEffectIntensity, player.nauseaEffectIntensity) * screenEffectScale * screenEffectScale;
		if (intensity > 0.0F) {
			float scale = 5.0F / (intensity * intensity + 5.0F) - intensity * 0.04F;
			scale *= scale;
			Vector3f axis = new Vector3f(0.0F, Mth.SQRT_OF_TWO / 2.0F, Mth.SQRT_OF_TWO / 2.0F);
			float angle = player.spinningEffectAngle * (float) (Math.PI / 180.0);
			effect.rotate(angle, axis);
			effect.scale(1.0F / scale, 1.0F, 1.0F);
			effect.rotate(-angle, axis);
		}

		this.pryzma$savedViewRotation = new Matrix4f(camera.viewRotationMatrix);
		camera.viewRotationMatrix.set(effect.mul(camera.viewRotationMatrix));

		return original.call(buffer, camera.projectionMatrix);
	}

	@WrapOperation(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"
		),
		require = 1
	)
	private void pryzma$restoreViewRotationAfterLevel(
		LevelRenderer instance,
		GraphicsResourceAllocator allocator,
		boolean shouldRenderBlockOutline,
		CameraRenderState cameraRenderState,
		GpuBufferSlice fogBuffer,
		Vector4f clearColor,
		boolean renderSky,
		boolean hasPostEffects,
		Operation<Void> original
	) {
		try {
			original.call(instance, allocator, shouldRenderBlockOutline, cameraRenderState, fogBuffer, clearColor, renderSky, hasPostEffects);
		} finally {
			if (this.pryzma$savedViewRotation != null) {
				cameraRenderState.viewRotationMatrix.set(this.pryzma$savedViewRotation);
				this.pryzma$savedViewRotation = null;
			}
		}
	}
}
