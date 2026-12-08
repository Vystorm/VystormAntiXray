package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core.packet.view.LayerSpec;
import Vystorm.vystorm_core.packet.view.PacketViewTesting;
import Vystorm.vystorm_core.packet.view.ViewerRef;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ClientCells;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Shown;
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
 * What 0.2.2 and 0.2.3 added for block and section updates at hidden cells, on the Core path: Core's packet view judges
 * them by position only, so the layer drops them and corrects the client with its own block updates. Checked against
 * the own path ({@link Filter}): a covered cell (a restore of a bulk edit) gets the same mask block, a Core client
 * block that came as a single update is sent with the answer and its restore becomes the mask block, the layer's own
 * updates pass, and the shared bookkeeping ({@link ChunkMasks}) leaves the same state on both paths.
 */
class CorePathCorrectionsTest {
    static final UUID WORLD = UUID.nameUUIDFromBytes("corrections".getBytes());
    static final BlockTables T = WireFixtures.tables();
    static final int MIN_Y = -64, SECTIONS = 24, CX = 3, CZ = 4;
    static final int ORE = 55, FAKE = 77, AIR = WireFixtures.AIR;
    /** A cell above the chunk's top (shown) and one deep below it (hidden). */
    static final int X = CX * 16 + 1, Z = CZ * 16 + 2, UP_Y = 100, DOWN_Y = -60;
    static final int[] FILL = MaskBuilder.fill(MIN_Y, SECTIONS, WireFixtures.STONE, WireFixtures.DEEPSLATE);

    record Block(int x, int y, int z, int state) {}

    Engine ownEngine, coreEngine;
    Filter filter;
    Viewer own, core;
    PacketViewTesting.Bench bench;
    ViewerRef ref;
    CoreViewHook.MaskLayer layer;
    final CorePathTest.Recorded out = new CorePathTest.Recorded();

    static Engine engine() {
        Engine e = new Engine(T, new Stats(), why -> { });
        e.worlds.put(WORLD, new WorldMasks(WORLD, MIN_Y, SECTIONS, FILL, (x, z) -> null));
        e.protectedWorlds.add(WORLD);
        return e;
    }

    @BeforeEach
    void setUp() {
        ownEngine = engine();
        coreEngine = engine();
        filter = new Filter(null, ownEngine, false).blockPackets(Block::new);
        own = new Viewer(UUID.randomUUID(), "t", null, WORLD, MIN_Y, SECTIONS, p -> { });
        core = new Viewer(own.id, "t", null, WORLD, MIN_Y, SECTIONS, p -> { });
        own.masked = core.masked = true;
        bench = PacketViewTesting.bench(CorePathTest.states(T), false).world(WORLD, MIN_Y, SECTIONS);
        layer = CoreViewHook.layerForTests(coreEngine, id -> id.equals(core.id) ? core : null, out);
        bench.layer(null, LayerSpec.builder(CoreViewHook.LAYER_ID).mask().perViewer().objects(true).build(), layer);
        ref = bench.viewer(core.id, core.name, WORLD);
        byte[] chunk = WireFixtures.chunk(CX, CZ, WireFixtures.world(SECTIONS, 7), T, MIN_Y);
        assertArrayEquals(filter.rewrite(own, Filter.Kind.CHUNK, chunk.clone(), WORLD), bench.rewrite(ref, "chunk", chunk.clone(), WORLD));
        for (Viewer v : new Viewer[] {own, core}) {
            assertFalse(v.state.hidden(X, UP_Y, Z));
            assertTrue(v.state.hidden(X, DOWN_Y, Z));
        }
    }

    int mask(int y) { return FILL[(y - MIN_Y) >> 4]; }

    static Shown.Restored one(int x, int y, int z, int state) {
        return new Shown.Restored() {
            @Override public int size() { return 1; }
            @Override public int x(int i) { return x; }
            @Override public int y(int i) { return y; }
            @Override public int z(int i) { return z; }
            @Override public int state(int i) { return state; }
        };
    }

