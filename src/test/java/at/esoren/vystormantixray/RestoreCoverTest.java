package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Shown;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A plugin restores blocks (an undo of a bulk edit) at cells the viewer sees: they are hidden again before the write,
 * the restore's own updates become the mask block, a reveal shows them again. And what other plugins are told the
 * viewer sees ({@link Shown}). Without a server: the 26.x chunk of {@link WireFixtures} (hidden below its top).
 */
class RestoreCoverTest {
    static final UUID WORLD = UUID.randomUUID();
    static final BlockTables T = WireFixtures.tables();
    static final int MIN_Y = -64, SECTIONS = 24, CX = 3, CZ = 4;
    static final int ORE = 55, STONE = WireFixtures.STONE, AIR = WireFixtures.AIR;
    /** A cell above the chunk's top (shown) and one deep below it (hidden). */
    static final int X = CX * 16 + 1, Z = CZ * 16 + 2, UP_Y = 100, DOWN_Y = -60;
    static final int[] FILL = MaskBuilder.fill(MIN_Y, SECTIONS, WireFixtures.STONE, WireFixtures.DEEPSLATE);

    record Block(int x, int y, int z, int state) {}

    Engine engine;
    Filter filter;
    Viewer viewer;

    @BeforeEach
    void setUp() {
        engine = new Engine(T, new Stats(), why -> { });
        engine.worlds.put(WORLD, new WorldMasks(WORLD, MIN_Y, SECTIONS, FILL, (x, z) -> null));
        engine.protectedWorlds.add(WORLD);
        filter = new Filter(null, engine, false).blockPackets(Block::new);
        viewer = new Viewer(UUID.randomUUID(), "t", null, WORLD, MIN_Y, SECTIONS, p -> { });
        viewer.masked = true;
        assertNotNull(filter.rewrite(viewer, Filter.Kind.CHUNK, WireFixtures.chunk(CX, CZ, WireFixtures.world(SECTIONS, 7), T, MIN_Y), WORLD));
        assertFalse(viewer.state.hidden(X, UP_Y, Z));
        assertTrue(viewer.state.hidden(X, DOWN_Y, Z));
    }

    int mask(int y) { return FILL[(y - MIN_Y) >> 4]; }

    ViewChunk vc() { return viewer.state.chunk(CX, CZ); }

    Object update(int y, int state) {
        Object msg = new Block(X, y, Z, state);
        if (!viewer.state.hidden(X, y, Z)) return msg; // as the filter's decide: a shown cell passes
        return filter.hiddenBlock(viewer, X, y, Z, state, msg, s -> new Block(X, y, Z, s));
    }

    static Shown.Restored one(int x, int y, int z, int state) {
        return new Shown.Restored() {
            @Override public int size() { return 1; }
            @Override public int x(int i) { return x; }
            @Override public int y(int i) { return y; }
            @Override public int z(int i) { return z; }
            @Override public int state(int i) { return state; }
        };
    }

    int cover(int y, int state, int top) {
        return Shown.cover(viewer.state.layer(), one(X, y, Z, state), s -> s == AIR, FILL, (x, z) -> top);
    }

    @Test
    void givenAShownCell_whenARestoreWritesAnOreThere_thenItsUpdateBecomesTheMaskBlockOnce_andLaterOnesAreDropped() {
        assertEquals(1, cover(UP_Y, ORE, Integer.MAX_VALUE));
        assertTrue(viewer.state.hidden(X, UP_Y, Z), "covered: hidden now");
        assertEquals(new Block(X, UP_Y, Z, mask(UP_Y)), update(UP_Y, ORE), "the restore's update becomes the mask block");
        assertSame(Filter.DROP, update(UP_Y, ORE), "then it is a hidden cell like any other");
        assertEquals(1, engine.stats.get("covered.masked"));
    }

    @Test
    void givenACoveredCell_whenTheSectionUpdateCarriesIt_thenTheEntryBecomesTheMaskBlock_alsoWithoutClientBlocks() {
        viewer.cells.on(false);
        cover(UP_Y, ORE, Integer.MAX_VALUE);
        byte[] in = ClientBlocksFilterTest.section(CX, UP_Y >> 4, CZ, new int[] {X, UP_Y, Z, ORE}, new int[] {X + 1, UP_Y, Z, ORE});
        byte[] out = filter.rewrite(viewer, Filter.Kind.SECTION, in, WORLD);
        java.util.List<int[]> e = ClientBlocksFilterTest.entries(out);
        assertEquals(2, e.size());
        assertArrayEquals(new int[] {X, UP_Y, Z, mask(UP_Y)}, e.get(0), "the covered cell: its mask block");
        assertArrayEquals(new int[] {X + 1, UP_Y, Z, ORE}, e.get(1), "the shown neighbour: the real block");
        assertFalse(vc().coverPending((UP_Y - MIN_Y) >> 4));
    }

    @Test
    void givenACoveredCell_whenRevealed_thenItIsShownAgain_andTheChunkSentAgainMasksItUntilThen() {
        cover(UP_Y, ORE, Integer.MAX_VALUE);
        int sec = (UP_Y - MIN_Y) >> 4, k = Cells.index(X, UP_Y, Z);
        assertFalse(Cells.bit(vc().effective()[sec], k), "a chunk sent again masks the covered cell");
        assertTrue(vc().reveal(sec, k));
        assertFalse(viewer.state.hidden(X, UP_Y, Z));
        assertEquals(0, vc().coveredCells());
        assertTrue(Cells.bit(vc().effective()[sec], k));
        assertSame(Block.class, update(UP_Y, ORE).getClass());
        assertEquals(ORE, ((Block) update(UP_Y, ORE)).state(), "the real block passes again");
    }

