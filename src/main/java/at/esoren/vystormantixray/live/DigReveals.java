package at.esoren.vystormantixray.live;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.live.internal.EditBatch;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.RevealSearch;
import at.esoren.vystormantixray.reveal.SurveyCells;
import at.esoren.vystormantixray.reveal.WorldCells;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;

/**
 * Reveals after block changes: a broken block and explosions (at once, the rest of a large blast 64 blocks a tick),
 * the edit log of the seen memory, and what a finished bulk edit of Core's block writer exposed (one edit per tick).
 * Server thread (on Folia the thread of the block or player), except {@link #blocksEdited} (the edit's thread).
 * Internal, not API.
 */
public final class DigReveals {
    private final FullMode plugin;

    public DigReveals(FullMode plugin) { this.plugin = plugin; }

    /** A broken block next to hidden cells: reveal at once for every masked viewer who sees the broken block. */
    public void broken(BlockBreakEvent e) {
        edited(e.getBlock());
        if (plugin.offReason() != null || plugin.engine() == null) return;
        Block b = e.getBlock();
        dig(b.getWorld(), List.of(b), true);
    }

    /** Rest of large explosions, 64 blocks a tick (filled from the explosion's thread, taken by the timer). */
    private final java.util.Queue<List<Block>> blastBatches = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public void processBlastBatch() {
        List<Block> blast = blastBatches.poll();
        if (blast == null) return;
        Block at = blast.get(0);
        // read where the explosion was (Folia: that region's thread; at once on the main thread elsewhere)
        plugin.atChunk(at.getWorld(), at.getX() >> 4, at.getZ() >> 4, () -> dig(at.getWorld(), blast, false));
    }

    public void exploded(World w, List<Block> blocks) {
        for (Block b : blocks) edited(b);
        if (plugin.offReason() != null || plugin.engine() == null || blocks.isEmpty() || plugin.engine().protectedWorld(w.getUID()) == null) return;
        dig(w, blocks.subList(0, Math.min(64, blocks.size())), false);
        for (int i = 64; i < blocks.size(); i += 64)
            blastBatches.add(List.copyOf(blocks.subList(i, Math.min(i + 64, blocks.size()))));
    }

    public void dig(World w, List<Block> blocks, boolean flood) {
        WorldMasks wm = plugin.engine().protectedWorld(w.getUID());
        if (wm == null) return;
        var stats = plugin.stats();
        long t0 = System.nanoTime();
        for (Viewer v : plugin.viewers().values()) {
            if (!v.masked || v.revealAll || !w.getUID().equals(v.state.world())) continue;
            RevealSearch.Expansion all = new RevealSearch.Expansion();
            WorldCells cells = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
            for (Block b : blocks) {
                int x = b.getX(), y = b.getY(), z = b.getZ();
                if (v.state.chunk(x >> 4, z >> 4) == null || v.state.hidden(x, y, z)) continue; // he does not see this block
                RevealSearch.Found f = RevealSearch.dig(cells, x, y, z, flood ? plugin.settings().reveal().lead() : 0);
                all.addAll(RevealSearch.expand(cells.withOpen(x, y, z), f, v.state, p -> false));
            }
            if (all.isEmpty()) continue;
            v.queue.add(all, true);
            if (v.player != null) plugin.sender().send(v, w, v.queue.take(0), "dig");
            stats.inc("digReveals");
        }
        stats.sample("digMillis", (System.nanoTime() - t0) / 1e6);
    }

    /** A block changed: the seen memory of its chunk (and of the chunks next to it) is no longer trusted. */
    public void edited(Block b) { if (plugin.engine() != null) plugin.engine().edits.mark(b.getWorld().getUID(), b.getX() >> 4, b.getZ() >> 4, System.currentTimeMillis()); }

