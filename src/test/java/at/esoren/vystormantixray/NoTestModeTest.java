package at.esoren.vystormantixray;

import at.esoren.vystormantixray.command.AdminCommands;
import at.esoren.vystormantixray.command.AntiXrayCommand;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.commands.CommandRegistration;
import Vystorm.vystorm_core.commands.CommandTesting;
import Vystorm.vystorm_core.lang.Lang;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

/** 0.2.1: the test mode is gone; its command answers like any unknown subcommand, an old config still loads. */
class NoTestModeTest {
    private final List<String> chat = new ArrayList<>();

    private static String resource(String path) throws Exception {
        try (var in = NoTestModeTest.class.getResourceAsStream("/" + path)) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    }

    private CommandRegistration registration(AdminCommands plugin) throws Exception {
        Plugin owner = mock(Plugin.class);
        when(owner.isEnabled()).thenReturn(true);
        when(owner.getName()).thenReturn("VystormAntiXray");
        Map<String, String> files = new HashMap<>();
        for (String code : LangTest.LANGS) files.put(code, resource("lang/" + code + ".yml"));
        Lang lang = Lang.create("VystormAntiXray", files);
        return CommandTesting.detached(owner, lang, AntiXrayCommand.spec(plugin));
    }

    private ConsoleCommandSender console() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        when(console.hasPermission(anyString())).thenReturn(true);
        when(console.getName()).thenReturn("CONSOLE");
        doAnswer(i -> { chat.add(PlainTextComponentSerializer.plainText().serialize((Component) i.getArgument(0))); return null; })
                .when(console).sendMessage(any(Component.class));
        doAnswer(i -> { chat.add(i.getArgument(0)); return null; }).when(console).sendMessage(anyString());
        return console;
    }

    @Test
    void theRemovedTestCommandAnswersUnknownSubcommand_andTheKeptOnesStillRoute() throws Exception {
        AdminCommands plugin = mock(AdminCommands.class);
        CommandRegistration r = registration(plugin);
        ConsoleCommandSender console = console();
        for (String[] args : List.of(new String[] {"test", "Steve"}, new String[] {"test", "Steve", "on"}, new String[] {"test"})) {
            chat.clear();
            r.execute(console, "antixray", args);
            assertTrue(chat.stream().anyMatch(l -> l.contains("Unknown subcommand") && l.contains("test")), "answer to " + String.join(" ", args) + ": " + chat);
        }
        verifyNoInteractions(plugin);
        assertFalse(r.suggest(console, "antixray", new String[] {""}).contains("test"), "not suggested any more");
        assertTrue(r.suggest(console, "antixray", new String[] {""}).containsAll(List.of("status", "see", "reveal-all", "reset", "forget")));

        r.execute(console, "antixray", new String[] {"status"});
        verify(plugin).status(console);
        r.execute(console, "antixray", new String[] {"prepare", "720"});
        verify(plugin).prepare(console, 720);
        r.execute(console, "antixray", new String[] {"see", "Steve", "renew"});
        verify(plugin).see(console, "Steve", "renew");
        r.execute(console, "antixray", new String[] {"reset", "Steve"});
        verify(plugin).reset(console, "Steve");
        r.execute(console, "antixray", new String[] {"forget", "all"});
        verify(plugin).forget(console, "all");
        r.execute(console, "antixray", new String[] {"forget", "all", "confirm"});
        verify(plugin, times(2)).forget(console, "all");
        assertTrue(r.suggest(console, "antixray", new String[] {"world", "world", ""}).containsAll(List.of("on", "off")));
        r.execute(console, "antixray", new String[] {"see", "Steve", "on"});
        verify(plugin).see(console, "Steve", "on");
        r.execute(console, "antixray", new String[] {"reveal-all", "Alex"});
        verify(plugin, never()).revealWarning(console, "Alex");
        verify(plugin).revealAll(console, "Alex");
        r.execute(console, "antixray", new String[] {"reveal-all", "Alex", "confirm"});
        verify(plugin, times(2)).revealAll(console, "Alex");
        assertTrue(r.suggest(console, "antixray", new String[] {"forget", "all", "c"}).contains("confirm"));
        r.execute(console, "antixray", new String[] {"help", "forget"});
        assertTrue(chat.stream().anyMatch(line -> line.contains("forget all confirm")), chat.toString());
    }

    @Test
    void suggestionsFollowTheTargetPermissionAndIncludeKnownOfflinePlayers() throws Exception {
        var plugin = spy(new FullMode(null));
        var api = mock(Vystorm.vystorm_core.API.class, RETURNS_DEEP_STUBS);
        var field = FullMode.class.getDeclaredField("core");
        field.setAccessible(true);
        field.set(plugin, api);
        var staff = mock(org.bukkit.entity.Player.class);
        var alex = mock(org.bukkit.entity.Player.class);
        var world = mock(org.bukkit.World.class);
        when(world.getName()).thenReturn("nether");
        when(staff.getName()).thenReturn("Staff");
        when(alex.getName()).thenReturn("Alex");
        when(staff.canSee(any())).thenReturn(true);
        when(staff.hasPermission(FullMode.SEE)).thenReturn(true);
        var known = new Vystorm.vystorm_core.knownplayers.KnownPlayer(java.util.UUID.randomUUID(), "Former", 0, 0, java.util.Optional.empty());
        when(api.data().knownPlayers().search("", 100)).thenReturn(List.of(known));
        var commands = registration(new AdminCommands(plugin));
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class)) {
            bukkit.when(org.bukkit.Bukkit::getOnlinePlayers).thenReturn(List.of(staff, alex));
            bukkit.when(org.bukkit.Bukkit::getWorlds).thenReturn(List.of(world));
            var choices = commands.suggest(staff, "antixray", new String[]{"see", ""});
            assertTrue(choices.containsAll(List.of("Staff", "on", "off")), choices.toString());
            assertFalse(choices.contains("Alex"));
            when(staff.hasPermission(FullMode.SEE)).thenReturn(false);
            when(staff.hasPermission(FullMode.ADMIN)).thenReturn(true);
            choices = commands.suggest(staff, "antixray", new String[]{"see", ""});
            assertTrue(choices.contains("Alex"));
            assertFalse(choices.contains("Staff"));
            assertTrue(commands.suggest(staff, "antixray", new String[]{"see", "Alex", ""}).containsAll(List.of("on", "off")));
            assertTrue(commands.suggest(staff, "antixray", new String[]{"world", ""}).contains("nether"));
            assertTrue(commands.suggest(staff, "antixray", new String[]{"forget", ""}).containsAll(List.of("all", "Alex", "Former")));
        }
    }

    @Test
    void anOldConfigLoadsWithTheSameSettings() throws Exception {
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(resource("config-0.2.0.yml"));
        YamlConfiguration now = new YamlConfiguration();
        now.loadFromString(resource("config.yml"));
        assertEquals(1000, Settings.read(old).holdMillis());
        assertEquals(0, Settings.read(now).holdMillis());
        now.set("hold-millis", 1000);
        now.set("protection.excluded-worlds", null);
        now.set("see.reminder-seconds", null);
        now.set("protection.enabled", false); // ships ON since 0.5.1; an old config keeps its own OFF
        assertFalse(Settings.read(old).protection(), "read alone, an old enabled: false is off (DefaultOnMigration switches it on once at start)");
        assertEquals(Settings.read(now), Settings.read(old), "0.2.0's config gives the same settings");
        assertEquals(now.getKeys(true), old.getKeys(true), "test mode never had a key: nothing to ignore or migrate");
        old.set("protection.enabled", true);
        assertTrue(Settings.read(old).protection());
    }

    @Test
    void noTestModeTextIsLeftInAnyLanguage() throws Exception {
        for (String code : LangTest.LANGS) {
            YamlConfiguration c = LangTest.load(code);
            for (String k : List.of("test-on", "test-off", "status.test-only", "menu.test", "menu.test-row", "menu.chest-test-on", "menu.chest-test-off",
                    "menu.players-in-test", "menu.players-test", "menu.players-test-desc", "commands.antixray.sub.test"))
                assertFalse(c.contains(k), code + " still has " + k);
            assertFalse(c.getString("hint-off").contains("/antixray test"), code);
            assertFalse(c.getString("status.players").contains("{test}"), code);
        }
    }
}
