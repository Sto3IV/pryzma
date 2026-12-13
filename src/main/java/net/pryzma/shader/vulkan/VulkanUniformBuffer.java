package net.pryzma.shader.vulkan;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import net.pryzma.shader.gl.state.ValueUpdateNotifier;
import net.pryzma.shader.gl.uniform.DynamicLocationalUniformHolder;
import net.pryzma.shader.gl.uniform.DynamicUniformHolder;
import net.pryzma.shader.gl.uniform.FloatSupplier;
import net.pryzma.shader.gl.uniform.LocationalUniformHolder;
import net.pryzma.shader.gl.uniform.Uniform;
import net.pryzma.shader.gl.uniform.UniformType;
import net.pryzma.shader.gl.uniform.UniformUpdateFrequency;
import net.pryzma.shader.parsing.VectorType;
import net.pryzma.shader.stareval.function.FunctionReturn;
import net.pryzma.shader.stareval.function.Type;
import net.pryzma.shader.uniforms.custom.CustomUniforms;
import net.pryzma.shader.uniforms.custom.cached.CachedUniform;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
import org.joml.Vector4i;
import org.lwjgl.util.spvc.Spvc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * CPU-backed std140 UBO writer implementing {@link DynamicLocationalUniformHolder} so all existing
 * Iris/Pryzma uniform providers ({@code CommonUniforms}, {@code VanillaUniforms},
 * {@code BuiltinReplacementUniforms}, {@code CustomUniforms}) populate Vulkan UBOs natively
 * without touching OpenGL.
 */
public final class VulkanUniformBuffer implements DynamicLocationalUniformHolder {
	private final VulkanUniformLayout layout;
	private final ByteBuffer cpuBuffer;
	private final List<Runnable> onceUpdaters = new ArrayList<>();
	private final List<Runnable> perTickUpdaters = new ArrayList<>();
	private final List<Runnable> perFrameUpdaters = new ArrayList<>();
	private final List<Runnable> perDrawUpdaters = new ArrayList<>();
	private final Set<String> registeredNames = new HashSet<>();
	private final List<CustomUniformBinding> customUniforms = new ArrayList<>();
	private final FunctionReturn evalScratch = new FunctionReturn();
	private final Matrix4f scratchMat4 = new Matrix4f();
	private final Matrix3f scratchMat3 = new Matrix3f();

	private boolean onceUpdated = false;
	private int lastTick = Integer.MIN_VALUE;
	private long lastFrame = Long.MIN_VALUE;

	private record CustomUniformBinding(CachedUniform uniform, VulkanUniformLayout.Member member) {
	}

	public VulkanUniformBuffer(VulkanUniformLayout layout) {
		this.layout = layout;
		int size = Math.max(16, layout.totalSize());
		this.cpuBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
		// Initialize sentinel / defaults to zero
		for (int i = 0; i < size; i++) {
			this.cpuBuffer.put(i, (byte) 0);
		}
	}

	public VulkanUniformLayout layout() {
		return layout;
	}

	public boolean isEmpty() {
		return layout.isEmpty();
	}

	public ByteBuffer cpuBuffer() {
		return cpuBuffer;
	}

	/**
	 * Applies parsed constant default initializers (from {@code uniform float x = 1.0;}).
	 */
	public void applyDefaultValue(String name, float[] values) {
		VulkanUniformLayout.Member m = layout.member(name);
		if (m == null || values == null || values.length == 0) {
			return;
		}
		if (m.wasBool() || m.baseType() == Spvc.SPVC_BASETYPE_INT32 || m.baseType() == Spvc.SPVC_BASETYPE_UINT32) {
			int count = Math.min(values.length, Math.max(1, m.vectorSize()));
			for (int i = 0; i < count; i++) {
				putIntChecked(m.offset() + i * 4, Math.round(values[i]));
			}
		} else {
			int count = Math.min(values.length, Math.max(1, m.vectorSize()));
			for (int i = 0; i < count; i++) {
				putFloatChecked(m.offset() + i * 4, values[i]);
			}
		}
	}

