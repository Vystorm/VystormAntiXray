package at.esoren.vystormantixray.platform;

import at.esoren.vystormantixray.Stats;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.reveal.LightLater;
import at.esoren.vystormantixray.reveal.RevealQueue;
import at.esoren.vystormantixray.reveal.RevealSearch;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.World;

/**
 * Sends reveals to one viewer (server thread): per section a section blocks update with the true states, then the
 * block entities of the revealed cells, then one light update per chunk with the real light of the touched sections.
 * Cells are marked shown before their packets are sent, so the filter lets them through. Around a block change the
 * light update waits for the server's light engine ({@link LightLater}): built in the tick of the change it would
 * carry the light from before it, and the client, which lights its own changes, would keep that.
 */
public final class Sender {
    /** When a chunk or one of its side neighbours was last edited (milliseconds, 0 = not known). */
    public interface Edits { long lastAround(java.util.UUID world, int cx, int cz); }

    private final Nms nms;
    private final Stats stats;
    private final Edits edits;
    /** The plugin's tick count (set by the server thread each tick). */
    private long tick;

    public Sender(Nms nms, Stats stats) { this(nms, stats, (w, x, z) -> 0); }

    public Sender(Nms nms, Stats stats, Edits edits) {
        this.nms = nms;
        this.stats = stats;
        this.edits = edits;
    }

    public void tick(long now) { tick = now; }

    /**
     * The light update of a chunk's touched sections: now, or (after a block change: a dig, or an edit around the chunk
     * within {@link LightLater#RECENT_MILLIS}) once the light engine has caught up. Returns whether it was sent now.
     */
    private boolean light(Viewer v, World w, Object level, int cx, int cz, BitSet sections, boolean afterChange) {
        if (afterChange || LightLater.recent(edits.lastAround(w.getUID(), cx, cz), System.currentTimeMillis())) {
            v.lightLater.add(cx, cz, sections, tick);
            stats.inc("lightLater");
            return false;
        }
        v.sink.accept(nms.lightUpdate(level, cx, cz, sections, sections));
        return true;
    }

    /** Sends the light updates that waited for the light engine and are due now; returns how many went out. */
    public int flushLight(Viewer v, World w) {
        if (v.lightLater.size() == 0) return 0;
        List<LightLater.Due> due = v.lightLater.due(tick);
        if (due.isEmpty()) return 0;
        at.esoren.vystormantixray.mask.ViewerState.Layer layer = v.state.layer();
        if (!w.getUID().equals(layer.world())) { v.lightLater.clear(); return 0; } // the client is in another world now
        Object level = nms.level(w);
        int n = 0;
        for (LightLater.Due d : due) {
            if (layer.chunk(d.cx(), d.cz()) == null) continue; // the client dropped the chunk; it gets it whole again
            if (nms.chunkNow(level, d.cx(), d.cz()) == null) continue;
            v.sink.accept(nms.lightUpdate(level, d.cx(), d.cz(), d.sections(), d.sections()));
            n++;
        }
        stats.add("lightLaterSent", n);
        return n;
    }