    @Test
    void givenARestore_thenAirTheMaskBlockItselfCellsAtTheColumnTopAndHiddenCellsAreLeftAlone() {
        assertEquals(0, cover(UP_Y, AIR, Integer.MAX_VALUE), "air hides nothing");
        assertEquals(0, cover(UP_Y, mask(UP_Y), Integer.MAX_VALUE), "the mask block itself shows nothing new");
        assertEquals(0, cover(UP_Y, ORE, UP_Y), "the column's top block is surface");
        assertEquals(0, cover(DOWN_Y, ORE, Integer.MAX_VALUE), "a hidden cell stays hidden without being covered");
        assertFalse(viewer.state.hidden(X, UP_Y, Z));
        assertEquals(1, cover(UP_Y, ORE, UP_Y + 1), "below the top: covered");
    }

    @Test
    void givenACoveredCell_whenTheBaseWidensLater_thenItStaysHidden() {
        cover(UP_Y, ORE, Integer.MAX_VALUE);
        long[][] all = new long[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) all[s] = Cells.ALL;
        long[][] added = vc().widenBase(all);
        int sec = (UP_Y - MIN_Y) >> 4;
        assertTrue(added[sec] == null || !Cells.bit(added[sec], Cells.index(X, UP_Y, Z)), "not sent as a correction");
        assertTrue(viewer.state.hidden(X, UP_Y, Z));
    }

    @Test
    void givenACoveredCell_thenOrdinaryRevealsLeaveItAloneUntilTheEditIsDone_andTheEditsOwnRevealMayShowIt() {
        cover(UP_Y, ORE, Integer.MAX_VALUE);
        int sec = (UP_Y - MIN_Y) >> 4, k = Cells.index(X, UP_Y, Z);
        assertTrue(vc().guarded(sec, k), "guarded while the restore is written");
        at.esoren.vystormantixray.reveal.RevealSearch.Found f = new at.esoren.vystormantixray.reveal.RevealSearch.Found();
        f.cells.add(at.esoren.vystormantixray.reveal.RevealSearch.pack(X, UP_Y, Z));
        at.esoren.vystormantixray.reveal.WorldCells solid = new at.esoren.vystormantixray.reveal.WorldCells() {
            @Override public int minY() { return MIN_Y; }
            @Override public int maxY() { return MIN_Y + SECTIONS * 16; }
            @Override public boolean open(int x, int y, int z) { return false; }
            @Override public int room(int x, int y, int z) { return 0; }
        };
        assertTrue(at.esoren.vystormantixray.reveal.RevealSearch.expand(solid, f, viewer.state, p -> false).isEmpty(), "a walking or digging reveal skips it");
        assertFalse(at.esoren.vystormantixray.reveal.RevealSearch.expand(solid, f, viewer.state, p -> false, true).isEmpty(), "the edit's own reveal takes it");
        assertTrue(vc().unguard());
        assertFalse(vc().guarded(sec, k));
        assertFalse(at.esoren.vystormantixray.reveal.RevealSearch.expand(solid, f, viewer.state, p -> false).isEmpty(), "after the edit: an ordinary reveal again");
        assertTrue(viewer.state.hidden(X, UP_Y, Z), "still hidden until a reveal is sent");
    }

    // ---- what other plugins are told -----------------------------------------------------------------------------

    @Test
    void givenAHeldChunk_whenAskedWhatIsShown_thenHiddenCellsNameTheirMaskBlock_andShownSectionsAreNull() {
        int[] low = Shown.held(vc(), (DOWN_Y - MIN_Y) >> 4, mask(DOWN_Y), id -> id + 1000);
        assertNotNull(low);
        assertEquals(mask(DOWN_Y) + 1000, low[Cells.index(X, DOWN_Y, Z)], "converted mask block");
        assertNull(Shown.held(vc(), SECTIONS - 1, mask(300), id -> id), "the top section is all shown");
        int[] up = Shown.held(vc(), (UP_Y - MIN_Y) >> 4, mask(UP_Y), id -> id);
        assertTrue(up == null || up[Cells.index(X, UP_Y, Z)] == -1, "a shown cell reads -1");
    }

    @Test
    void givenAChunkNotHeld_thenItIsAnsweredAsAFreshChunk() {
        long[] half = new long[Cells.WORDS];
        for (int i = 0; i < 32; i++) half[i] = -1L;
        int[] r = Shown.fresh(half, STONE, id -> id);
        assertEquals(-1, r[0]);
        assertEquals(STONE, r[4095]);
        assertNull(Shown.fresh(Cells.ALL, STONE, id -> id));
        int[] none = Shown.fresh(null, STONE, id -> id);
        assertEquals(STONE, none[0]);
        int[] tops = new int[256];
        java.util.Arrays.fill(tops, 8);
        int[] fc = Shown.failClosed(0, tops, STONE, id -> id);
        assertEquals(STONE, fc[Cells.index(0, 7, 0)], "below the top: hidden");
        assertEquals(-1, fc[Cells.index(0, 8, 0)], "the top and above: shown");
    }
}
