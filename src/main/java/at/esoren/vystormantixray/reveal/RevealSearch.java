package at.esoren.vystormantixray.reveal;

import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The reveal rule (R3 of the reveal study): from where a player stands, everything reached by a flood of
 * {@code lead} steps along open cells from the feet and the head, plus everything in line of sight within
 * {@code range} from the eye and from the points the player reaches within about three blocks (eight grid moves and a
 * jump), followed as a bounded fan of rays. Every (chunk, section, room) pair touched is revealed whole with its solid
 * shell; open cells without room data are revealed one by one with their solid neighbours.
 */
public final class RevealSearch {
    private RevealSearch() {}

    public record Settings(int lead, int range, int rays, int reach) {
        public static final Settings DEFAULT = new Settings(24, 48, 384, 3);

        public Settings {
            lead = Math.max(1, Math.min(lead, 48));
            range = Math.max(0, Math.min(range, 128));
            rays = Math.max(0, Math.min(rays, 4096));
            reach = Math.max(0, Math.min(reach, 6));
        }
    }

    /** A (chunk, section, room) pair; {@code section} is the index from the bottom of the world. */
    public record Pair(int cx, int cz, int section, int room) {}

    /** What a search found: pairs to reveal whole, single cells (packed) to reveal with their solid neighbours. */
    public static final class Found {
        public final Set<Pair> pairs = new LinkedHashSet<>();
        public final Set<Long> cells = new LinkedHashSet<>();
        public int floodCells, raySteps, eyes;
        public long nanos;

        void touch(WorldCells w, int x, int y, int z) {
            int room = w.room(x, y, z);
            if (room > 0) pairs.add(new Pair(x >> 4, z >> 4, (y - w.minY()) >> 4, room));
            else if (room == WorldCells.UNKNOWN) cells.add(pack(x, y, z));
        }
    }

