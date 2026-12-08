package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core.survey.internal.CellClass;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Terrain;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.ChunkPacket;
import at.esoren.vystormantixray.wire.SectionCodec;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Whole scenes through Core's survey engine and the filter's byte rewrite: a giant tree with a 10x10 trunk and a crown
 * 44 wide, a closed plank house with a chest, a cave with an ore, and the same tree in a chunk without survey (the
 * far-away case). Above the terrain surface nothing may arrive as stone; underground nothing new may be shown.
 */
class SurfaceSceneTest {
    static final int MIN_Y = 0, SECTIONS = 8, H = 128;
    static final int AIR = 0, STONE = 1, DEEPSLATE = 2, WATER = 3, GRASS = 4, LOG = 5, LEAVES = 6, PLANKS = 7, CHEST = 8,
            DIRT = 9, DOOR = 10, GLASS = 11, ORE = 12, OPEN_DOOR = 13, BRICKS = 14, GOLD = 15, STATES = 16;
    static final String[] NAMES = {"air", "stone", "deepslate", "water", "grass_block", "oak_log", "oak_leaves", "oak_planks",
            "chest", "dirt", "oak_door", "glass", "diamond_ore", "oak_door", "stone_bricks", "gold_block"};
    static final boolean[] OCCLUDING = {false, true, true, false, true, true, false, true, false, true, false, false, true, false, true, true};
    static final byte[] CLASS = {CellClass.AIR, CellClass.OPAQUE, CellClass.OPAQUE, CellClass.FLUID, CellClass.OPAQUE, CellClass.OPAQUE,
            CellClass.SEE_THROUGH, CellClass.OPAQUE, CellClass.SEE_THROUGH, CellClass.OPAQUE, CellClass.DOOR_CELL, CellClass.SEE_THROUGH,
            CellClass.OPAQUE, CellClass.DOOR_CELL, CellClass.OPAQUE, CellClass.OPAQUE};
    static final UUID WORLD = UUID.randomUUID();

    static BlockTables plain() {
        boolean[] air = new boolean[STATES], fluid = new boolean[STATES];
        air[AIR] = true;
        fluid[WATER] = true;
        return new BlockTables(air, fluid);
    }

    static BlockTables terrain() {
        BlockTables p = plain();
        byte[] kinds = new byte[STATES];
        boolean[] floor = new boolean[STATES], passes = new boolean[STATES], opener = new boolean[STATES];
        for (int i = 0; i < STATES; i++) {
            kinds[i] = Terrain.kind(NAMES[i], i == AIR, OCCLUDING[i]);
            byte k = kinds[i];
            floor[i] = (k == Terrain.BUILT || k == Terrain.GROUND) && !Terrain.isValuable(NAMES[i]) && i != WATER;
            passes[i] = (k == Terrain.OPEN || k == Terrain.LEAF) && i != DOOR; // DOOR is closed, OPEN_DOOR open
            opener[i] = i == OPEN_DOOR;
        }
        return p.withTerrain(kinds, floor, passes, opener);
    }

    /** Block ids of chunks -2..2 (x, z from -32 to 47). */
    static final class Scene {
        final int[][][] ids = new int[80][H][80];

        void set(int x, int y, int z, int id) { if (x >= -32 && x < 48 && z >= -32 && z < 48 && y >= 0 && y < H) ids[x + 32][y][z + 32] = id; }

        int get(int x, int y, int z) { return ids[x + 32][y][z + 32]; }

        Scene ground() {
            for (int x = -32; x < 48; x++)
                for (int z = -32; z < 48; z++) {
                    for (int y = 0; y < 60; y++) set(x, y, z, STONE);
                    for (int y = 60; y < 63; y++) set(x, y, z, DIRT);
                    set(x, 63, z, GRASS);
                }
            // a cave with an ore in its wall, under chunk (0, 0)
            for (int x = 2; x < 14; x++) for (int z = 2; z < 14; z++) for (int y = 20; y < 26; y++) set(x, y, z, AIR);
            set(1, 22, 8, ORE);
            return this;
        }

