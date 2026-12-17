package at.esoren.vystormantixray;

import at.esoren.vystormantixray.wire.BlockTables;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * State shared by the server thread, the Netty threads and the search workers: the masks per protected world, the
 * block tables, the counters, the hold time and the breaker that switches everything off after a format mismatch.
 *
 * <p>The rule for switching off: only the self-test switches the plugin off for everyone (at start, and when it is run
 * again after a packet could not be read and then fails too: then this server's format really differs). Every other
 * failure belongs to one packet of one player and is handled there, fail-closed: a chunk, light or section update of
 * a protected world that cannot be rewritten is not sent (the chunk is asked again from the server thread, at most
 * twice), a packet the filter cannot judge is dropped; one console line per kind and minute names it.
 */
public final class Engine {
    public final BlockTables tables;
    public final Stats stats;
    final Map<UUID, WorldMasks> worlds = new ConcurrentHashMap<>();
    /** Worlds whose chunks are masked (protection.worlds); checked per chunk, so a world change needs no event. */
    public final Set<UUID> protectedWorlds = ConcurrentHashMap.newKeySet();
    /** The server's dimension key of every loaded world (as the login and respawn packets name it): its world and height. */
    public final Map<Object, Dim> dimensions = new ConcurrentHashMap<>();
    /** Chunks whose base mask may have grown (late survey, neighbour arrived): (world, chunk key) to correct. Internal, not API. */
    public final Set<Map.Entry<UUID, Long>> dirty = ConcurrentHashMap.newKeySet();
    /** Chunks a held packet waits for: asked from Core on the server thread. Internal, not API. */
    public final Set<Map.Entry<UUID, Long>> wanted = ConcurrentHashMap.newKeySet();
    /** Chunks to send again to every masked viewer holding them (a room next door opened, a door opened). Internal, not API. */
    public final Set<Map.Entry<UUID, Long>> resend = ConcurrentHashMap.newKeySet();
    private final Map<Map.Entry<UUID, Long>, Long> lastResend = new ConcurrentHashMap<>();

    /** What players have had revealed (null when the memory is switched off). */
    public volatile at.esoren.vystormantixray.reveal.SeenMemory memory;
    /** When chunks were last edited (seen memory); never null. */
    public final at.esoren.vystormantixray.reveal.EditLog edits = new at.esoren.vystormantixray.reveal.EditLog();

    /**
     * Keeps what a viewer had revealed in a chunk his client drops (it leaves his view, he changes worlds or leaves),
     * if the chunk was sent under the survey the world has now. Masked viewers only: a viewer with the real world or a
     * reveal-all writes nothing. Any thread.
     */
    public void remember(Viewer v, int cx, int cz) {
        at.esoren.vystormantixray.reveal.SeenMemory m = memory;
        if (m == null || !v.masked || v.revealAll) return;
        at.esoren.vystormantixray.mask.ViewChunk vc = v.state.chunk(cx, cz);
        WorldMasks wm = world(v.state.world());
        if (vc == null || wm == null) return;
        Vystorm.vystorm_core.survey.ChunkSurvey rec = wm.record(cx, cz);
        if (rec == null || !vc.sentUnder(WorldMasks.memoryKey(rec), rec.ruleHash())) return;
        // edits while he held the chunk are fine: the cells he revealed got their block updates live; an edit after he
        // left (lastSeen is the time he dropped the chunk) makes the lookup forget
        if (vc.extraCells() == 0) return;
        // neighbours not loaded at the first send are taken as they are now (so a change next door is caught later)
        long[] nb = vc.neighbours(), now = wm.neighbourHashes(cx, cz);
        for (int i = 0; i < 4; i++) if (nb[i] == 0) nb[i] = now[i];
        m.record(v.id, v.state.world(), cx, cz, WorldMasks.memoryKey(rec), rec.ruleHash(), nb, vc.extraCopy(), System.currentTimeMillis());
    }

    /** {@link #remember} for every chunk the viewer's client holds. */
    public void rememberAll(Viewer v) {
        for (Long k : java.util.List.copyOf(v.state.chunks().keySet())) remember(v, at.esoren.vystormantixray.mask.ViewerState.keyX(k), at.esoren.vystormantixray.mask.ViewerState.keyZ(k));
    }

    /** Asks for a chunk to be sent again, at most once in 5 seconds per chunk. Any thread. */
    private final Set<Map.Entry<UUID, Long>> deferredResends = ConcurrentHashMap.newKeySet();

    public synchronized void resend(UUID world, int cx, int cz) {
        var key = Map.entry(world, at.esoren.vystormantixray.mask.ViewerState.key(cx, cz));
        long now = System.currentTimeMillis();
        Long last = lastResend.get(key);
        if (last != null && now - last < 5000) { deferredResends.add(key); return; } // a redstone-clocked door cannot make a resend storm
        lastResend.put(key, now);
        if (lastResend.size() > 4096) lastResend.entrySet().removeIf(e -> now - e.getValue() > 10_000);
        deferredResends.remove(key);
        resend.add(key);
    }

    /** Resends that waited for the door cooldown go out once it is over (server thread). Internal, not API. */
    public synchronized void releaseResends(long now) {
        deferredResends.removeIf(key -> {
            if (now - lastResend.getOrDefault(key, 0L) < 5000) return false;
            lastResend.put(key, now);
            resend.add(key);
            return true;
        });
    }

    /** Chunks that were not sent because they could not be rewritten: sent again from the server thread. Internal, not API. */
    public final Set<Retry> retries = ConcurrentHashMap.newKeySet();
    /** Set when a packet could not be read: the server thread runs the self-test again (at most once a minute). Internal, not API. */
    public final AtomicBoolean recheck = new AtomicBoolean();
    public volatile boolean hideEntities = true;
    public volatile long holdNanos;
    /** Where the rate-limited warnings go (the plugin's logger). */
    public volatile Consumer<String> warnings = line -> { };
    private final Map<String, long[]> warned = new ConcurrentHashMap<>();
    private volatile String broken;
    private final Consumer<String> onBreak;

    /** A world as a dimension key names it. */
    public record Dim(UUID world, int minY, int sections) {}

    /** A chunk to ask again for one viewer. Internal, not API. */
    public record Retry(UUID viewer, UUID world, long chunk) {}

    public Engine(BlockTables tables, Stats stats, Consumer<String> onBreak) {
        this.tables = tables;
        this.stats = stats;
        this.onBreak = onBreak;
    }

    public WorldMasks world(UUID id) { return id == null ? null : worlds.get(id); }

    /** The masks of a world that is protected, null otherwise. */
    public WorldMasks protectedWorld(UUID id) { return id == null || !protectedWorlds.contains(id) ? null : worlds.get(id); }

    /** The world of a dimension key, null when this plugin has not seen it load. */
    public Dim dimension(Object key) { return key == null ? null : dimensions.get(key); }

    /** Marks a chunk for a correction on the server thread (its base mask may grow). Any thread. */
    public void dirty(UUID world, int cx, int cz) { dirty.add(Map.entry(world, at.esoren.vystormantixray.mask.ViewerState.key(cx, cz))); }

    /** Asks for a chunk's survey (from the server thread). Any thread. */
    public void want(UUID world, int cx, int cz) { wanted.add(Map.entry(world, at.esoren.vystormantixray.mask.ViewerState.key(cx, cz))); }

    /**
     * A packet of a protected world could not be rewritten and was not sent (any thread): one console line per kind and
     * minute, the self-test runs again on the server thread, and a chunk is sent again (at most twice per chunk).
     */
    public boolean unreadable(Viewer v, String what, UUID world, int[] chunk, String why) {
        stats.inc("unreadable");
        recheck.set(true);
        boolean logged = warn("unreadable " + what, "Anti-xray: a " + what + " packet for " + v.name + " could not be read (" + why + "); it was not sent"
                + (chunk == null ? "" : " (chunk " + chunk[0] + " " + chunk[1] + ", sent again)") + ". Another plugin that changes packets on the network side can cause this.");
        if (chunk == null || world == null) return logged;
        long key = at.esoren.vystormantixray.mask.ViewerState.key(chunk[0], chunk[1]);
        if (v.retried.merge(key, 1, Integer::sum) <= 2) retries.add(new Retry(v.id, world, key));
        return logged;
    }

    /** One console line per topic and minute (any thread); the next line says how many were left out. True if logged. */
    boolean hasEntityFilter(Viewer viewer) {
        return hideEntities && viewer.masked && !viewer.revealAll && broken == null;
    }

    public boolean suppressSpawn(Viewer viewer, int id) {
        synchronized (viewer.suppressedAdds) {
            if (!hasEntityFilter(viewer)) return false;
            viewer.suppressedAdds.add(id);
            return true;
        }
    }

    public boolean warn(String topic, String line) {
        long now = System.currentTimeMillis();
        long[] t = warned.computeIfAbsent(topic, k -> new long[] {0, 0});
        String out;
        synchronized (t) {
            if (now - t[0] < 60_000) { t[1]++; return false; }
            out = t[1] == 0 ? line : line + " (" + t[1] + " more like this in the last minute)";
            t[0] = now;
            t[1] = 0;
        }
        warnings.accept(out);
        return true;
    }

    /** Null while everything works; otherwise why the plugin switched itself off. */
    public String broken() { return broken; }

    /** Switches the plugin off once (any thread): packets pass unchanged from now on. Only the self-test calls this. */
    public synchronized void breakdown(String why) {
        if (broken != null) return;
        broken = why;
        onBreak.accept(why);
    }
}
