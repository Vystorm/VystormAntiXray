package at.esoren.vystormantixray;

import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.OpenChunk;
import Vystorm.vystorm_core.survey.SurveyMask;
import Vystorm.vystorm_core.survey.SurveyRule;
import Vystorm.vystorm_core.survey.internal.CellClass;
import Vystorm.vystorm_core.survey.internal.ChunkClasses;
import Vystorm.vystorm_core.survey.internal.SurveyEngine;
import Vystorm.vystorm_core.survey.internal.SurveyGrid;
import Vystorm.vystorm_core.survey.internal.SurveyThreads;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.reveal.SurveyCells;
import at.esoren.vystormantixray.reveal.WorldCells;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A small block world of cell classes for tests (chunks never set are solid), surveyed with Core's own engine. Chunks
 * in the range given to {@link #survey} are surveyed; others stay unknown (no survey, no open cells).
 */
public final class SurveyWorld {
    public static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000ab");
    public final int minY, height;
    private final Map<Long, byte[]> chunks = new HashMap<>();
    private final Map<Long, ChunkSurvey> surveys = new HashMap<>();

    static { SurveyThreads.install(() -> false); }

    /** Every survey gets a new stamp, as Core gives one to every survey run. */
    static final java.util.concurrent.atomic.AtomicLong STAMP = new java.util.concurrent.atomic.AtomicLong();

    public SurveyWorld(int minY, int height) { this.minY = minY; this.height = height; }

    static long key(int cx, int cz) { return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL); }

    private byte[] chunk(int cx, int cz) { return chunks.computeIfAbsent(key(cx, cz), k -> new byte[256 * height]); }

    public SurveyWorld set(int x, int y, int z, byte cls) {
        chunk(x >> 4, z >> 4)[((y - minY) * 16 + (z & 15)) * 16 + (x & 15)] = cls;
        return this;
    }

    public SurveyWorld box(int x0, int y0, int z0, int x1, int y1, int z1, byte cls) {
        for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
            for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++)
                for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) set(x, y, z, cls);
        return this;
    }

    public SurveyWorld air(int x0, int y0, int z0, int x1, int y1, int z1) { return box(x0, y0, z0, x1, y1, z1, CellClass.AIR); }

    /** Open sky from y up over the chunk range (flat ground at y - 1). */
    public SurveyWorld sky(int cx0, int cz0, int cx1, int cz1, int y) { return air(cx0 * 16, y, cz0 * 16, cx1 * 16 + 15, minY + height - 1, cz1 * 16 + 15); }

    ChunkClasses classes(int cx, int cz) { return ChunkClasses.of(minY, height, chunk(cx, cz).clone()); }

    /** Surveys every chunk of the range (its neighbours are read as they are). */
    public SurveyWorld survey(int cx0, int cz0, int cx1, int cz1) {
        SurveyRule rule = SurveyRule.OVERWORLD;
        for (int cx = cx0; cx <= cx1; cx++)
            for (int cz = cz0; cz <= cz1; cz++) {
                ChunkClasses[] nine = new ChunkClasses[9];
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) nine[(dz + 1) * 3 + dx + 1] = classes(cx + dx, cz + dz);
                surveys.put(key(cx, cz), SurveyEngine.survey(SurveyGrid.assemble(rule.margin(), nine), rule, ID, cx, cz, STAMP.incrementAndGet()));
            }
        return this;
    }

    public ChunkSurvey surveyOf(int cx, int cz) { return surveys.get(key(cx, cz)); }

    public SurveyMask maskOf(int cx, int cz) { ChunkSurvey s = surveys.get(key(cx, cz)); return s == null ? null : s.mask(); }

    /** The base mask the plugin would send for a chunk. */
    public MaskBuilder.Result base(int cx, int cz) {
        SurveyMask[] nb = new SurveyMask[4];
        for (int f = 0; f < 4; f++) nb[f] = maskOf(cx + MaskBuilder.OFFSETS[f][0], cz + MaskBuilder.OFFSETS[f][1]);
        return MaskBuilder.build(maskOf(cx, cz), nb);
    }

    public SurveyCells.Source source() {
        return new SurveyCells.Source() {
            @Override public OpenChunk open(int cx, int cz) { ChunkSurvey s = surveys.get(key(cx, cz)); return s == null ? null : s.cells().orElse(null); }
            @Override public ChunkSurvey rooms(int cx, int cz, OpenChunk cells) { return surveys.get(key(cx, cz)); }
        };
    }

    public WorldCells cells() { return new SurveyCells(source(), minY, minY + height); }

    /** Cells without any room data (a survey older than the blocks). */
    public WorldCells cellsWithoutRooms() {
        SurveyCells.Source s = source();
        return new SurveyCells(new SurveyCells.Source() {
            @Override public OpenChunk open(int cx, int cz) { return s.open(cx, cz); }
            @Override public ChunkSurvey rooms(int cx, int cz, OpenChunk cells) { return null; }
        }, minY, minY + height);
    }

    public boolean isOpenClass(int x, int y, int z) {
        byte[] c = chunks.get(key(x >> 4, z >> 4));
        return c != null && CellClass.open(c[((y - minY) * 16 + (z & 15)) * 16 + (x & 15)]);
    }
}
