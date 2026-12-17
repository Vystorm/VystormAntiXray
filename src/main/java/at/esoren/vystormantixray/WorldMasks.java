package at.esoren.vystormantixray;

import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.OpenChunk;
import Vystorm.vystorm_core.survey.SurveyMask;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.SurveyCells;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * The survey records of one world's loaded chunks (filled from Core's listener: inside the chunk load event, after a
 * survey, after a change) and the base masks built from them. Read on Netty threads without locks.
 */
public final class WorldMasks {
    final UUID world;
    final int minY, sections;
    final int[] fill;
    private final Map<Long, ChunkSurvey> records = new ConcurrentHashMap<>();
    private final Map<Long, Cached> masks = new ConcurrentHashMap<>();
    private final Map<Long, Full> full = new ConcurrentHashMap<>();
    private final BiFunction<Integer, Integer, OpenChunk> openCells;

    private record Cached(ChunkSurvey own, ChunkSurvey n, ChunkSurvey s, ChunkSurvey w, ChunkSurvey e, MaskBuilder.Result result) {}

    private record Full(ChunkSurvey record, OpenChunk cells, ChunkSurvey withCells) {}

    WorldMasks(UUID world, int minY, int sections, int[] fill, BiFunction<Integer, Integer, OpenChunk> openCells) {
        this.world = world;
        this.minY = minY;
        this.sections = sections;
        this.fill = fill;
        this.openCells = openCells;
    }

    public UUID world() { return world; }

    public int minY() { return minY; }

    public int sections() { return sections; }

    public int[] fill() { return fill; }

    /** A record for a chunk (newer replaces older); false when it does not fit this world. */
    boolean put(ChunkSurvey s) {
        if (s.minY() != minY || (s.height() >> 4) != sections) return false;
        ChunkSurvey before = records.put(ViewerState.key(s.chunkX(), s.chunkZ()), s);
        if (before != null && before != s) sides.remove(ViewerState.key(s.chunkX(), s.chunkZ())); // its blocks changed: its sides are known again when it is sent
        return true;
    }

    /** A chunk unloaded: its masks are dropped. Internal, not API. */
    public void remove(int cx, int cz) {
        long k = ViewerState.key(cx, cz);
        records.remove(k);
        masks.remove(k);
        full.remove(k);
        sides.remove(k);
    }

    public ChunkSurvey record(int cx, int cz) { return records.get(ViewerState.key(cx, cz)); }

    /**
     * What a chunk's seen memory is tied to: the record's open-cell hash (any change of the open spaces forgets). Edits
     * that keep the open spaces (a chest placed into air) are caught by the edit log ({@link
     * at.esoren.vystormantixray.reveal.EditLog}); the record's stamp is not used, it changes with every survey run.
     */
    public static long memoryKey(ChunkSurvey r) { long k = r.openHash(); return k == 0 ? 1 : k; }

    /** The open-cell hashes of the four side neighbours (north, south, west, east), 0 where no record is loaded. */
    public long[] neighbourHashes(int cx, int cz) {
        long[] out = new long[4];
        for (int f = 0; f < 4; f++) { ChunkSurvey n = record(cx + MaskBuilder.OFFSETS[f][0], cz + MaskBuilder.OFFSETS[f][1]); out[f] = n == null ? 0 : memoryKey(n); }
        return out;
    }

    public int size() { return records.size(); }

    /** The base mask of a chunk, or null when its own record is missing. Any thread. */
    public MaskBuilder.Result base(int cx, int cz) {
        ChunkSurvey own = record(cx, cz);
        if (own == null) return null;
        ChunkSurvey n = record(cx, cz - 1), s = record(cx, cz + 1), w = record(cx - 1, cz), e = record(cx + 1, cz);
        long k = ViewerState.key(cx, cz);
        Cached c = masks.get(k);
        if (c != null && c.own == own && c.n == n && c.s == s && c.w == w && c.e == e) return c.result;
        MaskBuilder.Result r = MaskBuilder.build(own.mask(), new SurveyMask[] {mask(n), mask(s), mask(w), mask(e)});
        masks.put(k, new Cached(own, n, s, w, e, r));
        return r;
    }

    private static SurveyMask mask(ChunkSurvey s) { return s == null ? null : s.mask(); }

