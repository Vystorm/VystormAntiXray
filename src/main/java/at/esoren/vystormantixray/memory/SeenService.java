package at.esoren.vystormantixray.memory;

import Vystorm.vystorm_core.API;
import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.reveal.SeenMemory;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The seen memory at runtime: switched on and off with the settings, loaded at login, written by one writer thread
 * (files in the order they were asked for; the stop waits for it), and {@code /antixray forget}. Server thread unless
 * a method says otherwise. Internal, not API.
 */
public final class SeenService {
    private final FullMode plugin;
    /** The seen memory's files (null before the start). */
    private SeenStore seenStore;
    /** One writer thread: files are written in the order they were asked for, and the stop waits for it. */
    private volatile ExecutorService seenWriter = newSeenWriter();

    public SeenService(FullMode plugin) { this.plugin = plugin; }

    /** Opens the files under {@code dir} (start, before {@link #apply}). */
    public void open(API core, Path dir, Logger log) { seenStore = new SeenStore(core, dir, log); }

    private java.nio.file.Path editsFile() { return plugin.owner().getDataFolder().toPath().resolve("seen").resolve("edits.bin"); }

    /** Switches the seen memory on or off and applies its limits (start and reload). */
    public void apply() {
        var engine = plugin.engine();
        var settings = plugin.settings();
        if (seenWriter.isShutdown()) seenWriter = newSeenWriter(); // a re-enable of the same plugin instance
        long age = settings.memoryMaxDays() * 86_400_000L;
        if (settings.memory()) {
            if (engine.memory == null) {
                var m = new SeenMemory(settings.memoryMaxChunks(), age);
                for (Player p : Bukkit.getOnlinePlayers()) seenStore.load(m, p.getUniqueId()); // a reload: players already online
                try { var f = editsFile(); if (java.nio.file.Files.isRegularFile(f)) engine.edits.decode(java.nio.file.Files.readAllBytes(f)); }
                catch (java.io.IOException | RuntimeException bad) { plugin.owner().getLogger().warning("Anti-xray: the edit log of the seen memory could not be read (" + bad + "); everything kept before now is forgotten."); engine.edits.floor(System.currentTimeMillis()); }
                engine.memory = m;
            } else engine.memory.limits(settings.memoryMaxChunks(), age);
        } else if (engine.memory != null) {
            saveSeen(false);
            engine.memory = null;
        }
    }

    /** Loads a joining player's memory before his first chunks go out (async pre-login thread). */
    public void preLogin(org.bukkit.event.player.AsyncPlayerPreLoginEvent e) {
        var engine = plugin.engine();
        var m = engine == null ? null : engine.memory;
        if (m != null && seenStore != null && e.getLoginResult() == org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result.ALLOWED) seenStore.load(m, e.getUniqueId());
    }

    /** At a join: loads the player's memory when the session before quit after this connection's async pre-login. */
    public void loadIfMissing(SeenMemory memory, UUID id) {
        if (memory != null && !memory.has(id)) seenStore.load(memory, id);
    }

    /** A player left: his memory is kept and written, then unloaded. */
    public void quit(Viewer v) {
        plugin.engine().rememberAll(v);
        saveOne(v.id, true, false);
    }

    /** Writes the memory of every loaded player that changed (all of them when {@code now}, on the server thread). */
    public void saveSeen(boolean now) {
        var engine = plugin.engine();
        var m = engine == null ? null : engine.memory;
        if (seenStore == null) return;
        for (UUID id : seenStore.pendingIds()) {
            if (now) seenStore.flush(id);
            else seenWriter.execute(() -> seenStore.flush(id));
        }
        if (m == null) return;
        for (UUID id : m.loaded()) if (now || m.dirty(id)) saveOne(id, false, now);
        if (now || engine.edits.dirty()) {
            var settings = plugin.settings();
            if (settings.memoryMaxDays() > 0) engine.edits.prune(System.currentTimeMillis() - settings.memoryMaxDays() * 86_400_000L);
            Runnable job = () -> { try { java.nio.file.Files.createDirectories(editsFile().getParent()); plugin.core().data().files().write(editsFile(), engine.edits.encode()); } catch (java.io.IOException | RuntimeException e) { plugin.owner().getLogger().warning("Anti-xray: the edit log could not be written (" + e + ")."); } };
            if (now) job.run(); else seenWriter.execute(job);
        }
    }

