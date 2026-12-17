package at.esoren.vystormantixray.live;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CostTest {
    @Test void givenWorkInFinishedSeconds_whenAsked_thenMeanPerSecond() {
        AtomicLong now = new AtomicLong(1_000_000);
        Cost cost = new Cost(now::get);
        cost.start();
        cost.add(4_000_000);          // second 1000: 4 ms
        now.addAndGet(1000);
        cost.add(2_000_000);          // second 1001: 2 ms
        now.addAndGet(1000);          // second 1002 runs: 1000 and 1001 are finished
        cost.add(50_000_000);         // the running second does not count yet
        assertEquals(3.0, cost.millisPerSecond(), 1e-9);
    }

    @Test void givenIdleSeconds_whenAsked_thenTheyCountAsZero() {
        AtomicLong now = new AtomicLong(5_000_000);
        Cost cost = new Cost(now::get);
        cost.start();
        cost.add(6_000_000);
        now.addAndGet(3000);          // 5000 (6 ms), 5001 and 5002 idle, 5003 running
        assertEquals(2.0, cost.millisPerSecond(), 1e-9);
    }

    @Test void givenOldWork_whenAMinutePassed_thenForgotten() {
        AtomicLong now = new AtomicLong(9_000_000);
        Cost cost = new Cost(now::get);
        cost.start();
        cost.add(60_000_000);
        now.addAndGet(120_000);
        assertEquals(0.0, cost.millisPerSecond(), 1e-9);
    }

    @Test void givenNoFullSecond_whenAsked_thenZero() {
        Cost cost = new Cost(() -> 1234);
        cost.start();
        cost.add(1_000_000);
        assertEquals(0.0, cost.millisPerSecond(), 1e-9);
    }

    @Test void givenTimedWork_whenRun_thenCountedAndRunsOnce() {
        AtomicLong now = new AtomicLong(0);
        Cost cost = new Cost(now::get);
        cost.start();
        int[] runs = {0};
        cost.timed(() -> runs[0]++).run();
        assertEquals(1, runs[0]);
        assertThrows(IllegalStateException.class, () -> cost.timed(() -> { throw new IllegalStateException(); }).run());
    }
}
