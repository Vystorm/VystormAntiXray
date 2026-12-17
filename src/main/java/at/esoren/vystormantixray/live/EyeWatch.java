package at.esoren.vystormantixray.live;

import Vystorm.vystorm_core.survey.OpenChunk;
import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.RevealSearch;
import at.esoren.vystormantixray.reveal.SurveyCells;
import at.esoren.vystormantixray.reveal.WorldCells;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * What a masked player looks at and stands in: the reveal search when his eye moves (on a worker thread, the latest
 * position wins), the open cells Core is asked for around him, and the rescue of a player who stands in cells his
 * client has as stone. The timers run on the server thread, each player on his own thread (Folia; at once elsewhere).
 * Internal, not API.
 */
public final class EyeWatch {
    private final FullMode plugin;
    private final Map<Map.Entry<UUID, Long>, Boolean> cellsAsked = new ConcurrentHashMap<>();

    public EyeWatch(FullMode plugin) { this.plugin = plugin; }

    /** A chunk unloaded: its open cells may be asked for again. */
    public void forgetAsked(UUID world, long chunkKey) { cellsAsked.remove(Map.entry(world, chunkKey)); }

    /** Eye moved (or a second passed): a search on a worker, the latest position wins. */
    public void eyes() {
        if (plugin.offReason() != null) return;
        long now = System.currentTimeMillis();
        for (Viewer v : plugin.viewers().values()) {
            Player p = v.player;
            if (!v.masked || v.revealAll || p == null) continue;
            // the player is read on his own thread (Folia; at once on the main thread elsewhere)
            plugin.forPlayer(p, () -> {
                if (!p.isOnline() || p.getGameMode() == GameMode.SPECTATOR) return;
                Location eye = p.getEyeLocation();
                long cell = RevealSearch.pack(eye.getBlockX(), eye.getBlockY(), eye.getBlockZ());
                if (cell == v.lastEyeCell && now - v.lastSearchMillis < 1000) return;
                v.lastEyeCell = cell;
                v.lastSearchMillis = now;
                search(v, p.getWorld(), eye.getX(), eye.getY(), eye.getZ());
            });
        }
    }

    public void search(Viewer v, World w, double x, double y, double z) {
        WorldMasks wm = plugin.engine().protectedWorld(w.getUID());
        if (wm == null) return;
        var look = v.player == null ? null : v.player.getEyeLocation().getDirection();
        v.pendingEye = look == null ? new double[] {x, y, z} : new double[] {x, y, z, look.getX(), look.getY(), look.getZ()};
        if (!v.searching.compareAndSet(false, true)) return;
        RevealSearch.Settings rs = plugin.settings().reveal();
        var stats = plugin.stats();
        plugin.workers().execute(() -> {
            try {
                double[] eye;
                do {
                    eye = v.pendingEye;
                    WorldCells cells = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
                    RevealSearch.Found f = RevealSearch.search(cells, eye[0], eye[1], eye[2], rs, eye.length == 6 ? java.util.Arrays.copyOfRange(eye, 3, 6) : null);
                    RevealSearch.Expansion e = RevealSearch.expand(cells, f, v.state, v.queue::queued);
                    stats.sample("searchMillis", f.nanos / 1e6);
                    if (!e.isEmpty()) { v.queue.add(e, false); stats.add("pairsQueued", e.pairs.size()); }
                } while (eye != v.pendingEye);
            } catch (RuntimeException e) {
                plugin.connections().recordFailure(e.toString(), v.name, "reveal search deferred");
            } finally { v.searching.set(false); }
        });
    }

    /** Every half second: open cells for chunks near masked players, and the stuck check. */
    public void slow() {
        if (plugin.offReason() != null) return;
        long now = System.currentTimeMillis();
        for (Viewer v : plugin.viewers().values()) {
            Player p = v.player;
            if (!v.masked || v.revealAll || p == null || !p.isOnline() || plugin.engine().protectedWorld(p.getWorld().getUID()) == null) continue;
            // around the player on his own thread (Folia; at once on the main thread elsewhere)
            plugin.forPlayer(p, () -> {
                if (!p.isOnline()) return;
                askCells(v, p);
                if (plugin.settings().stuckCheck() && p.getGameMode() != GameMode.SPECTATOR) stuck(v, p, now);
            });
        }
    }

