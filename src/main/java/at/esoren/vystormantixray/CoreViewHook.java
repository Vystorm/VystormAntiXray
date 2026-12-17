package at.esoren.vystormantixray;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.packet.PacketViewInterface;
import Vystorm.vystorm_core.packet.view.ChunkEdit;
import Vystorm.vystorm_core.packet.view.ChunkLayer;
import Vystorm.vystorm_core.packet.view.LayerSpec;
import Vystorm.vystorm_core.packet.view.ObjectPacket;
import Vystorm.vystorm_core.packet.view.Readiness;
import Vystorm.vystorm_core.packet.view.SectionEdit;
import Vystorm.vystorm_core.packet.view.ViewLayer;
import Vystorm.vystorm_core.packet.view.ViewStats;
import Vystorm.vystorm_core.packet.view.ViewerRef;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ClientCells;
import at.esoren.vystormantixray.mask.Terrain;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.platform.Nms;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.CoreSections;
import at.esoren.vystormantixray.wire.FloorFill;
import at.esoren.vystormantixray.wire.SectionCodec;
import io.netty.channel.Channel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The plugin's masks as a MASK layer of Vystorm Core's packet view (Core 0.73.0, capability {@code packet-view}): Core
 * runs the connection handlers, reads and writes the packets; this layer answers the same questions the own
 * {@code platform.Filter} answers, from the same per-viewer state and through the same {@link ChunkMasks} functions,
 * so a masked player gets the same chunk bytes either way. Reached only after {@code CoreApi.has("packet-view")}
 * (this class names Core types that older Cores do not have).
 *
 * <p>Single block and section updates: Core's view judges them by position only (no state, no replacement). So at a
 * hidden cell this layer drops every update and corrects the client itself with block updates of its own
 * ({@link Out}): a covered cell (a restore of a bulk edit, 0.2.3) gets its mask block when the restore's update comes,
 * and a Vystorm Core client block (portal views, 0.2.2) that came as a single block update is asked about and sent
 * with the next answer, its restore becomes the mask block. A client block that comes inside a section update cannot
 * be told from a real block here (its entries are trimmed unseen): that is why the plugin keeps its own handlers
 * while Core client blocks are in use ({@code FullMode.viaCore}).
 */
final class CoreViewHook implements PacketPath {
    static final String LAYER_ID = "vystormantixray:mask";

    private final FullMode plugin;
    private final PacketViewInterface view;
    private final Engine engine;
    private final MaskLayer mask = new MaskLayer();
    private volatile boolean stopping;
    private ViewLayer layer;
    private final Function<UUID, Viewer> viewers;
    private final Out out;

    private CoreViewHook(FullMode plugin, PacketViewInterface view, Engine engine, Function<UUID, Viewer> viewers, Out out) {
        this.plugin = plugin;
        this.view = view;
        this.engine = engine;
        this.viewers = viewers;
        this.out = out;
    }

    /** The mask layer alone, for tests: viewers come from {@code viewers}, the layer's own block updates go to {@code out}. */
    static MaskLayer layerForTests(Engine engine, Function<UUID, Viewer> viewers, Out out) { return new CoreViewHook(null, null, engine, viewers, out).mask; }

    /**
     * Registers the layer (server thread). Null when Core's view does not run on this server or refuses the layer: the
     * plugin then uses its own handlers.
     */
    static PacketPath start(FullMode plugin, API core, Engine engine, Nms nms, int holdMillis) {
        PacketViewInterface view = core.packages().packetView();
        if (!view.supported()) {
            plugin.owner.getLogger().info("Vystorm Core's packet view does not run here (" + view.unsupportedReason().orElse("?") + "); the plugin uses its own handlers.");
            return null;
        }
        CoreViewHook hook = new CoreViewHook(plugin, view, engine, plugin.viewers::get, new Connections(nms, engine));
        try {
            hook.layer = view.register(plugin.owner, LayerSpec.builder(LAYER_ID).mask().perViewer().objects(true)
                    .maxHoldMillis(LayerSpec.MAX_HOLD_MILLIS).build(), hook.mask);
            hook.layer.holdMillis(Math.max(0, Math.min(holdMillis, (int) LayerSpec.MAX_HOLD_MILLIS)));
        } catch (RuntimeException | LinkageError refused) {
            plugin.owner.getLogger().warning("Vystorm Core's packet view refused the mask layer (" + refused + "); the plugin uses its own handlers.");
            return null;
        }
        return hook;
    }

    Viewer viewer(ViewerRef ref) { return viewers.apply(ref.id()); }

