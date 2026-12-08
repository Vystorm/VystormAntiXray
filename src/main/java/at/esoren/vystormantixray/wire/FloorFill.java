package at.esoren.vystormantixray.wire;

/**
 * What a hidden cell above the terrain surface is sent as (owner rule 2026-11-27: "the floor material of the room"):
 * the first block straight below it, at most {@link #DEPTH} cells down, that may fill a room ({@link BlockTables#floor}:
 * a full opaque block that is no ore, no valuable or secret block, holds no block entity and gives no light). So a plank
 * floor fills its room with planks, every storey with its own floor, and a sandstone floor with sandstone. Without one
 * in its column the four side columns are asked the same way, then the fill block (stone) is used. Water cells are
 * filled the same way. One instance per chunk rewrite; the real blocks come from the {@link SectionIndex}, never from
 * the rewritten sections.
 */
public final class FloorFill {
    static final int DEPTH = 32;
    private final at.esoren.vystormantixray.mask.Terrain.Sections index;
    private final BlockTables t;
    private final int sections;
    /** Per column: the last cell asked and the floor found for it (id, height), so a column is walked once per storey. */
    private final int[] lastY = new int[256], lastId = new int[256], lastAt = new int[256];

    public FloorFill(at.esoren.vystormantixray.mask.Terrain.Sections index, BlockTables t, int sections) {
        this.index = index;
        this.t = t;
        this.sections = sections;
        java.util.Arrays.fill(lastY, Integer.MIN_VALUE);
    }

    private int real(int c, int yi) {
        int s = yi >> 4;
        int u = index.uniform(s);
        return u >= 0 ? u : index.ids(s)[(yi & 15) << 8 | c];
    }

    /** The floor below the cell (column {@code c}, height index {@code yi}), or -1. */
    private int below(int c, int yi) {
        if (lastY[c] == yi - 1) { // the cell above the one asked last in this column: one more cell to look at
            int id = real(c, yi - 1);
            int found = t.floor[id] ? id : lastAt[c] >= yi - DEPTH ? lastId[c] : -1;
            int at = t.floor[id] ? yi - 1 : lastAt[c];
            remember(c, yi, found, at);
            return found;
        }
        for (int y = yi - 1; y >= Math.max(0, yi - DEPTH); y--) {
            int id = real(c, y);
            if (t.floor[id]) { remember(c, yi, id, y); return id; }
        }
        remember(c, yi, -1, Integer.MIN_VALUE / 2);
        return -1;
    }

    private void remember(int c, int yi, int id, int at) { lastY[c] = yi; lastId[c] = id; lastAt[c] = id < 0 ? Integer.MIN_VALUE / 2 : at; }

    /**
     * The one rule for a hidden cell that both paths use (the own {@link SectionCodec#rewrite} and the Core layer): at
     * or above its column's {@code ground} the floor below it ({@link #fill(int, int, int)}), below it {@code fill}.
     * {@code k} is the cell index in its section ({@code y << 8 | z << 4 | x}), {@code y0} the section's lowest height
     * index from the world's bottom.
     */
    public int hidden(int k, int y0, int[] ground, int fill) {
        int c = k & 255, yi = y0 + (k >>> 8);
        return yi >= ground[c] ? fill(c, yi, fill) : fill;
    }

    /** The lowest ground of a chunk's columns ({@link Integer#MAX_VALUE} without ground). */
    public static int minGround(int[] ground) {
        int min = Integer.MAX_VALUE;
        if (ground != null) for (int g : ground) min = Math.min(min, g);
        return min;
    }

    /** Whether a whole section lies below every column's ground (then every hidden cell is the fill). */
    public static boolean underground(int sec, int[] ground, int minGround) { return ground == null || sec * 16 + 15 < minGround; }

    /** The block a hidden cell above the ground is sent as. */
    int fill(int c, int yi, int fallback) {
        int id = below(c, yi);
        if (id >= 0) return id;
        int x = c & 15, z = c >> 4;
        if (x > 0 && (id = side(c - 1, yi)) >= 0) return id;
        if (x < 15 && (id = side(c + 1, yi)) >= 0) return id;
        if (z > 0 && (id = side(c - 16, yi)) >= 0) return id;
        if (z < 15 && (id = side(c + 16, yi)) >= 0) return id;
        return fallback;
    }

    /** A side column's floor, without touching that column's memo. */
    private int side(int c, int yi) {
        for (int y = yi - 1; y >= Math.max(0, yi - DEPTH); y--) {
            int id = real(c, y);
            if (t.floor[id]) return id;
        }
        return -1;
    }

    int sections() { return sections; }
}
