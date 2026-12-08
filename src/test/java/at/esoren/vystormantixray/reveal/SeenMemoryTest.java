package at.esoren.vystormantixray.reveal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The seen memory on its own: survey match, merge, eviction, age, files. */
class SeenMemoryTest {
    static final UUID P = UUID.randomUUID(), W = UUID.randomUUID();
    static final long DAY = 86_400_000L;
    static final long[] NB = new long[4];

    static long[][] cells(int sections, int sec, int... ks) {
        long[][] m = new long[sections][];
        m[sec] = new long[64];
        for (int k : ks) m[sec][k >>> 6] |= 1L << (k & 63);
        return m;
    }

    @Test
    void givenRevealedCells_whenTheSameSurveyIsAsked_thenTheyComeBack_andAnotherSurveyDropsThem() {
        SeenMemory m = new SeenMemory(100, 30 * DAY);
        m.record(P, W, 3, -4, 11L, 7, NB, cells(24, 5, 1, 4000), 1000);
        SeenMemory.Chunk c = m.lookup(P, W, 3, -4, 11L, 7, NB, 0, 2000);
        assertNotNull(c);
        long[][] mask = c.asMask(24);
        assertEquals(1L << 1, mask[5][0] & (1L << 1));
        assertNull(m.lookup(P, W, 3, -4, 12L, 7, NB, 0, 3000), "the chunk changed (another open-cell hash): nothing comes back");
        assertNull(m.lookup(P, W, 3, -4, 11L, 7, NB, 0, 3000), "and the old memory is gone for good (fails toward hiding)");
        assertNull(m.lookup(UUID.randomUUID(), W, 3, -4, 11L, 7, NB, 0, 3000), "another player has nothing");
    }

    @Test
    void givenTheSameSurvey_thenRevealsAddUp_andAnotherSurveyReplaces() {
        SeenMemory m = new SeenMemory(100, 0);
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 1, 10), 0);
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 2, 20), 0);
        assertEquals(2, m.cells(P));
        m.record(P, W, 0, 0, 2L, 1, NB, cells(4, 3, 30), 0);
        assertEquals(1, m.cells(P), "a new survey starts over");
    }

    @Test
    void givenMoreChunksThanTheCap_thenTheOldestGo() {
        SeenMemory m = new SeenMemory(3, 0);
        for (int i = 0; i < 5; i++) m.record(P, W, i, 0, 1L, 1, NB, cells(4, 0, i), i * 1000L);
        assertEquals(3, m.chunks(P));
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, NB, 0, 9000));
        assertNull(m.lookup(P, W, 1, 0, 1L, 1, NB, 0, 9000));
        assertNotNull(m.lookup(P, W, 4, 0, 1L, 1, NB, 0, 9000));
    }

    @Test
    void givenAnAgeLimit_thenAChunkNotVisitedSinceIsDropped_andZeroKeepsForever() {
        SeenMemory m = new SeenMemory(100, 30 * DAY);
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 0, 1), 0);
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, NB, 0, 31 * DAY));
        SeenMemory forever = new SeenMemory(100, 0);
        forever.record(P, W, 0, 0, 1L, 1, NB, cells(4, 0, 1), 0);
        assertNotNull(forever.lookup(P, W, 0, 0, 1L, 1, NB, 0, 3650 * DAY));
    }

    @Test
    void givenAMemory_whenWrittenAndReadBack_thenItIsTheSame_andExpiredChunksAreNotRead() throws Exception {
        SeenMemory m = new SeenMemory(100, 30 * DAY);
        m.record(P, W, 5, 6, 42L, 9, NB, cells(24, 7, 0, 63, 64, 4095), 10 * DAY);
        m.record(P, W, 1, 1, 43L, 9, NB, cells(24, 2, 5), 0);
        assertTrue(m.dirty(P));
        byte[] b = m.encode(P);
        assertFalse(m.dirty(P));
        SeenMemory back = new SeenMemory(100, 30 * DAY);
        back.decode(P, b, 35 * DAY);
        assertEquals(1, back.chunks(P), "the chunk last seen on day 0 is older than 30 days");
        assertEquals(4, back.cells(P));
        assertNotNull(back.lookup(P, W, 5, 6, 42L, 9, NB, 0, 35 * DAY));
        assertThrows(java.io.IOException.class, () -> back.decode(P, new byte[] {1, 2, 3}, 0));
    }

    @Test
    void givenANeighbourChunkChangedSinceTheVisit_thenTheMemoryIsDropped_butAnUnknownNeighbourDoesNotMatter() {
        SeenMemory m = new SeenMemory(100, 0);
        m.record(P, W, 0, 0, 1L, 1, new long[] {5, 6, 0, 8}, cells(4, 0, 1), 0);
        assertNotNull(m.lookup(P, W, 0, 0, 1L, 1, new long[] {5, 6, 7, 0}, 0, 0), "unknown on one side: no veto");
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, new long[] {5, 9, 7, 8}, 0, 0), "the south neighbour changed (a room sealed next door)");
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, new long[] {5, 6, 7, 8}, 0, 0), "and it stays dropped");
    }

    @Test
    void givenAnEditAfterTheVisit_thenTheMemoryIsDropped() {
        SeenMemory m = new SeenMemory(100, 0);
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 0, 1), 1000);
        assertNotNull(m.lookup(P, W, 0, 0, 1L, 1, NB, 999, 2000), "an edit before the visit does not matter");
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, NB, 1500, 3000), "an edit after he left: forgotten");
    }

    @Test
    void givenForget_thenNothingIsLeft() {
        SeenMemory m = new SeenMemory(100, 0);
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 0, 1), 0);
        assertTrue(m.forget(P));
        assertNull(m.lookup(P, W, 0, 0, 1L, 1, NB, 0, 0));
        m.record(P, W, 0, 0, 1L, 1, NB, cells(4, 0, 1), 0);
        assertEquals(1, m.forgetAll());
        assertEquals(0, m.players());
    }

    @Test
    void sizeOfAHeavyExplorer() throws Exception {
        // 4096 chunks (the default cap), each with 3 sections of revealed cave cells at a quarter density
        SeenMemory m = new SeenMemory(4096, 0);
        java.util.Random r = new java.util.Random(1);
        for (int c = 0; c < 4096; c++) {
            long[][] x = new long[24][];
            for (int s = 3; s < 6; s++) { x[s] = new long[64]; for (int i = 0; i < 64; i++) x[s][i] = r.nextLong() & r.nextLong(); }
            m.record(P, W, c % 64, c / 64, c, 1, NB, x, c);
        }
        byte[] b = m.encode(P);
        System.out.println("SEEN file for 4096 chunks x 3 sections at 25 % density: " + b.length / 1024 + " KiB");
        assertTrue(b.length < 8 << 20);
    }
}
