package at.esoren.vystormantixray;

import Vystorm.vystorm_core.survey.ChunkSurvey;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Terrain;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.SeenMemory;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * What one viewer is shown of one chunk packet, the one computation both packet paths run: the own handlers
 * ({@code platform.Filter}) and the layer in Vystorm Core's packet view ({@code CoreViewHook}). Base mask or the
 * fail-closed surface, trees looked through, rooms a player can look into, the seen memory, then the client's state.
 * Only the reading and writing of the packet bytes differ between the two paths; the fill of the hidden cells is
 * {@link at.esoren.vystormantixray.wire.FloorFill#hidden} on both.
 * After the write both note the same things ({@link #written}): what each hidden cell was sent as, that the client
 * holds no Vystorm Core client block of the chunk and no covered cell waits for its mask block (0.2.2, 0.2.3); an
 * unload, a world change and a configuration reset clear the client blocks on both ({@link #forgotten},
 * {@link #worldChanged}, {@link #reset}).
 */
public final class ChunkMasks {
    private ChunkMasks() { }

    /**
     * The decision for one chunk. {@code chunk} is what the client holds from now on (or a detached copy for a chunk
     * of another world than the client's current one, then {@code sameWorld} is false); {@code cols} null without terrain tables.
     */
    public record Decision(WorldMasks masks, MaskBuilder.Result base, boolean failClosed, Terrain.Columns cols, ViewChunk chunk, boolean sameWorld) {
        /** The terrain surface per column (height index from the world's bottom), null without terrain tables. */
        public int[] ground() { return cols == null ? null : cols.ground(); }
    }

    /**
     * The shown mask of chunk ({@code cx}, {@code cz}) of the protected world {@code wm} for viewer {@code v}, recorded in
     * his state. {@code real}: the chunk's real blocks (null without terrain tables), {@code cols} their terrain heights
     * (null without terrain tables), {@code heightmapTops} the packet's heightmaps for a fail-closed chunk without
     * terrain tables. Any thread (the viewer's packet thread).
     */
    public static Decision decide(Engine engine, Viewer v, WorldMasks wm, UUID world, int cx, int cz, Terrain.Sections real,
                                  Terrain.Columns cols, Supplier<int[]> heightmapTops) {
        MaskBuilder.Result base = wm.base(cx, cz);
        boolean failClosed = base == null;
        int minY = wm.minY(), sections = wm.sections();
        long[][] shown;
        if (failClosed) shown = MaskBuilder.failClosed(cols != null ? cols.topsAbsolute(minY) : heightmapTops.get(), minY, sections);
        else if (cols == null) shown = base.shown();
        else shown = Terrain.trees(base.shown(), cols.top(), cols.roof());
        // rooms above the ground a player can look into (windows, open doors) are shown whole
        if (cols != null) shown = wm.rooms(cx, cz, shown, cols, real, engine.tables.passes(), (nx, nz) -> engine.resend(wm.world(), nx, nz));
        // what this player had revealed here before (seen memory), if the chunk is still as it was then
        ChunkSurvey rec = failClosed ? null : wm.record(cx, cz);
        SeenMemory memory = engine.memory;
        if (memory != null && rec != null && v.masked && !v.revealAll) {
            SeenMemory.Chunk seen = memory.lookup(v.id, world, cx, cz, WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz), engine.edits.lastAround(world, cx, cz), System.currentTimeMillis());
            if (seen != null) { shown = MaskBuilder.or(shown, seen.asMask(sections)); engine.stats.inc("chunksFromMemory"); }
        }
        ViewerState.Layer layer = v.state.layer();
        ViewChunk vc;
        if (!v.retried.isEmpty()) v.retried.remove(ViewerState.key(cx, cz)); // read fine (again)
        if (world.equals(layer.world()) && layer.sections() == sections) {
            vc = layer.sent(cx, cz, shown, failClosed);
            if (rec != null) vc.survey(WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz));
        } else {
            // a chunk of another world than the client's current one (it was written before a world change the
            // client gets later): masked with ITS world's masks and height, not recorded for the new world
            vc = ViewChunk.detached(sections, shown, failClosed);
            engine.stats.inc("chunksOtherWorld");
        }
        return new Decision(wm, base, failClosed, cols, vc, world.equals(layer.world()));
    }

    /**
     * After the chunk was written: what its hidden cells were sent as (the section's fill, except the room floors in
     * {@code floorCells}/{@code floorIds}, ascending {@code section << 12 | cell}; the block a restore of a Core client
     * block or a covered cell there becomes), the client holds no client block of this chunk any more and no covered
     * cell waits for its mask block, then the counters and the corrections both paths keep.
     */
    public static void written(Engine engine, Viewer v, Decision d, int cx, int cz, int[] floorCells, int[] floorIds, int floors) {
        d.chunk().masks(d.masks().fill(), floorCells, floorIds, floors);
        if (d.sameWorld()) { v.cells.chunkSent(cx, cz); d.chunk().coverSent(); }
        if (d.failClosed()) {
            engine.want(d.masks().world(), cx, cz);
            engine.stats.inc("chunksFailClosed");
            engine.dirty(d.masks().world(), cx, cz);
        }
        else if (d.base().missing() != 0) { engine.stats.inc("chunksWithMissingNeighbour"); engine.dirty(d.masks().world(), cx, cz); }
        engine.stats.inc("chunksMasked");
    }

    /**
     * The client forgot a chunk: what the viewer had revealed there is kept (seen memory), then the chunk leaves his
     * state. Both paths call this for the unload packet.
     */
    public static void forgotten(Engine engine, Viewer v, int cx, int cz) {
        engine.remember(v, cx, cz);
        v.state.forget(cx, cz);
        v.cells.forget(cx, cz);
    }

    /**
     * The client enters another world (login or respawn packet): what he had revealed is kept first (seen memory),
     * cells asked again and Core client blocks of the old world are dropped. The caller then sets the new world.
     */
    public static void worldChanged(Engine engine, Viewer v) {
        engine.rememberAll(v);
        v.retried.clear();
        v.cells.clear();
    }

    /**
     * Whether a cell that changed to {@code state} opens a room (an open door, trapdoor or fence gate): its chunk is then
     * sent again to every masked viewer holding it, so the room behind it is decided anew. Both paths ask this for a
     * changed cell the viewer may see.
     */
    public static boolean opens(Engine engine, int state) { return engine.tables.hasTerrain() && engine.tables.opener(state); }

    /** The client went back to configuration and dropped its world: kept first (seen memory), then cleared. */
    public static void reset(Engine engine, Viewer v) {
        engine.rememberAll(v);
        v.state.clear();
        v.cells.clear();
    }
}
