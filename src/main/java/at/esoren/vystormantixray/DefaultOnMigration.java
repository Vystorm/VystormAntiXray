package at.esoren.vystormantixray;

import org.bukkit.configuration.ConfigurationSection;

/**
 * 0.5.1: the anti-xray is on by default (owner rule: features on by default). Servers that updated from an older
 * version still have {@code protection.enabled: false} from the old default, so the switch is set to true once, and a
 * marker remembers it: a later {@code /antixray off} (or the key set to false again) stays off.
 */
final class DefaultOnMigration {

    /** Marker key; present once the one-time switch-on ran. */
    static final String MARKER = "migrations.protection-on-0-5-1";

    private DefaultOnMigration() {
    }

    /**
     * Runs once per config.
     *
     * @return true when the config was changed and has to be saved
     */
    static boolean apply(ConfigurationSection config) {
        if (config.getBoolean(MARKER, false)) return false;
        config.set(Feature.PROTECTION.path, true);
        config.set(MARKER, true);
        return true;
    }

    /** True when the file is missing or parses as YAML; a broken file must never be rewritten from defaults. */
    static boolean readable(java.io.File file) {
        if (!file.isFile()) return true;
        try {
            new org.bukkit.configuration.file.YamlConfiguration().load(file);
            return true;
        } catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException | RuntimeException broken) {
            return false;
        }
    }

    /** Keeps the admin's file as it was before the one-time change (only the first time). */
    static void keepCopy(java.io.File file) {
        if (!file.isFile()) return;
        java.io.File copy = new java.io.File(file.getParentFile(), file.getName() + ".before-0.5.1");
        if (copy.exists()) return;
        try {
            java.nio.file.Files.copy(file.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        } catch (java.io.IOException ignored) {
            // the copy is a courtesy; the change itself is one key and the marker
        }
    }
}
