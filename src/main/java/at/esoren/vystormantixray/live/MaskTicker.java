package at.esoren.vystormantixray.live;

import at.esoren.vystormantixray.Engine;
import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.platform.SelfTest;
import at.esoren.vystormantixray.reveal.RevealQueue;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The work of every tick: chunk refreshes, the self-test again after a packet that could not be read, blasts and
 * finished edits, light that waited, chunks asked again or sent again, surveys for held chunks, corrections of grown
 * masks and the reveals within the byte budget. Server thread (Folia: the global region thread, which hands reads of
 * chunks and players to their own threads). Internal, not API.
 */
public final class MaskTicker {
    private final FullMode plugin;
    private long lastRecheck;
    /** The plugin's own tick count (Spigot has no server tick getter). */
    private long ticks;

    public MaskTicker(FullMode plugin) { this.plugin = plugin; }

    /** The plugin's own tick count. */
    public long ticks() { return ticks; }

    public void tick() {
        plugin.refreshChunks();
        if (plugin.offReason() != null) return;
        Engine engine = plugin.engine();
        var viewers = plugin.viewers();
        var nms = plugin.nms();
        var stats = plugin.stats();
        // a packet could not be read: the self-test decides whether this server's format differs (then everyone is
        // switched off) or the failure belonged to that packet (it was not sent; nothing else changes)
        if (engine.recheck.get() && System.currentTimeMillis() - lastRecheck > 60_000) {
            engine.recheck.set(false);
            lastRecheck = System.currentTimeMillis();
            recheck();
            if (plugin.offReason() != null) return;
        }
        plugin.digs().processBlastBatch();
        // Core client blocks at hidden cells: answers for the cells the filters saw updates at
        plugin.tickClientBlocks();
        // light that waited for the server's light engine after a block change (dig reveals, corrections)
        plugin.sender().tick(++ticks);
        // what finished bulk edits exposed
        plugin.digs().edits();
        for (Viewer v : viewers.values()) {
            if (v.lightLater.size() == 0) continue;
            World lw = v.player != null ? (v.player.isOnline() ? v.player.getWorld() : null) : Bukkit.getWorld(v.state.world()); // a viewer without a player: its world
            if (!v.masked || v.revealAll || lw == null) { v.lightLater.clear(); continue; }
            if (v.player == null) plugin.sender().flushLight(v, lw);
            else plugin.forPlayer(v.player, () -> plugin.sender().flushLight(v, lw));
        }
        // chunks that were not sent because they could not be rewritten: asked again (at most twice per chunk)
        int r = 0;
        for (Iterator<Engine.Retry> it = engine.retries.iterator(); it.hasNext() && r < 8; r++) {
            Engine.Retry e = it.next();
            it.remove();
            Viewer v = viewers.get(e.viewer());
            World w = Bukkit.getWorld(e.world());
            if (v == null || v.player == null || !v.player.isOnline() || w == null || !w.equals(v.player.getWorld())) continue;
            plugin.forPlayer(v.player, () -> {
                Object lc = nms.chunkNow(nms.level(w), ViewerState.keyX(e.chunk()), ViewerState.keyZ(e.chunk()));
                if (lc == null) return;
                v.sink.accept(nms.chunkPacket(nms.level(w), lc));
                stats.inc("chunksAskedAgain");
            });
        }
        engine.releaseResends(System.currentTimeMillis());
        // Core path: single block updates players may see, checked for doors that opened (adds to engine.resend)
        var corePath = plugin.corePath();
        if (corePath != null) try { corePath.tick(); } catch (RuntimeException | LinkageError failed) { engine.warn("core path tick", "Anti-xray: the Core path tick failed (" + failed + ")."); }
        // chunks to send again (a room next door or behind a door opened)
        int rs = 0;
        for (Iterator<Map.Entry<UUID, Long>> it = engine.resend.iterator(); it.hasNext() && rs < 16; rs++) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            World w = Bukkit.getWorld(e.getKey());
            if (w == null) continue;
            int cx = ViewerState.keyX(e.getValue()), cz = ViewerState.keyZ(e.getValue());
            // the chunk is read on its own thread (Folia: its region; at once on the main thread elsewhere)
            plugin.atChunk(w, cx, cz, () -> {
                Object lc = null;
                for (Viewer v : viewers.values()) {
                    if (!v.masked || v.revealAll || v.player == null || !e.getKey().equals(v.state.world()) || v.state.chunk(cx, cz) == null) continue;
                    if (lc == null) lc = nms.chunkNow(nms.level(w), cx, cz);
                    if (lc == null) break;
                    v.sink.accept(nms.chunkPacket(nms.level(w), lc));
                    stats.inc("roomResends");
                }
            });
        }
        // surveys for held chunks
        int n = 0;
        for (Iterator<Map.Entry<UUID, Long>> it = engine.wanted.iterator(); it.hasNext() && n < 32; n++) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            World w = Bukkit.getWorld(e.getKey());
            if (w == null) continue;
            plugin.core().survey().rooms().request(w, ViewerState.keyX(e.getValue()), ViewerState.keyZ(e.getValue()))
                    .thenAccept(s -> { if (s != null) plugin.tasks().now(() -> plugin.record(s)); });
        }
        // corrections: base masks that grew
        int[] corrected = {0};
        for (Iterator<Map.Entry<UUID, Long>> it = engine.dirty.iterator(); it.hasNext() && corrected[0] < 64; ) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            WorldMasks wm = engine.world(e.getKey());
            World w = Bukkit.getWorld(e.getKey());
            if (wm == null || w == null) continue;
            int cx = ViewerState.keyX(e.getValue()), cz = ViewerState.keyZ(e.getValue());
            // on the chunk's own thread (Folia: its region; there a chunk handed over counts as one correction)
            if (!plugin.atChunk(w, cx, cz, () -> corrected[0] += correct(wm, w, e.getKey(), cx, cz))) corrected[0]++;
        }
        // reveals within the byte budget, each from the player's own thread (Folia; at once elsewhere)
        for (Viewer v : viewers.values()) {
            if (!v.masked || v.queue.size() == 0 || v.player == null) continue;
            plugin.forPlayer(v.player, () -> {
                List<RevealQueue.Item> items = v.queue.take(plugin.settings().bytesPerTick());
                plugin.sender().send(v, v.player.getWorld(), items, "walk");
            });
        }
    }

    /** The correction of one chunk for every masked viewer holding it; returns how many viewers got cells (chunk's thread). */
    private int correct(WorldMasks wm, World w, UUID world, int cx, int cz) {
        var engine = plugin.engine();
        int n = 0;
        MaskBuilder.Result base = null;
        for (Viewer v : plugin.viewers().values()) {
            if (!v.masked || v.revealAll || !world.equals(v.state.world())) continue;
            ViewChunk vc = v.state.chunk(cx, cz);
            if (vc == null) continue;
            if (base == null) base = wm.base(cx, cz);
            if (base == null) break;
            long[][] wider = base.shown();
            Vystorm.vystorm_core.survey.ChunkSurvey rec = wm.record(cx, cz);
            if (rec != null) {
                vc.survey(WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz));
                // a chunk that went out before its survey gets the player's seen memory with the correction
                var memory = engine.memory;
                var seen = memory == null || v.revealAll ? null : memory.lookup(v.id, world, cx, cz, WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz), engine.edits.lastAround(world, cx, cz), System.currentTimeMillis());
                if (seen != null) wider = MaskBuilder.or(wider, seen.asMask(vc.sections()));
            }
            long[][] added = vc.widenBase(wider);
            int cells = plugin.sender().correct(v, w, cx, cz, added);
            if (cells > 0) { plugin.stats().inc("corrections"); n++; }
        }
        return n;
    }

    /** Runs the self-test again on a loaded chunk next to a player (or the spawn); switches everyone off only if it fails. */
    private void recheck() {
        World w = null;
        int cx = 0, cz = 0;
        for (Viewer v : plugin.viewers().values()) {
            Player p = v.player;
            if (p == null || !p.isOnline()) continue;
            Location l = p.getLocation();
            if (!p.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            w = p.getWorld(); cx = l.getBlockX() >> 4; cz = l.getBlockZ() >> 4;
            break;
        }
        boolean atSpawn = w == null;
        if (atSpawn) {
            w = Bukkit.getWorlds().get(0);
            Location s = w.getSpawnLocation();
            cx = s.getBlockX() >> 4; cz = s.getBlockZ() >> 4;
        }
        World tw = w;
        int tx = cx, tz = cz;
        // the test chunk is read on its own thread (Folia: its region; at once on the main thread elsewhere)
        plugin.atChunk(tw, tx, tz, () -> recheckAt(tw, tx, tz, atSpawn));
    }

    /** The self-test again on one chunk, then (when it fails) on the spawn chunk; on the test chunk's thread. */
    private void recheckAt(World w, int cx, int cz, boolean load) {
        var nms = plugin.nms();
        var engine = plugin.engine();
        var log = plugin.owner().getLogger();
        if (load) w.getChunkAt(cx, cz);
        // with the bitset form found at start (a chunk without light reads as either form); a live chunk can change
        // while it is tested, so only a second failure on the spawn chunk counts as a format difference
        Throwable first;
        try {
            SelfTest.Result r = SelfTest.run(nms, engine.tables, w, cx, cz, plugin.fill(w), plugin.bitsetBytes());
            log.info("Anti-xray: a packet could not be read, so the self-test ran again and passes (" + r.summary() + "): the failure belonged to that packet, which was not sent; the protection stays on.");
            return;
        } catch (Throwable failure) { first = failure; }
        World s = Bukkit.getWorlds().get(0);
        Location sp = s.getSpawnLocation();
        Throwable once = first;
        plugin.atChunk(s, sp.getBlockX() >> 4, sp.getBlockZ() >> 4, () -> {
            try {
                s.getChunkAt(sp.getBlockX() >> 4, sp.getBlockZ() >> 4);
                SelfTest.Result r = SelfTest.run(nms, engine.tables, s, sp.getBlockX() >> 4, sp.getBlockZ() >> 4, plugin.fill(s), plugin.bitsetBytes());
                log.info("Anti-xray: a packet could not be read; the self-test failed once (" + once + ") but passes on the spawn chunk (" + r.summary() + "); the protection stays on.");
            } catch (Throwable failure) {
                engine.breakdown("the self-test failed twice when it ran again after a packet could not be read (" + once + "; " + failure + ")");
            }
        });
    }
}