    private record Sides(at.esoren.vystormantixray.mask.Rooms.Faces[] open, at.esoren.vystormantixray.mask.Rooms.Faces[] hidden, at.esoren.vystormantixray.mask.Rooms.Faces[] flooded) {}

    private final Map<Long, Sides> sides = new ConcurrentHashMap<>();

    /**
     * The rooms above the ground of a chunk being sent that a player can look into (windows, open doors) shown
     * ({@link at.esoren.vystormantixray.mask.Rooms}), with the side faces of the neighbours sent before as seeds; a
     * neighbour whose closed-in side cells now face an open side of this chunk is asked to be sent again. Any thread.
     */
    public long[][] rooms(int cx, int cz, long[][] shown, at.esoren.vystormantixray.mask.Terrain.Columns cols,
                          at.esoren.vystormantixray.mask.Terrain.Sections ids, boolean[] passes, java.util.function.BiConsumer<Integer, Integer> resend) {
        long[][] surface = null;
        ChunkSurvey rec = record(cx, cz);
        if (rec != null) {
            SurveyMask m = rec.mask();
            surface = new long[sections][];
            int min = minY >> 4;
            for (int s = 0; s < sections; s++) {
                long[] w = new long[at.esoren.vystormantixray.mask.Cells.WORDS];
                for (int i = 0; i < w.length; i++) w[i] = m.surfaceWord(min + s, i);
                surface[s] = w;
            }
        }
        at.esoren.vystormantixray.mask.Rooms.Faces[] seeds = new at.esoren.vystormantixray.mask.Rooms.Faces[4], walls = new at.esoren.vystormantixray.mask.Rooms.Faces[4];
        for (int f = 0; f < 4; f++) {
            Sides n = sides.get(ViewerState.key(cx + MaskBuilder.OFFSETS[f][0], cz + MaskBuilder.OFFSETS[f][1]));
            seeds[f] = n == null ? null : n.open[at.esoren.vystormantixray.mask.Rooms.opposite(f)];
            walls[f] = n == null ? null : n.flooded[at.esoren.vystormantixray.mask.Rooms.opposite(f)];
        }
        at.esoren.vystormantixray.mask.Rooms.Result r = at.esoren.vystormantixray.mask.Rooms.open(shown, surface, cols.top(), cols.ground(), ids, passes, sections, seeds, walls);
        Sides before = sides.put(ViewerState.key(cx, cz), new Sides(r.openFaces(), r.hiddenFaces(), r.floodedFaces()));
        for (int f = 0; f < 4; f++) {
            int nx = cx + MaskBuilder.OFFSETS[f][0], nz = cz + MaskBuilder.OFFSETS[f][1];
            Sides n = sides.get(ViewerState.key(nx, nz));
            if (n != null && n.hidden[at.esoren.vystormantixray.mask.Rooms.opposite(f)] != null
                    && r.openFaces()[f].touches(n.hidden[at.esoren.vystormantixray.mask.Rooms.opposite(f)])) resend.accept(nx, nz);
            // a room flooded up to this side: the neighbour shows its wall next to it (sent again when that is new)
            else if (n != null && r.floodedFaces()[f] != null && (before == null || !same(before.flooded[f], r.floodedFaces()[f]))) resend.accept(nx, nz);
        }
        return r.shown();
    }

    private static boolean same(at.esoren.vystormantixray.mask.Rooms.Faces a, at.esoren.vystormantixray.mask.Rooms.Faces b) {
        return a != null && b != null && a.y0() == b.y0() && a.rows() == b.rows() && java.util.Arrays.equals(a.bits(), b.bits());
    }

    /** Where the reveal search reads open cells and rooms of this world (worker threads). */
    public SurveyCells.Source source() {
        return new SurveyCells.Source() {
            @Override public OpenChunk open(int cx, int cz) { return openCells.apply(cx, cz); }

            @Override public ChunkSurvey rooms(int cx, int cz, OpenChunk cells) {
                ChunkSurvey rec = record(cx, cz);
                if (rec == null) return null;
                long k = ViewerState.key(cx, cz);
                Full f = full.get(k);
                if (f != null && f.record == rec && f.cells == cells) return f.withCells;
                ChunkSurvey with = rec.cells().isPresent() && rec.cells().get() == cells ? rec : rec.withCells(cells).orElse(null);
                full.put(k, new Full(rec, cells, with));
                return with;
            }
        };
    }
}