        Scene giantTree() {
            for (int x = 4; x < 14; x++) for (int z = 4; z < 14; z++) for (int y = 64; y < 121; y++) set(x, y, z, LOG);
            for (int x = 3; x < 15; x++) for (int z = 3; z < 15; z++) for (int y = 121; y < 125; y++) set(x, y, z, LEAVES); // the top of the crown
            for (int x = -32; x < 48; x++)
                for (int z = -32; z < 48; z++) {
                    double d = Math.hypot(x - 8.5, z - 8.5);
                    if (d > 22) continue;
                    set(x, 100, z, LOG); // a dense log disc (branches)
                    for (int y = 101; y < 106; y++) if ((x * 7 + z * 3 + y) % 5 != 0) set(x, y, z, LEAVES); // leaves with air pockets
                    if (d > 18) for (int y = 90; y < 100; y++) set(x, y, z, LEAVES); // a hanging leaf rim
                }
            return this;
        }

        Scene house() {
            for (int x = 2; x < 14; x++)
                for (int z = 2; z < 14; z++)
                    for (int y = 64; y < 72; y++) {
                        boolean wall = x == 2 || x == 13 || z == 2 || z == 13 || y == 71;
                        set(x, y, z, wall ? PLANKS : AIR);
                    }
            set(2, 64, 8, DOOR);
            set(2, 65, 8, DOOR);
            set(8, 64, 8, CHEST);
            return this;
        }

        /** A log cabin (log walls and roof, no leaves) with a chest, and a 1x1 shaft to y 20 capped with a log and leaves. */
        Scene cabinAndShaft() {
            for (int x = 2; x < 10; x++)
                for (int z = 2; z < 10; z++)
                    for (int y = 64; y < 70; y++) set(x, y, z, x == 2 || x == 9 || z == 2 || z == 9 || y == 69 ? LOG : AIR);
            set(5, 64, 5, CHEST);
            for (int y = 21; y < 64; y++) set(13, y, 13, AIR);
            set(13, 63, 13, LOG);
            set(13, 64, 13, LEAVES);
            set(12, 22, 13, ORE);
            return this;
        }

        SurveyWorld survey() {
            SurveyWorld w = new SurveyWorld(MIN_Y, H);
            for (int x = -32; x < 48; x++)
                for (int z = -32; z < 48; z++)
                    for (int y = 0; y < H; y++) w.set(x, y, z, CLASS[get(x, y, z)]);
            return w.survey(-1, -1, 1, 1);
        }

        int[][] chunkIds(int cx, int cz) {
            int[][] out = new int[SECTIONS][4096];
            for (int y = 0; y < H; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) out[y >> 4][(y & 15) << 8 | z << 4 | x] = get(cx * 16 + x, y, cz * 16 + z);
            return out;
        }
    }

    record Outcome(int[][] ids, Viewer viewer) {}

