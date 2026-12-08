package at.esoren.vystormantixray.mask;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** The terrain surface rule on small synthetic columns (no server). */
class TerrainTest {
    // ids of the synthetic tables
    static final int AIR = 0, STONE = 1, GRASS = 2, LOG = 3, LEAVES = 4, PLANKS = 5, WATER = 6, SAND = 7, BEDROCK = 8,
            MUDDY_ROOTS = 9, MUD = 10, STRIPPED = 11, GLASS = 12, MUSHROOM = 13;
    static final byte[] KINDS = new byte[16];

    static {
        String[] names = {"air", "stone", "grass_block", "oak_log", "oak_leaves", "oak_planks", "water", "sand", "bedrock",
                "muddy_mangrove_roots", "mud", "stripped_oak_log", "glass", "red_mushroom_block"};
        boolean[] occluding = {false, true, true, true, false, true, false, true, true, true, true, true, false, true};
        for (int i = 0; i < names.length; i++) KINDS[i] = Terrain.kind(names[i], i == AIR, occluding[i]);
    }

    /** A world of {@code sections} sections where every column is given bottom up. */
    static final class Columns implements Terrain.Sections {
        final int[][] ids;

        Columns(int sections) { ids = new int[sections][4096]; }

        void column(int c, int... bottomUp) { for (int y = 0; y < bottomUp.length; y++) ids[y >> 4][(y & 15) << 8 | c] = bottomUp[y]; }

        void set(int c, int y, int id) { ids[y >> 4][(y & 15) << 8 | c] = id; }

        @Override public int uniform(int sec) {
            int v = ids[sec][0];
            for (int k : ids[sec]) if (k != v) return -1;
            return v;
        }

        @Override public int[] ids(int sec) { return ids[sec]; }
    }

    static int[] fill(int n, int id) { int[] a = new int[n]; java.util.Arrays.fill(a, id); return a; }

    static int[] concat(int[]... parts) { return java.util.Arrays.stream(parts).flatMapToInt(java.util.Arrays::stream).toArray(); }

    @Test
    void givenBlockNames_thenKindsFollowTheRule() {
        assertEquals(Terrain.TREE, Terrain.kind("OAK_LOG", false, true));
        assertEquals(Terrain.TREE, Terrain.kind("minecraft:jungle_wood", false, true));
        assertEquals(Terrain.TREE, Terrain.kind("CRIMSON_STEM", false, true));
        assertEquals(Terrain.TREE, Terrain.kind("MUSHROOM_STEM", false, true));
        assertEquals(Terrain.LEAF, Terrain.kind("DARK_OAK_LEAVES", false, false));
        assertEquals(Terrain.LEAF, Terrain.kind("RED_MUSHROOM_BLOCK", false, true));
        assertEquals(Terrain.BUILT, Terrain.kind("GLOWSTONE", false, true), "glowstone lamps are building blocks");
        assertEquals(Terrain.TREE, Terrain.kind("MUDDY_MANGROVE_ROOTS", false, true));
        assertEquals(Terrain.BUILT, Terrain.kind("STRIPPED_OAK_LOG", false, true), "stripped logs are building blocks");
        assertEquals(Terrain.BUILT, Terrain.kind("OAK_PLANKS", false, true));
        assertEquals(Terrain.BUILT, Terrain.kind("COBBLESTONE", false, true));
        assertEquals(Terrain.BUILT, Terrain.kind("STONE_BRICKS", false, true));
        assertEquals(Terrain.BUILT, Terrain.kind("WHITE_GLAZED_TERRACOTTA", false, true));
        assertEquals(Terrain.GROUND, Terrain.kind("ORANGE_TERRACOTTA", false, true));
        assertEquals(Terrain.GROUND, Terrain.kind("DEEPSLATE_DIAMOND_ORE", false, true));
        assertEquals(Terrain.GROUND, Terrain.kind("GRASS_BLOCK", false, true));
        assertEquals(Terrain.GROUND, Terrain.kind("WARPED_NYLIUM", false, true));
        assertEquals(Terrain.GROUND, Terrain.kind("INFESTED_STONE", false, true));
        assertEquals(Terrain.OPEN, Terrain.kind("PUMPKIN_STEM", false, false));
        assertEquals(Terrain.OPEN, Terrain.kind("GLASS", false, false));
        assertEquals(Terrain.OPEN, Terrain.kind("AIR", true, false));
        assertEquals(Terrain.OPEN, Terrain.kind("WATER", false, false));
    }