	/**
	 * Binds all custom uniforms declared by the shaderpack that exist in this UBO layout.
	 */
	public void bindCustomUniforms(CustomUniforms packCustomUniforms, List<CachedUniform> orderedUniforms) {
		if (packCustomUniforms == null || orderedUniforms == null) {
			return;
		}
		for (CachedUniform cu : orderedUniforms) {
			VulkanUniformLayout.Member m = layout.member(cu.getName());
			if (m != null && registeredNames.add(cu.getName())) {
				customUniforms.add(new CustomUniformBinding(cu, m));
			}
		}
	}

	public void update(long frameIndex, int tickIndex) {
		if (!onceUpdated) {
			onceUpdated = true;
			for (int i = 0; i < onceUpdaters.size(); i++) {
				onceUpdaters.get(i).run();
			}
		}
		if (tickIndex != lastTick) {
			lastTick = tickIndex;
			for (int i = 0; i < perTickUpdaters.size(); i++) {
				perTickUpdaters.get(i).run();
			}
		}
		if (frameIndex != lastFrame) {
			lastFrame = frameIndex;
			for (int i = 0; i < perFrameUpdaters.size(); i++) {
				perFrameUpdaters.get(i).run();
			}
		}
		for (int i = 0; i < perDrawUpdaters.size(); i++) {
			perDrawUpdaters.get(i).run();
		}
		for (int i = 0; i < customUniforms.size(); i++) {
			CustomUniformBinding binding = customUniforms.get(i);
			writeCustomUniform(binding.uniform, binding.member);
		}
	}

	public void forceUpdateAll() {
		for (int i = 0; i < onceUpdaters.size(); i++) {
			onceUpdaters.get(i).run();
		}
		for (int i = 0; i < perTickUpdaters.size(); i++) {
			perTickUpdaters.get(i).run();
		}
		for (int i = 0; i < perFrameUpdaters.size(); i++) {
			perFrameUpdaters.get(i).run();
		}
		for (int i = 0; i < perDrawUpdaters.size(); i++) {
			perDrawUpdaters.get(i).run();
		}
		for (int i = 0; i < customUniforms.size(); i++) {
			CustomUniformBinding binding = customUniforms.get(i);
			writeCustomUniform(binding.uniform, binding.member);
		}
	}

	public GpuBufferSlice upload(TransientMemory transientMemory) {
		cpuBuffer.position(0);
		cpuBuffer.limit(Math.max(16, layout.totalSize()));
		return transientMemory.uploadGpu(cpuBuffer, PrVk.minUniformOffsetAlignment(), com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM);
	}

	private void writeCustomUniform(CachedUniform uniform, VulkanUniformLayout.Member m) {
		uniform.writeTo(evalScratch);
		Type type = uniform.getType();
		if (type.equals(Type.Boolean)) {
			writeBool(m, evalScratch.booleanReturn);
		} else if (type.equals(Type.Int)) {
			writeInt(m, evalScratch.intReturn);
		} else if (type.equals(Type.Float)) {
			writeFloat(m, evalScratch.floatReturn);
		} else if (type.equals(VectorType.VEC2) && evalScratch.objectReturn instanceof Vector2f v) {
			writeVec2f(m, v);
		} else if (type.equals(VectorType.VEC3) && evalScratch.objectReturn instanceof Vector3f v) {
			writeVec3f(m, v);
		} else if (type.equals(VectorType.VEC4) && evalScratch.objectReturn instanceof Vector4f v) {
			writeVec4f(m, v);
		}
	}

	// --- Direct typed write helpers (respecting reflected std140 baseType & strides) ---

	public void writeFloat(VulkanUniformLayout.Member m, float value) {
		if (m.wasBool()) {
			putIntChecked(m.offset(), value != 0.0f ? 1 : 0);
		} else if (m.baseType() == Spvc.SPVC_BASETYPE_INT32 || m.baseType() == Spvc.SPVC_BASETYPE_UINT32) {
			putIntChecked(m.offset(), (int) value);
		} else {
			putFloatChecked(m.offset(), value);
		}
	}