    /** Sends queued items; returns the bytes estimate sent. */
    public long send(Viewer v, World w, List<RevealQueue.Item> items, String why) {
        if (items.isEmpty()) return 0;
        long t0 = System.nanoTime();
        // one snapshot of what the client holds: the reveal belongs to that world or is not sent (the client is
        // between worlds; the queue was cleared on the world change)
        at.esoren.vystormantixray.mask.ViewerState.Layer layer = v.state.layer();
        if (!w.getUID().equals(layer.world())) { stats.inc("revealSkippedOtherWorld"); return 0; }
        Object level = nms.level(w);
        int minY = layer.minY();
        Map<Long, BitSet> light = new HashMap<>();
        Map<Long, long[][]> blockEntityCells = new HashMap<>();
        long bytes = 0;
        int cellsSent = 0, packets = 0;
        for (RevealQueue.Item it : items) {
            if (it.cells() == null) { // pairs whose cells were all shown already
                for (RevealSearch.Pair p : it.pairs()) { ViewChunk vc = layer.chunk(p.cx(), p.cz()); if (vc != null) vc.addPair(ViewChunk.pair(p.section(), p.room())); }
                continue;
            }
            int cx = RevealSearch.sectionX(it.section()), cz = RevealSearch.sectionZ(it.section()), sec = RevealSearch.sectionIndex(it.section());
            ViewChunk vc = layer.chunk(cx, cz);
            if (vc == null) { stats.inc("revealSkippedNotHeld"); continue; }
            Object lc = nms.chunkNow(level, cx, cz);
            if (lc == null) { stats.inc("revealSkippedNotLoaded"); continue; }
            int[] cells = new int[it.count()];
            int n = 0;
            // a cell a restore covered is shown again only by the restoring edit's own reveal (it ends the guard first)
            for (int k = 0; k < 4096; k++) if (Cells.bit(it.cells(), k) && !vc.guarded(sec, k) && vc.reveal(sec, k)) cells[n++] = k;
            for (RevealSearch.Pair p : it.pairs()) vc.addPair(ViewChunk.pair(p.section(), p.room()));
            if (n == 0) continue;
            if (n < cells.length) cells = java.util.Arrays.copyOf(cells, n);
            v.sink.accept(nms.sectionUpdate(lc, cx, (minY >> 4) + sec, cz, sec, cells));
            packets++;
            cellsSent += n;
            bytes += it.bytes();
            long ck = at.esoren.vystormantixray.mask.ViewerState.key(cx, cz);
            light.computeIfAbsent(ck, k -> new BitSet()).set(sec + 1);
            long[][] be = blockEntityCells.computeIfAbsent(ck, k -> new long[vc.sections()][]);
            if (be[sec] == null) be[sec] = new long[Cells.WORDS];
            for (int k : cells) Cells.set(be[sec], k);
        }
        int bePackets = 0;
        for (Map.Entry<Long, BitSet> e : light.entrySet()) {
            int cx = at.esoren.vystormantixray.mask.ViewerState.keyX(e.getKey()), cz = at.esoren.vystormantixray.mask.ViewerState.keyZ(e.getKey());
            Object lc = nms.chunkNow(level, cx, cz);
            if (lc == null) continue;
            long[][] be = blockEntityCells.get(e.getKey());
            for (Object pk : nms.blockEntityPackets(lc, pos -> {
                int s = (pos[1] - minY) >> 4;
                return s >= 0 && s < be.length && be[s] != null && Cells.bit(be[s], Cells.index(pos[0], pos[1], pos[2]));
            })) { v.sink.accept(pk); bePackets++; }
            if (light(v, w, level, cx, cz, e.getValue(), "dig".equals(why))) packets++;
        }
        stats.inc("revealBatches." + why);
        stats.add("revealCells", cellsSent);
        stats.add("revealPackets", packets);
        stats.add("revealBlockEntities", bePackets);
        stats.add("revealBytes", bytes);
        stats.sample("revealCellsPerBatch", cellsSent);
        stats.sample("revealMainMillis", (System.nanoTime() - t0) / 1e6);
        return bytes;
    }

    /** Sends the cells that became shown in a chunk's base (late survey, neighbour arrived) with their true states. */
    public int correct(Viewer v, World w, int cx, int cz, long[][] added) {
        at.esoren.vystormantixray.mask.ViewerState.Layer layer = v.state.layer();
        if (!w.getUID().equals(layer.world())) return 0;
        Object level = nms.level(w);
        Object lc = nms.chunkNow(level, cx, cz);
        if (lc == null) return 0;
        int minY = layer.minY(), n = 0;
        BitSet light = new BitSet();
        for (int sec = 0; sec < added.length; sec++) {
            long[] a = added[sec];
            if (a == null || Cells.isNone(a)) continue;
            int[] cells = new int[Cells.count(a)];
            int i = 0;
            for (int k = 0; k < 4096; k++) if (Cells.bit(a, k)) cells[i++] = k;
            v.sink.accept(nms.sectionUpdate(lc, cx, (minY >> 4) + sec, cz, sec, cells));
            light.set(sec + 1);
            n += cells.length;
        }
        if (!light.isEmpty()) {
            int sections = added.length;
            long[][] be = added;
            for (Object pk : nms.blockEntityPackets(lc, pos -> {
                int s = (pos[1] - minY) >> 4;
                return s >= 0 && s < sections && be[s] != null && Cells.bit(be[s], Cells.index(pos[0], pos[1], pos[2]));
            })) v.sink.accept(pk);
            light(v, w, level, cx, cz, light, false);
        }
        stats.add("correctionCells", n);
        return n;
    }

    public void resend(Viewer viewer, World world, int x, int z) {
        Object level = nms.level(world);
        Object chunk = nms.chunkNow(level, x, z);
        if (chunk != null) {
            viewer.sink.accept(nms.chunkPacket(level, chunk));
            stats.inc("chunksResent");
        }
    }
}
