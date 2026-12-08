package at.esoren.vystormantixray.mask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The masking state of one viewer (a player's client, or a viewer in unit tests): the chunks his client holds
 * with what is shown of them. A chunk's state is dropped when the client forgets the chunk (unload packet), on a world
 * change and on quit, so a chunk sent again starts from its base mask.
 *
 * <p>The world, its height and the chunks of that world form one {@link Layer} that is swapped as a whole (one volatile
 * swap): a reader that took a layer never sees the new world's height with the old world's chunks or the other way
 * round, and a chunk recorded into a layer that was replaced meanwhile never shows up in the new one.
 */
public final class ViewerState {
    /** One world as the client holds it: id, height and the chunks it was sent. Immutable apart from the chunk map. */
    public static final class Layer {
        private final UUID world;
        private final int minY, sections;
        private final Map<Long, ViewChunk> chunks = new ConcurrentHashMap<>();

        Layer(UUID world, int minY, int sections) {
            this.world = world;
            this.minY = minY;
            this.sections = sections;
        }

        public UUID world() { return world; }

        public int minY() { return minY; }

        public int sections() { return sections; }

        public ViewChunk chunk(int cx, int cz) { return chunks.get(key(cx, cz)); }

        public Map<Long, ViewChunk> chunks() { return chunks; }

        /** The chunk was sent with this base mask (union with what the client already had of it). */
        public ViewChunk sent(int cx, int cz, long[][] base, boolean failClosed) {
            ViewChunk vc = chunks.computeIfAbsent(key(cx, cz), k -> new ViewChunk(sections));
            vc.sent(base, failClosed);
            return vc;
        }

        public boolean hidden(int x, int y, int z) {
            ViewChunk vc = chunks.get(key(x >> 4, z >> 4));
            if (vc == null) return false;
            int sec = (y - minY) >> 4;
            if (y < minY || sec >= vc.sections) return false;
            return !vc.shown(sec, Cells.index(x, y, z));
        }

        public boolean reveal(int x, int y, int z) {
            ViewChunk vc = chunks.get(key(x >> 4, z >> 4));
            if (vc == null) return false;
            int sec = (y - minY) >> 4;
            if (y < minY || sec >= vc.sections) return false;
            return vc.reveal(sec, Cells.index(x, y, z));
        }
    }

    private final java.util.concurrent.atomic.AtomicReference<Layer> layer = new java.util.concurrent.atomic.AtomicReference<>();

    public ViewerState(UUID world, int minY, int sections) { world(world, minY, sections); }

    /** A new world: everything known about the old one is dropped (one atomic swap). */
    public void world(UUID world, int minY, int sections) { layer.set(new Layer(world, minY, sections)); }

    /** The current world with its chunks; read it once and use it for everything that belongs together. */
    public Layer layer() { return layer.get(); }

    public UUID world() { return layer.get().world; }

    public int minY() { return layer.get().minY; }

    public int sections() { return layer.get().sections; }

    public static long key(int cx, int cz) { return (cx & 0xFFFFFFFFL) | ((long) cz << 32); }

    public static int keyX(long key) { return (int) key; }

    public static int keyZ(long key) { return (int) (key >> 32); }

    /** The chunk was sent with this base mask (union with what the client already had of it). */
    public ViewChunk sent(int cx, int cz, long[][] base, boolean failClosed) { return layer.get().sent(cx, cz, base, failClosed); }

    /** The client dropped the chunk. */
    public void forget(int cx, int cz) { layer.get().chunks.remove(key(cx, cz)); }

    public ViewChunk chunk(int cx, int cz) { return layer.get().chunk(cx, cz); }

    public Map<Long, ViewChunk> chunks() { return layer.get().chunks; }

    /**
     * Every chunk dropped, same world (a new empty layer). Compare-and-set: a world switch from the network side that
     * happens meanwhile is never undone; the new empty layer then belongs to that new world.
     */
    public void clear() { layer.updateAndGet(l -> new Layer(l.world, l.minY, l.sections)); }

    /**
     * Whether the client was sent this cell as the fill block (and it was not revealed since). Cells of chunks the
     * client does not hold count as not hidden: the client ignores packets for them anyway.
     */
    public boolean hidden(int x, int y, int z) { return layer.get().hidden(x, y, z); }

    /** Marks a cell revealed in a held chunk; true if it was hidden. */
    public boolean reveal(int x, int y, int z) { return layer.get().reveal(x, y, z); }
}