    // ---- the layer's own block updates ------------------------------------------------------------------------------

    /**
     * Where the layer's own block updates (corrections) go. {@link #later} runs a task on the viewer's connection thread
     * behind what is queued there now; {@link #block} (only inside such a task) writes one block update that this layer
     * lets pass; {@link #flush} sends what was written.
     */
    interface Out {
        void later(Viewer v, Runnable task);

        /** False when it could not be written (no connection, no packet). */
        boolean block(Viewer v, int x, int y, int z, int state);

        void flush(Viewer v);
    }

    /**
     * The cell of the block update this thread writes right now (set only around the write, see {@link Connections}):
     * Core judges it synchronously inside the write, and {@link MaskLayer#hides} lets exactly that cell pass once. When
     * Core holds packets the update waits behind them and is judged later without the mark: then it is dropped (the
     * safe direction).
     */
    static final ThreadLocal<long[]> PASSING = ThreadLocal.withInitial(() -> new long[] {0, 0});

    /** Real players: the server connection's channel, written from its own event loop. */
    static final class Connections implements Out {
        private final Nms nms;
        private final Engine engine;

        Connections(Nms nms, Engine engine) { this.nms = nms; this.engine = engine; }

        private Channel channel(Viewer v) {
            if (v.player == null || nms == null) return null;
            try { return nms.channel(v.player); } catch (RuntimeException gone) { return null; }
        }

        @Override public void later(Viewer v, Runnable task) {
            Channel ch = channel(v);
            if (ch == null || !ch.isActive()) return;
            ch.eventLoop().execute(() -> {
                try { task.run(); }
                catch (RuntimeException e) { engine.warn("core path corrections", "Anti-xray: correcting the blocks of " + v.name + " failed: " + e); }
            });
        }

        @Override public boolean block(Viewer v, int x, int y, int z, int state) {
            Channel ch = channel(v);
            if (ch == null || !ch.isActive() || !ch.eventLoop().inEventLoop()) return false;
            Object packet = nms.blockUpdate(x, y, z, state);
            if (packet == null) return false;
            long[] pass = PASSING.get();
            pass[0] = 1;
            pass[1] = ClientCells.key(x, y, z);
            try { ch.write(packet, ch.voidPromise()); }
            finally { pass[0] = 0; }
            return true;
        }

        @Override public void flush(Viewer v) {
            Channel ch = channel(v);
            if (ch != null) ch.flush();
        }
    }

    /** Connection thread: the server thread's answers about Core client blocks; corrections are written at once. */
    void answer(Viewer v, ClientCells.Answers a) {
        ViewerState.Layer layer = v.state.layer();
        if (engine.broken() != null || !Filter.filters(v) || !a.world().equals(layer.world())) return;
        int[] n = {0};
        v.cells.apply(a.cells(), a.states(), new ClientCells.Client() {
            @Override public boolean hidden(int x, int y, int z) { return layer.hidden(x, y, z); }
            @Override public int mask(int x, int y, int z) { return Filter.maskId(layer, x, y, z); }
            @Override public void send(int x, int y, int z, int state) { if (out.block(v, x, y, z, state)) n[0]++; }
        });
        if (n[0] > 0) { out.flush(v); engine.stats.add("clientBlocks.corrected", n[0]); }
    }

    /**
     * Connection thread: covered cells of one section (hidden again before a plugin restored them) whose client still
     * shows the old block get their mask block, as the own path turns the restore's update into it. A cell shown again
     * meanwhile (a reveal sent its real block) is left alone.
     */
    void coverMasks(Viewer v, UUID world, int cx, int sec, int cz, long[] cells) {
        ViewerState.Layer layer = v.state.layer();
        if (engine.broken() != null || !Filter.filters(v) || !world.equals(layer.world())) return;
        int x0 = cx << 4, y0 = layer.minY() + (sec << 4), z0 = cz << 4, n = 0;
        for (int k = 0; k < 4096; k++) {
            if (!Cells.bit(cells, k)) continue;
            int x = x0 + (k & 15), y = y0 + (k >>> 8), z = z0 + ((k >>> 4) & 15);
            if (!layer.hidden(x, y, z)) continue;
            int m = Filter.maskOrFill(engine, layer, x, y, z);
            if (m >= 0 && out.block(v, x, y, z, m)) n++;
        }
        if (n > 0) { out.flush(v); engine.stats.add("covered.masked", n); }
    }

    // ---- PacketPath ----------------------------------------------------------------------------------------------

