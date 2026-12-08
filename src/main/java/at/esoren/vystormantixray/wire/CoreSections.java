package at.esoren.vystormantixray.wire;

import Vystorm.vystorm_core.packet.view.ChunkEdit;
import Vystorm.vystorm_core.packet.view.SectionEdit;
import at.esoren.vystormantixray.mask.Terrain;

/**
 * The terrain scan over a chunk that Vystorm Core's packet view decodes ({@link ChunkEdit}): the same
 * {@link Terrain.Sections} the own path reads from {@link SectionIndex}, each section copied at most once. Loaded only
 * on the Core path (after the capability check).
 */
public final class CoreSections implements Terrain.Sections {
    private final ChunkEdit edit;
    private final int[][] ids;

    public CoreSections(ChunkEdit edit) {
        this.edit = edit;
        this.ids = new int[edit.sections()][];
    }

    @Override public int uniform(int sec) { return edit.section(sec).uniform(); }

    @Override public int[] ids(int sec) {
        int[] d = ids[sec];
        if (d == null) {
            SectionEdit s = edit.section(sec);
            d = new int[4096];
            s.copyRealTo(d); // the real terrain, whatever another layer showed before
            ids[sec] = d;
        }
        return d;
    }

    /** The terrain heights of the chunk, with the tree and ground rules applied (as {@link SectionIndex#columns}). */
    public Terrain.Columns columns(BlockTables t) { return Terrain.settle(Terrain.scan(this, ids.length, t.kinds)); }
}
