package at.esoren.vystormantixray.platform;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import at.esoren.vystormantixray.Stats;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.reveal.LightLater;
import at.esoren.vystormantixray.reveal.RevealQueue;
import at.esoren.vystormantixray.reveal.RevealSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The light rule of every path that sends light: a light update built in the tick of a block change carries the light
 * from before it (the client keeps that, the server sends no light after block changes to a client inside the view),
 * so around a change the light goes out once the light engine has caught up, built from the light at that moment.
 */
class SenderLightTest {
    static final int SECTIONS = 24, MIN_Y = -64;
    final UUID worldId = UUID.randomUUID();
    final AtomicInteger serverLight = new AtomicInteger(); // the server light's "version": changes when the light engine runs
    final List<Object> sent = new ArrayList<>();
    Nms nms;
    World world;
    Viewer v;
    long lastEdit;
    Sender sender;

    @BeforeEach
    void setUp() {
        nms = mock(Nms.class);
        world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(nms.level(world)).thenReturn("level");
        when(nms.chunkNow(any(), anyInt(), anyInt())).thenReturn("chunk");
        when(nms.sectionUpdate(any(), anyInt(), anyInt(), anyInt(), anyInt(), any())).thenReturn("section");
        when(nms.blockEntityPackets(any(), any())).thenReturn(List.of());
        when(nms.lightUpdate(any(), anyInt(), anyInt(), any(), any())).thenAnswer(a -> "light@" + serverLight.get());
        v = new Viewer(UUID.randomUUID(), "t", null, worldId, MIN_Y, SECTIONS, sent::add);
        v.masked = true;
        long[][] none = new long[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) none[s] = new long[Cells.WORDS];
        v.state.sent(0, 0, none, false);
        sender = new Sender(nms, new Stats(), (w, x, z) -> lastEdit);
    }

    List<RevealQueue.Item> reveal(int sec, int... cells) {
        long[] m = new long[Cells.WORDS];
        for (int k : cells) Cells.set(m, k);
        return List.of(new RevealQueue.Item(RevealSearch.sectionKey(0, 0, sec), m, cells.length, List.of()));
    }

    /** One server tick: the light engine catches up with the change, then the plugin's tick runs. */
    void tick(long t) { serverLight.incrementAndGet(); sender.tick(t); sender.flushLight(v, world); }

    /** The ticks up to the first light send after a change in tick 10 (none earlier). */
    void settle() { for (long t = 11; t < 10 + LightLater.SETTLE; t++) { tick(t); assertEquals(0, lights(), "not before the light engine ran"); } tick(10 + LightLater.SETTLE); }

    long lights() { return sent.stream().filter(o -> o.toString().startsWith("light")).count(); }

    @Test
    void givenADigReveal_whenSent_thenNoLightInTheBreakTickAndTheSettledLightTheNextTick() {
        sender.tick(10);
        lastEdit = System.currentTimeMillis();
        sender.send(v, world, reveal(5, 1, 2, 3), "dig");
        assertEquals(List.of("section"), sent, "the revealed blocks at once, no light built before the block is even removed");
        settle();
        assertEquals(List.of("section", "light@" + LightLater.SETTLE), sent, "the light of the tick after the break");
        for (long t = 11 + LightLater.SETTLE; t <= 10 + LightLater.SETTLE + LightLater.AGAIN; t++) tick(t);
        assertEquals("light@" + (LightLater.SETTLE + LightLater.AGAIN), sent.get(sent.size() - 1), "and once more when the light engine surely ran");
        assertEquals(2, lights());
        for (long t = 22; t < 60; t++) tick(t);
        assertEquals(2, lights(), "nothing after that");
    }

    @Test
    void givenASightRevealFarFromEdits_whenSent_thenTheLightGoesWithItAtOnce() {
        sender.tick(10);
        lastEdit = 0;
        sender.send(v, world, reveal(5, 1, 2, 3), "walk");
        assertEquals(List.of("section", "light@0"), sent);
        for (long t = 11; t < 40; t++) tick(t);
        assertEquals(1, lights(), "no second send without a change");
    }

    @Test
    void givenASightRevealRightAfterAnEditNextDoor_whenSent_thenTheLightWaitsForTheLightEngine() {
        sender.tick(10);
        lastEdit = System.currentTimeMillis();
        sender.send(v, world, reveal(5, 7), "walk");
        assertEquals(0, lights());
        settle();
        assertEquals(1, lights());
        assertEquals("light@" + LightLater.SETTLE, sent.get(sent.size() - 1));
    }

    @Test
    void givenACorrectionAfterAnEdit_whenSent_thenItsLightWaitsToo() {
        sender.tick(10);
        lastEdit = System.currentTimeMillis();
        long[][] added = new long[SECTIONS][];
        added[6] = new long[Cells.WORDS];
        Cells.set(added[6], 100);
        assertEquals(1, sender.correct(v, world, 0, 0, added));
        assertEquals(0, lights());
        settle();
        assertEquals(List.of("section", "light@" + LightLater.SETTLE), sent);
    }

    @Test
    void givenALateSurveyCorrectionWithoutEdits_whenSent_thenTheLightGoesAtOnce() {
        sender.tick(10);
        lastEdit = 0;
        long[][] added = new long[SECTIONS][];
        added[6] = new long[Cells.WORDS];
        Cells.set(added[6], 100);
        sender.correct(v, world, 0, 0, added);
        assertEquals(List.of("section", "light@0"), sent);
    }

    @Test
    void givenTheClientDroppedTheChunkOrChangedWorlds_whenDue_thenNothingIsSent() {
        sender.tick(10);
        sender.send(v, world, reveal(5, 1), "dig");
        v.state.forget(0, 0);
        settle();
        assertEquals(0, lights(), "a dropped chunk comes whole again with its light");
        long[][] none = new long[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) none[s] = new long[Cells.WORDS];
        v.state.sent(0, 0, none, false);
        sender.send(v, world, reveal(5, 2), "dig");
        v.state.world(UUID.randomUUID(), MIN_Y, SECTIONS);
        for (long t = 11 + LightLater.SETTLE; t < 40; t++) tick(t);
        assertEquals(0, lights());
        assertEquals(0, v.lightLater.size());
    }

    @Test
    void givenRevealedCells_whenTheDelayedLightPasses_thenItIsTheOneLightPacketOfThoseSections() {
        sender.tick(10);
        sender.send(v, world, reveal(5, 1), "dig");
        settle();
        verify(nms).lightUpdate(eq("level"), eq(0), eq(0), argThat(b -> b.get(6) && b.cardinality() == 1), argThat(b -> b.get(6) && b.cardinality() == 1));
    }
}