    @Override public void joined(Viewer v, Player p) {
        v.tapped = true;
        // answers about Core client blocks are applied on this connection's thread, in order with its packets
        v.cells.poster(a -> out.later(v, () -> answer(v, a)));
    }

    @Override public Set<Long> held(Player player) { return view.heldChunks(player); }

    @Override public void resend(Player player, long key) {
        engine.stats.add("chunksResent", view.resend(player, List.of(key)));
    }

    @Override public void holdMillis(int millis) {
        if (layer != null && !layer.isClosed()) layer.holdMillis(Math.max(0, Math.min(millis, (int) LayerSpec.MAX_HOLD_MILLIS)));
    }

    @Override public void stopping() { stopping = true; }

    @Override public void close() { if (layer != null) layer.close(); }

    private ViewStats.Layer row() {
        for (ViewStats.Layer l : view.stats().layers()) if (l.id().equals(LAYER_ID)) return l;
        return null;
    }

    @Override public long bytesBefore() { return view.stats().counter("chunk.bytesBefore"); }

    @Override public long bytesAfter() { return view.stats().counter("chunk.bytesAfter"); }

    @Override public String micros() {
        ViewStats.Layer l = row();
        return l == null || l.chunks() == 0 ? "-" : String.format(Locale.ROOT, "%.0f/%.0f", l.p50Micros(), l.p95Micros());
    }

    @Override public String describe() { return "masks through Vystorm Core's packet view (layer " + LAYER_ID + ")"; }

    // ---- the layer -------------------------------------------------------------------------------------------------

    /**
     * The masking questions of {@code platform.Filter}, asked by Core on the viewer's Netty thread (the order and the
     * state changes are those of the own path: the client's world and forgotten chunks arrive in packet order).
     */
    final class MaskLayer implements ChunkLayer {
        /** The hook this layer belongs to (tests). */
        CoreViewHook hook() { return CoreViewHook.this; }

        @Override public boolean interested(ViewerRef ref, UUID world, int cx, int cz) {
            Viewer v = viewer(ref);
            return v != null && engine.broken() == null && Filter.filters(v) && engine.protectedWorld(world) != null;
        }

        @Override public Readiness ready(ViewerRef ref, UUID world, int cx, int cz) {
            WorldMasks wm = engine.protectedWorld(world);
            return wm != null && wm.record(cx, cz) == null ? Readiness.HOLD : Readiness.READY;
        }

        @Override public void held(ViewerRef ref, UUID world, int cx, int cz) {
            engine.want(world, cx, cz);
            engine.stats.inc("chunksHeld");
        }

        /** {@code Filter.chunk} on Core's decoded chunk: the same {@link ChunkMasks#decide}, the same fill, the same bookkeeping. */
        @Override public void apply(ViewerRef ref, ChunkEdit edit) {
            Viewer v = viewer(ref);
            if (v == null) throw new IllegalStateException("no viewer " + ref.name());
            UUID world = edit.world();
            WorldMasks wm = engine.protectedWorld(world);
            if (wm == null) return; // not protected (any more): the real chunk
            int cx = edit.chunkX(), cz = edit.chunkZ();
            int minY = wm.minY(), sections = wm.sections();
            if (edit.sections() != sections || edit.minY() != minY) throw new IllegalStateException("world height differs: Core " + edit.minY() + "/" + edit.sections() + ", masks " + minY + "/" + sections);
            BlockTables t = engine.tables;
            // the terrain surface from the chunk's own (real) blocks, as the own path reads it from the packet
            CoreSections index = t.hasTerrain() ? new CoreSections(edit) : null;
            Terrain.Columns cols = index == null ? null : index.columns(t);
            ChunkMasks.Decision d = ChunkMasks.decide(engine, v, wm, world, cx, cz, index, cols, edit::heightmapTops);
            SectionCodec.Result floors = hide(edit, d.chunk().effective(), wm.fill(), t, d.ground(), index);
            ChunkMasks.written(engine, v, d, cx, cz, floors.floorCells, floors.floorIds, floors.floors);
        }

