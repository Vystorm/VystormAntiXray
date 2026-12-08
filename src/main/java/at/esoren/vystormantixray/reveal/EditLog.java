package at.esoren.vystormantixray.reveal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * When a chunk last had a block placed, broken, blown up, pushed or written by an edit (per world, kept across
 * restarts): a seen memory older than the last edit of its chunk or of a side neighbour is dropped, so a chest placed
 * into a remembered room or a wall changed next door is never shown from memory. Entries older than the memory's age
 * limit are pruned. Any thread.
 */
public final class EditLog {
    private final Map<UUID, Map<Long, Long>> worlds = new ConcurrentHashMap<>();
    private volatile boolean dirty;
    /** Every chunk counts as edited at least at this time (the log could not be read: nothing older is trusted). */
    private volatile long floor;

    public void floor(long time) { floor = Math.max(floor, time); }

    static long key(int cx, int cz) { return (cx & 0xFFFFFFFFL) | ((long) cz << 32); }

    public void mark(UUID world, int cx, int cz, long now) {
        worlds.computeIfAbsent(world, w -> new ConcurrentHashMap<>()).put(key(cx, cz), now);
        dirty = true;
    }

    /** The last edit of a chunk, 0 when none is known. */
    public long last(UUID world, int cx, int cz) {
        Map<Long, Long> m = worlds.get(world);
        Long t = m == null ? null : m.get(key(cx, cz));
        return Math.max(floor, t == null ? 0 : t);
    }

    /** The last edit of a chunk and its four side neighbours. */
    public long lastAround(UUID world, int cx, int cz) {
        return Math.max(last(world, cx, cz), Math.max(Math.max(last(world, cx, cz - 1), last(world, cx, cz + 1)),
                Math.max(last(world, cx - 1, cz), last(world, cx + 1, cz))));
    }

    public void prune(long olderThan) {
        for (Map<Long, Long> m : worlds.values()) m.values().removeIf(t -> t < olderThan);
    }

    public boolean dirty() { return dirty; }

    public int size() { int n = 0; for (Map<Long, Long> m : worlds.values()) n += m.size(); return n; }

    public byte[] encode() throws IOException {
        dirty = false;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeInt(0x45444C31); // "EDL1"
            out.writeInt(worlds.size());
            for (Map.Entry<UUID, Map<Long, Long>> w : worlds.entrySet()) {
                out.writeLong(w.getKey().getMostSignificantBits());
                out.writeLong(w.getKey().getLeastSignificantBits());
                Map<Long, Long> copy = Map.copyOf(w.getValue());
                out.writeInt(copy.size());
                for (Map.Entry<Long, Long> e : copy.entrySet()) { out.writeLong(e.getKey()); out.writeLong(e.getValue()); }
            }
        }
        return bytes.toByteArray();
    }

    public void decode(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
            if (in.readInt() != 0x45444C31) throw new IOException("not an edit log");
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                UUID w = new UUID(in.readLong(), in.readLong());
                int c = in.readInt();
                if (c < 0 || c > 50_000_000) throw new IOException("bad count " + c);
                Map<Long, Long> m = worlds.computeIfAbsent(w, x -> new ConcurrentHashMap<>());
                for (int j = 0; j < c; j++) { long k = in.readLong(), t = in.readLong(); m.merge(k, t, Math::max); }
            }
        }
    }
}
