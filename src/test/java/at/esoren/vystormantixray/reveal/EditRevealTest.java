package at.esoren.vystormantixray.reveal;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ViewerState;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * What a bulk edit exposes ({@link RevealSearch#edited}): a room the viewer sees (x 2..4, y 2..4, z 2..4) in solid
 * ground, one chunk, no room data (cells are revealed one by one).
 */
class EditRevealTest {
    static final int MIN_Y = 0, SECTIONS = 1;

    /** Open cells of the test world; everything else is solid. */
    final Set<Long> open = new HashSet<>();

    WorldCells world() {
        return new WorldCells() {
            @Override public int minY() { return MIN_Y; }
            @Override public int maxY() { return 16; }
            @Override public boolean open(int x, int y, int z) { return x >= 0 && z >= 0 && x < 16 && z < 16 && open.contains(RevealSearch.pack(x, y, z)); }
            @Override public int room(int x, int y, int z) { return open(x, y, z) ? UNKNOWN : 0; }
        };
    }

    void box(Set<Long> into, int x1, int y1, int z1, int x2, int y2, int z2) {
        for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) into.add(RevealSearch.pack(x, y, z));
    }

    /** The viewer sees the room and its shell. */
    ViewerState viewer() {
        ViewerState v = new ViewerState(java.util.UUID.randomUUID(), MIN_Y, SECTIONS);
        long[] shown = new long[Cells.WORDS];
        for (int x = 1; x <= 5; x++) for (int y = 1; y <= 5; y++) for (int z = 1; z <= 5; z++) Cells.set(shown, Cells.index(x, y, z));
        v.sent(0, 0, new long[][] {shown}, false);
        return v;
    }

    static Set<Long> revealed(RevealSearch.Expansion e) {
        Set<Long> out = new HashSet<>();
        for (Map.Entry<Long, long[]> s : e.sections.entrySet())
            for (int k = 0; k < 4096; k++) if (Cells.bit(s.getValue(), k)) out.add(RevealSearch.pack(k & 15, k >> 8, (k >> 4) & 15));
        return out;
    }

    long[] cells(Set<Long> s) { return s.stream().mapToLong(Long::longValue).toArray(); }

    @Test
    void givenARoomCarvedThroughTheWallTheViewerSees_thenTheNewSpaceAndItsWallsAreRevealed_butNothingBehindThem() {
        box(open, 2, 2, 2, 4, 4, 4);
        Set<Long> carved = new HashSet<>();
        box(carved, 5, 3, 3, 9, 3, 3); // a tunnel from the room's east wall (x 5, shown) to x 9 (hidden)
        open.addAll(carved);
        ViewerState v = viewer();
        WorldCells w = world();
        RevealSearch.Found f = RevealSearch.edited(w, cells(carved), v, 24, 8);
        Set<Long> r = revealed(RevealSearch.expand(w, f, v, p -> false));
        for (int x = 6; x <= 9; x++) assertTrue(r.contains(RevealSearch.pack(x, 3, 3)), "tunnel cell " + x);
        assertTrue(r.contains(RevealSearch.pack(7, 4, 3)), "the tunnel's ceiling");
        assertTrue(r.contains(RevealSearch.pack(10, 3, 3)), "the tunnel's end wall");
        assertFalse(r.contains(RevealSearch.pack(7, 5, 3)), "one block behind the ceiling stays hidden");
        assertFalse(r.contains(RevealSearch.pack(11, 3, 3)), "one block behind the end wall stays hidden");
    }

    @Test
    void givenACarveTheViewerCannotSee_thenNothingIsRevealed() {
        box(open, 2, 2, 2, 4, 4, 4);
        Set<Long> carved = new HashSet<>();
        box(carved, 9, 9, 9, 11, 11, 11);
        open.addAll(carved);
        ViewerState v = viewer();
        RevealSearch.Found f = RevealSearch.edited(world(), cells(carved), v, 24, 8);
        assertTrue(f.cells.isEmpty() && f.pairs.isEmpty(), "an enclosed carve stays hidden: " + f.cells.size());
    }

    @Test
    void givenARestoredWallNextToTheRoom_thenTheCellsThatFaceTheRoomAreRevealed_andTheOnesBehindStayHidden() {
        box(open, 2, 2, 2, 4, 4, 4);
        ViewerState v = viewer();
        // the restore covered x 5 (the wall the viewer saw) and x 6 (inside the old tunnel)
        for (int x = 5; x <= 6; x++) v.chunk(0, 0).cover(0, Cells.index(x, 3, 3));
        assertTrue(v.hidden(5, 3, 3));
        Set<Long> restored = new HashSet<>();
        box(restored, 5, 3, 3, 6, 3, 3);
        WorldCells w = world();
        RevealSearch.Found f = RevealSearch.edited(w, cells(restored), v, 24, 8);
        assertTrue(RevealSearch.expand(w, f, v, p -> false).isEmpty(), "an ordinary reveal leaves the fresh covers alone");
        Set<Long> r = revealed(RevealSearch.expand(w, f, v, p -> false, true));
        assertEquals(Set.of(RevealSearch.pack(5, 3, 3)), r, "the edit's own reveal: only the cell facing the room");
    }
}