    public static long pack(int x, int y, int z) { return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF); }

    public static int unpackX(long p) { return (int) (p >> 38); }

    public static int unpackY(long p) { return (int) (p << 52 >> 52); }

    public static int unpackZ(long p) { return (int) (p << 26 >> 38); }

    private static final int[][] SIX = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** The full rule from an eye position (block coordinates as doubles, the eye 1.62 above the feet). */
    public static Found search(WorldCells w, double ex, double ey, double ez, Settings s) {
        return search(w, ex, ey, ez, s, null);
    }

    public static Found search(WorldCells w, double ex, double ey, double ez, Settings s, double[] look) {
        long t0 = System.nanoTime();
        Found f = new Found();
        int fx = floor(ex), fz = floor(ez), feetY = floor(ey - 1.62 + 1e-6), headY = floor(ey);
        flood(w, new int[][] {{fx, feetY, fz}, {fx, headY, fz}}, s.lead(), f);
        if (s.rays() > 0 && s.range() > 0) {
            if (look != null) rays(w, ex, ey, ez, look, Math.min(128, 2 * s.range()), f);
            List<double[]> eyes = eyes(w, fx, feetY, fz, ex, ey, ez, s.reach());
            f.eyes = eyes.size();
            double[] dirs = fan(s.rays());
            for (double[] e : eyes) rays(w, e[0], e[1], e[2], dirs, s.range(), f);
        }
        f.nanos = System.nanoTime() - t0;
        return f;
    }

    /** Digging: a flood from the opened cell (forced open) plus its six neighbours. */
    public static Found dig(WorldCells w, int bx, int by, int bz, int lead) {
        long t0 = System.nanoTime();
        WorldCells o = w.withOpen(bx, by, bz);
        Found f = new Found();
        flood(o, new int[][] {{bx, by, bz}}, lead, f);
        f.cells.add(pack(bx, by, bz));
        for (int[] d : SIX) {
            int x = bx + d[0], y = by + d[1], z = bz + d[2];
            if (y < w.minY() || y >= w.maxY()) continue;
            if (o.open(x, y, z)) f.touch(o, x, y, z);
            else f.cells.add(pack(x, y, z));
        }
        f.nanos = System.nanoTime() - t0;
        return f;
    }

    /**
     * A bulk edit wrote these cells (packed with {@link #pack}): what it exposed for this viewer, the rule of digging
     * applied to an edit. An edited cell he sees that is open now is a dug cell (itself, its six neighbours, a flood of
     * {@code lead} steps into the open space behind it, at most {@code maxFloods} floods); an edited solid cell hidden
     * from him next to an open cell he sees is exposed (a restored wall). Cells he does not see that are not reached
     * from a cell he sees stay hidden. Cells of chunks his client does not hold are left out.
     */
    public static Found edited(WorldCells w, long[] cells, ViewerState v, int lead, int maxFloods) {
        long t0 = System.nanoTime();
        Found f = new Found();
        int floods = 0;
        for (long c : cells) {
            int x = unpackX(c), y = unpackY(c), z = unpackZ(c);
            if (y < w.minY() || y >= w.maxY() || v.chunk(x >> 4, z >> 4) == null) continue;
            boolean shown = !v.hidden(x, y, z);
            if (w.open(x, y, z)) {
                if (!shown) continue;
                f.cells.add(c);
                for (int[] d : SIX) {
                    int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                    if (ny < w.minY() || ny >= w.maxY()) continue;
                    if (w.open(nx, ny, nz)) f.touch(w, nx, ny, nz);
                    else f.cells.add(pack(nx, ny, nz));
                }
                int room = w.room(x, y, z);
                boolean known = room > 0 && f.pairs.contains(new Pair(x >> 4, z >> 4, (y - w.minY()) >> 4, room));
                if (!known && floods < maxFloods) { floods++; flood(w, new int[][] {{x, y, z}}, lead, f); }
            } else if (!shown) {
                for (int[] d : SIX) {
                    int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                    if (ny < w.minY() || ny >= w.maxY() || v.chunk(nx >> 4, nz >> 4) == null) continue;
                    if (w.open(nx, ny, nz) && !v.hidden(nx, ny, nz)) { f.cells.add(c); break; }
                }
            }
        }
        f.nanos = System.nanoTime() - t0;
        return f;
    }

    static int floor(double d) { return (int) Math.floor(d); }

    static void flood(WorldCells w, int[][] starts, int lead, Found f) {
        int size = 2 * lead + 1;
        long[] visited = new long[(size * size * size + 63) >>> 6];
        int[] queue = new int[size * size * size];
        int head = 0, tail = 0;
        int ox = starts[0][0] - lead, oy = starts[0][1] - lead, oz = starts[0][2] - lead;
        for (int[] st : starts) {
            int dx = st[0] - ox, dy = st[1] - oy, dz = st[2] - oz;
            if (dx < 0 || dy < 0 || dz < 0 || dx >= size || dy >= size || dz >= size) continue;
            if (!w.open(st[0], st[1], st[2])) continue;
            int c = (dx * size + dy) * size + dz;
            if ((visited[c >>> 6] & (1L << c)) != 0) continue;
            visited[c >>> 6] |= 1L << c;
            queue[tail++] = c;
        }
        int[] depth = new int[queue.length];
        while (head < tail) {
            int c = queue[head], d = depth[head++];
            int dx = c / (size * size), dy = (c / size) % size, dz = c % size;
            int x = ox + dx, y = oy + dy, z = oz + dz;
            f.floodCells++;
            f.touch(w, x, y, z);
            if (d >= lead) continue;
            for (int[] n : SIX) {
                int nx = dx + n[0], ny = dy + n[1], nz = dz + n[2];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= size || ny >= size || nz >= size) continue;
                int nc = (nx * size + ny) * size + nz;
                if ((visited[nc >>> 6] & (1L << nc)) != 0) continue;
                visited[nc >>> 6] |= 1L << nc;
                if (!w.open(ox + nx, oy + ny, oz + nz)) continue;
                depth[tail] = d + 1;
                queue[tail++] = nc;
            }
        }
    }

    /** The eye and the eyes of the points reachable within {@code reach} steps (grid moves, diagonals one less, a jump). */
    static List<double[]> eyes(WorldCells w, int fx, int fy, int fz, double ex, double ey, double ez, int reach) {
        List<double[]> out = new ArrayList<>();
        out.add(new double[] {ex, ey, ez});
        if (reach <= 0) return out;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        for (int[] d : dirs) {
            int steps = d[0] != 0 && d[1] != 0 ? Math.max(1, reach - 1) : reach;
            int x = fx, y = fy, z = fz;
            boolean moved = false;
            for (int i = 0; i < steps; i++) {
                int nx = x + d[0], nz = z + d[1], ny = Integer.MIN_VALUE;
                for (int dy = 1; dy >= -3; dy--) {
                    int yy = y + dy;
                    if (dy == 1 && !w.open(x, y + 2, z)) continue; // no headroom to step up
                    if (standable(w, nx, yy, nz)) { ny = yy; break; }
                }
                if (ny == Integer.MIN_VALUE) break;
                x = nx; y = ny; z = nz;
                moved = true;
            }
            if (moved) out.add(new double[] {x + 0.5, y + 1.62, z + 0.5});
        }
        if (w.open(fx, fy + 2, fz)) out.add(new double[] {ex, ey + 1.25, ez});
        return out;
    }

    static boolean standable(WorldCells w, int x, int y, int z) { return w.open(x, y, z) && w.open(x, y + 1, z) && !w.open(x, y - 1, z); }

    private static final Map<Integer, double[]> FANS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Fibonacci sphere of n unit directions (x, y, z interleaved). */
    static double[] fan(int n) {
        return FANS.computeIfAbsent(n, k -> {
            double[] out = new double[3 * k];
            double ga = Math.PI * (3 - Math.sqrt(5));
            for (int i = 0; i < k; i++) {
                double y = 1 - 2 * (i + 0.5) / k, r = Math.sqrt(1 - y * y), th = ga * i;
                out[3 * i] = Math.cos(th) * r;
                out[3 * i + 1] = y;
                out[3 * i + 2] = Math.sin(th) * r;
            }
            return out;
        });
    }

    /** Rays through open cells (3D DDA); every cell passed is touched; a ray ends at the first non-open cell. */
    static void rays(WorldCells w, double ex, double ey, double ez, double[] dirs, int range, Found f) {
        int k = dirs.length / 3;
        for (int i = 0; i < k; i++) {
            double dx = dirs[3 * i], dy = dirs[3 * i + 1], dz = dirs[3 * i + 2];
            int x = floor(ex), y = floor(ey), z = floor(ez);
            int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
            double tdx = dx != 0 ? Math.abs(1 / dx) : Double.POSITIVE_INFINITY;
            double tdy = dy != 0 ? Math.abs(1 / dy) : Double.POSITIVE_INFINITY;
            double tdz = dz != 0 ? Math.abs(1 / dz) : Double.POSITIVE_INFINITY;
            double tmx = dx > 0 ? (x + 1 - ex) * tdx : dx < 0 ? (ex - x) * tdx : Double.POSITIVE_INFINITY;
            double tmy = dy > 0 ? (y + 1 - ey) * tdy : dy < 0 ? (ey - y) * tdy : Double.POSITIVE_INFINITY;
            double tmz = dz > 0 ? (z + 1 - ez) * tdz : dz < 0 ? (ez - z) * tdz : Double.POSITIVE_INFINITY;
            double t = 0;
            while (t <= range) {
                f.raySteps++;
                if (!w.open(x, y, z)) break;
                f.touch(w, x, y, z);
                if (tmx < tmy && tmx < tmz) { x += sx; t = tmx; tmx += tdx; }
                else if (tmy < tmz) { y += sy; t = tmy; tmy += tdy; }
                else { z += sz; t = tmz; tmz += tdz; }
            }
        }
    }

    /** Section key of (chunk, section index): cx 26 bits, cz 26 bits, section 12 bits. */
    public static long sectionKey(int cx, int cz, int sec) { return ((long) (cx & 0x3FFFFFF) << 38) | ((long) (cz & 0x3FFFFFF) << 12) | (sec & 0xFFF); }

    public static int sectionX(long key) { return (int) (key >> 38); }

    public static int sectionZ(long key) { return (int) (key << 26 >> 38); }

    public static int sectionIndex(long key) { return (int) (key & 0xFFF); }

    /**
     * The cells to send for what a search found, per section, leaving out cells the viewer already sees and pairs he
     * has (or that are already queued: {@code skipPair}). Pairs of chunks the client does not hold are left out (the
     * next search finds them again).
     *
     * <p>A touched room is also revealed in the section above and below it (same chunk, same room) when it has cells
     * there: a room cut by a section border is not left half stone where the player cannot see the cut yet.
     */
    public static Expansion expand(WorldCells w, Found f, ViewerState v, java.util.function.Predicate<Pair> skipPair) {
        return expand(w, f, v, skipPair, false);
    }

    /**
     * {@code edit}: the reveal of a finished bulk edit ({@link #edited}), the only one that may show cells a restore
     * covered while that restore is being written (an ordinary search then still sees the old open space there).
     */
    public static Expansion expand(WorldCells w, Found f, ViewerState v, java.util.function.Predicate<Pair> skipPair, boolean edit) {
        Expansion out = new Expansion(edit);
        int minY = w.minY(), sections = (w.maxY() - minY) >> 4;
        java.util.ArrayDeque<Pair> work = new java.util.ArrayDeque<>(f.pairs);
        java.util.Set<Pair> touched = new java.util.HashSet<>(f.pairs), seen = new java.util.HashSet<>();
        while (!work.isEmpty()) {
            Pair p = work.poll();
            if (!seen.add(p)) continue;
            ViewChunk vc = v.chunk(p.cx(), p.cz());
            if (vc == null || vc.pairRevealed(ViewChunk.pair(p.section(), p.room())) || skipPair.test(p)) continue;
            int x0 = p.cx() << 4, z0 = p.cz() << 4, y0 = minY + (p.section() << 4), n = 0;
            boolean below = false, above = false;
            for (int k = 0; k < 4096; k++) {
                int x = x0 + (k & 15), z = z0 + ((k >> 4) & 15), y = y0 + (k >> 8);
                if (w.room(x, y, z) != p.room()) continue;
                n++;
                out.roomCells++;
                out.add(v, x, y, z, minY);
                shell(w, v, x, y, z, out);
                if ((k >> 8) == 0 && w.room(x, y - 1, z) == p.room()) below = true;
                if ((k >> 8) == 15 && w.room(x, y + 1, z) == p.room()) above = true;
            }
            if (n == 0) continue;
            out.pairs.add(p);
            if (!touched.contains(p)) continue; // spread one section from a touched pair only
            if (below && p.section() > 0) work.add(new Pair(p.cx(), p.cz(), p.section() - 1, p.room()));
            if (above && p.section() + 1 < sections) work.add(new Pair(p.cx(), p.cz(), p.section() + 1, p.room()));
        }
        for (long c : f.cells) {
            int x = unpackX(c), y = unpackY(c), z = unpackZ(c);
            out.add(v, x, y, z, minY);
            if (w.open(x, y, z)) shell(w, v, x, y, z, out);
        }
        return out;
    }

    private static void shell(WorldCells w, ViewerState v, int x, int y, int z, Expansion out) {
        for (int[] d : SIX) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            if (ny < w.minY() || ny >= w.maxY() || w.open(nx, ny, nz)) continue;
            out.add(v, nx, ny, nz, w.minY());
        }
    }

    /** Cells to reveal grouped by section ({@link #sectionKey}), each a {@code long[64]} of section-local cells. */
    public static final class Expansion {
        public final Map<Long, long[]> sections = new LinkedHashMap<>();
        public final List<Pair> pairs = new ArrayList<>();
        public int cells, roomCells;
        private final boolean edit;

        public Expansion() { this(false); }

        Expansion(boolean edit) { this.edit = edit; }

        void add(ViewerState v, int x, int y, int z, int minY) {
            ViewChunk vc = v.chunk(x >> 4, z >> 4);
            if (vc == null) return;
            int sec = (y - minY) >> 4, k = Cells.index(x, y, z);
            if (sec < 0 || sec >= vc.sections() || vc.shown(sec, k)) return;
            if (!edit && vc.guarded(sec, k)) return;
            long[] m = sections.computeIfAbsent(sectionKey(x >> 4, z >> 4, sec), key -> new long[Cells.WORDS]);
            if (!Cells.bit(m, k)) { Cells.set(m, k); cells++; }
        }

        public boolean isEmpty() { return sections.isEmpty() && pairs.isEmpty(); }

        /** Merges another expansion into this one. */
        public void addAll(Expansion o) {
            for (Map.Entry<Long, long[]> e : o.sections.entrySet()) {
                long[] m = sections.computeIfAbsent(e.getKey(), key -> new long[Cells.WORDS]);
                for (int i = 0; i < Cells.WORDS; i++) { cells += Long.bitCount(e.getValue()[i] & ~m[i]); m[i] |= e.getValue()[i]; }
            }
            pairs.addAll(o.pairs);
            roomCells += o.roomCells;
        }
    }
}
