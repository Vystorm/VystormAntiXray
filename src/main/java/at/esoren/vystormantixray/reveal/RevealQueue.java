package at.esoren.vystormantixray.reveal;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reveals of one viewer waiting to be sent, spread over ticks: per tick the urgent ones (digging) go out whole, the
 * others until the byte budget of the tick is used (at least one section per tick, so nothing waits forever). Pairs
 * stay "queued" until they are sent, so a new search does not queue them again.
 */
public final class RevealQueue {
    /** One section to send: its key ({@link RevealSearch#sectionKey}) and cells. */
    public record Item(long section, long[] cells, int count, List<RevealSearch.Pair> pairs) {
        /** Estimate of the bytes on the wire: section update header, about 4 bytes per entry, a light packet share. */
        public int bytes() { return cells == null ? 0 : 24 + 4 * count + LIGHT_BYTES; }
    }

    /** Two 2048-byte light arrays plus headers for one section. */
    public static final int LIGHT_BYTES = 4200;

    private final Deque<Item> urgent = new ArrayDeque<>(), normal = new ArrayDeque<>();
    private final Set<RevealSearch.Pair> queuedPairs = new HashSet<>();
    private long queuedBytes;

    public synchronized boolean queued(RevealSearch.Pair p) { return queuedPairs.contains(p); }

    /** Adds an expansion as items, one per section; the pairs ride with the first item of their chunk section. */
    public synchronized void add(RevealSearch.Expansion e, boolean isUrgent) {
        Deque<Item> q = isUrgent ? urgent : normal;
        List<RevealSearch.Pair> pending = new ArrayList<>(e.pairs);
        for (Map.Entry<Long, long[]> s : e.sections.entrySet()) {
            int n = 0;
            for (long w : s.getValue()) n += Long.bitCount(w);
            List<RevealSearch.Pair> mine = new ArrayList<>();
            for (var it = pending.iterator(); it.hasNext(); ) {
                RevealSearch.Pair p = it.next();
                if (RevealSearch.sectionKey(p.cx(), p.cz(), p.section()) == s.getKey()) { mine.add(p); it.remove(); }
            }
            Item item = new Item(s.getKey(), s.getValue(), n, mine);
            q.add(item);
            queuedBytes += item.bytes();
        }
        // pairs whose own section had nothing new (all cells already shown) are still marked as done with the last item
        if (!pending.isEmpty()) {
            Item item = new Item(Long.MIN_VALUE, null, 0, pending);
            q.add(item);
        }
        queuedPairs.addAll(e.pairs);
    }

    /** The items to send this tick. */
    public synchronized List<Item> take(int budgetBytes) {
        List<Item> out = new ArrayList<>();
        while (!urgent.isEmpty()) out.add(done(urgent.poll()));
        int used = 0;
        while (!normal.isEmpty()) {
            Item next = normal.peek();
            if (used > 0 && used + next.bytes() > budgetBytes) break;
            used += next.bytes();
            out.add(done(normal.poll()));
        }
        return out;
    }

    private Item done(Item i) {
        queuedPairs.removeAll(i.pairs());
        if (i.cells() != null) queuedBytes -= i.bytes();
        return i;
    }

    public synchronized int size() { return urgent.size() + normal.size(); }

    public synchronized long queuedBytes() { return queuedBytes; }

    public synchronized void clear() { urgent.clear(); normal.clear(); queuedPairs.clear(); queuedBytes = 0; }
}
