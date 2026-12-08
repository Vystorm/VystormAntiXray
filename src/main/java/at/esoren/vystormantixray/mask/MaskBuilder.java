package at.esoren.vystormantixray.mask;

import Vystorm.vystorm_core.survey.SurveyMask;

/**
 * The base mask of a chunk: which cells a viewer gets for real before any reveal. Shown are Core's {@code visible}
 * cells (surface cells and their six neighbours inside the chunk) plus the side-face cells whose neighbour across the
 * chunk border is a surface cell of the neighbour's survey. Everything else (enclosed cells, rock that touches no
 * surface) is hidden. A missing neighbour adds nothing on that face (fail closed); {@link Result#missing} names it so
 * the mask is built again when the neighbour arrives.
 */
public final class MaskBuilder {
    private MaskBuilder() {}

    /** Faces in the order of the neighbour array. */
    public static final int NORTH = 0, SOUTH = 1, WEST = 2, EAST = 3;
    /** Chunk offsets (dx, dz) of the four faces. */
    public static final int[][] OFFSETS = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};

    private static final long LANE_LOW = 0x0001_0001_0001_0001L, LANE_HIGH = 0x8000_8000_8000_8000L;

    public record Result(long[][] shown, int missing, int shownCells) {}

    /**
     * @param own        the chunk's survey mask
     * @param neighbours north, south, west, east (null where unknown)
     */
    public static Result build(SurveyMask own, SurveyMask[] neighbours) {
        int sections = own.sectionCount(), min = own.minSection(), missing = 0, cells = 0;
        long[][] out = new long[sections][];
        for (int f = 0; f < 4; f++) {
            SurveyMask n = neighbours == null ? null : neighbours[f];
            if (n == null || n.minSection() != min || n.sectionCount() != sections) missing |= 1 << f;
        }
        for (int s = 0; s < sections; s++) {
            int sy = min + s;
            long[] w = new long[Cells.WORDS];
            for (int i = 0; i < Cells.WORDS; i++) w[i] = own.visibleWord(sy, i);
            for (int f = 0; f < 4; f++) {
                if ((missing & (1 << f)) != 0) continue;
                SurveyMask n = neighbours[f];
                for (int layer = 0; layer < 16; layer++) {
                    int b = layer * 4;
                    switch (f) {
                        case WEST -> { for (int i = b; i < b + 4; i++) w[i] |= (n.surfaceWord(sy, i) & LANE_HIGH) >>> 15; }
                        case EAST -> { for (int i = b; i < b + 4; i++) w[i] |= (n.surfaceWord(sy, i) & LANE_LOW) << 15; }
                        case NORTH -> w[b] |= n.surfaceWord(sy, b + 3) >>> 48;
                        case SOUTH -> w[b + 3] |= n.surfaceWord(sy, b) << 48;
                        default -> { }
                    }
                }
            }
            out[s] = Cells.share(w);
            cells += Cells.count(out[s]);
        }
        return new Result(out, missing, cells);
    }

    /**
     * Fail-closed mask from the packet's heightmaps when no survey exists: a cell is shown when it is the column's top
     * block or above it, or when a neighbouring column inside the chunk is open at its height (cliff faces).
     *
     * @param tops first free y per column (index z << 4 | x)
     */
    public static long[][] failClosed(int[] tops, int minY, int sections) {
        int[] low = new int[256];
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int c = z << 4 | x, h = tops[c] - 1;
                if (x > 0) h = Math.min(h, tops[c - 1]);
                if (x < 15) h = Math.min(h, tops[c + 1]);
                if (z > 0) h = Math.min(h, tops[c - 16]);
                if (z < 15) h = Math.min(h, tops[c + 16]);
                low[c] = h;
            }
        long[][] out = new long[sections][];
        for (int s = 0; s < sections; s++) {
            int y0 = minY + s * 16;
            long[] w = new long[Cells.WORDS];
            for (int k = 0; k < 4096; k++) if (y0 + (k >> 8) >= low[k & 255]) Cells.set(w, k);
            out[s] = Cells.share(w);
        }
        return out;
    }

    /** a | b per section without changing either ({@code b} may have null sections). */
    public static long[][] or(long[][] a, long[][] b) {
        long[][] out = a.clone();
        for (int s = 0; s < out.length && s < b.length; s++) if (b[s] != null) out[s] = Cells.or(a[s], b[s]);
        return out;
    }

    /** Fill block id per section: stone at and above y 0, deepslate below (Overworld); one id for other worlds. */
    public static int[] fill(int minY, int sections, int aboveZero, int belowZero) {
        int[] fill = new int[sections];
        for (int s = 0; s < sections; s++) fill[s] = minY + s * 16 >= 0 ? aboveZero : belowZero;
        return fill;
    }
}