    /** ViewService.restoring on both sides: the cell is covered before the restore writes the ore. */
    void coverBoth(int y) {
        for (Viewer v : new Viewer[] {own, core})
            assertEquals(1, Shown.cover(v.state.layer(), one(X, y, Z, ORE), s -> s == AIR, FILL, (x, z) -> Integer.MAX_VALUE));
    }

    static byte[] section(int x, int y, int z, int state) {
        Bytes.Writer w = new Bytes.Writer(64);
        w.varint(9);
        int sx = x >> 4, sy = y >> 4, sz = z >> 4;
        w.s64(((long) (sx & 0x3FFFFF) << 42) | ((long) (sz & 0x3FFFFF) << 20) | (sy & 0xFFFFF));
        w.varint(1);
        w.varlong(((long) state << 12) | ((x & 15) << 8) | ((z & 15) << 4) | (y & 15));
        return w.done();
    }

    @Test
    void givenACoveredCell_whenTheRestoreComesAsASectionUpdate_thenBothPathsGiveTheClientTheSameMaskBlock() {
        coverBoth(UP_Y);
        byte[] restore = section(X, UP_Y, Z, ORE);
        byte[] a = filter.rewrite(own, Filter.Kind.SECTION, restore.clone(), WORLD);
        assertNotNull(a, "own path: the entry becomes the mask block");
        SmallPackets.SectionUpdate u = SmallPackets.SectionUpdate.parse(a, 1);
        assertEquals(1, u.entries().length);
        int ownState = (int) (u.entries()[0] >>> 12);
        assertEquals(mask(UP_Y), ownState);
        assertNull(bench.rewrite(ref, "section", restore.clone(), WORLD), "Core path: the ore entry never passes");
        assertEquals(1, out.blocks.size(), "Core path: one correction");
        assertArrayEquals(new int[] {X, UP_Y, Z, ownState}, out.blocks.get(0), "the same mask block, written by the layer");
        // once: the next restore update there is a hidden cell like any other on both paths
        assertNull(filter.rewrite(own, Filter.Kind.SECTION, restore.clone(), WORLD));
        assertNull(bench.rewrite(ref, "section", restore.clone(), WORLD));
        assertEquals(1, out.blocks.size());
        assertEquals(ownEngine.stats.get("covered.masked"), coreEngine.stats.get("covered.masked"));
    }

    @Test
    void givenACoveredCell_whenTheRestoreComesAsASingleBlockUpdate_thenTheCorePathSendsTheMaskBlockOnce() {
        coverBoth(UP_Y);
        assertEquals(new Block(X, UP_Y, Z, mask(UP_Y)), filter.hiddenBlock(own, X, UP_Y, Z, ORE, new Block(X, UP_Y, Z, ORE), s -> new Block(X, UP_Y, Z, s)));
        assertTrue(layer.hides(ref, WORLD, X, UP_Y, Z), "the ore update is dropped");
        assertEquals(1, out.blocks.size());
        assertArrayEquals(new int[] {X, UP_Y, Z, mask(UP_Y)}, out.blocks.get(0));
        assertTrue(layer.hides(ref, WORLD, X, UP_Y, Z));
        assertEquals(1, out.blocks.size(), "only once");
    }

    @Test
    void givenACoveredCell_thenTheCorePathCountsItHiddenForLightAndSections_asTheOwnPath() {
        coverBoth(UP_Y);
        int sy = UP_Y >> 4;
        long[] h = layer.hiddenCells(ref, WORLD, CX, sy, CZ);
        assertNotNull(h);
        assertTrue(Cells.bit(h, Cells.index(X, UP_Y, Z)), "covered: hidden for light and section updates");
        long[] shown = own.state.chunk(CX, CZ).effective()[sy - (MIN_Y >> 4)];
        for (int i = 0; i < Cells.WORDS; i++) assertEquals(~shown[i], h[i], "the same cells as the own path's light zeroing");
    }

