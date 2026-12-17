package at.esoren.vystormantixray.live.internal;

import java.util.UUID;

/**
 * The cells of one bulk edit of Core's block writer waiting for the reveal of what it exposed (pure). Filled from the
 * edit's thread and taken by the timer, always under the lock of the map that holds it. Internal, not API.
 */
public final class EditBatch {
    /** At most this many cells are kept per edit; the rest of a larger edit is left to the ordinary reveals. */
    public static final int MAX_CELLS = 1 << 20;
    public final UUID world;
    public long[] cells = new long[256];
    public int size;
    public long lastTick;
    public boolean done;

    public EditBatch(UUID world) { this.world = world; }

    public void add(long c) { if (size == cells.length) cells = java.util.Arrays.copyOf(cells, size * 2); cells[size++] = c; }
}
