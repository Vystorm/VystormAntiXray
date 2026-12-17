package at.esoren.vystormantixray.see;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** /antixray see: the personal switch to the real world (never saved, ends by itself). */
class SeeTogglesTest {
    static final UUID ALEX = UUID.nameUUIDFromBytes("Alex".getBytes()), BEA = UUID.nameUUIDFromBytes("Bea".getBytes());
    static final long MIN = 60_000L, T0 = 5_000_000L;

    @Test
    void givenSeeSwitchedOn_thenItIsListedWithTheMinutesLeft_andOffRemovesIt() {
        SeeToggles s = new SeeToggles();
        assertEquals("-", s.names(T0, 30));
        assertTrue(s.switchOn(ALEX, "Alex", "Alex", T0));
        assertFalse(s.switchOn(ALEX, "Alex", "Alex", T0 + 1), "already on");
        assertTrue(s.has(ALEX));
        assertEquals(30, s.minutesLeft(ALEX, T0, 30));
        assertEquals(20, s.minutesLeft(ALEX, T0 + 10 * MIN, 30));
        assertEquals(1, s.minutesLeft(ALEX, T0 + 29 * MIN + 1, 30), "rounded up");
        assertEquals(-1, s.minutesLeft(ALEX, T0, 0), "no limit");
        assertEquals(-1, s.minutesLeft(BEA, T0, 30), "not on");
        assertEquals("Alex (20 min)", s.names(T0 + 10 * MIN, 30));
        assertEquals("Alex", s.names(T0, 0), "no limit: names only");
        s.switchOn(BEA, "Bea", "CONSOLE", T0);
        assertEquals("Alex (30 min), Bea (30 min)", s.names(T0, 30), "everyone who has it on, sorted");
        SeeToggles.On off = s.switchOff(ALEX);
        assertNotNull(off);
        assertEquals("Alex", off.name());
        assertNull(s.switchOff(ALEX), "already off");
        assertFalse(s.has(ALEX));
        assertEquals("Bea (30 min)", s.names(T0, 30));
    }

    @Test
    void givenTheTimeLimit_thenSeeSwitchesItselfOff_andZeroMeansNoLimit() {
        SeeToggles s = new SeeToggles();
        s.switchOn(ALEX, "Alex", "Alex", T0);
        s.switchOn(BEA, "Bea", "Bea", T0 + 10 * MIN);
        assertTrue(s.expire(T0 + 29 * MIN, 30).isEmpty());
        assertTrue(s.expire(T0 + 300 * MIN, 0).isEmpty(), "0 = no limit");
        List<SeeToggles.On> gone = s.expire(T0 + 30 * MIN, 30);
        assertEquals(List.of("Alex"), gone.stream().map(SeeToggles.On::name).toList());
        assertFalse(s.has(ALEX));
        assertTrue(s.has(BEA));
        assertEquals(List.of("Bea"), s.expire(T0 + 40 * MIN, 30).stream().map(SeeToggles.On::name).toList());
        assertEquals(0, s.size());
    }

    @Test
    void givenAQuitOrARestart_thenSeeIsOff_andNothingWasSaved() throws Exception {
        SeeToggles s = new SeeToggles();
        s.switchOn(ALEX, "Alex", "Alex", T0);
        assertNotNull(s.switchOff(ALEX), "the quit handler switches it off");
        s.switchOn(ALEX, "Alex", "Alex", T0);
        // a restart: the plugin starts with a new, empty set and the same config.yml; see never writes to the config
        YamlConfiguration config = new YamlConfiguration();
        try (var in = getClass().getResourceAsStream("/config.yml")) { config.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8)); }
        String before = config.saveToString();
        SeeToggles afterRestart = new SeeToggles();
        assertFalse(afterRestart.has(ALEX));
        assertEquals(0, afterRestart.size());
        assertEquals(before, config.saveToString());
        assertFalse(config.contains("see.players"), "no list of players in the config");
        assertEquals(List.of("max-minutes", "reminder-seconds"), List.copyOf(config.getConfigurationSection("see").getKeys(false)), "only timing settings persist");
    }

    @Test
    void givenTheCommandArguments_thenTheTargetAndTheStateAreRead() {
        // /antixray see            -> toggle myself
        assertEquals(new SeeToggles.Target("Alex", null, false), SeeToggles.target(null, null, "Alex"));
        // /antixray see on|off     -> myself
        assertEquals(new SeeToggles.Target("Alex", true, false), SeeToggles.target("on", null, "Alex"));
        assertEquals(new SeeToggles.Target("Alex", false, false), SeeToggles.target("OFF", null, "Alex"));
        // /antixray see Bea [on|off] -> another player
        assertEquals(new SeeToggles.Target("Bea", null, true), SeeToggles.target("Bea", null, "Alex"));
        assertEquals(new SeeToggles.Target("Bea", false, true), SeeToggles.target("Bea", "off", "Alex"));
        assertEquals(new SeeToggles.Target("alex", true, false), SeeToggles.target("alex", "on", "Alex"), "his own name is himself");
        // from the console every target is another player; without a name there is no target
        assertEquals(new SeeToggles.Target("Bea", true, true), SeeToggles.target("Bea", "on", null));
        assertNull(SeeToggles.target(null, null, null));
        assertNull(SeeToggles.target("on", null, null));
    }

    @Test
    void givenAnotherPlayerAsTarget_thenOnlyTheConsoleOrAnAdminMaySwitchIt() {
        SeeToggles.Target self = SeeToggles.target(null, null, "Alex"), other = SeeToggles.target("Bea", null, "Alex");
        assertTrue(SeeToggles.allowed(self, false, false), "his own switch needs only the see permission (checked by the command)");
        assertFalse(SeeToggles.allowed(other, false, false));
        assertTrue(SeeToggles.allowed(other, false, true), "an admin");
        assertTrue(SeeToggles.allowed(SeeToggles.target("Bea", "on", null), true, false), "the console");
        SeeToggles s = new SeeToggles();
        s.switchOn(BEA, "Bea", "CONSOLE", T0);
        assertEquals("CONSOLE", s.get(BEA).by(), "who switched it is kept for the log");
    }
}
