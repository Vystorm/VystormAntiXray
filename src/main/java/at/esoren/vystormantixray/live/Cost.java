package at.esoren.vystormantixray.live;

/**
 * Main-thread time of the plugin's repeating work (reveal searches, line of sight, entity hiding, decisions), summed
 * per wall-clock second over the last minute, for the "cost" line of {@code /antixray status}: what the anti-xray
 * really costs the server, as a number an owner can compare with the 1000 ms a second has. Thread-safe and cheap.
 * Internal, not API.
 */
public final class Cost {
    static final int SECONDS = 60;

    private final long[] nanos = new long[SECONDS];
    private final long[] second = new long[SECONDS];
    private final java.util.function.LongSupplier clock;

    Cost(java.util.function.LongSupplier millisClock) { this.clock = millisClock; }

    public Cost() { this(System::currentTimeMillis); }

    /** Runs {@code work} and counts its time; exceptions pass through (counted too). */
    public Runnable timed(Runnable work) {
        return () -> {
            long t0 = System.nanoTime();
            try { work.run(); } finally { add(System.nanoTime() - t0); }
        };
    }

    synchronized void add(long workNanos) {
        long s = clock.getAsLong() / 1000;
        int slot = (int) Math.floorMod(s, SECONDS);
        if (second[slot] != s) { second[slot] = s; nanos[slot] = 0; }
        nanos[slot] += Math.max(0, workNanos);
    }

    /**
     * Mean milliseconds per second over the finished seconds of the last minute (the running second is left out, it
     * is not over yet); seconds without any work count as 0. 0 before the first full second. Internal, not API.
     */
    public synchronized double millisPerSecond() {
        long now = clock.getAsLong() / 1000;
        long total = 0;
        int seconds = 0;
        for (long s = now - SECONDS + 1; s < now; s++) {
            int slot = (int) Math.floorMod(s, SECONDS);
            if (second[slot] == s) total += nanos[slot];
            if (s >= first) seconds++;
        }
        return seconds == 0 ? 0 : total / 1e6 / seconds;
    }

    /** The first second that counted (seconds before the plugin ran do not lower the mean). */
    private long first = Long.MAX_VALUE;

    /** Marks the start of measuring (the plugin's timers start now). */
    public synchronized void start() { first = clock.getAsLong() / 1000; }
}
