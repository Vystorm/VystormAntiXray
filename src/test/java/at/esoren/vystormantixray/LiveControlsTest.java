package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.lang.Lang;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.platform.Sender;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LiveControlsTest {
    private final JavaPlugin owner = mock(JavaPlugin.class);
    private final FullMode plugin = spy(new FullMode(owner));
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);
    private final Lang lang = mock(Lang.class);
    private final Engine engine = mock(Engine.class);
    private final UUID id = UUID.randomUUID(), worldId = UUID.randomUUID();
    private final Viewer viewer = new Viewer(id, "Alex", player, worldId, 0, 1, packet -> {});

    private void inject(String name, Object value) throws Exception {
        var field = FullMode.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }

    @BeforeEach void setup() throws Exception {
        inject("engine", engine);
        inject("lang", lang);
        when(owner.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(owner.getName()).thenReturn("AntiXray");
        when(world.getUID()).thenReturn(worldId);
        when(world.getName()).thenReturn("survival");
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 4, 0));
        plugin.viewers.put(id, viewer);
    }

    @Test void refreshBudgetSurvivesToggleAndSkipsForgottenChunks() throws Exception {
        var sender = mock(Sender.class);
        inject("sender", sender);
        for (int x = 20; x >= 0; x--) viewer.heldChunks.add(ViewerState.key(x, 0));
        assertEquals(21, plugin.resend(viewer, player));
        plugin.refreshChunks();
        var ordered = inOrder(sender);
        for (int x = 0; x < 16; x++) ordered.verify(sender).resend(viewer, world, x, 0);
        verify(sender, times(16)).resend(any(), any(), anyInt(), anyInt());
        viewer.heldChunks.remove(ViewerState.key(17, 0));
        plugin.refreshChunks();
        verify(sender, never()).resend(viewer, world, 17, 0);
        verify(sender).resend(viewer, world, 20, 0);
    }

    @Test void failedHookUsesScopeAndLocalizedDisconnect() {
        var config = new YamlConfiguration();
        config.set("protection.enabled", true);
        config.set("protection.excluded-worlds", List.of("lobby"));
        plugin.settings = Settings.read(config);
        when(world.getName()).thenReturn("lobby");
        plugin.notTappedByCore(player, "encoder unavailable");
        verify(player, never()).kickPlayer(any());
        when(world.getName()).thenReturn("survival");
        when(lang.plain(player, "filter-disconnect")).thenReturn("reconnect");
        plugin.notTappedByCore(player, "encoder unavailable");
        verify(player).kickPlayer("reconnect");
    }

    @Test void enablingSeeRemembersBeforeChangingViewAndRenewLeavesChunksAlone() {
        doNothing().when(plugin).apply(viewer);
        assertTrue(plugin.seeOn(viewer, "Alex"));
        var order = inOrder(engine, plugin);
        order.verify(engine).rememberAll(viewer);
        order.verify(plugin).apply(viewer);
        when(player.hasPermission(FullMode.SEE)).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayerExact("Alex")).thenReturn(player);
            plugin.see(player, "renew", null);
            verify(lang).send(player, "see.on", "minutes", 30);
            verify(lang, never()).send(player, "see.off");
        }
        verify(plugin, times(1)).apply(viewer);
    }

    @Test void quietRemindersRepeatOnlyAtExpiry() {
        long now = System.currentTimeMillis();
        plugin.see.switchOn(id, "Alex", "staff", now);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            plugin.seeTick();
            plugin.seeTick();
            verify(lang, times(1)).actionBar(player, "see.reminder", "minutes", 30);
        }
    }

    @Test void allBlastBlocksEventuallyReceiveTheNormalVisibilityCheck() {
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < 131; i++) {
            Block block = mock(Block.class);
            when(block.getWorld()).thenReturn(world);
            blocks.add(block);
        }
        WorldMasks masks = mock(WorldMasks.class);
        when(engine.protectedWorld(worldId)).thenReturn(masks);
        doNothing().when(plugin).edited(any(Block.class));
        doNothing().when(plugin).dig(any(), anyList(), anyBoolean());
        plugin.exploded(world, blocks);
        verify(plugin).dig(world, blocks.subList(0, 64), false);
        verify(plugin, times(1)).dig(any(), anyList(), anyBoolean());
        plugin.processBlastBatch();
        plugin.processBlastBatch();
        verify(plugin).dig(world, blocks.subList(64, 128), false);
        verify(plugin).dig(world, blocks.subList(128, 131), false);
    }

    @Test void setupAcknowledgmentSuppressesTheSameReasonOnTheNextLogin() {
        when(owner.namespace()).thenReturn("antixray");
        var data = mock(org.bukkit.persistence.PersistentDataContainer.class);
        when(player.getPersistentDataContainer()).thenReturn(data);
        when(player.hasPermission(FullMode.ADMIN)).thenReturn(true);
        var key = new org.bukkit.NamespacedKey(owner, "setup-notice");
        var type = org.bukkit.persistence.PersistentDataType.STRING;
        plugin.hint(player);
        verify(data).set(key, type, "disabled");
        when(data.get(key, type)).thenReturn("disabled");
        plugin.hint(player);
        verify(lang, times(1)).send(player, "hint-off", "world", "survival");
    }

    @Test void conflictNamesIncludeThePluginAndPaperWorld() {
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        var other = mock(org.bukkit.plugin.Plugin.class);
        when(other.isEnabled()).thenReturn(true);
        when(manager.getPlugin("Orebfuscator")).thenReturn(other);
        doReturn("ChunkPacketBlockControllerAntiXray").when(plugin).paperAntiXray(world);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
            var conflicts = Compat.conflicts(plugin);
            assertTrue(conflicts.contains("Orebfuscator"));
            assertTrue(conflicts.contains("Paper anticheat.anti-xray (survival)"));
        }
    }

    @Test void prepareUsesSelectedWorldSpawnAndPreservesRunningJob() throws Exception {
        var api = mock(API.class, RETURNS_DEEP_STUBS);
        inject("core", api);
        var config = new YamlConfiguration();
        config.set("protection.worlds", List.of("survival"));
        plugin.settings = Settings.read(config);
        World lobby = mock(World.class);
        when(lobby.getName()).thenReturn("lobby");
        when(world.getSpawnLocation()).thenReturn(new Location(world, 41, 63, -309));
        var prep = api.survey().precompute();
        when(prep.job(world)).thenReturn(java.util.Optional.empty());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(lobby, world));
            plugin.prepare(player, 720);
            verify(prep).start(eq(world), eq(41), eq(-309), eq(720), any());
            verify(prep, never()).job(lobby);
            var active = mock(Vystorm.vystorm_core.survey.SurveyJob.class, RETURNS_DEEP_STUBS);
            when(active.progress().state()).thenReturn(Vystorm.vystorm_core.survey.SurveyJob.State.RUNNING);
            when(prep.job(world)).thenReturn(java.util.Optional.of(active));
            plugin.prepare(player, 720);
            verify(prep, times(1)).start(any(), anyInt(), anyInt(), anyInt(), any());
        }
    }
}
