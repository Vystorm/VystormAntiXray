package at.esoren.vystormantixray.mask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Vystorm Core client blocks (fake blocks a plugin shows one player, such as a portal view) at cells this viewer's
 * client has hidden. Core sends them as ordinary block and section updates, so the filter cannot tell them from real
 * updates by the packet; and Core's own answer ({@code ClientBlocks.shown}) may only be asked on the server thread,
 * while the filter runs on the connection's Netty thread. So:
 * <ul>
 * <li>every update at a hidden cell is put in {@link #takeQuestions questions}; the server thread asks Core about
 * those cells and the answers come back to the Netty thread ({@link #apply});</li>
 * <li>an update at a hidden cell passes only when its state is exactly what Core last answered it shows there
 * ({@link #decide}); the client then holds that client block ({@code fakes});</li>
 * <li>any other update at a hidden cell where the client holds a client block (a restore: Core sends the real block
 * again) becomes the cell's mask block, never the real block; without a client block it is dropped, as before;</li>
 * <li>an answer that differs from what the client holds is corrected right away: a client block that was dropped
 * because its answer was not there yet is sent, a client block Core no longer shows becomes the mask block.</li>
 * </ul>
 * So the real block of a hidden cell never reaches the client through this path, and a client block of a hidden cell
 * reaches it at the latest one answer later. Without the capability ({@code on} false) nothing is asked and every
 * update at a hidden cell is dropped, as before 0.2.2.
 * <p>
 * <b>Threads:</b> {@link #decide}, {@link #apply}, {@link #chunkSent}, {@link #forget} and {@link #clear} run on the
 * connection's Netty thread only (one viewer, one connection); {@link #takeQuestions} and {@link #post} on the server
 * thread; {@link #on} anywhere.
 */
public final class ClientCells {
    /** No client block at the cell (an answer), or: drop the update (a decision). */
    public static final int NONE = -1;
    /** At most this many cells wait for an answer; more are not asked (counted in {@link #questionsLost}). */
    public static final int MAX_QUESTIONS = 65_536;

    /** Answers of the server thread for one world: per cell what Core shows there, {@link #NONE} for nothing. */
    public record Answers(UUID world, long[] cells, int[] states) {}

    /** What {@link #apply} needs to know about the client's chunks, and where corrections go. */
    public interface Client {
        boolean hidden(int x, int y, int z);

        /** The block the client was sent at this hidden cell with the chunk; {@link #NONE} when not known. */
        int mask(int x, int y, int z);

        void send(int x, int y, int z, int state);
    }

    private volatile boolean on;
    private volatile Consumer<Answers> poster;

    // Netty thread: per chunk key, per cell key: what Core answered last / what the client holds as a client block
    private final Map<Long, Map<Long, Integer>> answers = new HashMap<>(), fakes = new HashMap<>();
    private int answerCount, fakeCount;
    /** answerCount + fakeCount, for the server thread's "nothing to correct" check. */
    private volatile int held;

    // any thread
    private final Set<Long> questions = ConcurrentHashMap.newKeySet();
    private volatile long questionsLost;

    public boolean on() { return on; }

    /** Switched on when Core has client blocks (server thread, before the connection's handlers go in). */
    public void on(boolean value) { on = value; }

    /** Where answers go: the connection's handlers put them on their Netty thread (set when they go in). */
    public void poster(Consumer<Answers> p) { poster = p; }

    public long questionsLost() { return questionsLost; }

    public int waiting() { return questions.size(); }

    /** Cells whose client block or answer is kept (Netty thread; tests and status). */
    public int fakes() { return fakeCount; }

    public int answers() { return answerCount; }

    // ---- keys -------------------------------------------------------------------------------------------------------

    /** A cell as one long (x and z 26 bits, y 12 bits, like the game's block positions). */
    public static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFFL);
    }

    public static int x(long key) { return (int) (key >> 38); }

    public static int y(long key) { return (int) (key << 52 >> 52); }

    public static int z(long key) { return (int) (key << 26 >> 38); }

    static long chunkOf(long key) { return ViewerState.key(x(key) >> 4, z(key) >> 4); }

    // ---- Netty thread -------------------------------------------------------------------------------------------------

    /**
     * An update with {@code state} at a cell that is hidden for this viewer: the state to send (the same state: pass,
     * another: the mask block) or {@link #NONE} to drop it. {@code mask} gives the cell's mask block.
     */
    public int decide(int x, int y, int z, int state, IntSupplier mask) {
        if (!on) return NONE;
        long key = key(x, y, z);
        ask(key);
        long chunk = chunkOf(key);
        Integer said = get(answers, chunk, key);
        if (said != null && said == state) {
            if (put(fakes, chunk, key, state)) fakeCount++;
            publish();
            return state;
        }
        // Core sent something else than its last answer: that answer is out of date (asked again above)
        if (said != null && remove(answers, chunk, key) != null) answerCount--;
        Integer had = remove(fakes, chunk, key);
        if (had == null) { publish(); return NONE; }
        fakeCount--;
        publish();
        int m = mask.getAsInt();
        // without a known mask block the client keeps the client block it has (never the real one); asked again
        return m < 0 ? NONE : m;
    }

    /**
     * An update at a hidden cell was dropped without its state being known (Vystorm Core's packet view judges single
     * block updates by position only): the cell is asked, and the answer corrects the client ({@link #apply}): a client
     * block Core shows there is sent, one it no longer shows becomes the mask block. What the client holds is unchanged.
     */
    public void dropped(int x, int y, int z) { if (on) ask(key(x, y, z)); }

    /** The server thread's answers, in the order they were asked: corrections go to {@code client.send}. */
    public void apply(long[] cells, int[] states, Client client) {
        for (int i = 0; i < cells.length; i++) {
            long key = cells[i];
            long chunk = chunkOf(key);
            int s = states[i];
            if (s >= 0) { if (put(answers, chunk, key, s)) answerCount++; }
            else if (remove(answers, chunk, key) != null) answerCount--;
            int x = x(key), y = y(key), z = z(key);
            if (!client.hidden(x, y, z)) {
                // shown now (revealed, or its chunk is gone): normal updates reach it, nothing kept for it
                if (remove(fakes, chunk, key) != null) fakeCount--;
                continue;
            }
            Integer had = get(fakes, chunk, key);
            if (s >= 0) {
                if (had == null || had != s) {
                    if (put(fakes, chunk, key, s)) fakeCount++;
                    client.send(x, y, z, s);
                }
            } else if (had != null) {
                int m = client.mask(x, y, z);
                if (m >= 0) {
                    remove(fakes, chunk, key);
                    fakeCount--;
                    client.send(x, y, z, m);
                }
            }
        }
        publish();
    }

    /** The client got this chunk (masked) again: it holds no client block there any more. */
    public void chunkSent(int cx, int cz) {
        Map<Long, Integer> m = fakes.remove(ViewerState.key(cx, cz));
        if (m != null) { fakeCount -= m.size(); publish(); }
    }

    /** The client dropped this chunk. */
    public void forget(int cx, int cz) {
        long chunk = ViewerState.key(cx, cz);
        Map<Long, Integer> f = fakes.remove(chunk), a = answers.remove(chunk);
        if (f != null) fakeCount -= f.size();
        if (a != null) answerCount -= a.size();
        if (f != null || a != null) publish();
        for (Iterator<Long> it = questions.iterator(); it.hasNext(); ) if (chunkOf(it.next()) == chunk) it.remove();
    }

    /** The client dropped its world (world change, configuration). */
    public void clear() {
        fakes.clear();
        answers.clear();
        fakeCount = answerCount = 0;
        questions.clear();
        publish();
    }

    private void ask(long key) {
        if (questions.size() >= MAX_QUESTIONS) { questionsLost++; return; }
        questions.add(key);
    }

    private void publish() { held = answerCount + fakeCount; }

    private static Integer get(Map<Long, Map<Long, Integer>> m, long chunk, long key) {
        Map<Long, Integer> c = m.get(chunk);
        return c == null ? null : c.get(key);
    }

    /** True when the cell was not there before. */
    private static boolean put(Map<Long, Map<Long, Integer>> m, long chunk, long key, int state) {
        return m.computeIfAbsent(chunk, k -> new HashMap<>()).put(key, state) == null;
    }

    private static Integer remove(Map<Long, Map<Long, Integer>> m, long chunk, long key) {
        Map<Long, Integer> c = m.get(chunk);
        if (c == null) return null;
        Integer old = c.remove(key);
        if (c.isEmpty()) m.remove(chunk);
        return old;
    }

    // ---- server thread ------------------------------------------------------------------------------------------------

    /** Up to {@code max} cells waiting for an answer (removed from the waiting set). */
    public long[] takeQuestions(int max) {
        if (questions.isEmpty() || max <= 0) return new long[0];
        long[] out = new long[Math.min(max, questions.size())];
        int n = 0;
        for (Iterator<Long> it = questions.iterator(); it.hasNext() && n < out.length; ) { out[n++] = it.next(); it.remove(); }
        return n == out.length ? out : java.util.Arrays.copyOf(out, n);
    }

    /**
     * Sends answers to the connection's Netty thread; skipped when none names a client block and nothing is kept
     * there (then there is nothing to correct).
     */
    public void post(Answers a, boolean anyClientBlock) {
        if (!anyClientBlock && held == 0) return;
        Consumer<Answers> p = poster;
        if (p != null) p.accept(a);
    }
}
