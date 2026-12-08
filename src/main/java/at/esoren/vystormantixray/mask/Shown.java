package at.esoren.vystormantixray.mask;

import java.util.Arrays;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

/**
 * What a viewer is shown, for other plugins ({@code api.AntiXrayView}), and the cells a restore hides again. Pure:
 * the callers hand in the viewer's chunk state, the world's fill blocks and the id conversion.
 */
public final class Shown {
    private Shown() {}

    /**
     * A section of a chunk the client holds: null when every cell is shown, else 4096 entries (-1 = shown, otherwise the
     * block the client was sent there, converted with {@code out}).
     */
    public static int[] held(ViewChunk vc, int sec, int fill, IntUnaryOperator out) {
        int[] r = null;
        int lastIn = Integer.MIN_VALUE, lastOut = 0;
        for (int k = 0; k < 4096; k++) {
            if (vc.shown(sec, k)) continue;
            if (r == null) { r = new int[4096]; Arrays.fill(r, -1); }
            int m = vc.maskId(sec, k);
            if (m < 0) m = fill;
            if (m != lastIn) { lastIn = m; lastOut = out.applyAsInt(m); }
            r[k] = lastOut;
        }
        return r;
    }

    /** A section as a fresh chunk would be sent: {@code shown} its base mask (null = everything hidden). */
    public static int[] fresh(long[] shown, int fill, IntUnaryOperator out) {
        if (shown != null && Cells.isAll(shown)) return null;
        int id = out.applyAsInt(fill);
        int[] r = new int[4096];
        for (int k = 0; k < 4096; k++) r[k] = shown != null && Cells.bit(shown, k) ? -1 : id;
        return r;
    }

    /** Where a fresh chunk without a survey hides: below each column's top (index z << 4 | x; absolute y). */
    public static int[] failClosed(int baseY, int[] tops, int fill, IntUnaryOperator out) {
        int id = out.applyAsInt(fill);
        int[] r = null;
        for (int k = 0; k < 4096; k++) {
            int y = baseY + (k >> 8);
            if (y >= tops[k & 255]) continue;
            if (r == null) { r = new int[4096]; Arrays.fill(r, -1); }
            r[k] = id;
        }
        return r;
    }

    /** One cell a restore writes: absolute position and the global state id it gets. */
    public interface Restored {
        int size();
        int x(int i);
        int y(int i);
        int z(int i);
        int state(int i);
    }

    /**
     * Hides the cells of a restore again that the client shows (server thread, before the write): every cell that gets a
     * block other than air and other than its mask block, below its column's top ({@code top} of the column after the
     * write, absolute y of the highest block). Returns how many cells were covered.
     */
    public static int cover(ViewerState.Layer layer, Restored cells, IntPredicate air, int[] fill, java.util.function.IntBinaryOperator top) {
        int n = 0;
        int minY = layer.minY();
        for (int i = 0; i < cells.size(); i++) {
            int x = cells.x(i), y = cells.y(i), z = cells.z(i), s = cells.state(i);
            if (air.test(s)) continue;
            ViewChunk vc = layer.chunk(x >> 4, z >> 4);
            if (vc == null) continue;
            int sec = (y - minY) >> 4;
            if (sec < 0 || sec >= vc.sections()) continue;
            int k = Cells.index(x, y, z);
            int m = vc.maskId(sec, k);
            if (m < 0) m = sec < fill.length ? fill[sec] : -1;
            if (s == m) continue;
            if (y >= top.applyAsInt(x, z)) continue;
            if (vc.cover(sec, k)) n++;
        }
        return n;
    }
}