    @Test
    void givenAGiantTreeOnGrass_thenTopAndGroundAreTheGrass() {
        Columns w = new Columns(8);
        // trunk column: stone 0..59, grass 60, logs 61..119
        w.column(0, concat(fill(60, STONE), new int[] {GRASS}, fill(59, LOG)));
        // under a branch: grass, air 61..99, log branch 100, leaves 101..104
        w.column(1, concat(fill(60, STONE), new int[] {GRASS}, fill(39, AIR), new int[] {LOG}, fill(4, LEAVES)));
        // a giant mushroom cap
        w.column(2, concat(fill(60, STONE), new int[] {GRASS}, fill(9, AIR), fill(3, MUSHROOM)));
        Terrain.Columns c = Terrain.scan(w, 8, KINDS);
        for (int col = 0; col < 3; col++) {
            assertEquals(61, c.top()[col], "cover of column " + col);
            assertEquals(61, c.ground()[col], "ground of column " + col);
        }
    }

    @Test
    void givenAHouse_thenTheRoofCoversAndTheGroundIsBelowIt() {
        Columns w = new Columns(8);
        w.column(0, concat(fill(60, STONE), new int[] {GRASS}, new int[] {PLANKS}, fill(4, AIR), new int[] {PLANKS}));
        // a plank house under a tree crown: the roof still covers
        w.column(1, concat(fill(60, STONE), new int[] {GRASS}, new int[] {PLANKS}, fill(4, AIR), new int[] {PLANKS}, fill(10, AIR), new int[] {LOG}, fill(3, LEAVES)));
        // a stripped-log roof is a building block too
        w.column(2, concat(fill(60, STONE), new int[] {GRASS}, fill(4, AIR), new int[] {STRIPPED}));
        // a glass roof covers nothing (as for the survey's sky)
        w.column(3, concat(fill(60, STONE), new int[] {GRASS}, fill(4, AIR), new int[] {GLASS}));
        Terrain.Columns c = Terrain.scan(w, 8, KINDS);
        assertEquals(67, c.top()[0]);
        assertEquals(61, c.ground()[0]);
        assertEquals(67, c.top()[1]);
        assertEquals(61, c.ground()[1]);
        assertEquals(66, c.top()[2]);
        assertEquals(61, c.ground()[2]);
        assertEquals(61, c.top()[3]);
    }