    /** Every hour: files older than {@code memory.max-days} are retired on the writer thread. */
    public void retireOld() {
        var settings = plugin.settings();
        if (!settings.memory()) return;
        long age = settings.memoryMaxDays() * 86_400_000L;
        long cutoff = age == 0 ? 0 : System.currentTimeMillis() - age;
        seenWriter.execute(() -> seenStore.retire(cutoff));
    }

    /** The plugin stops: every viewer's memory is kept, the writer finishes (10 s at most), then all is written. */
    public void stop() {
        if (plugin.engine() != null && seenStore != null) {
            for (Viewer v : plugin.viewers().values()) if (v.player != null) plugin.engine().rememberAll(v);
            seenWriter.shutdown(); // the writes asked for before go first
            try { seenWriter.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            saveSeen(true);
        }
    }

    private static ExecutorService newSeenWriter() {
        return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "VystormAntiXray seen memory"); t.setDaemon(true); return t; });
    }

    private void saveOne(UUID id, boolean unload, boolean now) {
        var m = plugin.engine().memory;
        if (m == null) return;
        synchronized (seenStore) {
            Object token = m.token(id);
            seenStore.stage(id, m.snapshot(id));
            if (unload) m.unloadIf(id, token);
        }
        if (now) seenStore.flush(id);
        else seenWriter.execute(() -> seenStore.flush(id));
    }

    /** /antixray forget <player|all>: what the player (everybody) had revealed is hidden again from the next chunk on. */
    public void forget(CommandSender s, String name) {
        if (plugin.refuse(s)) return;
        var m = plugin.engine().memory;
        if (name.equalsIgnoreCase("all")) {
            java.util.Set<UUID> ids = new java.util.HashSet<>(seenStore.stored());
            ids.addAll(seenStore.pendingIds());
            if (m != null) ids.addAll(m.loaded());
            int n = m == null ? 0 : m.forgetAll();
            for (Viewer v : plugin.viewers().values()) if (v.player != null && v.masked) { v.queue.clear(); v.lightLater.clear(); v.state.clear(); v.lastEyeCell = Long.MIN_VALUE; plugin.resend(v, v.player); }
            for (UUID id : ids) forgetFile(id);
            plugin.lang().send(s, "forget-all", "players", Math.max(n, ids.size()));
            return;
        }
        UUID id = null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) id = online.getUniqueId();
        else id = plugin.core().data().knownPlayers().byName(name).map(k -> k.id()).orElse(null);
        if (id == null) { plugin.lang().send(s, "unknown-player", "player", name); return; }
        forgetPlayer(s, id, name);
    }

    private void forgetFile(UUID id) {
        seenStore.stage(id, SeenMemory.Snapshot.EMPTY);
        seenWriter.execute(() -> seenStore.flush(id));
    }

    public void forgetPlayer(CommandSender s, UUID target, String name) {
        if (plugin.refuse(s)) return;
        Player online = Bukkit.getPlayer(target);
        var m = plugin.engine().memory;
        if (m != null) m.forget(target);
        forgetFile(target);
        // an online player also starts his view from scratch, so this session's reveals are not kept again
        Viewer v = online == null ? null : plugin.viewers().get(target);
        if (v != null && v.masked) { v.queue.clear(); v.lightLater.clear(); v.state.clear(); v.lastEyeCell = Long.MIN_VALUE; plugin.resend(v, online); }
        plugin.lang().send(s, "forget-done", "player", online != null ? online.getName() : name);
    }

    /** Chunks and cells the memory keeps for a player (status, Players view). */
    public int[] seenCounts(UUID id) { var engine = plugin.engine(); var m = engine == null ? null : engine.memory; return m == null ? null : new int[] {m.chunks(id), m.cells(id)}; }
}
