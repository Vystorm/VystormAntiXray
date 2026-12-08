package at.esoren.vystormantixray.mask;

import java.util.HashSet;
import java.util.Set;

/**
 * What one viewer's client holds of one chunk: the mask it was sent with ({@code base}) plus every cell revealed since
 * ({@code extra}) and the (section, room) pairs revealed. Revealed cells are never hidden again while the client keeps
 * the chunk: a chunk sent again keeps the union of the old and the new base. Read on Netty threads, written on the
 * server thread and the Netty thread (base on send): base is swapped as a whole, extra words only grow.
 */
public final class ViewChunk {
    final int sections;
    private volatile long[][] base;
    private volatile boolean failClosed;
    private final long[][] extra;
    private final Set<Long> pairs = new HashSet<>();
    /** The survey the chunk was sent under (seen memory): its open-cell and rule hash; {@code mixed} once two differed. */
    private long openHash;
    private int ruleHash;
    private boolean surveyed, mixed;
    private long[] neighbours = new long[4];
    private long sentAt;

    /**
     * Cells hidden again although the base or a reveal showed them: a plugin restores what was hidden there (an undo of
     * a bulk edit). They stay hidden until a reveal finds them again.
     */
    private final long[][] covered;
    /** Covered cells whose client still shows what it was sent before: their next block update becomes the mask block. */
    private final long[][] coverPending;
    /**
     * Until when (milliseconds) covered cells are left alone by the ordinary reveals (walking, digging): the restore is
     * still being written and the open cells of the world still show the old space. The edit's own reveal ends it.
     */
    private volatile long guardUntil;
    /** How long a cover guards its cells at most when the edit's reveal never comes. */
    public static final long GUARD_MILLIS = 10_000;

    ViewChunk(int sections) {
        this.sections = sections;
        this.extra = new long[sections][];
        this.covered = new long[sections][];
        this.coverPending = new long[sections][];
    }

    /** A chunk state kept by nobody (a chunk of a world the viewer's state no longer follows): just its mask. */
    public static ViewChunk detached(int sections, long[][] base, boolean failClosed) {
        ViewChunk vc = new ViewChunk(sections);
        vc.sent(base, failClosed);
        return vc;
    }

    public int sections() { return sections; }

    /** The blocks the last chunk packet put into hidden cells: {@code fill} per section, and the room floors above it. */
    private record Masks(int[] fill, int[] floorCells, int[] floorIds, int floors) {}

    private volatile Masks masks;

    /**
     * Notes what the chunk packet just sent put into its hidden cells: the section's fill, except the cells listed in
     * {@code floorCells} (ascending {@code section << 12 | cell}), which got {@code floorIds} (rooms above the ground).
     */
    public void masks(int[] fill, int[] floorCells, int[] floorIds, int floors) { masks = new Masks(fill, floorCells, floorIds, floors); }

    /** The block the client was sent at a hidden cell with this chunk; -1 when no masked chunk was noted. */
    public int maskId(int sec, int k) {
        Masks m = masks;
        if (m == null || m.fill == null || sec < 0 || sec >= m.fill.length) return -1;
        if (m.floors > 0) {
            int i = java.util.Arrays.binarySearch(m.floorCells, 0, m.floors, sec << 12 | k);
            if (i >= 0) return m.floorIds[i];
        }
        return m.fill[sec];
    }

    public boolean failClosed() { return failClosed; }

    /** The chunk goes out (again) with this base mask; the shown part never shrinks. */
    synchronized void sent(long[][] newBase, boolean failClosedNow) {
        long[][] old = base;
        if (old == null) { base = newBase; failClosed = failClosedNow; return; }
        long[][] union = new long[sections][];
        for (int s = 0; s < sections; s++) union[s] = Cells.or(old[s], newBase[s]);
        base = union;
        failClosed = failClosed && failClosedNow;
    }

    /** Cells shown now beyond the base the client got: true per newly shown cell; used for corrections. */
    public synchronized long[][] widenBase(long[][] newBase) {
        long[][] old = base;
        long[][] added = new long[sections][];
        long[][] union = new long[sections][];
        for (int s = 0; s < sections; s++) {
            long[] o = old == null ? Cells.NONE : old[s], n = newBase[s];
            union[s] = Cells.or(o, n);
            long[] e = extra[s], c = covered[s];
            long[] a = null;
            for (int i = 0; i < Cells.WORDS; i++) {
                // covered cells stay hidden: a restore wrote what the old base had no business showing
                long w = n[i] & ~o[i] & ~(e == null ? 0 : e[i]) & ~(c == null ? 0 : c[i]);
                if (w != 0) { if (a == null) a = new long[Cells.WORDS]; a[i] = w; }
            }
            added[s] = a;
        }
        base = union;
        failClosed = false;
        return added;
    }

    public boolean shown(int sec, int k) {
        if (sec < 0 || sec >= sections) return true;
        long[] c, e;
        synchronized (this) { c = covered[sec]; e = extra[sec]; }
        if (c != null && Cells.bit(c, k)) return false;
        long[][] b = base;
        if (b == null || Cells.bit(b[sec], k)) return true;
        return e != null && Cells.bit(e, k);
    }

    /** Marks a cell revealed; true if it was hidden before. A covered cell is uncovered. */
    public synchronized boolean reveal(int sec, int k) {
        if (shown(sec, k)) return false;
        clear(covered[sec], k);
        clear(coverPending[sec], k);
        long[] e = extra[sec];
        if (e == null) extra[sec] = e = new long[Cells.WORDS];
        Cells.set(e, k);
        return true;
    }

