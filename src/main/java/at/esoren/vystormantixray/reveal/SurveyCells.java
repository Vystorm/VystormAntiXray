package at.esoren.vystormantixray.reveal;

import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.OpenChunk;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link WorldCells} over Core's survey data: open cells from the chunk's live {@link OpenChunk}, rooms from a survey
 * whose cells match them. One instance per search (it caches the chunks it looked at).
 */
public final class SurveyCells implements WorldCells {
    /** Where the chunks come from (any thread; null when unknown). */
    public interface Source {
        OpenChunk open(int cx, int cz);

        /** A survey of the chunk with its cells attached that matches {@link #open}, or null. */
        ChunkSurvey rooms(int cx, int cz, OpenChunk cells);
    }

    private record Entry(OpenChunk cells, ChunkSurvey rooms) {}

    private static final Entry NONE = new Entry(null, null);
    private final Source source;
    private final int minY, maxY;
    private final Map<Long, Entry> cache = new HashMap<>();
    private long lastKey = Long.MIN_VALUE;
    private Entry last = NONE;

    public SurveyCells(Source source, int minY, int maxY) {
        this.source = source;
        this.minY = minY;
        this.maxY = maxY;
    }

    @Override public int minY() { return minY; }

    @Override public int maxY() { return maxY; }

    private Entry entry(int x, int z) {
        long key = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xFFFFFFFFL);
        if (key == lastKey) return last;
        Entry e = cache.get(key);
        if (e == null) {
            OpenChunk oc = source.open(x >> 4, z >> 4);
            e = oc == null ? NONE : new Entry(oc, source.rooms(x >> 4, z >> 4, oc));
            cache.put(key, e);
        }
        lastKey = key;
        last = e;
        return e;
    }

    @Override public boolean open(int x, int y, int z) {
        if (y < minY || y >= maxY) return false;
        Entry e = entry(x, z);
        return e.cells != null && e.cells.isOpen(x, y, z);
    }

    @Override public int room(int x, int y, int z) {
        if (y < minY || y >= maxY) return 0;
        Entry e = entry(x, z);
        if (e.cells == null || !e.cells.isOpen(x, y, z)) return 0;
        return e.rooms == null ? UNKNOWN : e.rooms.roomAt(x, y, z);
    }
}
