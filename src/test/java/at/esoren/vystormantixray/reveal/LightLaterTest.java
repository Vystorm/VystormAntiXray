package at.esoren.vystormantixray.reveal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class LightLaterTest {
    static BitSet bits(int... b) { BitSet s = new BitSet(); for (int i : b) s.set(i); return s; }

    @Test
    void givenADig_whenTicksPass_thenTheLightGoesOutTheNextTickAndOnceMoreLater() {
        LightLater l = new LightLater();
        l.add(3, -2, bits(5), 100);
        assertTrue(l.due(100).isEmpty(), "not in the tick of the change: the light engine has not run yet");
        List<LightLater.Due> d = l.due(100 + LightLater.SETTLE);
        assertEquals(1, d.size());
        assertEquals(3, d.get(0).cx());
        assertEquals(-2, d.get(0).cz());
        assertEquals(bits(5), d.get(0).sections());
        assertTrue(l.due(100 + LightLater.SETTLE + 1).isEmpty());
        assertEquals(1, l.due(100 + LightLater.SETTLE + LightLater.AGAIN).size(), "a second time, in case the light engine was still working");
        assertEquals(0, l.size());
        assertTrue(l.due(1000).isEmpty());
    }

    @Test
    void givenADigBurst_whenEveryTickDigs_thenTheLightStillGoesOutWithinTheLongestWait() {
        LightLater l = new LightLater();
        int sent = 0;
        long lastSent = -1;
        for (long t = 0; t < 30; t++) {
            l.add(0, 0, bits((int) (t % 3)), t);
            for (LightLater.Due d : l.due(t)) { sent++; lastSent = t; assertTrue(d.sections().cardinality() >= 1); }
        }
        assertTrue(sent >= 2, "a dig every tick never starves the light: " + sent);
        for (long t = 30; t < 60; t++) for (LightLater.Due d : l.due(t)) { sent++; lastSent = t; }
        assertTrue(lastSent >= 29 + LightLater.SETTLE, "the last change gets a send after it: " + lastSent);
        assertEquals(0, l.size());
    }

    @Test
    void givenSectionsOfTwoDigs_whenDue_thenOneUpdatePerChunkWithAllSections() {
        LightLater l = new LightLater();
        l.add(1, 1, bits(4), 10);
        l.add(1, 1, bits(5, 6), 10);
        l.add(2, 1, bits(4), 10);
        List<LightLater.Due> d = l.due(10 + LightLater.SETTLE);
        assertEquals(2, d.size());
        for (LightLater.Due x : d) if (x.cx() == 1) assertEquals(bits(4, 5, 6), x.sections());
    }

    @Test
    void givenAChangeAfterTheFirstSend_whenDue_thenItStartsOver() {
        LightLater l = new LightLater();
        l.add(0, 0, bits(1), 0);
        assertEquals(1, l.due(LightLater.SETTLE).size());
        l.add(0, 0, bits(2), 3);
        assertTrue(l.due(3).isEmpty());
        assertEquals(bits(1, 2), l.due(3 + LightLater.SETTLE).get(0).sections());
    }

    @Test
    void givenNoSections_whenAdded_thenNothingWaits() {
        LightLater l = new LightLater();
        l.add(0, 0, new BitSet(), 0);
        assertEquals(0, l.size());
    }

    @Test
    void recentEditsCount() {
        assertTrue(LightLater.recent(1000, 1000 + LightLater.RECENT_MILLIS - 1));
        assertFalse(LightLater.recent(1000, 1000 + LightLater.RECENT_MILLIS));
        assertFalse(LightLater.recent(0, 5), "no edit known");
    }
}
