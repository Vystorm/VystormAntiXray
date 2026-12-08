package at.esoren.vystormantixray.reveal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * What each player has had revealed, kept across leaving the area, relogs and restarts (owner wish 2026-11-27: "people
 * do not get the zones they have already seen hidden again"). The unit is a chunk's revealed cells (the cells the
 * player got beyond the base mask: rooms, tunnels, dug spaces and their walls) tied to the survey of the chunk they
 * were seen in: the record's open-cell hash and rule hash. A chunk whose open cells changed since (a block placed or
 * broken anywhere in it, a room sealed, split or merged) no longer matches and its memory is dropped: the memory fails
 * toward hiding and never reveals a new space because an id was reused.
 *
 * <p>Bounded per player ({@code maxChunks}, oldest first out) and by age ({@code maxAgeMillis} without the chunk being
 * sent to the player again; 0 = forever). Read on Netty threads (a chunk packet per viewer: one map lookup), written on
 * Netty threads (a chunk leaves the client's view) and on the server thread; files are written by the caller. Stored by
 * player id only.
 */
public final class SeenMemory {
    static final int FORMAT = 1;

    /** The revealed cells of one chunk: per listed section its 64 words. */
    public record Chunk(long openHash, int ruleHash, long[] neighbours, long lastSeen, int[] sections, long[][] words) {
        int cells() { int n = 0; for (long[] w : words) for (long v : w) n += Long.bitCount(v); return n; }

        /** The cells as a full per-section array of {@code count} sections (null sections where none). */
        public long[][] asMask(int count) {
            long[][] out = new long[count][];
            for (int i = 0; i < sections.length; i++) if (sections[i] >= 0 && sections[i] < count) out[sections[i]] = words[i];
            return out;
        }
    }

    record Key(UUID world, long chunk) {}

    static final class Player {
        final Map<Key, Chunk> chunks = new ConcurrentHashMap<>();
        volatile boolean dirty;
    }

    private final Map<UUID, Player> players = new ConcurrentHashMap<>();
    private volatile int maxChunks;
    private volatile long maxAgeMillis;

    public SeenMemory(int maxChunks, long maxAgeMillis) { limits(maxChunks, maxAgeMillis); }

    public void limits(int maxChunks, long maxAgeMillis) {
        this.maxChunks = Math.max(1, maxChunks);
        this.maxAgeMillis = Math.max(0, maxAgeMillis);
    }

    static long key(int cx, int cz) { return (cx & 0xFFFFFFFFL) | ((long) cz << 32); }

    /**
     * Keeps what a player had revealed in a chunk that was sent under this survey (cells beyond the base mask, per
     * section; null sections are empty). The same survey adds to what was kept, another survey replaces it.
     */
    public void record(UUID player, UUID world, int cx, int cz, long openHash, int ruleHash, long[] neighbours, long[][] extra, long now) {
        List<Integer> secs = new ArrayList<>();
        for (int s = 0; s < extra.length; s++) if (extra[s] != null && any(extra[s])) secs.add(s);
        Player p = players.computeIfAbsent(player, id -> new Player());
        Key k = new Key(world, key(cx, cz));
        synchronized (p) { // Netty threads and the server thread record for the same player
        Chunk old = p.chunks.get(k);
        boolean same = old != null && old.openHash == openHash && old.ruleHash == ruleHash && agree(old.neighbours, neighbours);
        if (secs.isEmpty() && !same) return;
        long[][] merged = new long[extra.length][];
        if (same) for (int i = 0; i < old.sections.length; i++) if (old.sections[i] < merged.length) merged[old.sections[i]] = old.words[i].clone();
        for (int s : secs) {
            if (merged[s] == null) merged[s] = new long[64];
            for (int i = 0; i < 64; i++) merged[s][i] |= extra[s][i];
        }
        List<Integer> keep = new ArrayList<>();
        for (int s = 0; s < merged.length; s++) if (merged[s] != null) keep.add(s);
        int[] sections = keep.stream().mapToInt(Integer::intValue).toArray();
        long[][] words = new long[sections.length][];
        for (int i = 0; i < sections.length; i++) words[i] = merged[sections[i]];
        p.chunks.put(k, new Chunk(openHash, ruleHash, neighbours.clone(), now, sections, words));
        p.dirty = true;
        if (p.chunks.size() > maxChunks) evict(p);
        }
    }

    /**
     * The four side neighbours' open-cell hashes (0 = not known) must agree where both sides know them: a room sealed
     * next door changes the neighbour and the memory of this chunk is dropped too.
     */
    static boolean agree(long[] a, long[] b) {
        for (int i = 0; i < 4; i++) if (a[i] != 0 && b[i] != 0 && a[i] != b[i]) return false;
        return true;
    }

    private static boolean any(long[] w) { for (long v : w) if (v != 0) return true; return false; }

    private void evict(Player p) {
        int over = p.chunks.size() - maxChunks;
        if (over <= 0) return;
        List<Map.Entry<Key, Chunk>> all = new ArrayList<>(p.chunks.entrySet());
        all.sort(Comparator.comparingLong(e -> e.getValue().lastSeen()));
        for (int i = 0; i < over && i < all.size(); i++) p.chunks.remove(all.get(i).getKey());
        p.dirty = true;
    }

    /**
     * The cells a player had revealed in a chunk, or null: nothing kept, kept under another survey (then dropped), or
     * older than the age limit (dropped). A hit counts as a visit.
     */
    public Chunk lookup(UUID player, UUID world, int cx, int cz, long openHash, int ruleHash, long[] neighbours, long lastEdit, long now) {
        Player p = players.get(player);
        if (p == null) return null;
        Key k = new Key(world, key(cx, cz));
        Chunk c = p.chunks.get(k);
        if (c == null) return null;
        long age = maxAgeMillis;
        if (c.openHash != openHash || c.ruleHash != ruleHash || !agree(c.neighbours, neighbours) || (lastEdit > 0 && lastEdit >= c.lastSeen) || (age > 0 && now - c.lastSeen > age)) {
            p.chunks.remove(k, c);
            p.dirty = true;
            return null;
        }
        if (now - c.lastSeen > 60_000) { p.chunks.replace(k, c, new Chunk(c.openHash, c.ruleHash, c.neighbours, now, c.sections, c.words)); p.dirty = true; }
        return c;
    }

    /** Drops what a player kept of one chunk (it was edited while he held it). */
    public void drop(UUID player, UUID world, int cx, int cz) {
        Player p = players.get(player);
        if (p != null && p.chunks.remove(new Key(world, key(cx, cz))) != null) p.dirty = true;
    }

    /** Forgets one player (true if anything was kept). */
    public boolean forget(UUID player) {
        Player p = players.remove(player);
        return p != null && !p.chunks.isEmpty();
    }

    /** Forgets everybody; returns how many players had a memory. */
    public int forgetAll() { int n = players.size(); players.clear(); return n; }

    /** Drops a player from memory (after his file was written, e.g. on quit). */
    public void unload(UUID player) { players.remove(player); }

    /** The current memory object of a player (for {@link #unloadIf}), or null. */
    public Object token(UUID player) { return players.get(player); }

    /** Drops a player only if his memory is still the one {@link #token} gave (a new login loaded another meanwhile). */
    public void unloadIf(UUID player, Object token) { if (token != null) players.remove(player, token); }

    public void ensureLoaded(UUID player) { players.computeIfAbsent(player, id -> new Player()); }

    public boolean has(UUID player) { return players.containsKey(player); }

    public int chunks(UUID player) { Player p = players.get(player); return p == null ? 0 : p.chunks.size(); }

    public int cells(UUID player) {
        Player p = players.get(player);
        if (p == null) return 0;
        int n = 0;
        for (Chunk c : p.chunks.values()) n += c.cells();
        return n;
    }

    public int players() { return players.size(); }

    /** Whether the player's memory changed since the last {@link #encode}. */
    public boolean dirty(UUID player) { Player p = players.get(player); return p != null && p.dirty; }

    public List<UUID> loaded() { return List.copyOf(players.keySet()); }

    /** The player's memory as bytes (deflated), or null when nothing is kept. Clears the dirty flag. */
    public byte[] encode(UUID player) throws IOException {
        return snapshot(player).encode();
    }

    /** Chunks are replaced on edits, so a stable copy of their references can be compressed on the writer. */
    public Snapshot snapshot(UUID player) {
        Player p = players.get(player);
        if (p == null) return Snapshot.EMPTY;
        synchronized (p) {
            p.dirty = false;
            var chunks = Map.copyOf(p.chunks);
            return () -> encodeChunks(chunks);
        }
    }

    @FunctionalInterface
    public interface Snapshot {
        Snapshot EMPTY = () -> null;
        byte[] encode() throws IOException;
    }

    private static byte[] encodeChunks(Map<Key, Chunk> chunks) throws IOException {
        if (chunks.isEmpty()) return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeInt(0x53454E31); // "SEN1"
            out.writeInt(FORMAT);
            out.writeInt(chunks.size());
            for (Map.Entry<Key, Chunk> e : chunks.entrySet()) {
                Chunk c = e.getValue();
                out.writeLong(e.getKey().world().getMostSignificantBits());
                out.writeLong(e.getKey().world().getLeastSignificantBits());
                out.writeLong(e.getKey().chunk());
                out.writeLong(c.openHash);
                out.writeInt(c.ruleHash);
                for (int j = 0; j < 4; j++) out.writeLong(c.neighbours[j]);
                out.writeLong(c.lastSeen);
                out.writeShort(c.sections.length);
                for (int i = 0; i < c.sections.length; i++) {
                    out.writeShort(c.sections[i]);
                    long[] w = c.words[i];
                    long present = 0;
                    for (int j = 0; j < 64; j++) if (w[j] != 0) present |= 1L << j;
                    out.writeLong(present);
                    for (int j = 0; j < 64; j++) if (w[j] != 0) out.writeLong(w[j]);
                }
            }
        }
        return bytes.toByteArray();
    }

    /** Loads a player's memory from {@link #encode} bytes (replacing what is in memory); drops expired chunks. */
    public void decode(UUID player, byte[] data, long now) throws IOException {
        Player p = new Player();
        try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
            if (in.readInt() != 0x53454E31) throw new IOException("not a seen-memory file");
            int format = in.readInt();
            if (format != FORMAT) throw new IOException("seen-memory format " + format);
            int n = in.readInt();
            if (n < 0 || n > 1_000_000) throw new IOException("bad count " + n);
            for (int i = 0; i < n; i++) {
                UUID world = new UUID(in.readLong(), in.readLong());
                long chunk = in.readLong(), openHash = in.readLong();
                int ruleHash = in.readInt();
                long[] nb = {in.readLong(), in.readLong(), in.readLong(), in.readLong()};
                long lastSeen = in.readLong();
                int secs = in.readUnsignedShort();
                int[] sections = new int[secs];
                long[][] words = new long[secs][];
                for (int s = 0; s < secs; s++) {
                    sections[s] = in.readShort();
                    long present = in.readLong();
                    long[] w = new long[64];
                    for (int j = 0; j < 64; j++) if ((present & (1L << j)) != 0) w[j] = in.readLong();
                    words[s] = w;
                }
                if (maxAgeMillis > 0 && now - lastSeen > maxAgeMillis) { p.dirty = true; continue; }
                p.chunks.put(new Key(world, chunk), new Chunk(openHash, ruleHash, nb, lastSeen, sections, words));
            }
        }
        players.put(player, p);
        if (p.chunks.size() > maxChunks) evict(p);
    }
}
