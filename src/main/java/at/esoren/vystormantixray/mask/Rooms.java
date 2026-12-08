package at.esoren.vystormantixray.mask;

/**
 * Rooms above the ground that a player can look into are not hidden (owner rule 2026-11-27: "a window makes the room
 * visible at once").
 *
 * <p>A see-through cell above the ground is <em>outside</em> when only open, leaf or tree blocks lie above it (its
 * column's cover {@code top}), when the survey counts it as surface, or when it sits on a side face next to an outside
 * cell of the neighbour chunk. From every outside cell a flood runs into the see-through cells above the ground that
 * are not outside: air, glass, panes, bars, fences, open doors and trapdoors, slabs, stairs, leaves, water. Closed doors,
 * closed trapdoors and opaque blocks stop it, and it never enters a cell below its column's {@code ground}, so nothing
 * underground opens (a basement with a window keeps the reveal by sight). Every reached cell is shown with its six
 * neighbours (the room's walls, floor and ceiling seen from inside), but never a neighbour more than one cell below the
 * ground. A room that joins the outside only through a closed door, or has no see-through opening at all, stays
 * hidden; so does a room behind a solid shared wall when the room next to it has a window.
 *
 * <p>Across chunk borders the flood starts from the neighbour chunk's open face cells as far as they are known
 * ({@link Faces}, kept per chunk by the caller); {@link Result#hiddenFaces} names this chunk's closed-in border cells,
 * so the caller can send a chunk again when its neighbour opens next to them. The work is the size of the closed-in
 * spaces: a chunk without hidden see-through cells above the ground costs only the face bits.
 *
 * <p>Pure: the blocks come from {@link Terrain.Sections}, see-through-ness per block state from {@code passes}.
 */
public final class Rooms {
    private Rooms() {}

    /** Face order as {@link MaskBuilder}: north (z 0), south (z 15), west (x 0), east (x 15). */
    public static final int NORTH = 0, SOUTH = 1, WEST = 2, EAST = 3;

    /** How far a flood may go below the see-through cell it started from. */
    static final int DESCENT = 3;

    /** The face of the neighbour chunk that touches a face of this chunk. */
    public static int opposite(int face) { return face ^ 1; }

    /**
     * Cells on one side face of a chunk: bit {@code (y - y0) * 16 + t} for the cell at height index {@code y}, where
     * {@code t} is x on the north and south face and z on the west and east face; every cell from {@code above} up
     * counts as set.
     */
    public record Faces(int y0, int rows, long[] bits, int above) {
        public boolean get(int y, int t) {
            if (y >= above) return true;
            int r = y - y0;
            if (r < 0 || r >= rows) return false;
            int i = r * 16 + t;
            return (bits[i >>> 6] & (1L << (i & 63))) != 0;
        }

        public boolean anySet() { for (long b : bits) if (b != 0) return true; return false; }

        /** Whether a set cell here faces a set cell of {@code other} (the same face position on the far side). */
        public boolean touches(Faces other) {
            if (other == null) return false;
            for (int r = 0; r < rows; r++) for (int t = 0; t < 16; t++) if (get(y0 + r, t) && other.get(y0 + r, t)) return true;
            for (int r = 0; r < other.rows; r++) for (int t = 0; t < 16; t++) if (other.get(other.y0 + r, t) && get(other.y0 + r, t)) return true;
            return false;
        }
    }

    /**
     * @param shown       the mask with the rooms that can be looked into shown
     * @param openFaces   per face this chunk's see-through cells above the ground that are outside or reached
     * @param hiddenFaces per face this chunk's see-through cells above the ground that stay hidden (null where none)
     * @param opened      hidden cells the flood showed
     */
    public record Result(long[][] shown, Faces[] openFaces, Faces[] hiddenFaces, Faces[] floodedFaces, int opened) {}

    private static boolean bit(long[] m, int k) { return m != null && (m[k >>> 6] & (1L << (k & 63))) != 0; }

    private static void set(long[][] m, int s, int k) {
        if (m[s] == null) m[s] = new long[Cells.WORDS];
        m[s][k >>> 6] |= 1L << (k & 63);
    }

