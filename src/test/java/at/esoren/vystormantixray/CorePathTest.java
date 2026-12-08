package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core.packet.view.ChunkLayer;
import Vystorm.vystorm_core.packet.view.LayerSpec;
import Vystorm.vystorm_core.packet.view.PacketViewTesting;
import Vystorm.vystorm_core.packet.view.ViewerRef;
import Vystorm.vystorm_core.packet.view.WireStates;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.Bytes;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The acceptance rule of the Core path, without a server: the same packets to the same viewer through the own
 * handlers' {@link Filter} and through Vystorm Core's packet view with {@link CoreViewHook}'s mask layer give the same
 * bytes, packet for packet (chunks with and without survey, with and without terrain tables, light and section updates
 * after them, a forgotten chunk sent again), and leave the same hidden cells in the viewer's state.
 */
class CorePathTest {
    static final UUID WORLD = SurfaceSceneTest.WORLD;
    static final int MIN_Y = SurfaceSceneTest.MIN_Y, SECTIONS = SurfaceSceneTest.SECTIONS, H = SurfaceSceneTest.H;

    static WireStates states(BlockTables t) {
        boolean[] air = new boolean[t.size()], fluid = new boolean[t.size()];
        for (int i = 0; i < air.length; i++) { air[i] = t.air(i); fluid[i] = t.fluid(i); }
        return new WireStates(air, fluid);
    }

    /** One side: an engine with the world's masks and one masked viewer. */
    static final class Side {
        final Engine engine;
        final Viewer viewer;

