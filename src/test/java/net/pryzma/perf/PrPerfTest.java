package net.pryzma.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import java.util.TreeSet;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;

class PrPerfTest {
    /** The SectionRenderDispatcher constructor whose executor argument LevelRendererOptionsMixin replaces. */
    private static final String HOOKED_DISPATCHER_INIT = "(Lnet/minecraft/TracingExecutor;"
            + "Lnet/minecraft/client/renderer/RenderBuffers;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler;"
            + "Ljava/util/function/Consumer;)V";

    /** Camera at the origin looking down -Z, 90 degree vertical field of view. */
    private static Frustum frustum() {
        Frustum f = new Frustum(new Matrix4f(), new Matrix4f().perspective((float) Math.toRadians(90.0), 16.0F / 9.0F, 0.05F, 512.0F));
        f.prepare(0.0, 0.0, 0.0);
        return f;
    }

    @Test
    void partiallyInfiniteBoxIsCulledByTheUnpatchedTest() {
        // A column in front of the camera, infinite along Y only. NeoForge's isInfinite() is false for it,
        // and the side planes have a zero Y component: 0 * Infinity = NaN fails every plane comparison.
        AABB column = new AABB(-1.0, Double.NEGATIVE_INFINITY, -6.0, 1.0, Double.POSITIVE_INFINITY, -4.0);
        assertFalse(column.isInfinite());
        assertFalse(frustum().isVisible(column), "vanilla test turns the column into NaN and culls it");
        assertTrue(frustum().isVisible(PrFrustumCulling.clamped(column, 0.0, 0.0, 0.0)), "clamped column is in view");
    }

    @Test
    void clampingKeepsBoxesBehindTheCameraCulled() {
        AABB behind = new AABB(-1.0, Double.NEGATIVE_INFINITY, 4.0, 1.0, Double.POSITIVE_INFINITY, 6.0);
        assertFalse(frustum().isVisible(PrFrustumCulling.clamped(behind, 0.0, 0.0, 0.0)));
        AABB farAside = new AABB(5000.0, Double.NEGATIVE_INFINITY, -6.0, 5001.0, Double.POSITIVE_INFINITY, -4.0);
        assertFalse(frustum().isVisible(PrFrustumCulling.clamped(farAside, 0.0, 0.0, 0.0)));
    }

    @Test
    void finiteAndNaNBoundsAreClassified() {
        AABB finite = new AABB(0, 0, 0, 1, 1, 1);
        assertTrue(PrFrustumCulling.isFinite(finite));
        assertFalse(PrFrustumCulling.hasNaN(finite));
        AABB nan = new AABB(0, Double.NaN, 0, 1, 1, 1);
        assertFalse(PrFrustumCulling.isFinite(nan));
        assertTrue(PrFrustumCulling.hasNaN(nan));
        assertEquals(100.0 + PrFrustumCulling.EXTENT, PrFrustumCulling.clamp(Double.POSITIVE_INFINITY, 100.0));
        assertEquals(-PrFrustumCulling.EXTENT, PrFrustumCulling.clamp(Double.NEGATIVE_INFINITY, 0.0));
        assertEquals(3.5, PrFrustumCulling.clamp(3.5, 0.0));
    }

    @Test
    void smoothWorldPacesOnlyBeyondTheRadius() {
        for (int tick = 0; tick < 16; tick++) {
            assertFalse(PrSmoothWorld.skipsTick(64.0, -64.0, tick, 7), "at the radius the mob thinks every tick");
            assertFalse(PrSmoothWorld.skipsTick(10.0, 3.0, tick, 7));
        }
        int ran = 0;
        for (int tick = 0; tick < 400; tick++) {
            if (!PrSmoothWorld.skipsTick(64.5, 0.0, tick, 7)) {
                ran++;
            }
        }
        assertEquals(400 / PrSmoothWorld.INTERVAL, ran, "one AI step in INTERVAL beyond the radius");
    }