    @Test
    void givenCavesOverhangsAndIslands_thenTheNaturalTopIsTheGround() {
        Columns w = new Columns(8);
        // a cave below the grass
        w.column(0, concat(fill(30, STONE), fill(10, AIR), fill(20, STONE), new int[] {GRASS}));
        // under an overhang: stone, air, stone overhang
        w.column(1, concat(fill(50, STONE), fill(10, AIR), fill(5, STONE)));
        // a floating island of grass over open air
        w.column(2, concat(fill(50, STONE), new int[] {GRASS}, fill(30, AIR), fill(4, STONE), new int[] {GRASS}));
        // ocean: sand under water
        w.column(3, concat(fill(40, STONE), fill(3, SAND), fill(20, WATER)));
        // the Nether: bedrock roof over everything
        w.column(4, concat(new int[] {BEDROCK}, fill(80, AIR), fill(40, STONE), fill(6, AIR), new int[] {BEDROCK}));
        // mangrove: roots in the water over mud
        w.column(5, concat(fill(55, STONE), fill(3, MUD), fill(2, WATER), fill(3, MUDDY_ROOTS), fill(6, LOG), fill(2, LEAVES)));
        // no ground at all (void), a plank platform
        w.column(6, concat(fill(70, AIR), new int[] {PLANKS}));
        Terrain.Columns c = Terrain.scan(w, 8, KINDS);
        assertEquals(61, c.ground()[0]);
        assertEquals(61, c.top()[0]);
        assertEquals(65, c.ground()[1], "the overhang is the ground: the space below it is underground");
        assertEquals(86, c.ground()[2], "a natural floating island is ground (known: the space below it counts as underground)");
        assertEquals(43, c.ground()[3]);
        assertEquals(43, c.top()[3]);
        assertEquals(128, c.ground()[4]);
        assertEquals(128, c.top()[4]);
        assertEquals(58, c.ground()[5]);
        assertEquals(58, c.top()[5], "roots and logs over the mud do not cover");
        assertEquals(0, c.ground()[6]);
        assertEquals(71, c.top()[6]);
        // untouched columns: stone in section 0 only (ids 0 elsewhere are air): ground at 0 for empty columns
        assertEquals(0, c.ground()[200]);
    }

    /** Flat land: stone 0..59, grass 60 in every column. */
    static Columns land(int sections) {
        Columns w = new Columns(sections);
        for (int c = 0; c < 256; c++) w.column(c, concat(fill(60, STONE), new int[] {GRASS}));
        return w;
    }

    @Test
    void givenATreeWithLeaves_thenSettleLooksThroughIt_butALogCabinWithoutLeavesIsARoof() {
        Columns w = land(8);
        // a tree: logs 61..90, leaves 91..94
        w.column(5, concat(fill(60, STONE), new int[] {GRASS}, fill(30, LOG), fill(4, LEAVES)));
        // under a branch: air, a log at 80, leaves above
        w.column(6, concat(fill(60, STONE), new int[] {GRASS}, fill(19, AIR), new int[] {LOG}, fill(3, LEAVES)));
        // a log cabin: planks floor... no, logs on grass: air 61..64, log roof 65, nothing above
        w.column(7, concat(fill(60, STONE), new int[] {GRASS}, fill(4, AIR), new int[] {LOG}));
        Terrain.Columns c = Terrain.settle(Terrain.scan(w, 8, KINDS));
        assertEquals(61, c.top()[5]);
        assertEquals(61, c.top()[6]);
        assertEquals(66, c.top()[7], "no leaves above the log roof: the cabin keeps its roof");
        assertEquals(61, c.ground()[7]);
    }

    @Test
    void givenAShaftCappedWithALogAndLeaves_thenItIsNotLookedThrough_andItsGroundStaysUp() {
        Columns w = land(8);
        // a 1x1 shaft from the grass down to a stone floor at 20, capped with a log at 61 and leaves at 62
        int c0 = 8 << 4 | 8;
        w.column(c0, concat(fill(20, STONE), fill(41, AIR), new int[] {LOG, LEAVES}));
        // a 3x3 shaft capped with planks (a lid): ground would be the floor, the land around keeps it up
        for (int dz = 0; dz < 3; dz++) for (int dx = 0; dx < 3; dx++) w.column((2 + dz) << 4 | (2 + dx), concat(fill(20, STONE), fill(41, AIR), new int[] {PLANKS}));
        Terrain.Columns raw = Terrain.scan(w, 8, KINDS), c = Terrain.settle(raw);
        assertEquals(20, raw.top()[c0], "raw: the cover is the shaft floor");
        assertEquals(63, c.top()[c0], "settled: the shaft is far below the ground around it, its top (the leaves) is its roof");
        assertEquals(58, c.ground()[c0], "settled: the ground of the shaft column is the land around minus 3");
        assertEquals(62, c.ground()[3 << 4 | 3], "the lidded shaft stays underground: its lid at the level of the land is the ground (paving)");
        assertEquals(61, c.ground()[0], "the land itself is unchanged");
    }