    @Test
    void givenTheLayersOwnUpdate_thenItPassesOnce_andOnlyAtItsCell() {
        long[] pass = CoreViewHook.PASSING.get();
        pass[0] = 1;
        pass[1] = ClientCells.key(X, DOWN_Y, Z);
        try {
            assertTrue(layer.hides(ref, WORLD, X + 1, DOWN_Y, Z), "another hidden cell stays dropped");
            assertFalse(layer.hides(ref, WORLD, X, DOWN_Y, Z), "the layer's own update passes");
            assertTrue(layer.hides(ref, WORLD, X, DOWN_Y, Z), "once");
        } finally { pass[0] = 0; }
    }

    @Test
    void givenACoreClientBlockAtAHiddenCell_thenTheAnswerSendsIt_andItsRestoreBecomesTheMaskBlock() {
        core.cells.on(true);
        layer.hook().joined(core, null);
        assertTrue(layer.hides(ref, WORLD, X, DOWN_Y, Z), "dropped: Core's view gives no state");
        long[] asked = core.cells.takeQuestions(Integer.MAX_VALUE);
        assertArrayEquals(new long[] {ClientCells.key(X, DOWN_Y, Z)}, asked, "the cell is asked about");
        core.cells.post(new ClientCells.Answers(WORLD, asked, new int[] {FAKE}), true);
        assertEquals(1, out.blocks.size());
        assertArrayEquals(new int[] {X, DOWN_Y, Z, FAKE}, out.blocks.get(0), "the client block is sent with the answer");
        assertEquals(1, core.cells.fakes());
        // the preview ends: Core sends the real block (dropped), the next answer says nothing is shown there
        assertTrue(layer.hides(ref, WORLD, X, DOWN_Y, Z));
        asked = core.cells.takeQuestions(Integer.MAX_VALUE);
        core.cells.post(new ClientCells.Answers(WORLD, asked, new int[] {ClientCells.NONE}), false);
        assertEquals(2, out.blocks.size());
        assertArrayEquals(new int[] {X, DOWN_Y, Z, mask(DOWN_Y)}, out.blocks.get(1), "the restore becomes the mask block, never the real one");
        assertEquals(0, core.cells.fakes());
    }

    @Test
    void givenAClientBlockHeld_whenTheChunkIsSentAgainOrForgotten_thenBothPathsDropItTheSameWay() {
        for (Viewer v : new Viewer[] {own, core}) v.cells.on(true);
        layer.hook().joined(core, null);
        // own path: the update passes once its answer is known; Core path: sent with the answer
        filter.hiddenBlock(own, X, DOWN_Y, Z, FAKE, new Block(X, DOWN_Y, Z, FAKE), s -> new Block(X, DOWN_Y, Z, s));
        filter.answer(own, new ClientCells.Answers(WORLD, own.cells.takeQuestions(99), new int[] {FAKE}));
        layer.hides(ref, WORLD, X, DOWN_Y, Z);
        core.cells.post(new ClientCells.Answers(WORLD, core.cells.takeQuestions(99), new int[] {FAKE}), true);
        assertEquals(1, own.cells.fakes());
        assertEquals(1, core.cells.fakes());
        byte[] chunk = WireFixtures.chunk(CX, CZ, WireFixtures.world(SECTIONS, 7), T, MIN_Y);
        assertArrayEquals(filter.rewrite(own, Filter.Kind.CHUNK, chunk.clone(), WORLD), bench.rewrite(ref, "chunk", chunk.clone(), WORLD));
        assertEquals(0, own.cells.fakes(), "own path: the chunk replaced the client block");
        assertEquals(0, core.cells.fakes(), "Core path: the same (ChunkMasks.written)");
        List<Integer> masks = new ArrayList<>();
        for (Viewer v : new Viewer[] {own, core}) masks.add(Filter.maskId(v.state.layer(), X, DOWN_Y, Z));
        assertEquals(masks.get(0), masks.get(1), "the same mask block noted");
    }
}
