package net.pryzma.farlands.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.pryzma.PryzmaConfig;
import net.pryzma.farlands.lod.LodTile;
import net.pryzma.farlands.lod.Span;
import net.pryzma.farlands.lod.TileBuilder;

class FarlandsBetterGrassSnowTest {
    private static final int STATE_STONE = 1;
    private static final int STATE_DIRT = 2;
    private static final int STATE_GRASS = 3;
    private static final int STATE_GRASS_SNOWY = 4;
    private static final int STATE_BOP_GRASS = 5;
    private static final int STATE_SNOW_LAYER = 6;
    private static final int STATE_SHORT_GRASS = 7;

    private static final int SPRITE_STONE = 10;
    private static final int SPRITE_DIRT = 20;
    private static final int SPRITE_GRASS_TOP = 30;
    private static final int SPRITE_GRASS_SIDE = 31;
    private static final int SPRITE_GRASS_SNOW_SIDE = 32;
    private static final int SPRITE_BOP_TOP = 40;
    private static final int SPRITE_BOP_SIDE = 41;
    private static final int SPRITE_SNOW = 50;
    private static final int SPRITE_PLANT = 60;

    private int savedBetterGrass;
    private boolean savedBetterSnow;

    private record DecodedQuad(int x, int z, int w, int h, int face, int low16, int high16, int sprite) {}

    @BeforeEach
    void setUp() {
        savedBetterGrass = PryzmaConfig.prBetterGrass;
        savedBetterSnow = PryzmaConfig.prBetterSnow;
    }

    @AfterEach
    void tearDown() {
        PryzmaConfig.prBetterGrass = savedBetterGrass;
        PryzmaConfig.prBetterSnow = savedBetterSnow;
    }

    private static BlockLooks createTestLooks() {
        SpriteTable sprites = new SpriteTable();
        BlockLooks looks = new BlockLooks(sprites);
        looks.putLook(STATE_STONE, new BlockLooks.Look(
                SPRITE_STONE, SPRITE_STONE, SPRITE_STONE, -1, -1, -1,
                false, false, 16, 2, false, false, -1, 0, false,
                false, false, false, false, true, -1));
        looks.putLook(STATE_DIRT, new BlockLooks.Look(
                SPRITE_DIRT, SPRITE_DIRT, SPRITE_DIRT, -1, -1, -1,
                false, false, 16, 5, false, false, -1, 0, false,
                false, false, false, false, true, -1));
        looks.putLook(STATE_GRASS, new BlockLooks.Look(
                SPRITE_GRASS_TOP, SPRITE_GRASS_SIDE, SPRITE_DIRT, 0, -1, -1,
                false, false, 16, 13, false, false, -1, 0, true,
                true, false, false, false, true, STATE_GRASS_SNOWY));
        looks.putLook(STATE_GRASS_SNOWY, new BlockLooks.Look(
                SPRITE_SNOW, SPRITE_GRASS_SNOW_SIDE, SPRITE_DIRT, -1, -1, -1,
                false, false, 16, 8, false, false, -1, 0, false,
                true, false, true, false, true, -1));
        looks.putLook(STATE_BOP_GRASS, new BlockLooks.Look(
                SPRITE_BOP_TOP, SPRITE_BOP_SIDE, SPRITE_DIRT, 0, -1, -1,
                false, false, 16, 13, false, false, -1, 0, true,
                true, false, false, false, true, -1));
        looks.putLook(STATE_SNOW_LAYER, new BlockLooks.Look(
                SPRITE_SNOW, SPRITE_SNOW, SPRITE_SNOW, -1, -1, -1,
                false, false, 2, 8, false, false, -1, 0, false,
                false, false, true, false, false, -1));
        looks.putLook(STATE_SHORT_GRASS, new BlockLooks.Look(
                SPRITE_PLANT, SPRITE_PLANT, SPRITE_PLANT, 0, 0, 0,
                false, true, 16, 0, true, false, -1, 0, false,
                false, false, false, true, false, -1));
        looks.setSnowLayerStateId(STATE_SNOW_LAYER);
        return looks;
    }