    @Test
    void givenAHillsideTree_thenItIsStillLookedThrough() {
        Columns w = new Columns(8);
        for (int c = 0; c < 256; c++) { int x = c & 15; w.column(c, concat(fill(55 + x, STONE), new int[] {GRASS})); }
        int t = 8 << 4 | 8; // ground 64 here, a tree of logs 64..80 and leaves
        w.column(t, concat(fill(63, STONE), new int[] {GRASS}, fill(16, LOG), fill(3, LEAVES)));
        Terrain.Columns c = Terrain.settle(Terrain.scan(w, 8, KINDS));
        assertEquals(64, c.top()[t]);
        for (int col = 0; col < 256; col++) assertEquals(56 + (col & 15), c.ground()[col], "a slope keeps its ground");
    }

    @Test
    void givenUniformSections_thenTheyCountForEveryColumn() {
        Columns w = new Columns(4);
        java.util.Arrays.fill(w.ids[0], STONE);
        java.util.Arrays.fill(w.ids[1], LOG);
        Terrain.Columns c = Terrain.scan(w, 4, KINDS);
        for (int col = 0; col < 256; col++) { assertEquals(16, c.top()[col]); assertEquals(16, c.ground()[col]); }
    }

    @Test
    void givenNoTreeCover_thenTheMaskIsUnchanged() {
        long[][] shown = {Cells.NONE, Cells.ALL};
        int[] top = fill(256, 16), sky = fill(256, 16);
        assertSame(shown, Terrain.trees(shown, top, sky));
        int[] higher = fill(256, 20);
        assertSame(shown, Terrain.trees(shown, higher, sky), "a cover above the sky top changes nothing");
    }

    @Test
    void givenTreeColumns_thenTheirCellsAndSixNeighboursAreShown_asABruteForceDilationSays() {
        Random r = new Random(5);
        for (int round = 0; round < 40; round++) {
            int sections = 4;
            long[][] shown = new long[sections][];
            for (int s = 0; s < sections; s++) { shown[s] = new long[Cells.WORDS]; for (int i = 0; i < Cells.WORDS; i++) shown[s][i] = r.nextLong() & r.nextLong() & r.nextLong(); }
            int[] top = new int[256], sky = new int[256];
            for (int c = 0; c < 256; c++) {
                sky[c] = r.nextInt(65);
                top[c] = r.nextInt(3) == 0 ? Math.max(0, sky[c] - r.nextInt(30)) : sky[c];
            }
            long[][] out = Terrain.trees(shown, top, sky);
            for (int y = 0; y < 64; y++)
                for (int c = 0; c < 256; c++) {
                    int x = c & 15, z = c >> 4;
                    boolean want = Cells.bit(shown[y >> 4], (y & 15) << 8 | c) || in(top, sky, x, y, z)
                            || in(top, sky, x - 1, y, z) || in(top, sky, x + 1, y, z) || in(top, sky, x, y, z - 1)
                            || in(top, sky, x, y, z + 1) || in(top, sky, x, y - 1, z) || in(top, sky, x, y + 1, z);
                    assertEquals(want, Cells.bit(out[y >> 4], (y & 15) << 8 | c), "round " + round + " cell " + x + " " + y + " " + z);
                }
            for (int s = 0; s < sections; s++) assertFalse(shown[s] == Cells.ALL, "input untouched");
        }
    }

    private static boolean in(int[] top, int[] sky, int x, int y, int z) {
        if (x < 0 || x > 15 || z < 0 || z > 15 || y < 0 || y >= 64) return false;
        int c = z << 4 | x;
        return y >= top[c] && y < sky[c];
    }
}
