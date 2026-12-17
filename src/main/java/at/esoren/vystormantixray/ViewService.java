package at.esoren.vystormantixray;

import Vystorm.vystorm_core.blocks.StateTable;
import at.esoren.vystormantixray.api.AntiXrayView;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Shown;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntUnaryOperator;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The public view ({@link AntiXrayView}) on the plugin's per-viewer state, registered in Bukkit's services manager.
 * Server thread only. State ids are translated between Vystorm Core's shared state table and the server's global ids
 * through Bukkit block data (cached per id).
 */
final class ViewService implements AntiXrayView {
    private final FullMode plugin;
    private final StateTable states;
    private final Map<Integer, Integer> toCore = new ConcurrentHashMap<>(), toServer = new ConcurrentHashMap<>();

    ViewService(FullMode plugin, StateTable states) {
        this.plugin = plugin;
        this.states = states;
    }

    @Override public int apiVersion() { return API_VERSION; }

    @Override public String version() { return plugin.owner.getDescription().getVersion(); }

    @Override public boolean active() { return plugin.running() && plugin.settings.protection(); }

    @Override public boolean hides(Player player, World world) { return viewer(player, world) != null; }

    /** The viewer whose blocks of this world are hidden now, or null. */
    private Viewer viewer(Player player, World world) {
        if (player == null || world == null || !active()) return null;
        Engine engine = plugin.engine();
        if (engine == null || engine.broken() != null || engine.protectedWorld(world.getUID()) == null) return null;
        Viewer v = plugin.viewers.get(player.getUniqueId());
        return v == null || !v.masked || v.revealAll ? null : v;
    }

    @Override public int[] shownSection(Player player, World world, int chunkX, int sectionY, int chunkZ) {
        Viewer v = null;
        if (player != null) { v = viewer(player, world); if (v == null) return null; }
        else if (world == null || !active() || plugin.engine() == null || plugin.engine().broken() != null || plugin.engine().protectedWorld(world.getUID()) == null) return null;
        WorldMasks wm = plugin.engine().protectedWorld(world.getUID());
        int sec = sectionY - (wm.minY() >> 4);
        if (sec < 0 || sec >= wm.sections()) return null;
        int fill = wm.fill()[sec];
        IntUnaryOperator out = this::core;
        ViewerState.Layer layer = v == null ? null : v.state.layer();
        ViewChunk vc = layer != null && world.getUID().equals(layer.world()) ? layer.chunk(chunkX, chunkZ) : null;
        if (vc != null) return Shown.held(vc, sec, fill, out);
        // not held by his client: as a fresh chunk would be sent (base mask; without a survey everything below the top)
        MaskBuilder.Result base = wm.base(chunkX, chunkZ);
        if (base != null) return Shown.fresh(base.shown()[sec], fill, out);
        if (!world.isChunkLoaded(chunkX, chunkZ)) return Shown.fresh(null, fill, out);
        int[] tops = new int[256];
        for (int i = 0; i < 256; i++) tops[i] = world.getHighestBlockYAt((chunkX << 4) | (i & 15), (chunkZ << 4) | (i >> 4)) + 1;
        return Shown.failClosed(sectionY << 4, tops, fill, out);
    }

    @Override public void restoring(World world, int chunkX, int chunkZ, int count, int[] x, int[] y, int[] z, int[] afterIds) {
        if (world == null || count <= 0 || !active()) return;
        Engine engine = plugin.engine();
        if (engine == null || engine.broken() != null) return;
        WorldMasks wm = engine.protectedWorld(world.getUID());
        if (wm == null) return;
        int n = Math.min(count, Math.min(Math.min(x.length, y.length), Math.min(z.length, afterIds.length)));
        int[] server = new int[n];
        // the top of each column after the write: the highest block now, or a higher restored one
        Map<Integer, Integer> tops = new HashMap<>();
        for (int i = 0; i < n; i++) {
            server[i] = server(afterIds[i]);
            int key = ((x[i] & 15) << 4) | (z[i] & 15);
            int now = tops.computeIfAbsent(key, k -> world.isChunkLoaded(chunkX, chunkZ)
                    ? world.getHighestBlockYAt((chunkX << 4) | (k >> 4), (chunkZ << 4) | (k & 15)) : Integer.MAX_VALUE);
            if (!states.air(afterIds[i]) && y[i] > now) tops.put(key, y[i]);
        }
        Shown.Restored cells = new Shown.Restored() {
            @Override public int size() { return n; }
            @Override public int x(int i) { return x[i]; }
            @Override public int y(int i) { return y[i]; }
            @Override public int z(int i) { return z[i]; }
            @Override public int state(int i) { return server[i]; }
        };
        at.esoren.vystormantixray.wire.BlockTables tables = engine.tables;
        java.util.function.IntBinaryOperator top = (cx, cz) -> tops.getOrDefault(((cx & 15) << 4) | (cz & 15), Integer.MAX_VALUE);
        int covered = 0;
        for (Viewer v : plugin.viewers.values()) {
            if (!v.masked || v.revealAll || !world.getUID().equals(v.state.world())) continue;
            covered += Shown.cover(v.state.layer(), cells, s -> s >= 0 && s < tables.size() && tables.air(s), wm.fill(), top);
        }
        if (covered > 0) plugin.stats.add("restores.covered", covered);
    }

    @Override public void edited(UUID editId) { plugin.digs().editDone(editId); }

    /** Core state id of a global state id; stone when Bukkit cannot name it (the fill is stone-like anyway). */
    int core(int serverId) {
        return toCore.computeIfAbsent(serverId, id -> {
            org.bukkit.block.data.BlockData d = plugin.nms() == null ? null : plugin.nms().data(id);
            return states.id(d != null ? d : Material.STONE.createBlockData());
        });
    }

    /** Global state id of a Core state id; -1 when unknown. */
    int server(int coreId) {
        return toServer.computeIfAbsent(coreId, id -> {
            try {
                org.bukkit.block.data.BlockData d = states.data(id);
                return d == null || plugin.nms() == null ? -1 : plugin.nms().dataId(d);
            } catch (RuntimeException unknown) { return -1; }
        });
    }
}
