package at.esoren.vystormantixray;

import static at.esoren.vystormantixray.SurfaceSceneTest.*;
import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.ChunkPacket;
import at.esoren.vystormantixray.wire.SectionCodec;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Rooms across chunk borders and under paving (review findings 2026-11-27): one world, chunks sent one after another. */
class RoomsBorderTest {
    static final class World {
        final Engine engine = new Engine(terrain(), new Stats(), why -> { });
        final WorldMasks masks = new WorldMasks(WORLD, MIN_Y, SECTIONS, MaskBuilder.fill(MIN_Y, SECTIONS, STONE, DEEPSLATE), (x, z) -> null);
        Scene scene;

        World(Scene scene) {
            this.scene = scene;
            survey();
            engine.worlds.put(WORLD, masks);
            engine.protectedWorlds.add(WORLD);
        }

        void survey() { SurveyWorld w = scene.survey(); for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) masks.put(w.surveyOf(x, z)); }

        Viewer viewer() { Viewer v = new Viewer(UUID.randomUUID(), "t", null, WORLD, MIN_Y, SECTIONS, p -> { }); v.masked = true; return v; }

        int[][] send(Viewer v, int cx, int cz) {
            byte[] out = new Filter(null, engine, false).rewrite(v, Filter.Kind.CHUNK, WireFixtures.chunk(cx, cz, scene.chunkIds(cx, cz), terrain(), MIN_Y), WORLD);
            return SectionCodec.decode(ChunkPacket.parse(out, 2, false).sectionBuffer(), SECTIONS).ids;
        }
    }

    static int at(int[][] ids, int x, int y, int z) { return ids[y >> 4][(y & 15) << 8 | (z & 15) << 4 | (x & 15)]; }

    /** A long plank hall over the border of chunks 0 and 1 (x 9..30, z 3..11, y 64..70) with a window at its west end. */
    static Scene hall(boolean window) {
        Scene s = new Scene().ground();
        RoomsSceneTest.box(s, 9, 64, 3, 30, 70, 11, PLANKS);
        if (window) s.set(9, 66, 7, GLASS);
        s.set(27, 65, 7, CHEST);
        return s;
    }

    @Test
    void givenAHallOverAChunkBorderWithAWindow_thenBothPartsOpen_andWhenTheWindowIsWalledUpNothingStaysOpen() {
        World w = new World(hall(true));
        Viewer v = w.viewer();
        w.send(v, 0, 0);
        int[][] east = w.send(v, 1, 0);
        assertEquals(CHEST, at(east, 27, 65, 7), "the far end of the hall, in the next chunk, is real");
        // the window is walled up: a new survey; a new viewer gets both chunks again
        w.scene.set(9, 66, 7, PLANKS);
        w.survey();
        Viewer later = w.viewer();
        w.send(later, 1, 0);
        w.send(later, 0, 0);
        int[][] again = w.send(later, 1, 0);
        assertTrue(later.state.hidden(27, 65, 7), "no chunk keeps the other open: the closed hall is hidden");
        assertEquals(PLANKS, at(again, 27, 65, 7), "as its floor");
    }

    @Test
    void givenARoomUpToAChunkBorder_thenItsWallInTheNextChunkIsReal() {
        Scene s = new Scene().ground();
        RoomsSceneTest.box(s, 2, 64, 3, 16, 70, 11, PLANKS); // its east wall at x 16 is in chunk 1
        s.set(2, 66, 7, GLASS);
        World w = new World(s);
        Viewer v = w.viewer();
        w.send(v, 0, 0);
        int[][] east = w.send(v, 1, 0);
        assertFalse(v.state.hidden(16, 66, 7), "the wall cell next to the room is shown");
        assertEquals(PLANKS, at(east, 16, 66, 7));
    }

    @Test
    void givenABunkerUnderPavingWithASkylight_thenItStaysUnderground() {
        Scene s = new Scene().ground();
        for (int x = 1; x <= 14; x++) for (int z = 1; z <= 14; z++) s.set(x, 63, z, BRICKS); // a plaza at the level of the land
        for (int x = 3; x <= 12; x++) for (int z = 3; z <= 12; z++) for (int y = 50; y <= 62; y++) s.set(x, y, z, AIR);
        s.set(7, 63, 7, GLASS); // a skylight
        s.set(12, 51, 12, CHEST); // more than 8 steps from the skylight's sky column (the survey shows that part, as before)
        World w = new World(s);
        Viewer v = w.viewer();
        int[][] ids = w.send(v, 0, 0);
        assertTrue(v.state.hidden(12, 51, 12), "the bunker is not opened by its skylight");
        assertEquals(STONE, at(ids, 12, 51, 12), "and it is stone (underground), not floor material");
    }
}
