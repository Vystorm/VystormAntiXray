package at.esoren.vystormantixray.reveal;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Light updates of one viewer that wait for the server's light engine (server thread only).
 *
 * <p>Since 1.20 the server sends no light update after a block change to a client inside its view: the client lights
 * its own changes. A light update this plugin sends (with a reveal or a correction) replaces the client's whole
 * section arrays with the server's light at the moment the packet is built. Built in the tick of a block change (a
 * dig reveal runs in the break event, before the block is even removed) it carries the light from before the change:
 * the dug cell and the cells around it stay dark on the client until the chunk is sent again. So around a recent
 * edit the light part of a reveal waits here: it goes out {@link #SETTLE} ticks after the last change in that chunk
 * (at the latest {@link #MAX_WAIT} ticks after the first), and once more {@link #AGAIN} ticks later in case the light
 * engine was still working. Each send is built from the server's light at that moment and passes the filter like any
 * light update, so hidden cells stay 0.
 */
public final class LightLater {
    /** Ticks after the last change in a chunk before its light is sent (measured: Purpur 26.3 lights a break 1 tick later, Spigot 26.3 2 ticks later). */
    public static final int SETTLE = 2;
    /** At the latest this many ticks after the first change (a long dig burst still gets light). */
    public static final int MAX_WAIT = 10;
    /** The second send, this many ticks after the first. */
    public static final int AGAIN = 10;
    /** An edit this recent (milliseconds) around a chunk means its light may still change. */
    public static final long RECENT_MILLIS = 1500;

    /** A light update to send: chunk and the light sections (bit i = light section i = world section i - 1). */
    public record Due(int cx, int cz, BitSet sections) {}

    private static final class Entry {
        final BitSet sections = new BitSet();
        long first, last, sentAt;
        boolean sent;
    }

    private final Map<Long, Entry> pending = new HashMap<>();

    /** Whether a chunk's light may still change: an edit in it or next to it within {@link #RECENT_MILLIS}. */
    public static boolean recent(long lastEditMillis, long nowMillis) { return lastEditMillis > 0 && nowMillis - lastEditMillis < RECENT_MILLIS; }

    /** Light sections of a chunk to send once the light has settled. */
    public synchronized void add(int cx, int cz, BitSet sections, long tick) {
        if (sections.isEmpty()) return;
        Entry e = pending.computeIfAbsent(key(cx, cz), k -> { Entry n = new Entry(); n.first = tick; return n; });
        if (e.sent) { e.sent = false; e.first = tick; }
        e.sections.or(sections);
        e.last = tick;
    }

    /** The light updates due in this tick; each chunk comes twice (settled, then {@link #AGAIN} ticks later). */
    public synchronized List<Due> due(long tick) {
        if (pending.isEmpty()) return List.of();
        List<Due> out = new ArrayList<>();
        for (Iterator<Map.Entry<Long, Entry>> it = pending.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, Entry> me = it.next();
            Entry e = me.getValue();
            boolean now = e.sent ? tick >= e.sentAt + AGAIN : tick >= e.last + SETTLE || tick >= e.first + MAX_WAIT;
            if (!now) continue;
            out.add(new Due(keyX(me.getKey()), keyZ(me.getKey()), (BitSet) e.sections.clone()));
            if (e.sent) it.remove();
            else { e.sent = true; e.sentAt = tick; }
        }
        return out;
    }

    /** World change, configuration, unmask: nothing pending is valid any more. */
    public synchronized void clear() { pending.clear(); }

    public synchronized int size() { return pending.size(); }

    static long key(int cx, int cz) { return ((long) cx << 32) | (cz & 0xFFFFFFFFL); }
    static int keyX(long k) { return (int) (k >> 32); }
    static int keyZ(long k) { return (int) k; }
}
