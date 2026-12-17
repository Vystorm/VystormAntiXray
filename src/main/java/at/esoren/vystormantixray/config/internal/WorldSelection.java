package at.esoren.vystormantixray.config.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * The world list rule of {@code /antixray world <world> on|off} (pure, so it is tested without a server). Any thread.
 * Internal, not API.
 */
public final class WorldSelection {
    private WorldSelection() { }

    /**
     * The new value of {@code protection.worlds} after {@code /antixray world <world> on|off}. An empty list means every
     * world: switching one world on keeps "every world", switching one off turns it into "every loaded world but this
     * one"; a list that names every loaded world becomes empty again. Null when no world would be left protected.
     */
    public static List<String> worldsAfter(List<String> current, List<String> loaded, String world, boolean on) {
        if (current.isEmpty() && on) return List.of();
        List<String> list = new ArrayList<>(current.isEmpty() ? loaded : current);
        list.removeIf(n -> n.equalsIgnoreCase(world));
        if (on) list.add(world);
        if (list.isEmpty()) return null;
        boolean all = loaded.stream().allMatch(l -> list.stream().anyMatch(l::equalsIgnoreCase));
        return all ? List.of() : list;
    }
}
