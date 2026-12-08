package at.esoren.vystormantixray.mask;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ViewerStateTest {
    static long[][] base(int sections, long[] each) { long[][] m = new long[sections][]; java.util.Arrays.fill(m, each); return m; }

    @Test
    void givenARevealedCell_whenTheChunkIsSentAgain_thenItStaysShown() {
        ViewerState v = new ViewerState(UUID.randomUUID(), -64, 4);
        v.sent(0, 0, base(4, Cells.NONE), true);
        assertTrue(v.hidden(3, -60, 3));
        assertTrue(v.reveal(3, -60, 3));
        assertFalse(v.reveal(3, -60, 3), "only once");
        assertFalse(v.hidden(3, -60, 3));
        v.sent(0, 0, base(4, Cells.NONE), false);
        assertFalse(v.hidden(3, -60, 3), "never hidden again while the client keeps the chunk");
    }

    @Test
    void givenAShownBase_whenANarrowerBaseIsSent_thenTheUnionStays() {
        ViewerState v = new ViewerState(UUID.randomUUID(), 0, 2);
        v.sent(1, 1, base(2, Cells.ALL), false);
        v.sent(1, 1, base(2, Cells.NONE), false);
        assertFalse(v.hidden(20, 5, 20));
    }

    @Test
    void givenAForgottenChunk_whenSentAgain_thenItStartsFromItsBase() {
        ViewerState v = new ViewerState(UUID.randomUUID(), 0, 2);
        v.sent(0, 0, base(2, Cells.NONE), false);
        v.reveal(1, 1, 1);
        v.chunk(0, 0).addPair(ViewChunk.pair(0, 3));
        v.forget(0, 0);
        assertFalse(v.hidden(1, 1, 1), "a chunk the client does not hold counts as not hidden (packets are ignored)");
        v.sent(0, 0, base(2, Cells.NONE), false);
        assertTrue(v.hidden(1, 1, 1));
        assertFalse(v.chunk(0, 0).pairRevealed(ViewChunk.pair(0, 3)));
    }

    @Test
    void givenAWorldChange_thenEverythingIsDropped() {
        ViewerState v = new ViewerState(UUID.randomUUID(), 0, 2);
        v.sent(0, 0, base(2, Cells.NONE), false);
        v.world(UUID.randomUUID(), -64, 24);
        assertNull(v.chunk(0, 0));
        assertEquals(24, v.sections());
    }

    @Test
    void givenALateSurvey_whenTheBaseWidens_thenOnlyNewlyShownCellsAreReported() {
        ViewerState v = new ViewerState(UUID.randomUUID(), 0, 1);
        long[] some = new long[64];
        Cells.set(some, 5);
        ViewChunk vc = v.sent(0, 0, new long[][] {some}, true);
        vc.reveal(0, 6);
        long[] wider = new long[64];
        Cells.set(wider, 5);
        Cells.set(wider, 6);
        Cells.set(wider, 7);
        long[][] added = vc.widenBase(new long[][] {wider});
        assertEquals(1, Cells.count(added[0]), "only cell 7 is new (5 was in the base, 6 revealed)");
        assertTrue(Cells.bit(added[0], 7));
        assertFalse(vc.failClosed());
    }

    @Test
    void effectiveMaskIsBaseOrRevealed() {
        ViewerState v = new ViewerState(UUID.randomUUID(), 0, 2);
        v.sent(0, 0, new long[][] {Cells.ALL, Cells.NONE}, false);
        v.reveal(0, 17, 0);
        long[][] e = v.chunk(0, 0).effective();
        assertSame(Cells.ALL, e[0]);
        assertEquals(1, Cells.count(e[1]));
    }

    @Test
    void givenAWorldChange_thenALayerTakenBeforeKeepsItsWorldHeightAndChunks_andNothingRecordedIntoItReachesTheNewWorld() {
        UUID overworld = UUID.randomUUID(), nether = UUID.randomUUID();
        ViewerState v = new ViewerState(overworld, -64, 24);
        ViewerState.Layer before = v.layer();
        v.world(nether, 0, 16);
        assertEquals(overworld, before.world());
        assertEquals(-64, before.minY());
        assertEquals(24, before.sections(), "world, height and chunks are one snapshot");
        before.sent(1, 1, base(24, Cells.NONE), true); // a late writer still on the old layer
        assertNull(v.chunk(1, 1), "a chunk of the old world never shows up in the new one");
        assertEquals(nether, v.world());
        assertEquals(16, v.sections());
        assertEquals(0, v.minY());
        v.sent(2, 2, base(16, Cells.NONE), true);
        assertEquals(16, v.chunk(2, 2).sections(), "chunks of the new world get its height");
    }

    @Test
    void givenClear_thenTheWorldStays_andTheChunksAreGone() {
        UUID w = UUID.randomUUID();
        ViewerState v = new ViewerState(w, -64, 24);
        v.sent(0, 0, base(24, Cells.NONE), true);
        v.clear();
        assertEquals(w, v.world());
        assertNull(v.chunk(0, 0));
        assertFalse(v.hidden(1, -60, 1));
    }
}