        Side(BlockTables t, SurveyWorld surveyed, boolean memory) {
            engine = new Engine(t, new Stats(), why -> { });
            if (memory) engine.memory = new at.esoren.vystormantixray.reveal.SeenMemory(4096, 0);
            WorldMasks wm = new WorldMasks(WORLD, MIN_Y, SECTIONS, MaskBuilder.fill(MIN_Y, SECTIONS, SurfaceSceneTest.STONE, SurfaceSceneTest.DEEPSLATE), (x, z) -> null);
            if (surveyed != null) for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) assertTrue(wm.put(surveyed.surveyOf(x, z)));
            engine.worlds.put(WORLD, wm);
            engine.protectedWorlds.add(WORLD);
            viewer = new Viewer(UUID.nameUUIDFromBytes("same".getBytes()), "t", null, WORLD, MIN_Y, SECTIONS, p -> { });
            viewer.masked = true;
        }
    }

    /** Both paths fed packet by packet. */
    static final class Pair {
        final Side own, core;
        final Filter filter;
        final PacketViewTesting.Bench bench;
        final ViewerRef ref;
        final List<String> log = new ArrayList<>();
        /** The Core path's own block updates (corrections). */
        final Recorded out = new Recorded();

        Pair(BlockTables t, SurveyWorld surveyed) { this(t, surveyed, false); }

        Pair(BlockTables t, SurveyWorld surveyed, boolean memory) {
            own = new Side(t, surveyed, memory);
            core = new Side(t, surveyed, memory);
            filter = new Filter(null, own.engine, false);
            bench = PacketViewTesting.bench(states(t), false).world(WORLD, MIN_Y, SECTIONS);
            ChunkLayer layer = CoreViewHook.layerForTests(core.engine, id -> id.equals(core.viewer.id) ? core.viewer : null, out);
            bench.layer(null, LayerSpec.builder(CoreViewHook.LAYER_ID).mask().perViewer().objects(true).maxHoldMillis(1000).build(), layer);
            ref = bench.viewer(core.viewer.id, core.viewer.name, WORLD);
        }

        void send(String what, Filter.Kind kind, byte[] whole) {
            byte[] a = filter.rewrite(own.viewer, kind, whole.clone(), WORLD);
            byte[] b = bench.rewrite(ref, kind.name().toLowerCase(java.util.Locale.ROOT), whole.clone(), WORLD);
            assertEquals(a == null, b == null, what + ": dropped on one path only");
            if (a != null) assertArrayEquals(a, b, what + ": other bytes on the Core path");
            log.add(what + " " + (a == null ? "dropped" : hash(a)));
        }

        void forget(int cx, int cz) {
            ChunkMasks.forgotten(own.engine, own.viewer, cx, cz); // what Filter.decide does with the unload packet
            bench.forget(ref, cx, cz);
        }

        void sameState() {
            for (int x = -16; x < 32; x++) for (int z = -16; z < 32; z++) for (int y = MIN_Y; y < MIN_Y + H; y++)
                if (own.viewer.state.hidden(x, y, z) != core.viewer.state.hidden(x, y, z)) fail("hidden differs at " + x + " " + y + " " + z);
            // what each hidden cell was sent as (fill or room floor, 0.2.2): the block a restore there becomes
            for (int x = -16; x < 32; x++) for (int z = -16; z < 32; z++) for (int y = MIN_Y; y < MIN_Y + H; y++)
                if (Filter.maskId(own.viewer.state.layer(), x, y, z) != Filter.maskId(core.viewer.state.layer(), x, y, z)) fail("mask block differs at " + x + " " + y + " " + z);
            assertTrue(out.blocks.isEmpty(), "no corrections without covers or client blocks");
            // the side effects of a chunk: neighbours asked again (rooms), corrections, the seen memory, the counters
            assertEquals(own.engine.resend, core.engine.resend, "chunks asked again (rooms)");
            assertEquals(own.engine.dirty, core.engine.dirty, "corrections");
            for (String c : new String[] {"chunksMasked", "chunksFromMemory", "chunksFailClosed", "chunksWithMissingNeighbour", "chunksOtherWorld"})
                assertEquals(own.engine.stats.get(c), core.engine.stats.get(c), c);
            if (own.engine.memory != null) assertEquals(own.engine.memory.chunks(own.viewer.id), core.engine.memory.chunks(core.viewer.id), "remembered chunks");
        }
    }

    /** Corrections of the Core path, run at once (as on the connection thread). */
    static final class Recorded implements CoreViewHook.Out {
        final List<int[]> blocks = new ArrayList<>();
        @Override public void later(Viewer v, Runnable task) { task.run(); }
        @Override public boolean block(Viewer v, int x, int y, int z, int state) { blocks.add(new int[] {x, y, z, state}); return true; }
        @Override public void flush(Viewer v) { }
    }

    static String hash(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)).substring(0, 16); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    static byte[] lightUpdate(int cx, int cz) {
        Bytes.Writer w = new Bytes.Writer(64000);
        w.varint(130);
        w.varint(cx);
        w.varint(cz);
        int n = SECTIONS + 2;
        long bits = (1L << n) - 1;
        for (int i = 0; i < 2; i++) { w.varint(1); w.s64(bits); }
        w.varint(0);
        w.varint(0);
        for (int layer = 0; layer < 2; layer++) {
            w.varint(n);
            for (int s = 0; s < n; s++) { w.varint(2048); for (int i = 0; i < 2048; i++) w.u8((i * 7 + s * 13 + layer) & 0xFF); }
        }
        return w.done();
    }

    static byte[] sectionUpdate(int sx, int sy, int sz, int state, int... cells) {
        Bytes.Writer w = new Bytes.Writer(64);
        w.varint(131);
        w.s64(((long) (sx & 0x3FFFFF) << 42) | ((long) (sz & 0x3FFFFF) << 20) | (sy & 0xFFFFF));
        w.varint(cells.length);
        for (int k : cells) w.varlong((long) state << 12 | (k & 15) << 8 | ((k >> 4) & 15) << 4 | (k >> 8));
        return w.done();
    }

    static void run(SurfaceSceneTest.Scene s, boolean surveyed, BlockTables t, String name) {
        Pair p = new Pair(t, surveyed ? s.survey() : null);
        int[][] chunks = {{0, 0}, {-1, 0}, {1, 1}, {0, -1}};
        for (int[] c : chunks) p.send(name + " chunk " + c[0] + "," + c[1], Filter.Kind.CHUNK, WireFixtures.chunk(c[0], c[1], s.chunkIds(c[0], c[1]), t, MIN_Y));
        for (int[] c : chunks) p.send(name + " light " + c[0] + "," + c[1], Filter.Kind.LIGHT, lightUpdate(c[0], c[1]));
        p.send(name + " light of a chunk not held", Filter.Kind.LIGHT, lightUpdate(5, 5));
        for (int sy = 0; sy < SECTIONS; sy++)
            p.send(name + " section " + sy, Filter.Kind.SECTION, sectionUpdate(0, sy, 0, SurfaceSceneTest.ORE, 0, 1, 17, 273, 2047, 4095));
        p.forget(0, 0);
        p.send(name + " section of a forgotten chunk", Filter.Kind.SECTION, sectionUpdate(0, 1, 0, SurfaceSceneTest.ORE, 0, 300));
        p.send(name + " chunk 0,0 again", Filter.Kind.CHUNK, WireFixtures.chunk(0, 0, s.chunkIds(0, 0), t, MIN_Y));
        p.sameState();
        assertTrue(p.log.size() > 15);
    }

    @Test
    void givenTheSurfaceScenes_thenBothPathsSendTheSameBytes() {
        List<SurfaceSceneTest.Scene> scenes = List.of(new SurfaceSceneTest.Scene().ground().giantTree(), new SurfaceSceneTest.Scene().ground().house(),
                new SurfaceSceneTest.Scene().ground().cabinAndShaft());
        String[] names = {"tree", "house", "cabin"};
        for (int i = 0; i < scenes.size(); i++)
            for (boolean surveyed : new boolean[] {true, false})
                for (BlockTables t : new BlockTables[] {SurfaceSceneTest.plain(), SurfaceSceneTest.terrain()})
                    run(scenes.get(i), surveyed, t, names[i] + (surveyed ? " surveyed" : " fail-closed") + (t.hasTerrain() ? " terrain" : " plain"));
    }

    /**
     * Rooms above the ground (0.2.0): the windowed house (real at once), the back room behind a closed and an open inner
     * door, the two-storey vault (filled storey by storey with its floors), a basement with a glass shaft, and a gold
     * floor (never a fill): the same bytes, the same state and the same neighbour resends on both paths.
     */
    @Test
    void givenTheRoomScenes_thenBothPathsSendTheSameBytes() {
        String[] names = {"closed door", "open door", "basement"};
        SurfaceSceneTest.Scene[] scenes = {RoomsSceneTest.scene(SurfaceSceneTest.DOOR, false), RoomsSceneTest.scene(SurfaceSceneTest.OPEN_DOOR, false),
                RoomsSceneTest.scene(SurfaceSceneTest.DOOR, true)};
        for (int i = 0; i < scenes.length; i++)
            for (boolean surveyed : new boolean[] {true, false})
                run(scenes[i], surveyed, SurfaceSceneTest.terrain(), "rooms " + names[i] + (surveyed ? " surveyed" : " fail-closed"));
        SurfaceSceneTest.Scene gold = new SurfaceSceneTest.Scene().ground();
        RoomsSceneTest.box(gold, 2, 64, 2, 10, 70, 10, SurfaceSceneTest.PLANKS);
        for (int x = 3; x <= 9; x++) for (int z = 3; z <= 9; z++) gold.set(x, 64, z, SurfaceSceneTest.GOLD);
        run(gold, true, SurfaceSceneTest.terrain(), "gold floor");
        // the vault really goes out as its floors on the Core path too (not only "the same as the own path")
        SurfaceSceneTest.Scene vault = RoomsSceneTest.scene(SurfaceSceneTest.DOOR, false);
        Pair p = new Pair(SurfaceSceneTest.terrain(), vault.survey());
        byte[] whole = WireFixtures.chunk(0, 0, vault.chunkIds(0, 0), SurfaceSceneTest.terrain(), MIN_Y);
        byte[] out = p.bench.rewrite(p.ref, "chunk", whole, WORLD);
        int[][] ids = at.esoren.vystormantixray.wire.SectionCodec.decode(at.esoren.vystormantixray.wire.ChunkPacket.parse(out, 2, false).sectionBuffer(), SECTIONS).ids;
        assertEquals(SurfaceSceneTest.PLANKS, RoomsSceneTest.at(ids, 6, 65, 5), "vault storey one: planks");
        assertEquals(SurfaceSceneTest.BRICKS, RoomsSceneTest.at(ids, 6, 69, 5), "vault storey two: stone bricks");
        assertEquals(SurfaceSceneTest.CHEST, RoomsSceneTest.at(ids, 8, 65, 12), "the windowed room is real");
    }

    /**
     * The seen memory (0.2.0): a cave the player had revealed, the chunk dropped by his client and sent again, comes
     * back from memory on both paths; a chunk edited after he left forgets on both; a world change keeps it on both.
     */
    @Test
    void givenTheSeenMemory_thenBothPathsRememberAndSendTheSameBytes() {
        SurfaceSceneTest.Scene scene = new SurfaceSceneTest.Scene().ground();
        BlockTables t = SurfaceSceneTest.terrain();
        Pair p = new Pair(t, scene.survey(), true);
        byte[] whole = WireFixtures.chunk(0, 0, scene.chunkIds(0, 0), t, MIN_Y);
        p.send("cave first", Filter.Kind.CHUNK, whole);
        assertTrue(p.own.viewer.state.hidden(8, 22, 8), "the cave starts hidden");
        for (Viewer v : new Viewer[] {p.own.viewer, p.core.viewer})
            for (int x = 2; x < 14; x++) for (int z = 2; z < 14; z++) for (int y = 20; y < 26; y++) v.state.reveal(x, y, z);
        p.forget(0, 0);
        p.sameState();
        assertEquals(1, p.core.engine.memory.chunks(p.core.viewer.id), "the Core path's unload kept the cave");
        p.send("cave from memory", Filter.Kind.CHUNK, whole);
        p.sameState();
        assertEquals(1, p.core.engine.stats.get("chunksFromMemory"), "the Core path sent the cave from memory");
        assertFalse(p.core.viewer.state.hidden(8, 22, 8));
        // an edit after he left: both forget
        p.forget(0, 0);
        long later = System.currentTimeMillis() + 1000;
        p.own.engine.edits.mark(WORLD, 0, 0, later);
        p.core.engine.edits.mark(WORLD, 0, 0, later);
        p.send("cave after an edit", Filter.Kind.CHUNK, whole);
        p.sameState();
        assertTrue(p.core.viewer.state.hidden(8, 22, 8), "an edited chunk is hidden again on the Core path");
        // a world change keeps what the client held (the own path's passing(), Core's clientWorld)
        for (Viewer v : new Viewer[] {p.own.viewer, p.core.viewer})
            for (int x = 2; x < 14; x++) for (int z = 2; z < 14; z++) for (int y = 20; y < 26; y++) v.state.reveal(x, y, z);
        UUID other = UUID.nameUUIDFromBytes("other".getBytes());
        p.own.engine.rememberAll(p.own.viewer);
        p.own.viewer.state.world(other, MIN_Y, SECTIONS);
        p.bench.world(other, MIN_Y, SECTIONS).clientWorld(p.ref, other);
        assertEquals(p.own.engine.memory.chunks(p.own.viewer.id), p.core.engine.memory.chunks(p.core.viewer.id), "a world change remembers on both");
        assertEquals(p.own.viewer.state.world(), p.core.viewer.state.world());
    }

    @Test
    void givenTheWireFixtures_thenBothPathsSendTheSameBytes_alsoForAChunkOfAnotherHeightThatIsNotSent() {
        BlockTables t = WireFixtures.tables();
        Engine e1 = new Engine(t, new Stats(), why -> { }), e2 = new Engine(t, new Stats(), why -> { });
        for (Engine e : new Engine[] {e1, e2}) {
            e.worlds.put(WORLD, new WorldMasks(WORLD, -64, 24, MaskBuilder.fill(-64, 24, WireFixtures.STONE, WireFixtures.DEEPSLATE), (x, z) -> null));
            e.protectedWorlds.add(WORLD);
        }
        Viewer a = new Viewer(UUID.randomUUID(), "a", null, WORLD, -64, 24, x -> { }), b = new Viewer(a.id, "a", null, WORLD, -64, 24, x -> { });
        a.masked = b.masked = true;
        Filter f = new Filter(null, e1, false);
        PacketViewTesting.Bench bench = PacketViewTesting.bench(states(t), false).world(WORLD, -64, 24);
        bench.layer(null, LayerSpec.builder(CoreViewHook.LAYER_ID).mask().objects(true).build(), CoreViewHook.layerForTests(e2, id -> b, new Recorded()));
        ViewerRef ref = bench.viewer(b.id, "a", WORLD);
        for (long seed = 1; seed <= 4; seed++) {
            byte[] whole = WireFixtures.chunk((int) seed, -3, WireFixtures.world(24, seed), t, -64);
            assertArrayEquals(f.rewrite(a, Filter.Kind.CHUNK, whole.clone(), WORLD), bench.rewrite(ref, "chunk", whole.clone(), WORLD), "seed " + seed);
        }
        byte[] tall = WireFixtures.chunk(9, 9, WireFixtures.world(30, 3), t, -64); // 30 sections read as 24: refused on both
        assertNull(f.rewrite(a, Filter.Kind.CHUNK, tall.clone(), WORLD));
        assertNull(bench.rewrite(ref, "chunk", tall.clone(), WORLD));
        byte[] garbage = {46, 0, 0, 0, 1, 0, 0, 0, 2, 99, 99};
        assertNull(f.rewrite(a, Filter.Kind.CHUNK, garbage.clone(), WORLD));
        assertNull(bench.rewrite(ref, "chunk", garbage.clone(), WORLD));
    }
}
