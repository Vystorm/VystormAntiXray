package at.esoren.vystormantixray.reveal;

/**
 * What the reveal search reads of a world: open cells and rooms. Cells of chunks that are not known count as solid.
 * Implementations are used by one search at a time (they may cache per search).
 */
public interface WorldCells {
    int minY();

    /** Exclusive. */
    int maxY();

    boolean open(int x, int y, int z);

    /**
     * Local room id of the cell's chunk (above 0), 0 for cells in no room (solid or surface), {@link #UNKNOWN} when the
     * cell is open but the chunk has no room data that matches its cells (it is then revealed cell by cell).
     */
    int room(int x, int y, int z);

    int UNKNOWN = -1;

    /** The same world with one more open cell (a block that was just broken). */
    default WorldCells withOpen(int ox, int oy, int oz) {
        WorldCells base = this;
        return new WorldCells() {
            @Override public int minY() { return base.minY(); }
            @Override public int maxY() { return base.maxY(); }
            @Override public boolean open(int x, int y, int z) { return (x == ox && y == oy && z == oz) || base.open(x, y, z); }
            @Override public int room(int x, int y, int z) {
                if (x == ox && y == oy && z == oz) return base.open(x, y, z) ? base.room(x, y, z) : UNKNOWN;
                return base.room(x, y, z);
            }
        };
    }
}