    /**
     * Hides a cell the client shows (server thread): a plugin is about to restore what was hidden there. Its next block
     * update becomes the mask block ({@link #takeCoverPending}); a reveal uncovers it. True when it was shown before.
     */
    public synchronized boolean cover(int sec, int k) {
        if (sec < 0 || sec >= sections || !shown(sec, k)) return false;
        if (covered[sec] == null) covered[sec] = new long[Cells.WORDS];
        if (coverPending[sec] == null) coverPending[sec] = new long[Cells.WORDS];
        Cells.set(covered[sec], k);
        Cells.set(coverPending[sec], k);
        clear(extra[sec], k); // shown again only by a new reveal
        guardUntil = System.currentTimeMillis() + GUARD_MILLIS;
        return true;
    }

    /** A covered cell that only the edit's own reveal may show again now. */
    public boolean guarded(int sec, int k) {
        if (guardUntil == 0 || System.currentTimeMillis() > guardUntil) return false;
        synchronized (this) { return sec >= 0 && sec < sections && covered[sec] != null && Cells.bit(covered[sec], k); }
    }

    /** The edit that restored the covered cells is done: ordinary reveals may show them again. */
    public boolean unguard() { boolean was = guardUntil != 0; guardUntil = 0; return was; }

    /** True once for a covered cell whose client still shows the old block (Netty thread: that update becomes the mask). */
    public synchronized boolean takeCoverPending(int sec, int k) {
        if (sec < 0 || sec >= sections || coverPending[sec] == null || !Cells.bit(coverPending[sec], k)) return false;
        clear(coverPending[sec], k);
        return true;
    }

    /** Whether a section has covered cells waiting for their mask block. */
    public synchronized boolean coverPending(int sec) {
        return sec >= 0 && sec < sections && coverPending[sec] != null && !Cells.isNone(coverPending[sec]);
    }

    /** The chunk went out again (masked from {@link #effective}): no covered cell waits for its mask block any more. */
    public synchronized void coverSent() { java.util.Arrays.fill(coverPending, null); }

    /** Covered cells now (tests and status). */
    public synchronized int coveredCells() { int n = 0; for (long[] c : covered) if (c != null) n += Cells.count(c); return n; }

    private static void clear(long[] m, int k) { if (m != null) m[k >>> 6] &= ~(1L << (k & 63)); }

    /** base | extra per section without the covered cells, for a chunk packet rewrite (copies; shared constants where possible). */
    public synchronized long[][] effective() {
        long[][] out = new long[sections][];
        for (int s = 0; s < sections; s++) out[s] = section(s);
        return out;
    }

    /** base | extra of one section without its covered cells (a copy or a shared constant). */
    private long[] section(int s) {
        long[][] b = base;
        long[] m = Cells.or(b == null ? Cells.NONE : b[s], extra[s] == null ? null : extra[s].clone());
        long[] c = covered[s];
        if (c != null && !Cells.isNone(c) && m != Cells.NONE) {
            long[] w = m.clone();
            for (int i = 0; i < Cells.WORDS; i++) w[i] &= ~c[i];
            m = Cells.share(w);
        }
        return m;
    }

    /** base | extra of one section without its covered cells, as {@link #effective()}; {@link Cells#ALL} outside the chunk. */
    public synchronized long[] effective(int sec) {
        if (sec < 0 || sec >= sections) return Cells.ALL;
        return section(sec);
    }

    /**
     * Takes every covered cell of a section whose client still shows the old block (bit set = waiting for its mask
     * block), null when none waits. The Core path sends their mask blocks itself.
     */
    public synchronized long[] takeCoverPending(int sec) {
        if (sec < 0 || sec >= sections || coverPending[sec] == null || Cells.isNone(coverPending[sec])) return null;
        long[] out = coverPending[sec];
        coverPending[sec] = null;
        return out;
    }

    public synchronized boolean pairRevealed(long pair) { return pairs.contains(pair); }

    public synchronized boolean addPair(long pair) { return pairs.add(pair); }

    public synchronized int pairCount() { return pairs.size(); }

    /** Notes the survey this chunk was sent under; a chunk sent under two different surveys is kept by no memory. */
    public synchronized void survey(long open, int rule, long[] nb) {
        if (!surveyed) { surveyed = true; openHash = open; ruleHash = rule; neighbours = nb.clone(); sentAt = System.currentTimeMillis(); }
        else if (openHash != open || ruleHash != rule) mixed = true;
    }

    /** Whether every send of this chunk was under this survey (only then may its reveals be remembered). */
    public synchronized boolean sentUnder(long open, int rule) { return surveyed && !mixed && openHash == open && ruleHash == rule; }

    /** When the chunk was first sent under its survey (0 = not yet). */
    public synchronized long sentAt() { return sentAt; }

    /** The side neighbours' open-cell hashes at the first send under the survey (0 = not known then). */
    public synchronized long[] neighbours() { return neighbours.clone(); }

    /** A copy of the cells revealed beyond the base, per section (null where none). */
    public synchronized long[][] extraCopy() {
        long[][] out = new long[sections][];
        for (int s = 0; s < sections; s++) if (extra[s] != null) out[s] = extra[s].clone();
        return out;
    }

    /** Revealed cells beyond the base (for status and tests). */
    public synchronized int extraCells() { int n = 0; for (long[] e : extra) if (e != null) n += Cells.count(e); return n; }

    /** Pair key inside a chunk: section and local room id. */
    public static long pair(int sec, int room) { return ((long) sec << 32) | (room & 0xFFFFFFFFL); }
}