    private static List<DecodedQuad> decodeQuads(LodMesher.Mesh mesh) {
        ByteBuffer buf = mesh.data();
        List<DecodedQuad> out = new ArrayList<>(mesh.quads());
        for (int q = 0; q < mesh.quads(); q++) {
            int head = buf.getInt(q * 16);
            int y = buf.getInt(q * 16 + 8);
            int word3 = buf.getInt(q * 16 + 12);
            int x = head & 63;
            int z = (head >>> 6) & 63;
            int w = ((head >>> 12) & 63) + 1;
            int h = ((head >>> 18) & 63) + 1;
            int face = (head >>> 24) & 7;
            int low16 = (y & 0xFFFF) - 32768;
            int high16 = face < 2 ? low16 : ((y >>> 16) & 0xFFFF) - 32768;
            int sprite = word3 & 0x3FFF;
            out.add(new DecodedQuad(x, z, w, h, face, low16, high16, sprite));
        }
        return out;
    }

    @Test
    void testBetterGrassOffFastFancyAndInterBiomeSlopesAtLevel0() {
        BlockLooks looks = createTestLooks();
        TileBuilder tb = new TileBuilder();
        // (10, 10): BOP origin grass at y=66..65 over stone y=65..60
        // North neighbor (10, 9): bare stone at y=65..60 (cliff over stone -> Fast green, Fancy normal side!)
        // South neighbor (10, 11): vanilla grass at y=65..64 over stone y=64..60 (1-block inter-biome turf slope -> Fancy green!)
        tb.begin();
        tb.add(Span.pack(65, 60, STATE_STONE, 0, 15, 0));
        tb.end(10, 9);

        tb.begin();
        tb.add(Span.pack(66, 65, STATE_BOP_GRASS, 0, 15, 0));
        tb.add(Span.pack(65, 60, STATE_STONE, 0, 15, 0));
        tb.end(10, 10);

        tb.begin();
        tb.add(Span.pack(65, 64, STATE_GRASS, 0, 15, 0));
        tb.add(Span.pack(64, 60, STATE_STONE, 0, 15, 0));
        tb.end(10, 11);

        LodTile tile = tb.build(0, 0, 0, 0L, true);
        LodMesher mesher = new LodMesher(looks, new SpriteTable());
        try {
            // 1. OFF
            PryzmaConfig.prBetterGrass = 3;
            PryzmaConfig.prBetterSnow = false;
            LodMesher.Mesh offMesh = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                List<DecodedQuad> quads = decodeQuads(offMesh);
                DecodedQuad north = findWall(quads, 10, 10, 2, 65 * 16, 66 * 16);
                DecodedQuad south = findWall(quads, 10, 10, 3, 65 * 16, 66 * 16);
                assertEquals(SPRITE_BOP_SIDE, north.sprite());
                assertEquals(SPRITE_BOP_SIDE, south.sprite());
            } finally {
                offMesh.free();
            }

            // 2. FAST
            PryzmaConfig.prBetterGrass = 1;
            LodMesher.Mesh fastMesh = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                List<DecodedQuad> quads = decodeQuads(fastMesh);
                DecodedQuad north = findWall(quads, 10, 10, 2, 65 * 16, 66 * 16);
                DecodedQuad south = findWall(quads, 10, 10, 3, 65 * 16, 66 * 16);
                assertEquals(SPRITE_BOP_TOP, north.sprite());
                assertEquals(SPRITE_BOP_TOP, south.sprite());
            } finally {
                fastMesh.free();
            }

