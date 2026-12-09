package at.esoren.vystormantixray.wire;

import at.esoren.vystormantixray.mask.Terrain;

/**
 * The block containers of a chunk's section buffer, found once and decoded on demand (each section at most once). The
 * rewrite reuses what the terrain scan decoded.
 */
public final class SectionIndex implements Terrain.Sections {
    private final byte[] buf;
    private final int[] blocksStart, biomesStart, uniform;
    private final int[][] decoded;

    public SectionIndex(byte[] buf, int sections) {
        this.buf = buf;
        blocksStart = new int[sections];
        biomesStart = new int[sections];
        uniform = new int[sections];
        decoded = new int[sections][];
        Bytes.Reader r = new Bytes.Reader(buf, 0);
        for (int sec = 0; sec < sections; sec++) {
            r.s16();
            r.s16();
            blocksStart[sec] = r.p;
            int bits = buf[r.p] & 0xFF;
            if (bits == 0) {
                Bytes.Reader v = new Bytes.Reader(buf, r.p + 1);
                uniform[sec] = v.varint();
            } else uniform[sec] = -1;
            SectionCodec.skip(r, 4096, 8);
            biomesStart[sec] = r.p;
            SectionCodec.skip(r, BiomeLayout.current().entries(), BiomeLayout.current().maxIndirect());
        }
    }

    @Override public int uniform(int sec) { return uniform[sec]; }

    byte[] buffer() { return buf; }

    @Override public int[] ids(int sec) {
        int[] d = decoded[sec];
        if (d == null) {
            d = new int[4096];
            SectionCodec.readBlocks(new Bytes.Reader(buf, blocksStart[sec], biomesStart[sec]), d);
            decoded[sec] = d;
        }
        return d;
    }

    /** The decoded ids of a section if the scan already read them, else null. */
    int[] decodedOrNull(int sec) { return sec < decoded.length ? decoded[sec] : null; }

    /** The terrain heights of the chunk, with the tree and ground rules applied. */
    public Terrain.Columns columns(BlockTables t) { return Terrain.settle(Terrain.scan(this, blocksStart.length, t.kinds)); }
}