	public void writeInt(VulkanUniformLayout.Member m, int value) {
		if (m.wasBool()) {
			putIntChecked(m.offset(), value != 0 ? 1 : 0);
		} else if (m.baseType() == Spvc.SPVC_BASETYPE_FP32) {
			putFloatChecked(m.offset(), (float) value);
		} else {
			putIntChecked(m.offset(), value);
		}
	}

	public void writeBool(VulkanUniformLayout.Member m, boolean value) {
		if (m.baseType() == Spvc.SPVC_BASETYPE_FP32) {
			putFloatChecked(m.offset(), value ? 1.0f : 0.0f);
		} else {
			putIntChecked(m.offset(), value ? 1 : 0);
		}
	}

	public void writeVec2f(VulkanUniformLayout.Member m, Vector2f v) {
		if (v == null) return;
		if (m.baseType() == Spvc.SPVC_BASETYPE_INT32 || m.baseType() == Spvc.SPVC_BASETYPE_UINT32) {
			putIntChecked(m.offset(), (int) v.x);
			putIntChecked(m.offset() + 4, (int) v.y);
		} else {
			putFloatChecked(m.offset(), v.x);
			putFloatChecked(m.offset() + 4, v.y);
		}
	}

	public void writeVec2i(VulkanUniformLayout.Member m, Vector2i v) {
		if (v == null) return;
		if (m.baseType() == Spvc.SPVC_BASETYPE_FP32) {
			putFloatChecked(m.offset(), v.x);
			putFloatChecked(m.offset() + 4, v.y);
		} else {
			putIntChecked(m.offset(), v.x);
			putIntChecked(m.offset() + 4, v.y);
		}
	}

	public void writeVec3f(VulkanUniformLayout.Member m, Vector3f v) {
		if (v == null) return;
		if (m.baseType() == Spvc.SPVC_BASETYPE_INT32 || m.baseType() == Spvc.SPVC_BASETYPE_UINT32) {
			putIntChecked(m.offset(), (int) v.x);
			putIntChecked(m.offset() + 4, (int) v.y);
			putIntChecked(m.offset() + 8, (int) v.z);
		} else {
			putFloatChecked(m.offset(), v.x);
			putFloatChecked(m.offset() + 4, v.y);
			putFloatChecked(m.offset() + 8, v.z);
		}
	}

	public void writeVec3i(VulkanUniformLayout.Member m, Vector3i v) {
		if (v == null) return;
		if (m.baseType() == Spvc.SPVC_BASETYPE_FP32) {
			putFloatChecked(m.offset(), v.x);
			putFloatChecked(m.offset() + 4, v.y);
			putFloatChecked(m.offset() + 8, v.z);
		} else {
			putIntChecked(m.offset(), v.x);
			putIntChecked(m.offset() + 4, v.y);
			putIntChecked(m.offset() + 8, v.z);
		}
	}

	public void writeVec4f(VulkanUniformLayout.Member m, Vector4f v) {
		if (v == null) return;
		putFloatChecked(m.offset(), v.x);
		if (m.vectorSize() >= 2) putFloatChecked(m.offset() + 4, v.y);
		if (m.vectorSize() >= 3) putFloatChecked(m.offset() + 8, v.z);
		if (m.vectorSize() >= 4) putFloatChecked(m.offset() + 12, v.w);
	}

	public void writeVec4i(VulkanUniformLayout.Member m, Vector4i v) {
		if (v == null) return;
		if (m.baseType() == Spvc.SPVC_BASETYPE_FP32) {
			putFloatChecked(m.offset(), v.x);
			if (m.vectorSize() >= 2) putFloatChecked(m.offset() + 4, v.y);
			if (m.vectorSize() >= 3) putFloatChecked(m.offset() + 8, v.z);
			if (m.vectorSize() >= 4) putFloatChecked(m.offset() + 12, v.w);
		} else {
			putIntChecked(m.offset(), v.x);
			if (m.vectorSize() >= 2) putIntChecked(m.offset() + 4, v.y);
			if (m.vectorSize() >= 3) putIntChecked(m.offset() + 8, v.z);
			if (m.vectorSize() >= 4) putIntChecked(m.offset() + 12, v.w);
		}
	}