    /**
     * @param shown      the chunk's mask so far (base and trees); never written
     * @param surface    the survey's surface cells of this chunk per section (null without a survey)
     * @param top        per column the first cell above the cover with trees looked through
     * @param ground     per column the first cell above the natural ground (index from the world's bottom)
     * @param passes     per block state: a player can look through it (open doors yes, closed doors no)
     * @param neighbours per face of this chunk the neighbour's open face cells that touch it (null where unknown)
     * @param walls      per face the neighbour's flooded face cells: this chunk shows the cell next to each (a room's wall
     *                   on the far side of a chunk border); null where unknown
     */
    public static Result open(long[][] shown, long[][] surface, int[] top, int[] ground, Terrain.Sections ids, boolean[] passes,
                              int sections, Faces[] neighbours, Faces[] walls) {
        int minGround = Integer.MAX_VALUE, maxGround = 0, maxTop = 0;
        for (int c = 0; c < 256; c++) { minGround = Math.min(minGround, ground[c]); maxGround = Math.max(maxGround, ground[c]); maxTop = Math.max(maxTop, top[c]); }
        int height = sections * 16, y0 = Math.max(0, Math.min(minGround, height));
        int secLo = y0 >> 4;
        // see-through cells above the ground, per section (ALL for open sections over every ground)
        long[][] through = new long[sections][];
        int yTop = height; // from here up every cell is see-through and outside
        for (int s = sections - 1; s >= secLo; s--) {
            int u = ids.uniform(s);
            if (u >= 0 && passes[u] && s * 16 >= maxGround && s * 16 >= maxTop) { through[s] = Cells.ALL; yTop = s * 16; continue; }
            break;
        }
        if (!hiddenAbove(shown, ground, secLo, yTop, minGround, maxGround)) return quick(shown, ground, ids, passes, y0, yTop, sections);
        for (int s = secLo; s < sections && s * 16 < yTop; s++) {
            int u = ids.uniform(s);
            if (u >= 0 && !passes[u]) continue;
            int[] all = u >= 0 ? null : ids.ids(s);
            long[] t = new long[Cells.WORDS];
            for (int k = 0; k < 4096; k++) {
                if (s * 16 + (k >>> 8) < ground[k & 255]) continue;
                if (all == null || passes[all[k]]) t[k >>> 6] |= 1L << (k & 63);
            }
            through[s] = t;
        }
        // flood from the closed-in cells that touch an outside cell
        long[][] visited = new long[sections][];
        int[] queue = new int[256], limit = new int[256];
        int head = 0, tail = 0;
        boolean anyHidden = false;
        for (int s = secLo; s < sections && s * 16 < yTop && !anyHidden; s++) {
            long[] t = through[s];
            if (t == null) continue;
            for (int i = 0; i < Cells.WORDS; i++) if ((t[i] & ~shown[s][i]) != 0) { anyHidden = true; break; }
        }
        // pass 1 seeds from this chunk's own outside cells; pass 2 from the neighbours' open sides. Only pass 1 is published
        // as this chunk's open side, so two chunks never keep each other's room open after its window or door closed.
        // A flood goes at most DESCENT cells below the seed it came from: a skylight or hatch over a deep space opens
        // nothing far below it.
        long[][] local = null;
        for (int pass = 0; pass < 2 && anyHidden; pass++) {
            for (int s = secLo; s < sections && s * 16 < yTop; s++) {
                long[] t = through[s];
                if (t == null) continue;
                for (int i = 0; i < Cells.WORDS; i++) {
                    long w = t[i];
                    while (w != 0) {
                        int b = Long.numberOfTrailingZeros(w);
                        w &= w - 1;
                        int k = i << 6 | b;
                        if (outside(s, k, top, surface) || bit(visited[s], k)) continue;
                        if (pass == 0 ? !touchesOutside(through, top, surface, s, k, sections) : !borderSeed(neighbours, s, k)) continue;
                        set(visited, s, k);
                        if (tail == queue.length) { queue = java.util.Arrays.copyOf(queue, queue.length * 2); limit = java.util.Arrays.copyOf(limit, queue.length); }
                        limit[tail] = s * 16 + (k >>> 8) - DESCENT;
                        queue[tail++] = s << 12 | k;
                    }
                }
            }
            while (head < tail) {
                int e = queue[head], lim = limit[head++], s = e >>> 12, k = e & 4095, x = k & 15, z = (k >>> 4) & 15, y = k >>> 8;
                for (int d = 0; d < 6; d++) {
                    int ns = s, nk;
                    switch (d) {
                        case 0 -> { if (x == 15) continue; nk = k + 1; }
                        case 1 -> { if (x == 0) continue; nk = k - 1; }
                        case 2 -> { if (z == 15) continue; nk = k + 16; }
                        case 3 -> { if (z == 0) continue; nk = k - 16; }
                        case 4 -> { if (y == 15) { if (s + 1 >= sections) continue; ns = s + 1; nk = k & 255; } else nk = k + 256; }
                        default -> { if (y == 0) { if (s - 1 < secLo) continue; ns = s - 1; nk = (k & 255) | 15 << 8; } else nk = k - 256; }
                    }
                    if (ns * 16 + (nk >>> 8) < lim) continue;
                    if (!bit(through[ns], nk) || bit(visited[ns], nk) || outside(ns, nk, top, surface)) continue;
                    set(visited, ns, nk);
                    if (tail == queue.length) { queue = java.util.Arrays.copyOf(queue, queue.length * 2); limit = java.util.Arrays.copyOf(limit, queue.length); }
                    limit[tail] = lim;
                    queue[tail++] = ns << 12 | nk;
                }
            }
            if (pass == 0) { local = new long[sections][]; for (int q = 0; q < sections; q++) if (visited[q] != null) local[q] = visited[q].clone(); }
        }
        int opened = 0;
        long[][] out = shown;
        boolean wallsSet = false;
        if (walls != null) for (Faces f : walls) if (f != null && f.anySet()) wallsSet = true;
        if (tail > 0 || wallsSet) {
            long[][] grown = new long[sections][];
            if (wallsSet) for (int f = 0; f < 4; f++) {
                Faces wf = walls[f];
                if (wf == null) continue;
                for (int r = 0; r < wf.rows(); r++) for (int t = 0; t < 16; t++) {
                    if (!wf.get(wf.y0() + r, t)) continue;
                    int x = f == WEST ? 0 : f == EAST ? 15 : t, z = f == NORTH ? 0 : f == SOUTH ? 15 : t, yi = wf.y0() + r;
                    if (yi >> 4 < sections) grow(grown, ground, yi >> 4, x, yi & 15, z, sections);
                }
            }
            for (int q = 0; q < tail; q++) {
                int s = queue[q] >>> 12, k = queue[q] & 4095, x = k & 15, z = (k >>> 4) & 15, y = k >>> 8;
                if (!bit(shown[s], k)) opened++;
                grow(grown, ground, s, x, y, z, sections);
                grow(grown, ground, s, x + 1, y, z, sections);
                grow(grown, ground, s, x - 1, y, z, sections);
                grow(grown, ground, s, x, y, z + 1, sections);
                grow(grown, ground, s, x, y, z - 1, sections);
                grow(grown, ground, s, x, y + 1, z, sections);
                grow(grown, ground, s, x, y - 1, z, sections);
            }
            out = shown.clone();
            for (int s = 0; s < sections; s++) if (grown[s] != null) out[s] = Cells.or(shown[s], grown[s]);
        }
        int rows = Math.max(0, yTop - y0);
        Faces[] open = new Faces[4], hidden = new Faces[4], flooded = new Faces[4];
        for (int f = 0; f < 4; f++) {
            long[] ob = new long[(rows * 16 + 63) >>> 6], hb = new long[ob.length], fb = new long[ob.length];
            boolean faceHidden = false, anyFlooded = false;
            for (int r = 0; r < rows; r++) {
                int yi = y0 + r, s = yi >> 4, ly = yi & 15;
                if (through[s] == null) continue;
                for (int t = 0; t < 16; t++) {
                    int x = f == WEST ? 0 : f == EAST ? 15 : t, z = f == NORTH ? 0 : f == SOUTH ? 15 : t;
                    int k = ly << 8 | z << 4 | x;
                    if (!bit(through[s], k)) continue;
                    int i = r * 16 + t;
                    if (bit(visited[s], k)) { fb[i >>> 6] |= 1L << (i & 63); anyFlooded = true; }
                    if (bit(local == null ? null : local[s], k) || outside(s, k, top, surface)) ob[i >>> 6] |= 1L << (i & 63);
                    else if (!bit(out[s], k)) { hb[i >>> 6] |= 1L << (i & 63); faceHidden = true; }
                }
            }
            open[f] = new Faces(y0, rows, ob, yTop);
            hidden[f] = faceHidden ? new Faces(y0, rows, hb, Integer.MAX_VALUE) : null;
            flooded[f] = anyFlooded ? new Faces(y0, rows, fb, Integer.MAX_VALUE) : null;
        }
        return new Result(out, open, hidden, flooded, opened);
    }

