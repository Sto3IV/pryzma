package net.pryzma.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Direction;
import net.pryzma.PryzmaConfig;
import net.pryzma.ctm.PrCtmModel;

class PrBetterGrassSnowTest {
    private int savedBetterGrass;
    private boolean savedBetterSnow;

    @BeforeEach
    void setUp() {
        savedBetterGrass = PryzmaConfig.prBetterGrass;
        savedBetterSnow = PryzmaConfig.prBetterSnow;
        PrBetterGrass.clearContext();
        PrBetterGrass.clearCaches();
        PrBetterSnow.clearCaches();
    }

    @AfterEach
    void tearDown() {
        PryzmaConfig.prBetterGrass = savedBetterGrass;
        PryzmaConfig.prBetterSnow = savedBetterSnow;
        PrBetterGrass.clearContext();
        PrBetterGrass.clearCaches();
        PrBetterSnow.clearCaches();
    }

    @Test
    void testConfigModes() {
        PryzmaConfig.prBetterGrass = 1;
        assertTrue(PryzmaConfig.isBetterGrass());
        assertTrue(PryzmaConfig.isBetterGrassFast());
        assertFalse(PryzmaConfig.isBetterGrassFancy());

        PryzmaConfig.prBetterGrass = 2;
        assertTrue(PryzmaConfig.isBetterGrass());
        assertFalse(PryzmaConfig.isBetterGrassFast());
        assertTrue(PryzmaConfig.isBetterGrassFancy());

        PryzmaConfig.prBetterGrass = 3;
        assertFalse(PryzmaConfig.isBetterGrass());
        assertFalse(PryzmaConfig.isBetterGrassFast());
        assertFalse(PryzmaConfig.isBetterGrassFancy());
    }

    @Test
    void testContextLifecycle() {
        assertNull(PrBetterGrass.getCurrentLevel());
        assertNull(PrBetterGrass.getCurrentPos());
        assertNull(PrBetterGrass.getCurrentState());
        assertNull(PrBetterGrass.getFaceQuads(null, Direction.NORTH));
        assertNull(PrBetterGrass.getFaceQuads(null, Direction.UP));
        assertNull(PrBetterGrass.getFaceQuads(null, Direction.DOWN));
    }

    @Test
    void testBetterSnowReentrancyGuard() {
        assertFalse(PrBetterSnow.isRenderingSnow());
        assertFalse(PrBetterSnow.isSnowBlockCandidate(null));
    }

    @Test
    void testModdedTurfHeuristicsAndExclusions() {
        assertTrue(PrBetterGrass.isHeuristicTurfName("origin_grass_block"));
        assertTrue(PrBetterGrass.isHeuristicTurfName("aether_grass_block"));
        assertTrue(PrBetterGrass.isHeuristicTurfName("mossy_black_sand"));
        assertTrue(PrBetterGrass.isHeuristicTurfName("algal_end_stone"));
        assertTrue(PrBetterGrass.isHeuristicTurfName("overgrown_dacite"));
        assertTrue(PrBetterGrass.isHeuristicTurfName("fungal_turf"));

        assertTrue(PrBetterGrass.isSafeOfflineTurfName("origin_grass_block"));
        assertTrue(PrBetterGrass.isSafeOfflineTurfName("mossy_black_sand"));
        assertTrue(PrBetterGrass.isSafeOfflineTurfName("algal_end_stone"));
        assertTrue(PrBetterGrass.isSafeOfflineTurfName("overgrown_dacite"));

        assertFalse(PrBetterGrass.isSafeOfflineTurfName("mossy_cobblestone"));
        assertFalse(PrBetterGrass.isSafeOfflineTurfName("mossy_stone_bricks"));
        assertFalse(PrBetterGrass.isSafeOfflineTurfName("mossy_cobblestone_slab"));
        assertFalse(PrBetterGrass.isSafeOfflineTurfName("mossy_planks"));
        assertFalse(PrBetterGrass.isHeuristicTurfName("short_grass"));
        assertFalse(PrBetterGrass.isHeuristicTurfName("tall_grass"));
        assertFalse(PrBetterGrass.isHeuristicTurfName("seagrass"));
        assertFalse(PrCtmModel.isDynamicPart(null));
    }
}
