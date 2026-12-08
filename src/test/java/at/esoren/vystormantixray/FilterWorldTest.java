package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.wire.BlockTables;
import at.esoren.vystormantixray.wire.ChunkPacket;
import at.esoren.vystormantixray.wire.SectionCodec;
import at.esoren.vystormantixray.wire.WireFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The filter's byte rewrite with the world a packet was written for (findings 4 and 6 of the robustness review): a
 * chunk of the old world that goes out after the client's state moved to a new world of another height, and chunks
 * the filter cannot read. Real chunk bytes in the 26.x layout ({@link WireFixtures}); no server.
 */
class FilterWorldTest {
    static final UUID OVERWORLD = UUID.randomUUID(), NETHER = UUID.randomUUID(), OPEN = UUID.randomUUID();
    static final BlockTables T = WireFixtures.tables();

    static Engine engine() {
        Engine e = new Engine(T, new Stats(), why -> { });
        add(e, OVERWORLD, -64, 24, true);
        add(e, NETHER, 0, 16, true);
        add(e, OPEN, -64, 24, false);
        return e;
    }

    static void add(Engine e, UUID id, int minY, int sections, boolean protect) {
        e.worlds.put(id, new WorldMasks(id, minY, sections, MaskBuilder.fill(minY, sections, WireFixtures.STONE, WireFixtures.DEEPSLATE), (x, z) -> null));
        if (protect) e.protectedWorlds.add(id);
    }

    static Viewer viewerIn(UUID world, int minY, int sections) {
        Viewer v = new Viewer(UUID.randomUUID(), "t", null, world, minY, sections, p -> { });
        v.masked = true;
        return v;
    }

    static byte[] overworldChunk() { return WireFixtures.chunk(3, 4, WireFixtures.world(24, 7), T, -64); }

    @Test
    void givenAnOverworldChunkThatGoesOutAfterTheStateMovedToTheNether_thenItIsMaskedForTheOverworld_notRecordedForTheNether_andNothingSwitchesOff() {
        Engine e = engine();
        Filter f = new Filter(null, e, false);
        Viewer v = viewerIn(NETHER, 0, 16); // the respawn into the nether has gone out already
        byte[] whole = overworldChunk();
        byte[] out = f.rewrite(v, Filter.Kind.CHUNK, whole, OVERWORLD);
        assertNotNull(out, "the chunk goes out");
        assertNotSame(whole, out, "masked, not the real chunk");
        ChunkPacket p = ChunkPacket.parse(out, 2, false);
        SectionCodec.Decoded d = SectionCodec.decode(p.sectionBuffer(), 24);
        assertEquals(0, d.trailing, "a whole overworld chunk: 24 sections, nothing left over");
        int[][] real = WireFixtures.world(24, 7);
        int[] fill = MaskBuilder.fill(-64, 24, WireFixtures.STONE, WireFixtures.DEEPSLATE);
        long hidden = 0;
        for (int s = 0; s < 24; s++) for (int k = 0; k < 4096; k++) {
            assertTrue(d.ids[s][k] == real[s][k] || d.ids[s][k] == fill[s], "every cell is the true block or the overworld fill");
            if (d.ids[s][k] != real[s][k]) hidden++;
        }
        assertTrue(hidden > 0, "fail-closed masking hid the underground");
        assertNull(v.state.chunk(3, 4), "not recorded for the nether");
        assertEquals(1, e.stats.get("chunksOtherWorld"));
        assertNull(e.broken());
    }

    @Test
    void givenAnOverworldChunkParsedWithTheNetherHeight_asThe012FilterDid_thenItIsNotSent_andOnlyThatChunkIsAffected() {
        Engine e = engine();
        Filter f = new Filter(null, e, false);
        Viewer v = viewerIn(NETHER, 0, 16);
        assertNull(f.rewrite(v, Filter.Kind.CHUNK, overworldChunk(), NETHER), "fail-closed: not sent");
        assertNull(e.broken(), "no global switch-off");
        assertEquals(1, e.stats.get("dropped.unreadable.CHUNK"));
        assertEquals(1, e.retries.size(), "the chunk is asked again from the server thread");
        assertTrue(e.recheck.get(), "the self-test runs again");
    }

    @Test
    void givenAChunkInTheClientsOwnWorld_thenItIsRecorded() {
        Engine e = engine();
        Filter f = new Filter(null, e, false);
        Viewer v = viewerIn(OVERWORLD, -64, 24);
        assertNotNull(f.rewrite(v, Filter.Kind.CHUNK, overworldChunk(), OVERWORLD));
        assertNotNull(v.state.chunk(3, 4));
        assertEquals(0, e.stats.get("chunksOtherWorld"));
    }

    @Test
    void givenGarbage_thenAProtectedWorldGetsNothing_andAnUnprotectedWorldTheBytesUnchanged() {
        Engine e = engine();
        Filter f = new Filter(null, e, false);
        byte[] garbage = {46, 0, 0, 0, 1, 0, 0, 0, 2, 99, 99};
        assertNull(f.rewrite(viewerIn(OVERWORLD, -64, 24), Filter.Kind.CHUNK, garbage, OVERWORLD));
        assertSame(garbage, f.rewrite(viewerIn(OPEN, -64, 24), Filter.Kind.CHUNK, garbage, OPEN));
        assertNull(f.rewrite(viewerIn(OVERWORLD, -64, 24), Filter.Kind.LIGHT, garbage, OVERWORLD));
        assertSame(garbage, f.rewrite(viewerIn(OPEN, -64, 24), Filter.Kind.LIGHT, garbage, OPEN));
        assertNull(e.broken());
    }

    @Test
    void givenABundle_thenDroppedPacketsLeaveIt_andTheRestKeepsItsOrder() {
        Object a = "a", b = "b", c = "c";
        assertNull(Filter.keep(List.of(a, b), x -> x), "nothing dropped: the bundle itself");
        assertEquals(List.of(a, c), Filter.keep(List.of(a, b, c), x -> x == b ? Filter.DROP : x));
        assertNull(Filter.keep(List.of(b), x -> Filter.Kind.CHUNK), "packets to rewrite stay in");
    }
}