    /** Whether any cell at or above its column's ground (below yTop) is hidden. */
    private static boolean hiddenAbove(long[][] shown, int[] ground, int secLo, int yTop, int minGround, int maxGround) {
        for (int s = secLo; s * 16 < yTop && s < shown.length; s++) {
            long[] sh = shown[s];
            if (sh == Cells.ALL) continue;
            for (int i = 0; i < Cells.WORDS; i++) {
                long h = ~sh[i];
                if (h == 0) continue;
                int yi = s * 16 + (i >>> 2);
                if (yi < minGround) continue;
                if (yi >= maxGround) return true;
                while (h != 0) {
                    int b = Long.numberOfTrailingZeros(h);
                    h &= h - 1;
                    if (yi >= ground[(i & 3) << 6 | b]) return true;
                }
            }
        }
        return false;
    }

    /** Nothing above the ground is hidden: no flood; the open face cells are the see-through face cells above the ground. */
    private static Result quick(long[][] shown, int[] ground, Terrain.Sections ids, boolean[] passes, int y0, int yTop, int sections) {
        int rows = Math.max(0, yTop - y0);
        Faces[] open = new Faces[4];
        for (int f = 0; f < 4; f++) {
            long[] ob = new long[(rows * 16 + 63) >>> 6];
            for (int r = 0; r < rows; r++) {
                int yi = y0 + r, s = yi >> 4, ly = yi & 15, u = ids.uniform(s);
                int[] all = u >= 0 ? null : ids.ids(s);
                if (u >= 0 && !passes[u]) continue;
                for (int t = 0; t < 16; t++) {
                    int x = f == WEST ? 0 : f == EAST ? 15 : t, z = f == NORTH ? 0 : f == SOUTH ? 15 : t, col = z << 4 | x;
                    if (yi < ground[col] || (all != null && !passes[all[ly << 8 | col]])) continue;
                    int i = r * 16 + t;
                    ob[i >>> 6] |= 1L << (i & 63);
                }
            }
            open[f] = new Faces(y0, rows, ob, yTop);
        }
        return new Result(shown, open, new Faces[4], new Faces[4], 0);
    }

