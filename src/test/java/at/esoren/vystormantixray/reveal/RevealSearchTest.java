package at.esoren.vystormantixray.reveal;

import static at.esoren.vystormantixray.HandRooms.*;
import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.HandRooms;
import at.esoren.vystormantixray.SurveyWorld;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ViewerState;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RevealSearchTest {
    static final SurveyWorld W = HandRooms.build();

    /** A viewer holding chunks 0..3 x 0..2 with their base masks. */
    static ViewerState viewer() {
        ViewerState v = new ViewerState(SurveyWorld.ID, W.minY, W.height >> 4);
        for (int cx = 0; cx <= 3; cx++) for (int cz = 0; cz <= 2; cz++) v.sent(cx, cz, W.base(cx, cz).shown(), false);
        return v;
    }

    /** Applies an expansion to the viewer as the sender would (marks the cells and pairs). */
    static void apply(ViewerState v, RevealSearch.Expansion e) {
        for (Map.Entry<Long, long[]> s : e.sections.entrySet()) {
            int cx = RevealSearch.sectionX(s.getKey()), cz = RevealSearch.sectionZ(s.getKey()), sec = RevealSearch.sectionIndex(s.getKey());
            for (int k = 0; k < 4096; k++) if (Cells.bit(s.getValue(), k)) v.chunk(cx, cz).reveal(sec, k);
        }
        for (RevealSearch.Pair p : e.pairs) v.chunk(p.cx(), p.cz()).addPair(at.esoren.vystormantixray.mask.ViewChunk.pair(p.section(), p.room()));
    }

    static int count(RevealSearch.Expansion e, int[] box) {
        int n = 0;
        for (Map.Entry<Long, long[]> s : e.sections.entrySet()) {
            int x0 = RevealSearch.sectionX(s.getKey()) * 16, z0 = RevealSearch.sectionZ(s.getKey()) * 16, y0 = W.minY + RevealSearch.sectionIndex(s.getKey()) * 16;
            for (int k = 0; k < 4096; k++) if (Cells.bit(s.getValue(), k) && HandRooms.in(box, x0 + (k & 15), y0 + (k >> 8), z0 + ((k >> 4) & 15))) n++;
        }
        return n;
    }

    @Test void forwardRayReachesDownTheTrackAndStopsAtTheWall() {
        WorldCells tunnel = new WorldCells() {
            public int minY() { return 0; }
            public int maxY() { return 16; }
            public boolean open(int x, int y, int z) { return z == 0 && y == 4 && x >= 0 && x < 80; }
            public int room(int x, int y, int z) { return UNKNOWN; }
        };
        var settings = new RevealSearch.Settings(1, 48, 1, 0);
        var found = RevealSearch.search(tunnel, .5, 4.5, .5, settings, new double[]{1, 0, 0});
        assertTrue(found.cells.contains(RevealSearch.pack(79, 4, 0)));
        assertFalse(found.cells.contains(RevealSearch.pack(81, 4, 0)));
    }

    static int volume(int[] b) { return (b[3] - b[0] + 1) * (b[4] - b[1] + 1) * (b[5] - b[2] + 1); }

    @Test
    void givenAPlayerAtTheBottomOfTheShaft_whenSearched_thenRoomRIsRevealedWholeInBothSectionsAndNothingSealed() {
        ViewerState v = viewer();
        WorldCells w = W.cells();
        RevealSearch.Found f = RevealSearch.search(w, 24.5, 20 + 1.62, 24.5, RevealSearch.Settings.DEFAULT);
        RevealSearch.Expansion e = RevealSearch.expand(w, f, v, p -> false);
        assertEquals(volume(R), count(e, R), "every cell of R, in both sections and both chunks");
        assertEquals(0, count(e, S1), "nothing of the sealed cave S1");
        assertEquals(0, count(e, S2), "nothing of the sealed room S2 behind the wall");
        assertTrue(e.pairs.size() >= 4, "R spans two sections in two chunks: " + e.pairs);
        apply(v, e);
        assertFalse(v.hidden(WALL[0], WALL[1], WALL[2]), "the wall between R and S2 is shown (shell of R)");
        assertTrue(v.hidden(53, 16, 24), "S2 stays hidden");
        // a second search from the same place finds nothing new
        RevealSearch.Expansion again = RevealSearch.expand(w, RevealSearch.search(w, 24.5, 21.62, 24.5, RevealSearch.Settings.DEFAULT), v, p -> false);
        assertTrue(again.isEmpty(), "nothing new: " + again.pairs);
    }

    @Test
    void givenAPlayerOnTheSurfaceFarFromTheShaft_whenSearched_thenNothingUndergroundIsRevealed() {
        ViewerState v = viewer();
        WorldCells w = W.cells();
        RevealSearch.Expansion e = RevealSearch.expand(w, RevealSearch.search(w, 60.5, GROUND + 1 + 1.62, 44.5, RevealSearch.Settings.DEFAULT), v, p -> false);
        assertEquals(0, count(e, R) + count(e, S1) + count(e, S2));
    }

    @Test
    void givenRayFanOnly_whenTheEyeLooksDownTheTunnel_thenTheRoomIsSeenBeyondTheFloodLead() {
        ViewerState v = viewer();
        WorldCells w = W.cells();
        RevealSearch.Settings s = new RevealSearch.Settings(1, 48, 2048, 0);
        RevealSearch.Expansion e = RevealSearch.expand(w, RevealSearch.search(w, 26.5, 21.62, 24.5, s), v, p -> false);
        assertTrue(count(e, R) > 0, "line of sight down the straight tunnel reaches R");
        assertEquals(0, count(e, S2));
    }

    @Test
    void givenTheWallIsDug_whenDigging_thenAllOfS2IsRevealedAtOnceInBothSections() {
        ViewerState v = viewer();
        WorldCells w = W.cells();
        apply(v, RevealSearch.expand(w, RevealSearch.search(w, 24.5, 21.62, 24.5, RevealSearch.Settings.DEFAULT), v, p -> false));
        RevealSearch.Found f = RevealSearch.dig(w, WALL[0], WALL[1], WALL[2], 24);
        RevealSearch.Expansion e = RevealSearch.expand(w.withOpen(WALL[0], WALL[1], WALL[2]), f, v, p -> false);
        assertEquals(volume(S2), count(e, S2), "the whole of S2, also the part below y 16 (the spike left a stone block floating there)");
        assertEquals(0, count(e, S1));
    }

    @Test
    void givenNoRoomData_whenSearched_thenOpenCellsAreRevealedOneByOneWithTheirShell() {
        ViewerState v = viewer();
        WorldCells w = W.cellsWithoutRooms();
        RevealSearch.Expansion e = RevealSearch.expand(w, RevealSearch.search(w, 24.5, 21.62, 24.5, RevealSearch.Settings.DEFAULT), v, p -> false);
        assertTrue(e.pairs.isEmpty());
        assertTrue(count(e, TUNNEL) > 0, "the tunnel cells");
        assertEquals(0, count(e, S1) + count(e, S2));
    }

    @Test
    void givenUnknownChunks_whenSearched_thenTheyCountAsSolid() {
        ViewerState v = viewer();
        SurveyWorld empty = new SurveyWorld(W.minY, W.height);
        WorldCells w = empty.cells();
        RevealSearch.Found f = RevealSearch.search(w, 24.5, 21.62, 24.5, RevealSearch.Settings.DEFAULT);
        assertEquals(0, f.floodCells);
        assertTrue(RevealSearch.expand(w, f, v, p -> false).isEmpty());
    }

    @Test
    void sectionKeysAndPackedCellsRoundTripWithNegativeCoordinates() {
        long k = RevealSearch.sectionKey(-30000, 12345, 23);
        assertEquals(-30000, RevealSearch.sectionX(k));
        assertEquals(12345, RevealSearch.sectionZ(k));
        assertEquals(23, RevealSearch.sectionIndex(k));
        long p = RevealSearch.pack(-29999999, -64, 29999999);
        assertEquals(-29999999, RevealSearch.unpackX(p));
        assertEquals(-64, RevealSearch.unpackY(p));
        assertEquals(29999999, RevealSearch.unpackZ(p));
    }
}
