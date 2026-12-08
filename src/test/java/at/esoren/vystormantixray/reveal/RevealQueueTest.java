package at.esoren.vystormantixray.reveal;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.Cells;
import java.util.List;
import org.junit.jupiter.api.Test;

class RevealQueueTest {
    static RevealSearch.Expansion expansion(int sections, int cellsEach, int firstChunk) {
        RevealSearch.Expansion e = new RevealSearch.Expansion();
        for (int i = 0; i < sections; i++) {
            long[] m = new long[64];
            for (int k = 0; k < cellsEach; k++) Cells.set(m, k);
            e.sections.put(RevealSearch.sectionKey(firstChunk + i, 0, 4), m);
            e.pairs.add(new RevealSearch.Pair(firstChunk + i, 0, 4, 1));
        }
        return e;
    }

    @Test
    void givenABigReveal_whenTaken_thenItIsSpreadOverTicksWithinTheBudget() {
        RevealQueue q = new RevealQueue();
        q.add(expansion(10, 1000, 0), false);
        assertEquals(10, q.size());
        int budget = 2 * (24 + 4000 + RevealQueue.LIGHT_BYTES) + 10;
        List<RevealQueue.Item> first = q.take(budget);
        assertEquals(2, first.size());
        assertTrue(q.queued(new RevealSearch.Pair(5, 0, 4, 1)), "pairs not sent yet stay queued");
        assertFalse(q.queued(new RevealSearch.Pair(0, 0, 4, 1)));
        int ticks = 1, sent = 2;
        while (q.size() > 0) { sent += q.take(budget).size(); ticks++; }
        assertEquals(10, sent);
        assertEquals(5, ticks);
        assertEquals(0, q.queuedBytes());
    }

    @Test
    void givenATinyBudget_thenStillOneSectionPerTick() {
        RevealQueue q = new RevealQueue();
        q.add(expansion(3, 4096, 0), false);
        assertEquals(1, q.take(1).size());
    }

    @Test
    void givenDiggingAndWalking_thenDiggingGoesFirstAndWhole() {
        RevealQueue q = new RevealQueue();
        q.add(expansion(4, 100, 0), false);
        q.add(expansion(5, 4096, 100), true);
        List<RevealQueue.Item> t = q.take(1);
        assertEquals(6, t.size(), "all five urgent ones plus one normal");
        assertEquals(100, RevealSearch.sectionX(t.get(0).section()));
    }

    @Test
    void givenPairsWithoutNewCells_thenTheyAreStillMarkedDone() {
        RevealQueue q = new RevealQueue();
        RevealSearch.Expansion e = new RevealSearch.Expansion();
        e.pairs.add(new RevealSearch.Pair(1, 1, 1, 7));
        q.add(e, false);
        assertTrue(q.queued(new RevealSearch.Pair(1, 1, 1, 7)));
        List<RevealQueue.Item> t = q.take(1000);
        assertEquals(1, t.size());
        assertNull(t.get(0).cells());
        assertEquals(1, t.get(0).pairs().size());
        assertFalse(q.queued(new RevealSearch.Pair(1, 1, 1, 7)));
    }
}