        /**
         * A single block update at this cell. A hidden cell drops it (Core gives no state): a covered cell waiting for
         * its mask block gets it from {@link #coverMasks}, a Vystorm Core client block is asked about
         * ({@link ClientCells#dropped}) and the answer corrects the client. The layer's own updates pass
         * ({@link #PASSING}).
         */
        @Override public boolean hides(ViewerRef ref, UUID world, int x, int y, int z) {
            long[] pass = PASSING.get();
            if (pass[0] != 0 && pass[1] == ClientCells.key(x, y, z)) { pass[0] = 0; return false; }
            Viewer v = viewer(ref);
            if (v == null) return false;
            if (!v.state.hidden(x, y, z)) {
                // the own path asks ChunkMasks.opens with the update's state at once; Core's view gives no state, so the
                // server thread reads it at the next tick (same rule, one tick later)
                if (engine.tables.hasTerrain() && openerChecks.size() < MAX_OPENER_CHECKS) openerChecks.add(new Cell(v.state.world(), x, y, z));
                return false;
            }
            ViewerState.Layer layer = v.state.layer();
            ViewChunk vc = layer.chunk(x >> 4, z >> 4);
            int sec = (y - layer.minY()) >> 4;
            if (vc != null && vc.takeCoverPending(sec, Cells.index(x, y, z))) {
                long[] one = new long[Cells.WORDS];
                Cells.set(one, Cells.index(x, y, z));
                UUID w = layer.world();
                out.later(v, () -> coverMasks(v, w, x >> 4, sec, z >> 4, one));
            } else v.cells.dropped(x, y, z);
            engine.stats.inc("dropped.BlockUpdate");
            return true;
        }

        /**
         * As {@code Filter.light} and {@code Filter.section}: the cells the client's chunk has hidden (covered cells
         * included). Covered cells still waiting for their mask block get it right behind this packet.
         */
        @Override public long[] hiddenCells(ViewerRef ref, UUID world, int cx, int sectionY, int cz) {
            Viewer v = viewer(ref);
            if (v == null) return UNKNOWN;
            ViewerState.Layer layer = v.state.layer();
            if (!world.equals(layer.world())) return UNKNOWN; // which cells are hidden is not known: not sent
            ViewChunk vc = layer.chunk(cx, cz);
            if (vc == null) return null;
            int sec = sectionY - (layer.minY() >> 4);
            long[] pending = vc.takeCoverPending(sec);
            if (pending != null) out.later(v, () -> coverMasks(v, world, cx, sec, cz, pending));
            long[] shown = vc.effective(sec);
            if (Cells.isAll(shown)) return null;
            long[] hidden = new long[Cells.WORDS];
            for (int i = 0; i < Cells.WORDS; i++) hidden[i] = ~shown[i];
            return hidden;
        }

        @Override public boolean drop(ViewerRef ref, ObjectPacket p) {
            Viewer v = viewer(ref);
            if (v == null) return false;
            switch (p.kind()) {
                case ADD_ENTITY -> {
                    if (stopping || !engine.hideEntities) return false; // the plugin stops: its hidden entities are shown again (only spawns pass)
                    int x = p.blockX(), y = p.blockY(), z = p.blockZ();
                    if (v.state.hidden(x, y, z) || v.state.hidden(x, y + 1, z)) {
                        if (!engine.suppressSpawn(v, p.entityId())) return false;
                        engine.stats.inc("dropped.AddEntity");
                        return true;
                    }
                    return false;
                }
                case PLAYER_INFO_REMOVE -> {
                    if (stopping) return false;
                    if (engine.broken() != null || !Filter.filters(v)) return false;
                    for (UUID u : p.profileIds()) if (v.hiddenPlayers.contains(u)) { engine.stats.inc("dropped.PlayerInfoRemove"); return true; }
                    return false;
                }
                default -> {
                    if (!v.state.hidden(p.blockX(), p.blockY(), p.blockZ())) return false;
                    engine.stats.inc("dropped." + NAMES.apply(p.kind()));
                    return true;
                }
            }
        }

        @Override public void clientWorld(ViewerRef ref, UUID world, int minY, int sections) {
            Viewer v = viewer(ref);
            if (v == null || world.equals(v.state.world())) return;
            ChunkMasks.worldChanged(engine, v); // before the old world's chunks are dropped (as Filter.passing)
            v.state.world(world, minY, sections);
        }

        @Override public void clientReset(ViewerRef ref) {
            Viewer v = viewer(ref);
            if (v != null) ChunkMasks.reset(engine, v); // the client drops its world when it goes back to configuration
        }

        @Override public void forgotten(ViewerRef ref, UUID world, int cx, int cz) {
            Viewer v = viewer(ref);
            // as Filter.decide: kept in the seen memory, then forgotten (nothing changes while the plugin is switched off)
            if (v != null && engine.broken() == null) ChunkMasks.forgotten(engine, v, cx, cz);
        }

        @Override public void notAttached(ViewerRef ref, Player player, String why) { plugin.connections().notTappedByCore(player, why); }

