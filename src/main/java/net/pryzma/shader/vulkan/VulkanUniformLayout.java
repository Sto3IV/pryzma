package net.pryzma.shader.vulkan;

import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable std140 layout of the unified per-program {@code PryzmaPackUniforms} UBO block,
 * populated directly from SPIRV-Cross ({@code Spvc}) reflection of the compiled SPIR-V binary.
 */
public final class VulkanUniformLayout {
	public static final String BLOCK_NAME = "PryzmaPackUniforms";
	public static final String INSTANCE_NAME = "_pryzma_u";
	public static final VulkanUniformLayout EMPTY = new VulkanUniformLayout(0, Map.of());

	public record Member(
		String name,
		int offset,
		int size,
		int baseType,
		int vectorSize,
		int columns,
		int matrixStride,
		int arrayLength,
		int arrayStride,
		boolean wasBool
	) {
	}

	private final int totalSize;
	private final Map<String, Member> members;

	public VulkanUniformLayout(int totalSize, Map<String, Member> members) {
		this.totalSize = align16(totalSize);
		this.members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
	}

	private static int align16(int size) {
		if (size <= 0) {
			return 0;
		}
		return (size + 15) & ~15;
	}

	public boolean isEmpty() {
		return totalSize == 0 || members.isEmpty();
	}

	public int totalSize() {
		return totalSize;
	}

	public Map<String, Member> members() {
		return members;
	}

	@Nullable
	public Member member(String name) {
		return members.get(name);
	}

	public boolean hasMember(String name) {
		return members.containsKey(name);
	}

	/**
	 * Merges reflected member layouts from VS and FS (both declare the exact same
	 * {@code PryzmaPackUniforms} block, so offsets are identical; taking the larger totalSize
	 * and union of members handles any unused-member trimming).
	 */
	public static VulkanUniformLayout merge(VulkanUniformLayout a, VulkanUniformLayout b) {
		if (a == null || a.isEmpty()) {
			return b != null ? b : EMPTY;
		}
		if (b == null || b.isEmpty()) {
			return a;
		}
		Map<String, Member> merged = new LinkedHashMap<>(a.members);
		for (Map.Entry<String, Member> entry : b.members.entrySet()) {
			merged.putIfAbsent(entry.getKey(), entry.getValue());
		}
		return new VulkanUniformLayout(Math.max(a.totalSize, b.totalSize), merged);
	}
}
