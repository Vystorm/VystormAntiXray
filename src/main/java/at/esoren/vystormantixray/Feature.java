package at.esoren.vystormantixray;

import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The switches of the plugin with their keys in config.yml, listed in Core's {@code /vadmin features}. The protection
 * itself ships OFF: a server owner switches it on with {@code /antixray on} once the worlds are surveyed.
 */
enum Feature {
    /** Master switch: every player gets the masked world (ops and spectators too), except while his /antixray see is on. */
    PROTECTION("protection.enabled", false),
    /** Mobs, items and other players in hidden cells are not sent (players keep their tab list entry). */
    ENTITIES("entities.enabled", true),
    /** A player whose own surroundings would stay fake stone for more than a few seconds gets them revealed. */
    STUCK_CHECK("stuck-check.enabled", true),
    /** What a player had revealed stays revealed for him (after leaving the area, a relog, a restart). */
    SEEN_MEMORY("memory.enabled", true);

    final String path;
    final boolean defaultOn;

    Feature(String path, boolean defaultOn) {
        this.path = path;
        this.defaultOn = defaultOn;
    }

    String description() { return "switches." + name().toLowerCase(Locale.ROOT).replace('_', '-'); }

    String label() { return "switch-names." + name().toLowerCase(Locale.ROOT).replace('_', '-'); }

    boolean on(ConfigurationSection config) { return config == null ? defaultOn : config.getBoolean(path, defaultOn); }
}