        @Override public void stopped(String why) { engine.breakdown("Vystorm Core's packet view switched itself off: " + why); }
    }

    /** The own path's stat names of dropped object packets. */
    static final Function<ObjectPacket.Kind, String> NAMES = k -> switch (k) {
        case SOUND -> "Sound";
        case PARTICLES -> "Particles";
        case BLOCK_EVENT -> "BlockEvent";
        case BLOCK_DESTRUCTION -> "BlockDestruction";
        case LEVEL_EVENT -> "LevelEvent";
        case BLOCK_ENTITY_DATA -> "BlockEntityData";
        case ADD_ENTITY -> "AddEntity";
        case PLAYER_INFO_REMOVE -> "PlayerInfoRemove";
    };

    /** A cell whose single block update a viewer may see: checked for an opener on the server thread. */
    record Cell(UUID world, int x, int y, int z) {}

    static final int MAX_OPENER_CHECKS = 4096;
    final java.util.Set<Cell> openerChecks = ConcurrentHashMap.newKeySet();

    /**
     * Server thread, every tick: the cells of single block updates a viewer may see, read now; one that holds an opener
     * (open door, trapdoor, fence gate) makes its chunk go out again ({@link ChunkMasks#opens}, the own path's rule).
     * Only loaded chunks are read.
     */
    @Override public void tick() {
        int n = 0;
        for (java.util.Iterator<Cell> it = openerChecks.iterator(); it.hasNext() && n < 256; n++) {
            Cell c = it.next();
            it.remove();
            World w = c.world() == null ? null : org.bukkit.Bukkit.getWorld(c.world());
            if (w == null || !w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) continue;
            // the block is read on its chunk's thread (Folia: its region; at once on the main thread elsewhere)
            plugin.atChunk(w, c.x() >> 4, c.z() >> 4, () -> openerCheck(w, c));
        }
    }

    /** One opener check, on the thread of the cell's chunk. */
    private void openerCheck(World w, Cell c) {
        if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) return;
        int state;
        try { state = view.wireId(w.getBlockAt(c.x(), c.y(), c.z()).getBlockData()); }
        catch (RuntimeException | LinkageError failed) { engine.warn("opener check", "Anti-xray: a door check failed (" + failed + "); the room behind it opens with the next chunk send."); return; }
        if (ChunkMasks.opens(engine, state)) engine.resend(c.world(), c.x() >> 4, c.z() >> 4);
    }

    /**
     * The hidden cells of Core's chunk: the same fill as {@code SectionCodec.rewrite} on the own path, through the same
     * functions ({@link FloorFill#hidden}, {@link FloorFill#underground}): cells whose bit in {@code shown[sec]} is 0
     * become the fill, at or above the terrain surface ({@code ground}) the floor below them, read from the REAL blocks
     * ({@code index}, never the rewritten ones). A section whose mask is ALL is not touched (Core keeps its bytes); one
     * hidden in full below the ground is one value. Returns the room floors written (cells that did not get their
     * section's fill), as {@code SectionCodec.Result} lists them. {@code CorePathTest} compares both paths byte for byte.
     */
    static SectionCodec.Result hide(ChunkEdit edit, long[][] shown, int[] fill, BlockTables t, int[] ground, CoreSections index) {
        SectionCodec.Result res = new SectionCodec.Result();
        if (!t.hasTerrain()) ground = null;
        int minGround = FloorFill.minGround(ground);
        int sections = Math.min(shown.length, edit.sections());
        FloorFill floors = ground == null ? null : new FloorFill(index != null ? index : new CoreSections(edit), t, edit.sections());
        long[] hidden = new long[Cells.WORDS];
        for (int sec = 0; sec < sections; sec++) {
            long[] m = shown[sec];
            if (m == null || Cells.isAll(m)) continue;
            int f = fill[sec];
            boolean underground = FloorFill.underground(sec, ground, minGround);
            SectionEdit s = edit.section(sec);
            if (Cells.isNone(m) && underground) { s.fill(Cells.ALL, f); continue; }
            for (int i = 0; i < Cells.WORDS; i++) hidden[i] = ~m[i];
            if (underground) { s.fill(hidden, f); continue; }
            int y0 = sec * 16;
            for (int k = 0; k < 4096; k++) {
                if (Cells.bit(m, k)) continue;
                int id = floors.hidden(k, y0, ground, f);
                s.set(k, id);
                if (id != f) res.floor(sec, k, id);
            }
        }
        return res;
    }

}