	public void writeVec4fArray(VulkanUniformLayout.Member m, float[] arr) {
		if (arr == null || arr.length == 0) return;
		int count = Math.min(arr.length, Math.max(1, m.vectorSize()));
		for (int i = 0; i < count; i++) {
			putFloatChecked(m.offset() + i * 4, arr[i]);
		}
	}

	public void writeMatrix4f(VulkanUniformLayout.Member m, Matrix4fc mat) {
		if (mat == null) return;
		int stride = m.matrixStride() > 0 ? m.matrixStride() : 16;
		int cols = m.columns() > 0 ? m.columns() : 4;
		int rows = m.vectorSize() > 0 ? m.vectorSize() : 4;
		if (cols == 4 && rows == 4 && stride == 16 && m.offset() + 64 <= cpuBuffer.capacity()) {
			mat.get(m.offset(), cpuBuffer);
			return;
		}
		// General column-major write (also cleanly handles mat3 uniform populated from Matrix4fc)
		int base = m.offset();
		for (int c = 0; c < Math.min(cols, 4); c++) {
			int colBase = base + c * stride;
			for (int r = 0; r < Math.min(rows, 4); r++) {
				putFloatChecked(colBase + r * 4, mat.get(c, r));
			}
		}
	}

	public void writeMatrix3f(VulkanUniformLayout.Member m, Matrix3f mat) {
		if (mat == null) return;
		int stride = m.matrixStride() > 0 ? m.matrixStride() : 16;
		int base = m.offset();
		for (int c = 0; c < 3; c++) {
			int colBase = base + c * stride;
			putFloatChecked(colBase, mat.get(c, 0));
			putFloatChecked(colBase + 4, mat.get(c, 1));
			putFloatChecked(colBase + 8, mat.get(c, 2));
		}
	}

	public void writeFloatArrayMatrix(VulkanUniformLayout.Member m, float[] arr) {
		if (arr == null || arr.length < 16) return;
		scratchMat4.set(arr);
		writeMatrix4f(m, scratchMat4);
	}

	private void putFloatChecked(int offset, float value) {
		if (offset >= 0 && offset + 4 <= cpuBuffer.capacity()) {
			cpuBuffer.putFloat(offset, value);
		}
	}

	private void putIntChecked(int offset, int value) {
		if (offset >= 0 && offset + 4 <= cpuBuffer.capacity()) {
			cpuBuffer.putInt(offset, value);
		}
	}

	private void addUpdater(UniformUpdateFrequency freq, Runnable updater) {
		switch (freq) {
			case ONCE -> onceUpdaters.add(updater);
			case PER_TICK -> perTickUpdaters.add(updater);
			case PER_FRAME -> perFrameUpdaters.add(updater);
			case CUSTOM -> perDrawUpdaters.add(updater);
		}
	}

	private VulkanUniformLayout.Member resolveForRegister(String name) {
		VulkanUniformLayout.Member m = layout.member(name);
		if (m == null || !registeredNames.add(name)) {
			return null;
		}
		return m;
	}

	// --- LocationalUniformHolder / DynamicLocationalUniformHolder implementation ---

	@Override
	public OptionalInt location(String name, UniformType type) {
		VulkanUniformLayout.Member m = layout.member(name);
		return m != null ? OptionalInt.of(m.offset()) : OptionalInt.empty();
	}

