package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.ClientCells;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.Bytes;
import at.esoren.vystormantixray.wire.SmallPackets;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Vystorm Core client blocks (portal views, previews) at cells the viewer has hidden, without a server: the filter's
 * decision for block updates, section updates and bundles, the answers of the server thread and their corrections.
 * Block update "packets" are records; the chunk is the real 26.x layout of {@link WireFixtures} (fail-closed: hidden
 * below its top).
 */
class ClientBlocksFilterTest {
    static final UUID WORLD = UUID.randomUUID();
    static final BlockTables T = WireFixtures.tables();
    static final int MIN_Y = -64, SECTIONS = 24, CX = 3, CZ = 4;
    static final int FAKE_AIR = WireFixtures.AIR, SHELL = 77, REAL_DIRT = 55;
    /** A cell deep below the chunk's top (hidden) and one above it (shown). */
    static final int X = CX * 16 + 1, Y = -60, Z = CZ * 16 + 2, UP_Y = 100;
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
        viewer.cells.on(true);
        assertNotNull(filter.rewrite(viewer, Filter.Kind.CHUNK, WireFixtures.chunk(CX, CZ, WireFixtures.world(SECTIONS, 7), T, MIN_Y), WORLD));
        assertTrue(viewer.state.hidden(X, Y, Z), "the test cell is hidden");
        assertFalse(viewer.state.hidden(X, UP_Y, Z), "the cell above the top is shown");
    }

    int mask(int y) { return FILL[(y - MIN_Y) >> 4]; }

    Object block(int y, int state) { return block(X, y, Z, state); }

    Object block(int x, int y, int z, int state) {
        Object msg = new Block(x, y, z, state);
        return filter.hiddenBlock(viewer, x, y, z, state, msg, s -> new Block(x, y, z, s));
    }

    /** The server thread's answer: Core shows {@code state} (or nothing: NONE) at these cells; corrections returned. */
    List<Object> answer(int state, long... cells) {
        long[] asked = viewer.cells.takeQuestions(Integer.MAX_VALUE);
        for (long c : cells) assertTrue(java.util.Arrays.stream(asked).anyMatch(a -> a == c), "the filter asked about " + c);
        int[] states = new int[cells.length];
        java.util.Arrays.fill(states, state);
        return filter.answer(viewer, new ClientCells.Answers(WORLD, cells, states));
    }

    static long key(int x, int y, int z) { return ClientCells.key(x, y, z); }

    /** An encoded section blocks update (packet id 9 first) with entries {x, y, z, state} of one section. */
    static byte[] section(int sx, int sy, int sz, int[]... entries) {
        Bytes.Writer w = new Bytes.Writer(64);
        w.varint(9);
        w.s64(((long) (sx & 0x3FFFFF) << 42) | ((long) (sz & 0x3FFFFF) << 20) | (sy & 0xFFFFF));
        w.varint(entries.length);
        for (int[] e : entries) w.varlong(((long) e[3] << 12) | ((e[0] & 15) << 8) | ((e[2] & 15) << 4) | (e[1] & 15));
        return w.done();
    }

    /** cell (x y z) -> state of a section update body after the packet id. */
    static List<int[]> entries(byte[] whole) {
        SmallPackets.SectionUpdate u = SmallPackets.SectionUpdate.parse(whole, 1);
        List<int[]> out = new ArrayList<>();
        for (long e : u.entries()) out.add(new int[] {u.sx() * 16 + (int) ((e >> 8) & 15), u.sy() * 16 + (int) (e & 15), u.sz() * 16 + (int) ((e >> 4) & 15), (int) (e >>> 12)});
        return out;
    }

    // ---- single block updates --------------------------------------------------------------------------------------

    @Test
    void givenAClientBlockAtAHiddenCell_whenCoreConfirmsIt_thenItIsSentAtOnce_andLaterUpdatesOfItPassUnchanged() {
        assertSame(Filter.DROP, block(Y, FAKE_AIR), "no answer yet: not shown (as before), but asked");
        List<Object> fix = answer(FAKE_AIR, key(X, Y, Z));
        assertEquals(List.of(new Block(X, Y, Z, FAKE_AIR)), fix, "the answer sends the client block that was held back");
        Object again = new Block(X, Y, Z, FAKE_AIR);
        assertSame(again, filter.hiddenBlock(viewer, X, Y, Z, FAKE_AIR, again, s -> null), "Core sends it again (a repair): passes unchanged");
        assertEquals(1, viewer.cells.fakes());
    }

    @Test
    void givenAClientBlockShown_whenCoreRestoresTheHiddenCell_thenTheClientGetsTheMaskBlock_neverTheRealBlock() {
        block(Y, FAKE_AIR);
        answer(FAKE_AIR, key(X, Y, Z));
        Object restore = block(Y, REAL_DIRT);
        assertEquals(new Block(X, Y, Z, mask(Y)), restore, "the restore becomes the block the chunk had there");
        assertEquals(1, engine.stats.get("clientBlocks.masked"));
        assertSame(Filter.DROP, block(Y, REAL_DIRT), "a later real update there is dropped again, as any at a hidden cell");
        assertEquals(List.of(), answer(ClientCells.NONE, key(X, Y, Z)), "Core's answer (nothing shown) changes nothing more");
    }

    @Test
    void givenARestoreThatLooksLikeTheClientBlock_thenTheAnswerTurnsItIntoTheMaskBlock() {
        // a stale answer and a real block equal to the client block: it passes, and the next answer corrects it
        block(Y, FAKE_AIR);
        answer(FAKE_AIR, key(X, Y, Z));
        Object m = new Block(X, Y, Z, FAKE_AIR);
        assertSame(m, filter.hiddenBlock(viewer, X, Y, Z, FAKE_AIR, m, s -> null));
        assertEquals(List.of(new Block(X, Y, Z, mask(Y))), answer(ClientCells.NONE, key(X, Y, Z)));
        assertEquals(0, viewer.cells.fakes());
    }

    @Test
    void givenAnUpdateThatIsNotCoresAnswer_thenItIsDropped_andTheOutdatedAnswerIsForgotten() {
        block(Y, FAKE_AIR);
        answer(FAKE_AIR, key(X, Y, Z));
        viewer.cells.chunkSent(CX, CZ); // the chunk went out again (masked): no client block held
        assertSame(Filter.DROP, block(Y, REAL_DIRT), "a real block where the client holds no client block: dropped");
        assertSame(Filter.DROP, block(Y, FAKE_AIR), "the answer was out of date: not passed until Core confirms again");
    }

    @Test
    void givenAnAnswerForACellThatIsShownNow_thenNothingIsCorrected() {
        assertEquals(List.of(), filter.answer(viewer, new ClientCells.Answers(WORLD, new long[] {key(X, UP_Y, Z)}, new int[] {SHELL})));
        assertEquals(List.of(), filter.answer(viewer, new ClientCells.Answers(UUID.randomUUID(), new long[] {key(X, Y, Z)}, new int[] {SHELL})), "another world: ignored");
    }

    @Test
    void withoutTheCoreCapability_everyUpdateAtAHiddenCellIsDropped_andNothingIsAsked() {
        viewer.cells.on(false);
        assertSame(Filter.DROP, block(Y, FAKE_AIR));
        assertSame(Filter.DROP, block(Y, REAL_DIRT));
        assertEquals(0, viewer.cells.waiting(), "nothing asked");
        byte[] s = section(CX, Y >> 4, CZ, new int[] {X, Y, Z, FAKE_AIR}, new int[] {X, Y + 1, Z, SHELL});
        assertNull(filter.rewrite(viewer, Filter.Kind.SECTION, s, WORLD), "every entry at a hidden cell: the packet is dropped (the old trim)");
        assertEquals(0, viewer.cells.waiting());
        assertEquals(1, engine.stats.get("dropped.SectionUpdate"));
    }

    // ---- section updates --------------------------------------------------------------------------------------------

    @Test
    void givenASectionUpdate_thenConfirmedClientBlocksPass_restoresBecomeTheMask_andTheRestAtHiddenCellsIsDropped() {
        int y2 = Y + 1, y3 = Y + 2;
        // first: Core shows the shell at (X,Y), air at (X,y2)
        filter.rewrite(viewer, Filter.Kind.SECTION, section(CX, Y >> 4, CZ, new int[] {X, Y, Z, SHELL}, new int[] {X, y2, Z, FAKE_AIR}), WORLD);
        long[] asked = viewer.cells.takeQuestions(99);
        int[] states = new int[asked.length];
        for (int i = 0; i < asked.length; i++) states[i] = ClientCells.y(asked[i]) == Y ? SHELL : FAKE_AIR;
        assertEquals(2, filter.answer(viewer, new ClientCells.Answers(WORLD, asked, states)).size(), "both held-back client blocks are sent by the answer");
        // then one packet: the shell again, a restore of the air cell, and a real change at another hidden cell
        byte[] s = section(CX, Y >> 4, CZ, new int[] {X, Y, Z, SHELL}, new int[] {X, y2, Z, REAL_DIRT}, new int[] {X, y3, Z, REAL_DIRT});
        List<int[]> got = entries(filter.rewrite(viewer, Filter.Kind.SECTION, s, WORLD));
        assertEquals(2, got.size());
        assertArrayEquals(new int[] {X, Y, Z, SHELL}, got.get(0), "the client block passes");
        assertArrayEquals(new int[] {X, y2, Z, mask(y2)}, got.get(1), "the restore is the mask block");
    }

    @Test
    void givenASectionUpdateAtShownCells_thenItPassesUnchanged() {
        int sy = UP_Y >> 4;
        byte[] s = section(CX, sy, CZ, new int[] {X, UP_Y, Z, REAL_DIRT}, new int[] {X + 1, UP_Y, Z, SHELL});
        assertSame(s, filter.rewrite(viewer, Filter.Kind.SECTION, s, WORLD));
        assertEquals(0, viewer.cells.waiting(), "nothing to ask at shown cells");
    }

    // ---- bundles --------------------------------------------------------------------------------------------------

    @Test
    void givenABundle_thenItsBlockUpdatesAreJudgedOneByOne_inOrder() {
        int y2 = Y + 1;
        block(Y, FAKE_AIR);
        block(y2, SHELL);
        long[] asked = viewer.cells.takeQuestions(99);
        int[] states = new int[asked.length];
        for (int i = 0; i < asked.length; i++) states[i] = ClientCells.y(asked[i]) == Y ? FAKE_AIR : SHELL;
        filter.answer(viewer, new ClientCells.Answers(WORLD, asked, states));
        Object fake = new Block(X, Y, Z, FAKE_AIR), restore = new Block(X, y2, Z, REAL_DIRT), other = new Block(X, Y + 2, Z, REAL_DIRT), up = new Block(X, UP_Y, Z, REAL_DIRT);
        List<Object> kept = Filter.keep(List.of(fake, restore, other, up), sub -> {
            Block b = (Block) sub;
            return viewer.state.hidden(b.x, b.y, b.z) ? filter.hiddenBlock(viewer, b.x, b.y, b.z, b.state, b, s -> new Block(b.x, b.y, b.z, s)) : b;
        });
        assertEquals(List.of(fake, new Block(X, y2, Z, mask(y2)), up), kept);
    }

    // ---- the shared state -------------------------------------------------------------------------------------------

    @Test
    void givenTheClientDropsTheChunkOrItsWorld_thenNothingIsKeptForIt() {
        block(Y, FAKE_AIR);
        answer(FAKE_AIR, key(X, Y, Z));
        assertEquals(1, viewer.cells.fakes());
        viewer.cells.forget(CX, CZ);
        assertEquals(0, viewer.cells.fakes());
        assertEquals(0, viewer.cells.answers());
        block(Y, FAKE_AIR);
        viewer.cells.clear();
        assertEquals(0, viewer.cells.waiting());
    }

    @Test
    void cellKeysRoundTrip() {
        for (int[] c : new int[][] {{0, 0, 0}, {-1, -64, -1}, {29_999_999, 319, -29_999_999}, {-30_000_000, -2048, 30_000_000}, {X, Y, Z}}) {
            long k = ClientCells.key(c[0], c[1], c[2]);
            assertArrayEquals(c, new int[] {ClientCells.x(k), ClientCells.y(k), ClientCells.z(k)});
        }
    }

    @Test
    void theServerThreadPostsOnlyWhenThereIsSomethingToCorrect() {
        List<ClientCells.Answers> posted = new ArrayList<>();
        viewer.cells.poster(posted::add);
        ClientCells.Answers none = new ClientCells.Answers(WORLD, new long[] {1}, new int[] {ClientCells.NONE});
        viewer.cells.post(none, false);
        assertEquals(0, posted.size(), "no client block and nothing held: not posted");
        viewer.cells.post(none, true);
        assertEquals(1, posted.size());
    }
}