    /** Asks Core for the open cells of chunks around a player that have only their stored record (nearest first). */
    private void askCells(Viewer v, Player p) {
        var core = plugin.core();
        var stats = plugin.stats();
        World w = p.getWorld();
        int pcx = p.getLocation().getBlockX() >> 4, pcz = p.getLocation().getBlockZ() >> 4, asked = 0;
        for (int r = 0; r <= 3 && asked < 6; r++)
            for (int dx = -r; dx <= r && asked < 6; dx++)
                for (int dz = -r; dz <= r && asked < 6; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = pcx + dx, cz = pcz + dz;
                    if (!w.isChunkLoaded(cx, cz) || core.survey().openCells().chunk(w, cx, cz).isPresent()) continue;
                    Map.Entry<UUID, Long> key = Map.entry(w.getUID(), ViewerState.key(cx, cz));
                    if (cellsAsked.putIfAbsent(key, Boolean.TRUE) != null) continue;
                    asked++;
                    stats.inc("cellsRequested");
                    core.survey().openCells().request(w, cx, cz).whenComplete((OpenChunk c, Throwable err) -> {
                        cellsAsked.remove(key);
                        if (c != null) { stats.inc("cellsArrived"); v.lastSearchMillis = 0; }
                    });
                }
    }

    /** A player whose own cells are fake stone on his client for too long gets his surroundings revealed. */
    static void revealPassable(Viewer v, World world, RevealSearch.Expansion cells, int x, int y, int z) {
        for (int dy = 0; dy <= 1; dy++) {
            int cy = y + dy;
            if (!v.state.hidden(x, cy, z) || !world.getBlockAt(x, cy, z).isPassable()) continue;
            long key = RevealSearch.sectionKey(x >> 4, z >> 4, (cy - v.state.minY()) >> 4);
            at.esoren.vystormantixray.mask.Cells.set(cells.sections.computeIfAbsent(key, k -> new long[64]),
                    at.esoren.vystormantixray.mask.Cells.index(x, cy, z));
        }
    }

    private void stuck(Viewer v, Player p, long now) {
        var sender = plugin.sender();
        Location l = p.getLocation();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        boolean inStone = (v.state.hidden(x, y, z) && p.getWorld().getBlockAt(x, y, z).isPassable())
                || (v.state.hidden(x, y + 1, z) && p.getWorld().getBlockAt(x, y + 1, z).isPassable());
        if (!inStone) { v.stuckSince = 0; return; }
        if (v.stuckSince == 0) {
            RevealSearch.Expansion occupied = new RevealSearch.Expansion();
            revealPassable(v, p.getWorld(), occupied, x, y, z);
            var look = l.getDirection();
            int nx = x, nz = z;
            if (Math.abs(look.getX()) > Math.abs(look.getZ())) nx += (int) Math.signum(look.getX());
            else nz += (int) Math.signum(look.getZ());
            if (p.getWorld().isChunkLoaded(nx >> 4, nz >> 4) && p.getWorld().getBlockAt(nx, y, nz).isPassable()
                    && p.getWorld().getBlockAt(nx, y + 1, nz).isPassable())
                revealPassable(v, p.getWorld(), occupied, nx, y, nz);
            v.queue.add(occupied, true);
            sender.send(v, p.getWorld(), v.queue.take(0), "occupied");
            v.stuckSince = now;
            return;
        }
        if (now - v.stuckSince < plugin.settings().stuckSeconds() * 1000L) return;
        v.stuckSince = 0;
        RevealSearch.Expansion e = new RevealSearch.Expansion();
        int minY = v.state.minY();
        for (int dx = -4; dx <= 4; dx++) for (int dy = -3; dy <= 4; dy++) for (int dz = -4; dz <= 4; dz++) {
            int cy = y + dy, cx = x + dx, cz = z + dz;
            ViewChunk vc = v.state.chunk(cx >> 4, cz >> 4);
            if (vc == null || cy < minY) continue;
            int sec = (cy - minY) >> 4, k = at.esoren.vystormantixray.mask.Cells.index(cx, cy, cz);
            if (sec >= vc.sections() || vc.shown(sec, k)) continue;
            e.sections.computeIfAbsent(RevealSearch.sectionKey(cx >> 4, cz >> 4, sec), key -> new long[64]);
            at.esoren.vystormantixray.mask.Cells.set(e.sections.get(RevealSearch.sectionKey(cx >> 4, cz >> 4, sec)), k);
        }
        v.queue.add(e, true);
        sender.send(v, p.getWorld(), v.queue.take(0), "stuck");
        plugin.stats().inc("stuckRescues");
        var engine = plugin.engine();
        plugin.owner().getLogger().info("Anti-xray: " + p.getName() + " stood in cells his client had as stone for " + plugin.settings().stuckSeconds()
                + " s at " + p.getWorld().getName() + " " + x + " " + y + " " + z + "; revealed the blocks around him (survey "
                + (engine.world(p.getWorld().getUID()) != null && engine.world(p.getWorld().getUID()).record(x >> 4, z >> 4) != null ? "present" : "missing") + ").");
    }
}
