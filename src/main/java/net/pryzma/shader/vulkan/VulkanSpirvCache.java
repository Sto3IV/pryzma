package net.pryzma.shader.vulkan;

import net.minecraft.client.Minecraft;
import net.pryzma.shader.PryzmaShaders;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Compact SHA-256 disk cache for compiled Vulkan 1.2 SPIR-V binaries.
 * Keys on {@code (SCHEMA_VERSION, shadercStageKind, resolvedGlsl450Source)} so warm
 * shaderpack loads skip {@code shaderc} compilation while still running fast SPIRV-Cross reflection.
 */
public final class VulkanSpirvCache {
	private static final String SCHEMA_VERSION = "vk12-spv-v1";
	private static final int MAX_CACHE_ENTRIES = 2500;
	private static final int SPIRV_MAGIC = 0x07230203;

	private static final AtomicInteger sessionHits = new AtomicInteger();
	private static final AtomicInteger sessionMisses = new AtomicInteger();

	@Nullable
	private static volatile Path overrideCacheDir;
	private static volatile boolean prunedOnce;

	private VulkanSpirvCache() {
	}

	/**
	 * Overrides the cache directory (primarily for offline JUnit tests). Pass {@code null} to restore default.
	 */
	public static void setOverrideCacheDir(@Nullable Path dir) {
		overrideCacheDir = dir;
		prunedOnce = false;
	}

	public static void resetSessionStats() {
		sessionHits.set(0);
		sessionMisses.set(0);
	}

	public static int getSessionHits() {
		return sessionHits.get();
	}

	public static int getSessionMisses() {
		return sessionMisses.get();
	}

	@Nullable
	private static Path resolveCacheDir() {
		Path override = overrideCacheDir;
		if (override != null) {
			return override;
		}
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.gameDirectory == null) {
				return null;
			}
			return mc.gameDirectory.toPath().resolve(".pryzma").resolve("vk-spirv-cache");
		} catch (Throwable ignored) {
			return null;
		}
	}

	public static String computeKey(int shadercStageKind, String glsl450Source) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update(SCHEMA_VERSION.getBytes(StandardCharsets.UTF_8));
			md.update((byte) '|');
			md.update(Integer.toString(shadercStageKind).getBytes(StandardCharsets.UTF_8));
			md.update((byte) '|');
			md.update(glsl450Source.getBytes(StandardCharsets.UTF_8));
			byte[] digest = md.digest();
			char[] hex = new char[digest.length * 2];
			final char[] digits = "0123456789abcdef".toCharArray();
			for (int i = 0; i < digest.length; i++) {
				int v = digest[i] & 0xFF;
				hex[i * 2] = digits[v >>> 4];
				hex[i * 2 + 1] = digits[v & 0x0F];
			}
			return new String(hex);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}

	/**
	 * Attempts to load a cached SPIR-V binary into an off-heap {@link MemoryUtil#memCalloc} buffer.
	 * Caller owns the returned buffer and must free it (or pass ownership to {@code SPIRVModule}).
	 */
	@Nullable
	public static ByteBuffer tryLoad(String key) {
		Path dir = resolveCacheDir();
		if (dir == null) {
			return null;
		}
		Path file = dir.resolve(key + ".spv");
		if (!Files.isRegularFile(file)) {
			sessionMisses.incrementAndGet();
			return null;
		}
		try {
			byte[] bytes = Files.readAllBytes(file);
			if (bytes.length < 20 || (bytes.length & 3) != 0) {
				Files.deleteIfExists(file);
				sessionMisses.incrementAndGet();
				return null;
			}
			int magic = (bytes[0] & 0xFF)
				| ((bytes[1] & 0xFF) << 8)
				| ((bytes[2] & 0xFF) << 16)
				| ((bytes[3] & 0xFF) << 24);
			if (magic != SPIRV_MAGIC) {
				Files.deleteIfExists(file);
				sessionMisses.incrementAndGet();
				return null;
			}
			ByteBuffer buf = MemoryUtil.memCalloc(bytes.length);
			buf.put(bytes).flip();
			sessionHits.incrementAndGet();
			return buf;
		} catch (IOException e) {
			sessionMisses.incrementAndGet();
			return null;
		}
	}

	/**
	 * Atomically stores compiled SPIR-V bytes on disk via temp file + replace move.
	 */
	public static void store(String key, ByteBuffer spvBytes) {
		Path dir = resolveCacheDir();
		if (dir == null || spvBytes == null || spvBytes.remaining() < 20) {
			return;
		}
		try {
			Files.createDirectories(dir);
			if (!prunedOnce) {
				prunedOnce = true;
				pruneIfOversized(dir);
			}

			byte[] data = new byte[spvBytes.remaining()];
			spvBytes.slice().get(data);

			long pid = ProcessHandle.current().pid();
			long tid = Thread.currentThread().threadId();
			Path tmp = dir.resolve(key + "." + pid + "." + tid + ".tmp");
			Path dst = dir.resolve(key + ".spv");
			Files.write(tmp, data);
			try {
				Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException atomicUnsupported) {
				Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException e) {
			PryzmaShaders.logger.debug("[Vulkan] SPIR-V cache write skipped for " + key + ": " + e.getMessage());
		}
	}

	private static void pruneIfOversized(Path dir) {
		try (Stream<Path> stream = Files.list(dir)) {
			List<Path> files = stream.filter(p -> p.getFileName().toString().endsWith(".spv")).toList();
			if (files.size() <= MAX_CACHE_ENTRIES) {
				return;
			}
			int toDelete = files.size() - (MAX_CACHE_ENTRIES * 4 / 5);
			files.stream()
				.sorted(Comparator.comparingLong(p -> {
					try {
						return Files.getLastModifiedTime(p).toMillis();
					} catch (IOException e) {
						return 0L;
					}
				}))
				.limit(toDelete)
				.forEach(p -> {
					try {
						Files.deleteIfExists(p);
					} catch (IOException ignored) {
					}
				});
		} catch (IOException ignored) {
		}
	}
}