    /** LevelRendererOptionsMixin swaps the executor of every SectionRenderDispatcher LevelRenderer builds. */
    @Test
    void chunkWorkerHookCoversEveryDispatcherConstruction() throws IOException {
        ClassNode levelRenderer = new ClassNode();
        try (InputStream in = LevelRenderer.class.getResourceAsStream("LevelRenderer.class")) {
            new ClassReader(in).accept(levelRenderer, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        Set<String> constructing = new TreeSet<>();
        for (MethodNode method : levelRenderer.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.name.equals("<init>")
                        && call.owner.equals("net/minecraft/client/renderer/chunk/SectionRenderDispatcher")) {
                    assertEquals(HOOKED_DISPATCHER_INIT, call.desc, method.name);
                    constructing.add(method.name);
                }
            }
        }
        assertTrue(constructing.contains("invalidateCompiledGeometry"), "no dispatcher built in invalidateCompiledGeometry");
        assertTrue(Set.of("invalidateCompiledGeometry").containsAll(constructing), "unhooked dispatcher construction in " + constructing);
    }

    @Test
    void smoothWorldStaggersMobsById() {
        // Four mobs with consecutive ids never all think on the same tick: the load is spread.
        for (int tick = 0; tick < 8; tick++) {
            int thinking = 0;
            for (int id = 0; id < PrSmoothWorld.INTERVAL; id++) {
                if (!PrSmoothWorld.skipsTick(0.0, 100.0, tick, id)) {
                    thinking++;
                }
            }
            assertEquals(1, thinking);
        }
        assertFalse(PrSmoothWorld.skipsTick(100.0, 0.0, 3, -3), "negative sums stay in range (floorMod)");
    }

    @Test
    void chunkWorkersThreadScalingIsMonotonicAndPreservesHeadroom() {
        int cores = Runtime.getRuntime().availableProcessors();
        for (int opt = 1; opt <= 5; opt++) {
            int threads = PrChunkWorkers.threadsFor(opt);
            assertTrue(threads >= 1, "worker threads must be at least 1");
            if (cores > 4) {
                assertTrue(threads <= cores - 2, "must preserve at least 2 cores for render and server threads on >4 cores");
            } else {
                assertTrue(threads <= Math.max(1, cores / 2), "must preserve at least half the cores on <=4 cores");
            }
            if (opt > 1) {
                int prev = PrChunkWorkers.threadsFor(opt - 1);
                assertTrue(threads >= prev, "threads must scale monotonically: " + prev + " -> " + threads);
            }
            String label = PrChunkWorkers.getOptionLabel(opt);
            assertNotNull(label);
            assertTrue(label.contains("(" + threads + ")"), "label must display thread count in parentheses: " + label);
        }
    }

    @Test
    void distantHorizonsBridgeThreadBudgetSafelyExecutes() {
        // Must execute cleanly without unhandled exceptions regardless of whether DH is present or absent
        net.pryzma.farlands.DistantHorizonsBridge.applyThreadBudget();
        net.pryzma.farlands.DistantHorizonsBridge.clearThreadBudget();
    }