    /** An edit of Core's block writer (VystormBuild and others). */
    public void blocksEdited(Vystorm.vystorm_core.blocks.BlocksEditedEvent e) {
        var engine = plugin.engine();
        if (engine == null) return;
        var c = e.chunk();
        engine.edits.mark(c.world().getUID(), c.chunkX(), c.chunkZ(), System.currentTimeMillis());
        if (plugin.offReason() != null || engine.protectedWorld(c.world().getUID()) == null || c.size() == 0) return;
        // what the edit exposed is revealed when it is done (its last chunk plus a second, or at once when the
        // writer says so through the view): a restore covered its cells first, and a reveal half way through could
        // show cells that a later chunk of the same edit closes in again
        synchronized (editBatches) { // Folia: edits arrive on region threads, the timer takes them on the global one
            EditBatch b = editBatches.computeIfAbsent(c.editId(), id -> new EditBatch(c.world().getUID()));
            b.lastTick = plugin.ticker().ticks();
            for (int i = 0; i < c.size() && b.size < EditBatch.MAX_CELLS; i++) b.add(RevealSearch.pack(c.x(i), c.y(i), c.z(i)));
        }
    }

    private final Map<UUID, EditBatch> editBatches = new java.util.LinkedHashMap<>();

    /** The chunks of an edit's cells: covers of a restore there are left to the ordinary reveals again. */
    private static boolean unguard(Viewer v, long[] cells) {
        long last = Long.MIN_VALUE;
        boolean any = false;
        for (long c : cells) {
            int cx = RevealSearch.unpackX(c) >> 4, cz = RevealSearch.unpackZ(c) >> 4;
            long key = ViewerState.key(cx, cz);
            if (key == last) continue;
            last = key;
            var vc = v.state.chunk(cx, cz);
            if (vc != null && vc.unguard()) any = true;
        }
        return any;
    }

    /** The writer of an edit says it is done (the view's edited call). */
    public void editDone(UUID editId) { synchronized (editBatches) { EditBatch b = editBatches.get(editId); if (b != null) b.done = true; } }

    /** One finished edit per tick: what it exposed, for every masked viewer of its world. */
    public void edits() {
        long ticks = plugin.ticker().ticks();
        EditBatch b = null;
        synchronized (editBatches) {
            if (editBatches.isEmpty()) return;
            java.util.Iterator<Map.Entry<UUID, EditBatch>> it = editBatches.entrySet().iterator();
            while (it.hasNext()) {
                EditBatch next = it.next().getValue();
                if (!next.done && ticks - next.lastTick < 20) continue;
                it.remove();
                b = next;
                break;
            }
        }
        if (b == null) return;
        WorldMasks wm = plugin.engine().protectedWorld(b.world);
        World w = Bukkit.getWorld(b.world);
        if (wm == null || w == null) return;
        var stats = plugin.stats();
        long t0 = System.nanoTime();
        long[] cells = java.util.Arrays.copyOf(b.cells, b.size);
        UUID world = b.world;
        for (Viewer v : plugin.viewers().values()) {
            if (!v.masked || v.revealAll || v.player == null || !world.equals(v.state.world())) continue;
            // each viewer from his own thread (Folia; at once on the main thread elsewhere)
            plugin.forPlayer(v.player, () -> {
                WorldCells wc = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
                RevealSearch.Found f = RevealSearch.edited(wc, cells, v.state, plugin.settings().reveal().lead(), 8);
                RevealSearch.Expansion e = f.cells.isEmpty() && f.pairs.isEmpty() ? null : RevealSearch.expand(wc, f, v.state, p -> false, true);
                // reveals queued before the restore may name covered cells (the old open space): searched again instead
                if (unguard(v, cells)) { v.queue.clear(); v.lastEyeCell = Long.MIN_VALUE; }
                if (e == null || e.isEmpty()) return;
                v.queue.add(e, true);
                plugin.sender().send(v, w, v.queue.take(0), "edit");
                stats.inc("editReveals");
            });
        }
        stats.sample("editMillis", (System.nanoTime() - t0) / 1e6);
        // one edit per tick
    }
}
