package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class DefaultOnMigrationTest {

    @Test
    void givenAnOldConfigWithProtectionOff_whenMigrated_thenItIsOnOnceAndALaterOffStays() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("protection.enabled", false);

        assertTrue(DefaultOnMigration.apply(c), "first start of 0.5.1 changes the config");
        assertTrue(c.getBoolean("protection.enabled"));
        assertTrue(Settings.read(c).protection());

        c.set("protection.enabled", false); // /antixray off afterwards
        assertFalse(DefaultOnMigration.apply(c), "runs only once");
        assertFalse(Settings.read(c).protection(), "the owner's later off is kept");
    }

    @Test
    void givenAFreshConfig_whenMigrated_thenProtectionStaysOn() throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        try (var in = getClass().getResourceAsStream("/config.yml")) {
            c.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        DefaultOnMigration.apply(c);
        assertTrue(Settings.read(c).protection());
        assertTrue(c.getBoolean(DefaultOnMigration.MARKER));
    }

    @Test
    void givenABrokenConfigFile_thenItIsNotReadableAndMustNotBeRewritten(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path broken = dir.resolve("config.yml");
        java.nio.file.Files.writeString(broken, "protection:\n  enabled: false\n  worlds: [world\n   bad: : :\n");
        assertFalse(DefaultOnMigration.readable(broken.toFile()));

        java.nio.file.Path good = dir.resolve("good.yml");
        java.nio.file.Files.writeString(good, "protection:\n  enabled: false\n");
        assertTrue(DefaultOnMigration.readable(good.toFile()));
        assertTrue(DefaultOnMigration.readable(dir.resolve("missing.yml").toFile()), "no file yet: the default is written");
    }

    @Test
    void givenAConfigFile_whenKeepCopy_thenTheOriginalIsKeptOnce(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path file = dir.resolve("config.yml");
        java.nio.file.Files.writeString(file, "# admin text\nprotection:\n  enabled: false\n");
        DefaultOnMigration.keepCopy(file.toFile());
        java.nio.file.Path copy = dir.resolve("config.yml.before-0.5.1");
        assertEquals(java.nio.file.Files.readString(file), java.nio.file.Files.readString(copy));

        java.nio.file.Files.writeString(file, "changed\n");
        DefaultOnMigration.keepCopy(file.toFile());
        assertTrue(java.nio.file.Files.readString(copy).contains("# admin text"), "a second run does not overwrite the first copy");
    }
}
