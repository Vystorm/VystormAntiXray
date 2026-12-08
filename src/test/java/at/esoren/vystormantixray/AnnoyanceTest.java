package at.esoren.vystormantixray;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AnnoyanceTest {
    @Test void newInstallSendsFallbackImmediatelyAndKeepsExplicitHold() {
        var config = new YamlConfiguration();
        assertEquals(0, Settings.read(config).holdMillis());
        config.set("hold-millis", 123);
        assertEquals(123, Settings.read(config).holdMillis());
    }
    @Test void emptyMemoryRemovesOldFile(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        var id = UUID.randomUUID();
        Files.write(store.file(id), new byte[]{1});
        store.write(id, new byte[0]);
        assertFalse(Files.exists(store.file(id)));
    }
    @Test void renewOnlyExtendsAnActiveSession() {
        var see = new SeeToggles();
        var id = UUID.randomUUID();
        assertFalse(see.renew(id, "staff", 100));
        see.switchOn(id, "Alex", "Alex", 0);
        assertTrue(see.renew(id, "staff", 50_000));
        assertTrue(see.expire(60_000, 1).isEmpty());
        assertEquals("staff", see.expire(110_000, 1).getFirst().by());
    }

    @Test void doorRefreshRunsOnceAfterCooldown() {
        var engine = new Engine(null, new Stats(), reason -> fail(reason));
        UUID world = UUID.randomUUID();
        engine.resend(world, 1, 2);
        engine.resend.clear();
        engine.resend(world, 1, 2);
        engine.resend(world, 1, 2);
        engine.releaseResends(System.currentTimeMillis());
        assertTrue(engine.resend.isEmpty());
        engine.releaseResends(System.currentTimeMillis() + 5001);
        assertEquals(1, engine.resend.size());
        engine.resend.clear();
        engine.releaseResends(System.currentTimeMillis() + 11000);
        assertTrue(engine.resend.isEmpty());
    }

    @Test void configurationReportsEffectiveValuesTogether() {
        var config = new YamlConfiguration();
        config.set("reveal.lead", 100);
        config.set("stuck-check.seconds", 0);
        var lines = new java.util.ArrayList<String>();
        Settings.read(config).reportClamps(config, lines::add);
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains("reveal.lead 100 -> 48"));
        assertTrue(lines.getFirst().contains("stuck-check.seconds 0 -> 1"));
        assertEquals(100, config.getInt("reveal.lead"));
    }

    @Test void failedWriteKeepsLatestSnapshotForReconnect(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        UUID id = UUID.randomUUID(), world = UUID.randomUUID();
        var memory = new at.esoren.vystormantixray.reveal.SeenMemory(16, 0);
        long[][] words = {new long[64]};
        words[0][0] = 5;
        memory.record(id, world, 0, 0, 3, 5, new long[4], words, 1);
        store.stage(id, memory.snapshot(id));
        store.flush(id);
        assertTrue(store.pendingIds().contains(id));
        memory.unload(id);
        store.load(memory, id);
        assertEquals(2, memory.cells(id));
        store.stage(id, () -> null);
        store.flush(id);
        assertTrue(store.pendingIds().isEmpty());
    }

    @Test void cleanupPreservesRecentAndPendingFiles(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        var old = store.file(UUID.randomUUID());
        var recent = store.file(UUID.randomUUID());
        Files.write(old, new byte[]{1});
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.fromMillis(1));
        Files.write(recent, new byte[]{1});
        UUID pending = UUID.randomUUID();
        Files.createFile(store.file(pending));
        store.stage(pending, () -> new byte[]{1});
        store.retire(10);
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(recent));
        assertTrue(Files.exists(store.file(pending)));
    }

    @Test void disablingEntityHidingPassesPreviouslyHiddenSpawns() {
        var engine = new Engine(null, new Stats(), reason -> fail(reason));
        var viewer = new Viewer(UUID.randomUUID(), "Alex", null, UUID.randomUUID(), 0, 1, packet -> {});
        viewer.masked = true;
        assertTrue(engine.suppressSpawn(viewer, 3));
        engine.hideEntities = false;
        assertFalse(engine.suppressSpawn(viewer, 4));
        assertEquals(java.util.Set.of(3), viewer.suppressedAdds);
    }

    @Test void occupiedCorrectionOnlyRevealsPassableCells() {
        var viewer = new Viewer(UUID.randomUUID(), "Alex", null, UUID.randomUUID(), 0, 1, packet -> {});
        viewer.state.sent(0, 0, new long[][]{new long[64]}, false);
        var world = org.mockito.Mockito.mock(org.bukkit.World.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        org.mockito.Mockito.when(world.getBlockAt(2, 4, 6).isPassable()).thenReturn(true);
        var cells = new at.esoren.vystormantixray.reveal.RevealSearch.Expansion();
        FullMode.revealPassable(viewer, world, cells, 2, 4, 6);
        long bits = cells.sections.values().stream().flatMapToLong(java.util.Arrays::stream).map(Long::bitCount).sum();
        assertEquals(1, bits);
    }

    @Test void playerStatusUsesCurrentWorldAndRepairOverride() {
        var plugin = new FullMode(null);
        var player = org.mockito.Mockito.mock(org.bukkit.entity.Player.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        var id = UUID.randomUUID();
        org.mockito.Mockito.when(player.getUniqueId()).thenReturn(id);
        var v = new Viewer(id, "Alex", player, UUID.randomUUID(), 0, 1, packet -> {});
        plugin.viewers.put(id, v);
        v.masked = true;
        var config = new YamlConfiguration();
        config.set("protection.excluded-worlds", java.util.List.of("lobby"));
        plugin.settings = Settings.read(config);
        org.mockito.Mockito.when(player.getWorld().getName()).thenReturn("lobby");
        assertFalse(plugin.masked(player));
        org.mockito.Mockito.when(player.getWorld().getName()).thenReturn("survival");
        assertTrue(plugin.masked(player));
        v.revealAll = true;
        assertFalse(plugin.masked(player));
    }

    @Test void paperStatusDistinguishesUnrecognizedControllers() {
        assertEquals("paper-on", Compat.paperState("ChunkPacketBlockControllerAntiXray"));
        assertEquals("paper-off", Compat.paperState("ChunkPacketBlockController"));
        assertEquals("paper-unknown", Compat.paperState("CustomController"));
    }

    @Test void exclusionKeepsFutureWorldsProtected() {
        var config = new YamlConfiguration();
        config.set("protection.excluded-worlds", java.util.List.of("Lobby"));
        assertFalse(Settings.read(config).protects("LOBBY"));
        assertTrue(Settings.read(config).protects("future"));
    }
}
