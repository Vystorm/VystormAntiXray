package at.esoren.vystormantixray.memory;

import Vystorm.vystorm_core.API;
import at.esoren.vystormantixray.reveal.SeenMemory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The seen memory's files: one per player, {@code plugins/VystormAntiXray/seen/<uuid>.bin}, written atomically through
 * Core's files part, off the server thread except when the plugin stops. A file that cannot be read is moved aside
 * and empty or expired discovery files are retired.
 */
final class SeenStore {
    private final API core;
    private final Path dir;
    private final Logger log;

    SeenStore(API core, Path dir, Logger log) {
        this.core = core;
        this.dir = dir;
        this.log = log;
    }

    private final java.util.concurrent.ConcurrentMap<UUID, SeenMemory.Snapshot> pending = new java.util.concurrent.ConcurrentHashMap<>();

    void stage(UUID id, SeenMemory.Snapshot snapshot) { pending.put(id, snapshot); }

    java.util.Set<UUID> pendingIds() { return java.util.Set.copyOf(pending.keySet()); }

    void flush(UUID id) {
        SeenMemory.Snapshot snapshot = pending.get(id);
        try {
            if (snapshot != null && write(id, snapshot.encode())) pending.remove(id, snapshot);
        } catch (IOException failure) {
            log.warning("Could not encode discoveries for " + id + ": " + failure);
        }
    }

    Path file(UUID id) { return dir.resolve(id + ".bin"); }

    /** Reads a player's file into the memory (any thread; the async pre-login event). */
    synchronized void load(SeenMemory m, UUID id) {
        if (m.has(id)) return; // a duplicate pre-login can arrive before the previous session quits
        Path f = file(id);
        SeenMemory.Snapshot latest = pending.get(id);
        if (latest == null && !Files.isRegularFile(f)) { m.ensureLoaded(id); return; }
        try {
            byte[] b = latest == null ? Files.readAllBytes(f) : latest.encode();
            if (b == null || b.length == 0) { m.ensureLoaded(id); return; }
            m.decode(id, b, System.currentTimeMillis());
        } catch (IOException | RuntimeException bad) {
            Path aside = latest == null ? core.data().files().moveAside(f) : null;
            log.warning("Anti-xray: the seen memory of " + id + " could not be read (" + bad + "); it starts empty"
                    + (aside != null ? " (the old file is kept as " + aside.getFileName() + ")" : "") + ".");
        }
    }

    /** Writes bytes taken on the server thread (any thread). */
    boolean write(UUID id, byte[] bytes) {
        try {
            if (bytes == null || bytes.length == 0) { Files.deleteIfExists(file(id)); return true; }
            Files.createDirectories(dir);
            core.data().files().write(file(id), bytes);
            return true;
        } catch (IOException | RuntimeException failed) {
            log.warning("Anti-xray: the seen memory of " + id + " could not be written (" + failed + ").");
            return false;
        }
    }

    /** Run on the single writer. A file older than the retention window contains only expired visits. */
    void retire(long cutoff) {
        for (UUID id : stored()) {
            if (pending.containsKey(id)) continue;
            try {
                Path path = file(id);
                if (Files.size(path) == 0 || Files.getLastModifiedTime(path).toMillis() < cutoff) {
                    Files.deleteIfExists(path);
                } else if (cutoff > 0) {
                    // A recent file can still contain visits older than the retention window.
                    var records = new SeenMemory(Integer.MAX_VALUE, Math.max(1, System.currentTimeMillis() - cutoff));
                    records.decode(id, Files.readAllBytes(path), System.currentTimeMillis());
                    if (records.dirty(id)) write(id, records.encode(id));
                }
            } catch (IOException failure) {
                log.warning("Could not retire discoveries for " + id + ": " + failure);
            }
        }
    }

    /** Every player id with a file. */
    java.util.List<UUID> stored() {
        if (!Files.isDirectory(dir)) return java.util.List.of();
        try (var s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".bin"))
                    .map(n -> { try { return UUID.fromString(n.substring(0, n.length() - 4)); } catch (IllegalArgumentException x) { return null; } })
                    .filter(java.util.Objects::nonNull).toList();
        } catch (IOException e) { return java.util.List.of(); }
    }
}
