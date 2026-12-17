package at.esoren.vystormantixray;

import at.esoren.vystormantixray.see.SeeToggles;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.junit.jupiter.api.Test;

class MaskRuleTest {
    static final long NOW = 1_000_000L;

    @Test
    void givenTheMasterSwitchOff_thenNobodyIsMasked() {
        assertFalse(MaskRule.masked(true, true, false, false), "switch off: the normal world for everyone");
    }

    @Test
    void givenTheMasterSwitchOn_thenEveryoneIsMasked_unlessHeSwitchedSeeOn() {
        assertTrue(MaskRule.masked(true, true, true, false));
        assertFalse(MaskRule.masked(true, true, true, true), "see on: the real world");
    }

    @Test
    void givenAnUnprotectedWorldOrABrokenPlugin_thenNeverMasked() {
        assertFalse(MaskRule.masked(true, false, true, false), "world not in the list");
        assertFalse(MaskRule.masked(false, true, true, false), "self-test failed or switched itself off");
    }

    /** An op in spectator mode who holds every permission, including the two nodes that exempted players in 0.1.0. */
    static Player op(String name) {
        Player p = mock(Player.class);
        UUID id = UUID.nameUUIDFromBytes(name.getBytes());
        when(p.getUniqueId()).thenReturn(id);
        when(p.getName()).thenReturn(name);
        when(p.isOp()).thenReturn(true);
        when(p.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(p.hasPermission(anyString())).thenReturn(true);
        when(p.hasPermission(any(Permission.class))).thenReturn(true);
        when(p.isPermissionSet(anyString())).thenReturn(true);
        return p;
    }

    @Test
    void givenAnOpInSpectatorWithTheOldBypassAndSpectatorPermissions_withoutSee_thenHeIsMasked() {
        Player admin = op("Admin");
        assertTrue(admin.hasPermission("vystormantixray.bypass") && admin.hasPermission("vystormantixray.spectator"));
        clearInvocations(admin);
        SeeToggles see = new SeeToggles();
        assertTrue(MaskRule.masked(admin, true, true, see), "an op is masked like every player");
        assertFalse(MaskRule.masked(admin, true, false, see), "switch off: the normal world, as for everyone");
        verify(admin, never()).hasPermission(anyString());
        verify(admin, never()).hasPermission(any(Permission.class));
        verify(admin, never()).isOp();
        verify(admin, never()).getGameMode();
    }

    @Test
    void givenSeeOn_thenThatPlayerGetsTheRealWorld_andSwitchedOffHeIsMaskedAgain() {
        Player admin = op("Admin"), other = op("Other");
        SeeToggles see = new SeeToggles();
        see.switchOn(admin.getUniqueId(), "Admin", "Admin", NOW);
        assertFalse(MaskRule.masked(admin, true, true, see));
        assertTrue(MaskRule.masked(other, true, true, see), "only his own toggle counts");
        see.switchOff(admin.getUniqueId());
        assertTrue(MaskRule.masked(admin, true, true, see));
    }

    @Test
    void givenTheShippedConfig_thenProtectionIsOnAndEveryWorldIsListed() throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        try (var in = getClass().getResourceAsStream("/config.yml")) { c.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)); }
        Settings s = Settings.read(c);
        assertTrue(s.protection(), "ships ON since 0.5.1 (owner: features on by default)");
        assertTrue(s.protects("world") && s.protects("world_nether"), "empty list = every world");
        assertEquals(0, s.holdMillis());
        assertEquals(24, s.reveal().lead());
        assertEquals(30, s.seeMaxMinutes(), "see switches itself off after 30 minutes");
        assertEquals(30, Settings.DEFAULT.seeMaxMinutes());
        c.set("protection.worlds", List.of("World"));
        assertTrue(Settings.read(c).protects("world"));
        assertFalse(Settings.read(c).protects("world_nether"));
        c.set("hold-millis", 999999);
        assertEquals(3000, Settings.read(c).holdMillis(), "clamped");
        c.set("see.max-minutes", 0);
        assertEquals(0, Settings.read(c).seeMaxMinutes(), "0 = no limit");
        c.set("see.max-minutes", -5);
        assertEquals(0, Settings.read(c).seeMaxMinutes());
        c.set("see.max-minutes", 99999);
        assertEquals(1440, Settings.read(c).seeMaxMinutes(), "clamped to a day");
    }

    @Test
    void givenThePluginYml_thenSeeIsAnOpPermission_andNoNodeExemptsAnyone() throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        c.options().pathSeparator('/');
        try (var in = getClass().getResourceAsStream("/plugin.yml")) { c.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)); }
        assertEquals("op", c.getString("permissions/vystormantixray.see/default"));
        assertEquals("op", c.getString("permissions/vystormantixray.admin/default"));
        assertFalse(c.contains("permissions/vystormantixray.bypass"), "the old bypass node is gone");
        assertFalse(c.contains("permissions/vystormantixray.spectator"), "the old spectator node is gone");
    }
}
