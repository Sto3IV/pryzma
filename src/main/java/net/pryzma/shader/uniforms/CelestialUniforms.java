package net.pryzma.shader.uniforms;

import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.EndFlashState;
import net.pryzma.shader.gl.uniform.UniformHolder;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.Objects;

import static net.pryzma.shader.gl.uniform.UniformUpdateFrequency.PER_FRAME;

/**
 * @see <a href="Shader uniform documentation (celestial-bodies)">Uniforms: Celestial bodies</a>
 */
public final class CelestialUniforms {
	private final float sunPathRotation;
	private final boolean endFlashShadows;

	public CelestialUniforms(float sunPathRotation) {
		this(sunPathRotation, false);
	}

	public CelestialUniforms(float sunPathRotation, boolean endFlashShadows) {
		this.sunPathRotation = sunPathRotation;
		this.endFlashShadows = endFlashShadows;
	}

	public static float getSunAngle() {
		float skyAngle = getSkyAngle();

		if (skyAngle < 0.75F) {
			return skyAngle + 0.25F;
		} else {
			return skyAngle - 0.75F;
		}
	}

	private static float getShadowAngle() {
		float shadowAngle = getSunAngle();

		if (!isDay()) {
			shadowAngle -= 0.5F;
		}

		return shadowAngle;
	}

	private static Vector4f getUpPosition() {
		Vector4f upVector = new Vector4f(0.0F, 100.0F, 0.0F, 0.0F);

		// Get the current GBuffer model view matrix, since that is the basis of the celestial model view matrix
		Matrix4f preCelestial = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());

		// Apply the fixed -90.0F degrees rotation to mirror the same transformation in renderSky.
		// But, notably, skip the rotation by the skyAngle.
		preCelestial.rotate(Axis.YP.rotationDegrees(-90.0F));

		// Use this matrix to transform the vector.
		upVector = preCelestial.transform(upVector);

		return upVector;
	}

	public static boolean isDay() {
		// Determine whether it is day or night based on the sky angle.
		//
		// World#isDay appears to do some nontrivial calculations that appear to not entirely work for us here.
		return getSunAngle() <= 0.5;
	}

	private static ClientLevel getWorld() {
		return Objects.requireNonNull(Minecraft.getInstance().level);
	}

	private static float getSkyAngle() {
		long time = getWorld().getDefaultClockTime();
		float partialTick = CapturedRenderingState.INSTANCE.getTickDelta();
		double d = (double)(time % 24000L) / 24000.0 - 0.25 + (double) partialTick / 24000.0;
		if (d < 0.0) d += 1.0;
		if (d > 1.0) d -= 1.0;
		double e = 0.5 - Math.cos(d * Math.PI) / 2.0;
		return (float) (d * 2.0 + e) / 3.0F;
	}

	public void addCelestialUniforms(UniformHolder uniforms) {
		uniforms
			.uniform1f(PER_FRAME, "sunAngle", CelestialUniforms::getSunAngle)
			.uniformTruncated3f(PER_FRAME, "sunPosition", this::getSunPosition)
			.uniformTruncated3f(PER_FRAME, "moonPosition", this::getMoonPosition)
			.uniform1f(PER_FRAME, "shadowAngle", CelestialUniforms::getShadowAngle)
			.uniformTruncated3f(PER_FRAME, "shadowLightPosition", this::getShadowLightPosition)
			.uniformTruncated3f(PER_FRAME, "upPosition", CelestialUniforms::getUpPosition)
			.uniform1f(PER_FRAME, "endFlashIntensity", CelestialUniforms::getEndFlashIntensity)
			.uniformTruncated3f(PER_FRAME, "endFlashPosition", CelestialUniforms::getEndFlashPosition);
	}

	public static float getEndFlashIntensity() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || Minecraft.getInstance().options.hideLightningFlash().get()) {
			return 0.0F;
		}
		EndFlashState state = level.endFlashState();
		if (state == null) {
			return 0.0F;
		}
		return state.getIntensity(CapturedRenderingState.INSTANCE.getTickDelta());
	}

	public static Vector4f getEndFlashPosition() {
		ClientLevel level = Minecraft.getInstance().level;
		EndFlashState state = level != null ? level.endFlashState() : null;
		float xAngle = state != null ? state.getXAngle() : 0.0F;
		float yAngle = state != null ? state.getYAngle() : 0.0F;

		Vector4f position = new Vector4f(0.0F, 100.0F, 0.0F, 0.0F);
		Matrix4f celestial = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());
		celestial.rotate(Axis.YP.rotationDegrees(180.0F - yAngle));
		celestial.rotate(Axis.XP.rotationDegrees(-90.0F - xAngle));
		return celestial.transform(position);
	}

	public static Vector4f getEndFlashPositionInWorldSpace() {
		ClientLevel level = Minecraft.getInstance().level;
		EndFlashState state = level != null ? level.endFlashState() : null;
		float xAngle = state != null ? state.getXAngle() : 0.0F;
		float yAngle = state != null ? state.getYAngle() : 0.0F;

		Vector4f position = new Vector4f(0.0F, 100.0F, 0.0F, 0.0F);
		Matrix4f celestial = new Matrix4f();
		celestial.rotate(Axis.YP.rotationDegrees(180.0F - yAngle));
		celestial.rotate(Axis.XP.rotationDegrees(-90.0F - xAngle));
		return celestial.transform(position);
	}

	private boolean hasEndFlashShadows() {
		if (!endFlashShadows) {
			return false;
		}
		ClientLevel level = Minecraft.getInstance().level;
		return level != null && level.endFlashState() != null;
	}

	private Vector4f getSunPosition() {
		return getCelestialPosition(100.0F);
	}

	private Vector4f getMoonPosition() {
		return getCelestialPosition(-100.0F);
	}

	public Vector4f getShadowLightPosition() {
		if (hasEndFlashShadows()) {
			return getEndFlashPosition();
		}
		return isDay() ? getSunPosition() : getMoonPosition();
	}

	public Vector4f getShadowLightPositionInWorldSpace() {
		if (hasEndFlashShadows()) {
			return getEndFlashPositionInWorldSpace();
		}
		return isDay() ? getCelestialPositionInWorldSpace(100.0F) : getCelestialPositionInWorldSpace(-100.0F);
	}

	private Vector4f getCelestialPositionInWorldSpace(float y) {
		Vector4f position = new Vector4f(0.0F, y, 0.0F, 0.0F);

		// TODO: Deduplicate / remove this function.
		Matrix4f celestial = new Matrix4f();
		celestial.identity();

		// This is the same transformation applied by renderSky, however, it's been moved to here.
		// This is because we need the result of it before it's actually performed in vanilla.
		celestial.rotate(Axis.YP.rotationDegrees(-90.0F));
		celestial.rotate(Axis.ZP.rotationDegrees(sunPathRotation));
		celestial.rotate(Axis.XP.rotationDegrees(getSkyAngle() * 360.0F));

		celestial.transform(position);

		return position;
	}

	private Vector4f getCelestialPosition(float y) {
		Vector4f position = new Vector4f(0.0F, y, 0.0F, 0.0F);

		Matrix4f celestial = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());

		// This is the same transformation applied by renderSky, however, it's been moved to here.
		// This is because we need the result of it before it's actually performed in vanilla.
		celestial.rotate(Axis.YP.rotationDegrees(-90.0F));
		celestial.rotate(Axis.ZP.rotationDegrees(sunPathRotation));
		celestial.rotate(Axis.XP.rotationDegrees(getSkyAngle() * 360.0F));

		position = celestial.transform(position);

		return position;
	}
}