    @Test
    void cpuThreadGuardrailsScaleCleanlyAcrossAllHardwareTiers() {
        int[] coreTiers = {1, 2, 4, 6, 8, 12, 16, 20, 24, 32, 64};
        for (int cores : coreTiers) {
            int prev = 0;
            for (int opt = 1; opt <= 5; opt++) {
                int t = PrChunkWorkers.threadsFor(opt, cores);
                assertTrue(t >= 1, "chunk threads >= 1 on " + cores + " cores");
                if (cores > 4) {
                    assertTrue(t <= Math.min(22, cores - 2), "chunk headroom violated on " + cores + " cores: " + t);
                } else {
                    assertTrue(t <= Math.max(1, cores / 2), "low-core headroom violated on " + cores + " cores: " + t);
                }
                assertTrue(t >= prev, "non-monotonic on " + cores + " cores: " + prev + " -> " + t);
                prev = t;
            }
            if (cores >= 8) {
                // Balanced (3) must never collapse into Maximum (5) on 8+ thread CPUs.
                assertTrue(PrChunkWorkers.threadsFor(3, cores) < PrChunkWorkers.threadsFor(5, cores),
                        "Balanced must stay below Maximum on " + cores + " threads");
            }
            int flMax = net.pryzma.farlands.FarlandsSettings.maxThreadsForCores(cores);
            assertTrue(flMax >= 1 && flMax <= 12, "Farlands maxThreads out of bounds on " + cores + ": " + flMax);
            if (cores > 4) {
                assertTrue(flMax <= cores / 2, "Farlands maxThreads exceeded physical core half on " + cores);
            } else {
                assertEquals(1, flMax, "Farlands maxThreads must cap at 1 on <=4 threads");
            }
        }
        assertEquals(2, PrChunkWorkers.threadsFor(1, 24));
        assertEquals(6, PrChunkWorkers.threadsFor(2, 24));
        assertEquals(10, PrChunkWorkers.threadsFor(3, 24));
        assertEquals(16, PrChunkWorkers.threadsFor(4, 24));
        assertEquals(22, PrChunkWorkers.threadsFor(5, 24));
    }

    @Test
    void defaultOptionsSpiRegistersEarlyInitHandlerForOptionsPr() {
        java.util.concurrent.atomic.AtomicReference<java.io.File> registeredFile = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<net.blay09.mods.defaultoptions.api.DefaultOptionsLoadStage> registeredStage =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Runnable> registeredSave = new java.util.concurrent.atomic.AtomicReference<>();

        net.blay09.mods.defaultoptions.api.SimpleDefaultOptionsHandler handlerStub =
                (net.blay09.mods.defaultoptions.api.SimpleDefaultOptionsHandler) java.lang.reflect.Proxy.newProxyInstance(
                        PrPerfTest.class.getClassLoader(),
                        new Class<?>[]{net.blay09.mods.defaultoptions.api.SimpleDefaultOptionsHandler.class},
                        (proxy, method, args) -> {
                            if ("withLoadStage".equals(method.getName())) {
                                registeredStage.set((net.blay09.mods.defaultoptions.api.DefaultOptionsLoadStage) args[0]);
                                return proxy;
                            }
                            if ("withSaveHandler".equals(method.getName())) {
                                registeredSave.set((Runnable) args[0]);
                                return proxy;
                            }
                            if (method.getReturnType().isInstance(proxy)) {
                                return proxy;
                            }
                            return null;
                        });

        var previous = net.blay09.mods.defaultoptions.api.DefaultOptionsAPI.__internalMethods;
        try {
            net.blay09.mods.defaultoptions.api.DefaultOptionsAPI.__internalMethods =
                    (net.blay09.mods.defaultoptions.api.InternalMethods) java.lang.reflect.Proxy.newProxyInstance(
                            PrPerfTest.class.getClassLoader(),
                            new Class<?>[]{net.blay09.mods.defaultoptions.api.InternalMethods.class},
                            (proxy, method, args) -> {
                                if ("registerOptionsFile".equals(method.getName())) {
                                    registeredFile.set((java.io.File) args[0]);
                                    return handlerStub;
                                }
                                return null;
                            });

            boolean found = false;
            for (var plugin : java.util.ServiceLoader.load(net.blay09.mods.defaultoptions.api.DefaultOptionsPlugin.class)) {
                if (plugin instanceof net.pryzma.compat.PrDefaultOptionsPlugin) {
                    plugin.initialize();
                    found = true;
                }
            }
            assertTrue(found, "ServiceLoader must discover PrDefaultOptionsPlugin");
            assertNotNull(registeredFile.get());
            assertEquals("optionspr.txt", registeredFile.get().getName());
            assertEquals(net.blay09.mods.defaultoptions.api.DefaultOptionsLoadStage.EARLY_INIT, registeredStage.get());
            assertNotNull(registeredSave.get());
            registeredSave.get().run(); // Safe no-op when gameDir is uninitialized
        } finally {
            net.blay09.mods.defaultoptions.api.DefaultOptionsAPI.__internalMethods = previous;
        }
    }
}