            // 3. FANCY (North faces bare stone -> normal side; South steps onto vanilla grass -> top turf sprite!)
            PryzmaConfig.prBetterGrass = 2;
            LodMesher.Mesh fancyMesh = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                List<DecodedQuad> quads = decodeQuads(fancyMesh);
                DecodedQuad north = findWall(quads, 10, 10, 2, 65 * 16, 66 * 16);
                DecodedQuad south = findWall(quads, 10, 10, 3, 65 * 16, 66 * 16);
                assertEquals(SPRITE_BOP_SIDE, north.sprite());
                assertEquals(SPRITE_BOP_TOP, south.sprite());
            } finally {
                fancyMesh.free();
            }
        } finally {
            mesher.free();
        }
    }

    @Test
    void testCoarseMipLevelSubsoilSmoothingWithoutCliffBleed() {
        BlockLooks looks = createTestLooks();
        TileBuilder tb = new TileBuilder();
        // Level 2 (scale = 4):
        // (10, 10): grass y=68..67, dirt y=67..64, stone y=64..50
        // South (10, 11): gentle slope stepping down 4 blocks to grass y=64..63 -> subsoil dirt 64..67 MUST smooth to grass top!
        // North (10, 9): steep 12-block cliff down to stone y=56..50 -> subsoil dirt 64..67 MUST stay dirt!
        tb.begin();
        tb.add(Span.pack(56, 50, STATE_STONE, 0, 15, 0));
        tb.end(10, 9);

        tb.begin();
        tb.add(Span.pack(68, 67, STATE_GRASS, 0, 15, 0));
        tb.add(Span.pack(67, 64, STATE_DIRT, 0, 15, 0));
        tb.add(Span.pack(64, 50, STATE_STONE, 0, 15, 0));
        tb.end(10, 10);

        tb.begin();
        tb.add(Span.pack(64, 63, STATE_GRASS, 0, 15, 0));
        tb.add(Span.pack(63, 50, STATE_STONE, 0, 15, 0));
        tb.end(10, 11);

        LodTile tile = tb.build(2, 0, 0, 0L, true);
        LodMesher mesher = new LodMesher(looks, new SpriteTable());
        try {
            PryzmaConfig.prBetterGrass = 2;
            PryzmaConfig.prBetterSnow = false;
            LodMesher.Mesh mesh = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 50);
            try {
                List<DecodedQuad> quads = decodeQuads(mesh);
                DecodedQuad southSubsoil = findWall(quads, 10, 10, 3, 64 * 16, 67 * 16);
                DecodedQuad northSubsoil = findWall(quads, 10, 10, 2, 64 * 16, 67 * 16);
                assertEquals(SPRITE_GRASS_TOP, southSubsoil.sprite());
                assertEquals(SPRITE_DIRT, northSubsoil.sprite());
            } finally {
                mesh.free();
            }
        } finally {
            mesher.free();
        }
    }

    @Test
    void testBetterSnowInFarlandsSynthesizesCapAndSwitchesSnowyTurf() {
        BlockLooks looks = createTestLooks();
        TileBuilder tb = new TileBuilder();
        // (10, 10): short_grass (y=66..65) over grass_block (y=65..64), exposed on North (10, 9 is stone at y=64..60)
        // East neighbor (11, 10): real snow layer (y=66..65) over snowy grass_block (y=65..64)
        tb.begin();
        tb.add(Span.pack(64, 60, STATE_STONE, 0, 15, 0));
        tb.end(10, 9);

        tb.begin();
        tb.add(Span.pack(66, 65, STATE_SHORT_GRASS, 0, 15, 0));
        tb.add(Span.pack(65, 64, STATE_GRASS, 0, 15, 0));
        tb.add(Span.pack(64, 60, STATE_STONE, 0, 15, 0));
        tb.end(10, 10);

        tb.begin();
        tb.add(Span.pack(66, 65, STATE_SNOW_LAYER, 0, 15, 0));
        tb.add(Span.pack(65, 64, STATE_GRASS_SNOWY, 0, 15, 0));
        tb.add(Span.pack(64, 60, STATE_STONE, 0, 15, 0));
        tb.end(11, 10);

        LodTile tile = tb.build(0, 0, 0, 0L, true);
        LodMesher mesher = new LodMesher(looks, new SpriteTable());
        try {
            // Better Grass OFF + Better Snow ON:
            // 1) Synthesizes snow top at 65*16 + 2 (greedy-merged across x=10..11!)
            // 2) Switches (10,10) grass north cliff side to SPRITE_GRASS_SNOW_SIDE (snowy=true cap!)
            // 3) Culls interior snow wall between (10,10) synth snow and (11,10) real snow!
            PryzmaConfig.prBetterGrass = 3;
            PryzmaConfig.prBetterSnow = true;
            LodMesher.Mesh meshOffGrass = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                List<DecodedQuad> quads = decodeQuads(meshOffGrass);
                boolean mergedSnowCap = quads.stream().anyMatch(q ->
                        q.face() == 1 && q.low16() == 65 * 16 + 2 && q.sprite() == SPRITE_SNOW
                                && q.x() <= 10 && q.x() + q.w() >= 12 && q.z() == 10);
                assertTrue(mergedSnowCap, "Expected synthesized snow cap at (10,10) to greedy-merge with real snow at (11,10)");

                DecodedQuad northTurfCliff = findWall(quads, 10, 10, 2, 64 * 16, 65 * 16);
                assertEquals(SPRITE_GRASS_SNOW_SIDE, northTurfCliff.sprite());

                boolean interiorSnowSeam = quads.stream().anyMatch(q ->
                        ((q.x() == 10 && q.face() == 5) || (q.x() == 11 && q.face() == 4))
                                && q.z() == 10 && q.low16() == 65 * 16 && q.high16() == 65 * 16 + 2);
                assertTrue(!interiorSnowSeam, "Expected zero interior 2/16 snow wall between Better Snow and real snow");
            } finally {
                meshOffGrass.free();
            }

            // Better Grass FAST + Better Snow ON: north cliff side becomes full white SPRITE_SNOW!
            PryzmaConfig.prBetterGrass = 1;
            LodMesher.Mesh meshFastGrass = mesher.build(tile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                List<DecodedQuad> quads = decodeQuads(meshFastGrass);
                DecodedQuad northTurfCliff = findWall(quads, 10, 10, 2, 64 * 16, 65 * 16);
                assertEquals(SPRITE_SNOW, northTurfCliff.sprite());
            } finally {
                meshFastGrass.free();
            }
        } finally {
            mesher.free();
        }
    }

    @Test
    void testTileBorderHaloEliminates64x64FancySeam() {
        BlockLooks looks = createTestLooks();
        LodMesher mesher = new LodMesher(looks, new SpriteTable());
        try {
            PryzmaConfig.prBetterGrass = 2; // Fancy
            PryzmaConfig.prBetterSnow = false;

            // 1. Stone-only halo at x = -1 reproduces the old 64x64 tile-boundary dirt seam at x = 0 (face 4 = WEST)
            TileBuilder brokenHaloTb = new TileBuilder();
            brokenHaloTb.begin();
            brokenHaloTb.add(Span.pack(65, 60, STATE_STONE, 0, 15, 0));
            brokenHaloTb.end(-1, 10);

            brokenHaloTb.begin();
            brokenHaloTb.add(Span.pack(66, 65, STATE_GRASS, 0, 15, 0));
            brokenHaloTb.add(Span.pack(65, 60, STATE_STONE, 0, 15, 0));
            brokenHaloTb.end(0, 10);

            LodTile brokenTile = brokenHaloTb.build(0, 0, 0, 0L, true);
            LodMesher.Mesh brokenMesh = mesher.build(brokenTile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                DecodedQuad westEdge = findWall(decodeQuads(brokenMesh), 0, 10, 4, 65 * 16, 66 * 16);
                assertEquals(SPRITE_GRASS_SIDE, westEdge.sprite());
            } finally {
                brokenMesh.free();
            }

            // 2. Surface-material halo at x = -1 (as NoiseTerrain now emits) makes the x = 0 tile boundary seamless
            TileBuilder turfHaloTb = new TileBuilder();
            turfHaloTb.begin();
            turfHaloTb.add(Span.pack(65, 64, STATE_GRASS, 0, 15, 0));
            turfHaloTb.add(Span.pack(64, 60, STATE_STONE, 0, 15, 0));
            turfHaloTb.end(-1, 10);

            turfHaloTb.begin();
            turfHaloTb.add(Span.pack(66, 65, STATE_GRASS, 0, 15, 0));
            turfHaloTb.add(Span.pack(65, 60, STATE_STONE, 0, 15, 0));
            turfHaloTb.end(0, 10);

            LodTile fixedTile = turfHaloTb.build(0, 0, 0, 0L, true);
            LodMesher.Mesh fixedMesh = mesher.build(fixedTile, 0, null, LodMesher.Format.FARLANDS, false, false, 60);
            try {
                DecodedQuad westEdge = findWall(decodeQuads(fixedMesh), 0, 10, 4, 65 * 16, 66 * 16);
                assertEquals(SPRITE_GRASS_TOP, westEdge.sprite());
            } finally {
                fixedMesh.free();
            }
        } finally {
            mesher.free();
        }
    }

    private static DecodedQuad findWall(List<DecodedQuad> quads, int x, int z, int face, int low16, int high16) {
        for (DecodedQuad q : quads) {
            boolean matchX = (face == 2 || face == 3) ? (x >= q.x() && x < q.x() + q.w()) : (q.x() == x);
            boolean matchZ = (face == 4 || face == 5) ? (z >= q.z() && z < q.z() + q.h()) : (q.z() == z);
            if (q.face() == face && matchX && matchZ && q.low16() == low16 && q.high16() == high16) {
                return q;
            }
        }
        throw new AssertionError("Missing wall quad at (" + x + "," + z + ") face=" + face + " y16=" + low16 + ".." + high16 + " in " + quads);
    }
}