	@Override
	public LocationalUniformHolder addUniform(UniformUpdateFrequency updateFrequency, Uniform uniform) {
		// Legacy GL Uniform objects call GL20C; Vulkan overrides all typed registration methods directly.
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder addDynamicUniform(Uniform uniform, ValueUpdateNotifier notifier) {
		return this;
	}

	@Override
	public LocationalUniformHolder externallyManagedUniform(String name, UniformType type) {
		registeredNames.add(name);
		return this;
	}

	@Override
	public LocationalUniformHolder uniform1f(UniformUpdateFrequency freq, String name, FloatSupplier value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeFloat(m, value.getAsFloat()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform1f(UniformUpdateFrequency freq, String name, IntSupplier value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeFloat(m, (float) value.getAsInt()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform1f(UniformUpdateFrequency freq, String name, DoubleSupplier value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeFloat(m, (float) value.getAsDouble()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform1i(UniformUpdateFrequency freq, String name, IntSupplier value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeInt(m, value.getAsInt()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform1b(UniformUpdateFrequency freq, String name, BooleanSupplier value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeBool(m, value.getAsBoolean()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform2f(UniformUpdateFrequency freq, String name, Supplier<Vector2f> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec2f(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform2i(UniformUpdateFrequency freq, String name, Supplier<Vector2i> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec2i(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform3f(UniformUpdateFrequency freq, String name, Supplier<Vector3f> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec3f(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform3i(UniformUpdateFrequency freq, String name, Supplier<Vector3i> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec3i(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniformTruncated3f(UniformUpdateFrequency freq, String name, Supplier<Vector4f> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) {
			Vector3f tmp = new Vector3f();
			addUpdater(freq, () -> {
				Vector4f v = value.get();
				if (v != null) {
					tmp.set(v.x, v.y, v.z);
					writeVec3f(m, tmp);
				}
			});
		}
		return this;
	}

	@Override
	public LocationalUniformHolder uniform3d(UniformUpdateFrequency freq, String name, Supplier<Vector3d> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) {
			Vector3f tmp = new Vector3f();
			addUpdater(freq, () -> {
				Vector3d v = value.get();
				if (v != null) {
					tmp.set((float) v.x, (float) v.y, (float) v.z);
					writeVec3f(m, tmp);
				}
			});
		}
		return this;
	}

	@Override
	public LocationalUniformHolder uniform4f(UniformUpdateFrequency freq, String name, Supplier<Vector4f> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec4f(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniform4fArray(UniformUpdateFrequency freq, String name, Supplier<float[]> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeVec4fArray(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniformMatrix(UniformUpdateFrequency freq, String name, Supplier<Matrix4fc> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeMatrix4f(m, value.get()));
		return this;
	}

	@Override
	public LocationalUniformHolder uniformMatrixFromArray(UniformUpdateFrequency freq, String name, Supplier<float[]> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeFloatArrayMatrix(m, value.get()));
		return this;
	}

	// --- DynamicUniformHolder overloads (evaluated per draw before upload) ---

	@Override
	public DynamicLocationalUniformHolder uniform1f(String name, FloatSupplier value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeFloat(m, value.getAsFloat()));
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder uniform1f(String name, IntSupplier value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeFloat(m, (float) value.getAsInt()));
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder uniform1f(String name, DoubleSupplier value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeFloat(m, (float) value.getAsDouble()));
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder uniform1i(String name, IntSupplier value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeInt(m, value.getAsInt()));
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder uniform2f(String name, Supplier<Vector2f> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec2f(m, value.get()));
		return this;
	}

	@Override
	public DynamicLocationalUniformHolder uniform2i(String name, Supplier<Vector2i> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec2i(m, value.get()));
		return this;
	}

	@Override
	public DynamicUniformHolder uniform3f(String name, Supplier<Vector3f> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec3f(m, value.get()));
		return this;
	}

	@Override
	public DynamicUniformHolder uniform4f(String name, Supplier<Vector4f> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec4f(m, value.get()));
		return this;
	}

	@Override
	public DynamicUniformHolder uniform4fArray(String name, Supplier<float[]> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec4fArray(m, value.get()));
		return this;
	}

	@Override
	public DynamicUniformHolder uniform4i(String name, Supplier<Vector4i> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeVec4i(m, value.get()));
		return this;
	}

	@Override
	public DynamicUniformHolder uniformMatrix(String name, Supplier<Matrix4fc> value, ValueUpdateNotifier notifier) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) perDrawUpdaters.add(() -> writeMatrix4f(m, value.get()));
		return this;
	}

	/**
	 * Convenience method to write a {@link Matrix3f} (e.g. {@code iris_NormalMat}) directly if present.
	 */
	public void uniformMatrix3(UniformUpdateFrequency freq, String name, Supplier<Matrix3f> value) {
		VulkanUniformLayout.Member m = resolveForRegister(name);
		if (m != null) addUpdater(freq, () -> writeMatrix3f(m, value.get()));
	}
}
