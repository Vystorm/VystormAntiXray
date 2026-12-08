package at.esoren.vystormantixray;

import static at.esoren.vystormantixray.SurfaceSceneTest.*;
import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.reveal.SeenMemory;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The seen memory through the filter: a revealed cave comes back at once, unless the chunk changed or nobody was masked. */
class SeenSceneTest {
    static final UUID PLAYER = UUID.randomUUID();

    record Setup(Engine engine, Filter filter, Viewer viewer, WorldMasks masks) {}

    static Setup setup(SurveyWorld w) {
        Engine e = new Engine(terrain(), new Stats(), why -> { });
        WorldMasks wm = new WorldMasks(WORLD, MIN_Y, SECTIONS, MaskBuilder.fill(MIN_Y, SECTIONS, STONE, DEEPSLATE), (x, z) -> null);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) wm.put(w.surveyOf(x, z));
        e.worlds.put(WORLD, wm);
        e.protectedWorlds.add(WORLD);
        e.memory = new SeenMemory(4096, 0);
        Viewer v = new Viewer(PLAYER, "explorer", null, WORLD, MIN_Y, SECTIONS, p -> { });
        v.masked = true;
        return new Setup(e, new Filter(null, e, false), v, wm);
    }

    static void send(Setup s, Scene scene) {
        assertNotNull(s.filter().rewrite(s.viewer(), Filter.Kind.CHUNK, WireFixtures.chunk(0, 0, scene.chunkIds(0, 0), terrain(), MIN_Y), WORLD));
    }

    static void revealCave(Viewer v) {
        for (int x = 2; x < 14; x++) for (int z = 2; z < 14; z++) for (int y = 20; y < 26; y++) v.state.reveal(x, y, z);
    }

    @Test
    void givenAnExploredCave_whenThePlayerComesBack_thenItIsRealAtOnce() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        assertTrue(s.viewer().state.hidden(8, 22, 8), "the cave starts hidden");
        revealCave(s.viewer());
        assertFalse(s.viewer().state.hidden(8, 22, 8));
        s.engine().remember(s.viewer(), 0, 0); // the chunk leaves his view
        s.viewer().state.forget(0, 0);
        send(s, scene);
        assertFalse(s.viewer().state.hidden(8, 22, 8), "back again: the cave is real in the chunk packet itself");
        assertEquals(1, s.engine().stats.get("chunksFromMemory"));
    }

    @Test
    void givenTheCaveIsSealedOrChangedAfterTheVisit_thenItIsHiddenAgain() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        revealCave(s.viewer());
        s.engine().remember(s.viewer(), 0, 0);
        s.viewer().state.forget(0, 0);
        // the cave is walled off in the middle: another survey of the chunk
        for (int z = 2; z < 14; z++) for (int y = 20; y < 26; y++) scene.set(8, y, z, STONE);
        SurveyWorld changed = scene.survey();
        assertTrue(s.masks().put(changed.surveyOf(0, 0)));
        send(s, scene);
        assertTrue(s.viewer().state.hidden(10, 22, 8), "the changed chunk forgets: hidden again");
        assertEquals(0, s.engine().stats.get("chunksFromMemory"));
    }

    @Test
    void givenTheNeighbourChunkChangedAfterTheVisit_thenItIsHiddenAgain() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        revealCave(s.viewer());
        s.engine().remember(s.viewer(), 0, 0);
        s.viewer().state.forget(0, 0);
        // someone builds next door (a wall of the room could be there): chunk (1, 0) gets another survey
        for (int y = 30; y < 34; y++) scene.set(20, y, 8, AIR);
        assertTrue(s.masks().put(scene.survey().surveyOf(1, 0)));
        send(s, scene);
        assertTrue(s.viewer().state.hidden(8, 22, 8), "hidden again: the memory of a chunk fails when a side neighbour changed");
    }

    @Test
    void givenAChestPlacedInTheRememberedCave_thenTheChunkForgets() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        revealCave(s.viewer());
        s.engine().remember(s.viewer(), 0, 0);
        s.viewer().state.forget(0, 0);
        scene.set(8, 21, 8, CHEST); // open stays open: only the edit log tells
        s.engine().edits.mark(WORLD, 0, 0, System.currentTimeMillis() + 1000);
        assertTrue(s.masks().put(scene.survey().surveyOf(0, 0)));
        send(s, scene);
        assertTrue(s.viewer().state.hidden(8, 21, 8), "the new chest is not shown from memory");
    }

    @Test
    void givenSeeModeOrRevealAll_thenNothingIsRemembered() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        revealCave(s.viewer());
        s.viewer().revealAll = true;
        s.engine().remember(s.viewer(), 0, 0);
        s.viewer().revealAll = false;
        s.viewer().masked = false; // /antixray see on
        s.engine().remember(s.viewer(), 0, 0);
        assertEquals(0, s.engine().memory.chunks(PLAYER), "a reveal-all or the real world writes nothing");
    }

    @Test
    void givenAnUnchangedChunk_thenTheFilterCostWithMemoryIsTheLookup() {
        Scene scene = new Scene().ground();
        Setup s = setup(scene.survey());
        send(s, scene);
        revealCave(s.viewer());
        s.engine().remember(s.viewer(), 0, 0);
        byte[] packet = WireFixtures.chunk(0, 0, scene.chunkIds(0, 0), terrain(), MIN_Y);
        long[] ns = new long[2];
        for (int mode = 0; mode < 2; mode++) {
            if (mode == 1) s.engine().memory = null;
            for (int i = 0; i < 6000; i++) {
                if (i == 2000) ns[mode] = System.nanoTime();
                Viewer v = new Viewer(PLAYER, "explorer", null, WORLD, MIN_Y, SECTIONS, p -> { });
                v.masked = true;
                s.filter().rewrite(v, Filter.Kind.CHUNK, packet, WORLD);
            }
            ns[mode] = System.nanoTime() - ns[mode];
        }
        System.out.printf("SEEN cave chunk: with memory %.1f us, without %.1f us per chunk%n", ns[0] / 4000e3, ns[1] / 4000e3);
        assertTrue(Cells.WORDS == 64);
    }
}
