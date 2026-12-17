package at.esoren.vystormantixray.see;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /antixray see} at runtime: switching the real world on and off for one player, the time limit and the action
 * bar reminder, each logged with who and when. The rules live in {@link SeeToggles}. Server thread only.
 * Internal, not API.
 */
public final class SeeService {
    private final FullMode plugin;

    public SeeService(FullMode plugin) { this.plugin = plugin; }

    /** /antixray see [player] [on|off]: the real world for one player, until off, quit, restart or the time limit. */
    public void see(CommandSender s, String first, String second) {
        if (plugin.refuse(s)) return;
        var lang = plugin.lang();
        SeeToggles see = plugin.seeToggles();
        boolean renew = "renew".equalsIgnoreCase(second) || (second == null && "renew".equalsIgnoreCase(first));
        if (renew) {
            if (second == null) { first = "on"; }
            else second = "on";
        }
        if (second != null && !SeeToggles.isState(second)) { lang.send(s, "see-usage"); return; }
        boolean console = !(s instanceof Player);
        SeeToggles.Target t = SeeToggles.target(first, second, console ? null : s.getName());
        if (t == null) { lang.send(s, "see.needs-player"); return; }
        if (!t.other() && !s.hasPermission(FullMode.SEE)) { lang.send(s, "self-denied"); return; }
        if (!SeeToggles.allowed(t, console, s.hasPermission(FullMode.ADMIN))) { lang.send(s, "see.others-need-admin"); return; }
        Viewer v = viewerNamed(t.name());
        if (v == null) { lang.send(s, "unknown-player", "player", t.name()); return; }
        boolean on = t.state() == null ? !see.has(v.id) : t.state();
        if (renew) {
            if (!see.has(v.id)) { lang.send(s, "see.already-off", "player", v.name); return; }
            if (plugin.settings().seeMaxMinutes() == 0) { lang.send(s, "see.already-on", "player", v.name); return; }
            see.renew(v.id, s.getName(), System.currentTimeMillis());
            plugin.owner().getLogger().info("Anti-xray: " + s.getName() + " renewed See for " + v.name + " at " + when(System.currentTimeMillis()));
            reminders.remove(v.id);
        } else if (on) {
            if (!seeOn(v, s.getName())) { lang.send(s, "see.already-on", "player", v.name); return; }
        } else if (!seeOff(v.id, "switched off by " + s.getName())) { lang.send(s, "see.already-off", "player", v.name); return; }
        int max = plugin.settings().seeMaxMinutes();
        if (on) {
            if (t.other()) lang.send(s, max > 0 ? "see.on-other" : "see.on-other-no-limit", "player", v.name, "minutes", max);
            if (v.player != null) {
                lang.send(v.player, max > 0 ? "see.on" : "see.on-no-limit", "minutes", max);
                long now = System.currentTimeMillis();
                reminders.put(v.id, now);
                lang.actionBar(v.player, max > 0 ? "see.reminder" : "see.reminder-no-limit", "minutes", max);
            }
        } else {
            if (t.other()) lang.send(s, "see.off-other", "player", v.name);
            if (v.player != null) lang.send(v.player, "see.off");
        }
    }

    /** /antixray for a player with only the see permission: his own state. */
    public void seeState(CommandSender s) {
        SeeToggles see = plugin.seeToggles();
        if (s instanceof Player p && see.has(p.getUniqueId())) {
            int left = see.minutesLeft(p.getUniqueId(), System.currentTimeMillis(), plugin.settings().seeMaxMinutes());
            plugin.lang().send(s, left < 0 ? "see.state-on-no-limit" : "see.state-on", "minutes", left);
        } else plugin.lang().send(s, "see.state-off");
    }

    /** The viewer of an online player by exact name, or null. */
    private Viewer viewerNamed(String name) {
        Player p = Bukkit.getPlayerExact(name);
        return p == null ? null : plugin.viewers().get(p.getUniqueId());
    }

    /** False when it was on already. Logs who switched it, when, and for how long. */
    public boolean seeOn(Viewer v, String by) {
        long now = System.currentTimeMillis();
        if (!plugin.seeToggles().switchOn(v.id, v.name, by, now)) return false;
        if (plugin.engine() != null) plugin.engine().rememberAll(v);
        int max = plugin.settings().seeMaxMinutes();
        plugin.owner().getLogger().info("Anti-xray: real world ON for " + v.name + " (/antixray see by " + by + " at " + when(now) + "; ends "
                + (max > 0 ? "after " + max + " minutes, " : "") + "when switched off, on quit or on restart).");
        plugin.apply(v);
        return true;
    }

    /** False when it was off. Masks the viewer again at once (his chunks are sent again). */
    public boolean seeOff(UUID id, String why) {
        SeeToggles.On o = plugin.seeToggles().switchOff(id);
        if (o == null) return false;
        ended(o, why);
        return true;
    }

    /** Logs the end of a see switch and masks the viewer again. */
    private void ended(SeeToggles.On o, String why) {
        UUID id = o.id();
        reminders.remove(id);
        long now = System.currentTimeMillis();
        plugin.owner().getLogger().info("Anti-xray: real world OFF for " + o.name() + " (" + why + " at " + when(now) + ", was on for "
                + Math.max(0, (now - o.since()) / 60_000) + " min).");
        Viewer v = plugin.viewers().get(id);
        if (v != null && plugin.owner().isEnabled()) plugin.apply(v);
    }

    static String when(long millis) {
        return java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    /** Every two seconds: the time limit, and the action bar reminder for everyone who has see on. */
    private final Map<UUID, Long> reminders = new ConcurrentHashMap<>();
    public void seeTick() {
        SeeToggles see = plugin.seeToggles();
        var lang = plugin.lang();
        long now = System.currentTimeMillis();
        int max = plugin.settings().seeMaxMinutes();
        for (SeeToggles.On o : see.expire(now, max)) {
            ended(o, "time limit of " + max + " minutes");
            Player p = Bukkit.getPlayer(o.id());
            if (p != null) lang.send(p, "see.expired", "minutes", max);
        }
        for (SeeToggles.On o : see.all()) {
            Player p = Bukkit.getPlayer(o.id());
            if (p == null) continue;
            int left = see.minutesLeft(o.id(), now, max);
            Long last = reminders.get(o.id());
            long interval = plugin.settings().reminderSeconds() * 1000L;
            long warning = o.since() + max * 60_000L - 60_000L;
            if (last != null && !(left == 1 && last < warning) && (interval == 0 || now - last < interval)) continue;
            reminders.put(o.id(), now);
            lang.actionBar(p, left < 0 ? "see.reminder-no-limit" : "see.reminder", "minutes", left);
        }
    }
}