    static Outcome send(Scene s, SurveyWorld surveyed, BlockTables t, int cx, int cz) {
        Engine e = new Engine(t, new Stats(), why -> { });
        WorldMasks wm = new WorldMasks(WORLD, MIN_Y, SECTIONS, MaskBuilder.fill(MIN_Y, SECTIONS, STONE, DEEPSLATE), (x, z) -> null);
        if (surveyed != null)
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) assertTrue(wm.put(surveyed.surveyOf(x, z)));
        e.worlds.put(WORLD, wm);
        e.protectedWorlds.add(WORLD);
        Viewer v = new Viewer(UUID.randomUUID(), "t", null, WORLD, MIN_Y, SECTIONS, p -> { });
        v.masked = true;
        byte[] out = new Filter(null, e, false).rewrite(v, Filter.Kind.CHUNK, WireFixtures.chunk(cx, cz, s.chunkIds(cx, cz), t, MIN_Y), WORLD);
        assertNotNull(out);
        ChunkPacket p = ChunkPacket.parse(out, 2, false);
        return new Outcome(SectionCodec.decode(p.sectionBuffer(), SECTIONS).ids, v);
    }

    /** Counts: above ground (y >= 64) cells sent as stone, cells that differ; underground cells shown. */
    record Count(int stoneAbove, int wrongAbove, int realBelowHidden, int[] shownBelow) {}

    static Count count(Scene s, int[][] out, int cx, int cz) {
        int stone = 0, wrong = 0, real = 0;
        int[] shownBelow = new int[64 * 256];
        for (int y = 0; y < H; y++)
            for (int k = 0; k < 256; k++) {
                int x = k & 15, z = k >> 4, got = out[y >> 4][(y & 15) << 8 | k], want = s.get(cx * 16 + x, y, cz * 16 + z);
                if (y >= 64) {
                    if (got == STONE && want != STONE) stone++;
                    if (got != want) wrong++;
                } else {
                    shownBelow[y * 256 + k] = got == want ? 1 : 0;
                    if (got == want) real++;
                }
            }
        return new Count(stone, wrong, real, shownBelow);
    }

    @Test
    void givenAGiantTree_whenFarAway_thenNothingAboveTheGroundIsStone_andTheUndergroundIsAsBefore() {
        Scene s = new Scene().ground().giantTree();
        SurveyWorld w = s.survey();
        for (int[] c : new int[][] {{0, 0}, {-1, 0}, {1, 1}}) {
            Count before = count(s, send(s, w, plain(), c[0], c[1]).ids(), c[0], c[1]);
            Outcome after = send(s, w, terrain(), c[0], c[1]);
            Count now = count(s, after.ids(), c[0], c[1]);
            System.out.println("tree chunk " + c[0] + "," + c[1] + ": stone above ground before " + before.stoneAbove() + ", after " + now.stoneAbove()
                    + "; underground real before " + before.realBelowHidden() + ", after " + now.realBelowHidden());
            if (c[0] == 0 && c[1] == 0) assertTrue(before.stoneAbove() > 1000, "the bug: the crown's underside and the trunk arrive as stone");
            assertEquals(0, now.stoneAbove(), "no stone above the ground");
            assertEquals(0, now.wrongAbove(), "everything of the tree and the air under it is real");
            int opened = 0;
            for (int i = 0; i < before.shownBelow().length; i++) {
                if (before.shownBelow()[i] == 1 && now.shownBelow()[i] == 0) fail("underground cell hidden now that was shown");
                if (before.shownBelow()[i] == 0 && now.shownBelow()[i] == 1) {
                    opened++;
                    assertEquals(63, i / 256, "only the grass under the crown is newly shown underground");
                }
            }
            System.out.println("  newly shown at y 63 (the grass under the crown): " + opened);
            // a player under the crown is not in a hidden cell any more (entity hiding)
            int px = c[0] * 16 + 1, pz = c[1] * 16 + 1;
            if (s.get(px, 64, pz) == AIR) assertFalse(after.viewer().state.hidden(px, 64, pz) && after.viewer().state.hidden(px, 65, pz));
        }
    }

    @Test
    void givenAGiantTreeInAChunkWithoutSurvey_thenTheFailClosedChunkShowsTheTree_andHidesTheCave() {
        Scene s = new Scene().ground().giantTree();
        // before: the fail-closed mask from the packet's heightmaps (the highest block, leaves and logs included)
        int[] worldSurface = new int[256];
        for (int k = 0; k < 256; k++) { int y = H - 1; while (y > 0 && s.get(k & 15, y, k >> 4) == AIR) y--; worldSurface[k] = y + 1; }
        long[][] old = MaskBuilder.failClosed(worldSurface, MIN_Y, SECTIONS);
        int oldHiddenAbove = 0;
        for (int y = 64; y < H; y++) for (int k = 0; k < 256; k++) if (!at.esoren.vystormantixray.mask.Cells.bit(old[y >> 4], (y & 15) << 8 | k)) oldHiddenAbove++;
        Count now = count(s, send(s, null, terrain(), 0, 0).ids(), 0, 0);
        System.out.println("fail-closed tree: cells above ground hidden (as stone) before " + oldHiddenAbove + ", stone after " + now.stoneAbove());
        assertTrue(oldHiddenAbove > 1000);
        assertEquals(0, now.stoneAbove());
        assertEquals(0, now.wrongAbove());
        int[][] out = send(s, null, terrain(), 0, 0).ids();
        assertEquals(STONE, out[22 >> 4][(22 & 15) << 8 | 8 << 4 | 1], "the ore in the cave wall is stone");
        assertEquals(STONE, out[22 >> 4][(22 & 15) << 8 | 8 << 4 | 8], "the cave is stone");
    }

    @Test
    void givenAClosedPlankHouse_thenItsInsideStaysHidden_butAsAirNotStone_andTheChestIsGone() {
        Scene s = new Scene().ground().house();
        SurveyWorld w = s.survey();
        int[][] before = send(s, w, plain(), 0, 0).ids();
        Outcome after = send(s, w, terrain(), 0, 0);
        int[][] now = after.ids();
        int chest = (64 & 15) << 8 | 8 << 4 | 8;
        assertEquals(STONE, before[4][chest], "before: the room was stone");
        assertEquals(GRASS, now[4][chest], "the chest is not sent, the room is filled with its floor (grass)");
        assertTrue(after.viewer().state.hidden(8, 64, 8), "the room is still hidden (a player inside is hidden by design)");
        int stoneAbove = 0, wallsWrong = 0;
        for (int y = 64; y < H; y++)
            for (int k = 0; k < 256; k++) {
                int x = k & 15, z = k >> 4, got = now[y >> 4][(y & 15) << 8 | k], want = s.get(x, y, z);
                if (got == STONE) stoneAbove++;
                if (want == PLANKS || want == DOOR) { if (got != want) wallsWrong++; }
                else if (got != GRASS && got != want) fail("hidden cell above ground as " + got);
            }
        assertEquals(0, stoneAbove);
        assertEquals(0, wallsWrong, "walls, roof and door are real");
        Count c = count(s, now, 0, 0), b = count(s, before, 0, 0);
        assertEquals(b.realBelowHidden(), c.realBelowHidden(), "underground unchanged");
    }

    @Test
    void givenALogCabinAndAShaftUnderALogLid_thenTheCabinStaysHiddenAsAir_andTheShaftAsStone() {
        Scene s = new Scene().ground().cabinAndShaft();
        SurveyWorld w = s.survey();
        Outcome o = send(s, w, terrain(), 0, 0);
        int[][] now = o.ids();
        assertTrue(o.viewer().state.hidden(5, 64, 5), "the cabin's inside is hidden");
        assertEquals(GRASS, now[4][(64 & 15) << 8 | 5 << 4 | 5], "its chest is not sent, the room is filled with its floor (grass)");
        for (int y = 21; y < 61; y++) { // the ground there counts 3 below the land (GROUND_SLACK)
            int k = (y & 15) << 8 | 13 << 4 | 13;
            if (o.viewer().state.hidden(13, y, 13)) assertEquals(y < 0 ? DEEPSLATE : STONE, now[y >> 4][k], "the shaft at y " + y + " is stone");
        }
        assertTrue(o.viewer().state.hidden(13, 40, 13), "the shaft is hidden");
        assertTrue(o.viewer().state.hidden(12, 22, 13), "the ore next to it is hidden");
        assertEquals(STONE, now[1][(22 & 15) << 8 | 13 << 4 | 12]);
        Outcome f = send(s, null, terrain(), 0, 0);
        assertTrue(f.viewer().state.hidden(13, 40, 13) && f.viewer().state.hidden(5, 64, 5), "fail-closed: the shaft and the cabin stay hidden");
        assertEquals(STONE, f.ids()[2][(40 & 15) << 8 | 13 << 4 | 13], "fail-closed: the shaft is stone");
    }

    @Test
    void givenTheSameTreeWithoutTerrainTables_thenTheRewriteIsTheOldOne() {
        Scene s = new Scene().ground().giantTree();
        SurveyWorld w = s.survey();
        BlockTables t = plain();
        int[][] a = send(s, w, t, 0, 0).ids();
        assertTrue(count(s, a, 0, 0).stoneAbove() > 0);
    }
}