    private static boolean outside(int s, int k, int[] top, long[][] surface) {
        return s * 16 + (k >>> 8) >= top[k & 255] || (surface != null && bit(surface[s], k)); // border seeds start the flood instead
    }

    private static boolean touchesOutside(long[][] through, int[] top, long[][] surface, int s, int k, int sections) {
        int x = k & 15, z = (k >>> 4) & 15, y = k >>> 8;
        return (x < 15 && outsideThrough(through, top, surface, s, k + 1))
                || (x > 0 && outsideThrough(through, top, surface, s, k - 1))
                || (z < 15 && outsideThrough(through, top, surface, s, k + 16))
                || (z > 0 && outsideThrough(through, top, surface, s, k - 16))
                || (y < 15 ? outsideThrough(through, top, surface, s, k + 256) : s + 1 < sections && outsideThrough(through, top, surface, s + 1, k & 255))
                || (y > 0 ? outsideThrough(through, top, surface, s, k - 256) : s > 0 && outsideThrough(through, top, surface, s - 1, (k & 255) | 15 << 8));
    }

    private static boolean outsideThrough(long[][] through, int[] top, long[][] surface, int s, int k) {
        return bit(through[s], k) && outside(s, k, top, surface);
    }

    private static void grow(long[][] grown, int[] ground, int s, int x, int y, int z, int sections) {
        if (x < 0 || x > 15 || z < 0 || z > 15) return;
        if (y > 15) { s++; y = 0; } else if (y < 0) { s--; y = 15; }
        if (s < 0 || s >= sections) return;
        int col = z << 4 | x;
        if (s * 16 + y < ground[col] - 1) return; // never more than one cell below the ground
        set(grown, s, y << 8 | col);
    }

    /** A see-through cell on a side face whose neighbour across the border is an open face cell of the neighbour chunk. */
    private static boolean borderSeed(Faces[] neighbours, int s, int k) {
        if (neighbours == null) return false;
        int x = k & 15, z = (k >>> 4) & 15, yi = s * 16 + (k >>> 8);
        return (x == 15 && neighbours[EAST] != null && neighbours[EAST].get(yi, z))
                || (x == 0 && neighbours[WEST] != null && neighbours[WEST].get(yi, z))
                || (z == 15 && neighbours[SOUTH] != null && neighbours[SOUTH].get(yi, x))
                || (z == 0 && neighbours[NORTH] != null && neighbours[NORTH].get(yi, x));
    }
}
