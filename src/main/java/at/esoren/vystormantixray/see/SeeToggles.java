package at.esoren.vystormantixray.see;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /antixray see}: the personal switch to the real world. Lives only in memory, so a restart ends it; the plugin
 * also ends it on quit and after {@code see.max-minutes}. Plain class so the rules are tested without a server.
 * Any thread (concurrent map). Internal, not API.
 */
public final class SeeToggles {
    /** One player who switched see on: since when and who switched it (a player name or CONSOLE). */
    public record On(UUID id, String name, String by, long since) {}

    /** What {@code /antixray see [player] [on|off]} names: the player, the wanted state (null = toggle), another player or not. */
    public record Target(String name, Boolean state, boolean other) {}

    private final Map<UUID, On> on = new ConcurrentHashMap<>();

    public boolean has(UUID id) { return on.containsKey(id); }

    public On get(UUID id) { return on.get(id); }

    public int size() { return on.size(); }

    public Collection<On> all() { return List.copyOf(on.values()); }

    /** False when it was already on. */
    public boolean switchOn(UUID id, String name, String by, long now) { return on.putIfAbsent(id, new On(id, name, by, now)) == null; }

    public boolean renew(UUID id, String by, long now) {
        return on.computeIfPresent(id, (key, old) -> new On(id, old.name(), by, now)) != null;
    }

    /** What was on, or null when it was off. */
    public On switchOff(UUID id) { return on.remove(id); }

    /** Removes and returns everyone whose time is up (none when {@code maxMinutes} is 0). */
    public List<On> expire(long now, int maxMinutes) {
        List<On> gone = new ArrayList<>();
        if (maxMinutes <= 0) return gone;
        for (On o : List.copyOf(on.values()))
            if (now - o.since() >= maxMinutes * 60_000L && on.remove(o.id(), o)) gone.add(o);
        gone.sort(Comparator.comparing(On::name, String.CASE_INSENSITIVE_ORDER));
        return gone;
    }

    /** Whole minutes left, rounded up; -1 without a limit or when it is off. */
    public int minutesLeft(UUID id, long now, int maxMinutes) {
        On o = on.get(id);
        if (o == null || maxMinutes <= 0) return -1;
        long left = maxMinutes * 60_000L - (now - o.since());
        return (int) Math.max(0, (left + 59_999) / 60_000);
    }

    /** "Alex (12 min), Bea (30 min)", names only without a limit, "-" when nobody has it on. */
    public String names(long now, int maxMinutes) {
        List<On> list = new ArrayList<>(on.values());
        if (list.isEmpty()) return "-";
        list.sort(Comparator.comparing(On::name, String.CASE_INSENSITIVE_ORDER));
        List<String> out = new ArrayList<>();
        for (On o : list) out.add(maxMinutes <= 0 ? o.name() : o.name() + " (" + minutesLeft(o.id(), now, maxMinutes) + " min)");
        return String.join(", ", out);
    }

    /**
     * Reads {@code /antixray see [player] [on|off]}. {@code self} is the sender's name, null for the console. A lone
     * "on" or "off" is the state for the sender himself. Null when the console names nobody.
     */
    public static Target target(String first, String second, String self) {
        if (first == null || (second == null && isState(first))) {
            if (self == null) return null;
            return new Target(self, first == null ? null : on(first), false);
        }
        return new Target(first, second == null ? null : on(second), self == null || !first.equalsIgnoreCase(self));
    }

    /** Another player's switch needs the console or the admin permission. */
    public static boolean allowed(Target t, boolean console, boolean admin) { return !t.other() || console || admin; }

    public static boolean isState(String s) { String l = s.toLowerCase(Locale.ROOT); return l.equals("on") || l.equals("off"); }

    private static boolean on(String s) { return !s.equalsIgnoreCase("off"); }
}
