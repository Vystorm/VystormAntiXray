package at.esoren.vystormantixray.command;

import static at.esoren.vystormantixray.FullMode.ADMIN;
import static at.esoren.vystormantixray.FullMode.SEE;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Stats;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.platform.Platform;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * What the {@code /antixray} subcommands and the menus do: switching, the world list, repairs of one player, the
 * survey's precompute, the status and stats, and the routes to {@code see} and {@code forget}. Server thread only.
 * Internal, not API.
 */
public final class AdminCommands {
    private final FullMode plugin;

    public AdminCommands(FullMode plugin) { this.plugin = plugin; }

    /** Players enter their menu; the console gets diagnostics. */
    public void root(CommandSender s) { if (s instanceof Player p && (p.hasPermission(ADMIN) || p.hasPermission(SEE))) openMenu(p); else if (s.hasPermission(ADMIN)) status(s); }

    public void switchOn(CommandSender s) { if (plugin.refuse(s)) return; plugin.setProtection(true); plugin.lang().send(s, "protection-on"); }

    public void switchOff(CommandSender s) { plugin.setProtection(false); plugin.lang().send(s, "protection-off"); }

    public void openMenu(Player p) { plugin.openMenu(p); }

    /** /antixray see [player] [on|off] ({@link at.esoren.vystormantixray.see.SeeService}). */
    public void see(CommandSender s, String first, String second) { plugin.seeing().see(s, first, second); }

    /** /antixray forget <player|all> ({@link at.esoren.vystormantixray.memory.SeenService}). */
    public void forget(CommandSender s, String name) { plugin.memory().forget(s, name); }

    /** Forgets one player's seen memory (Players menu). */
    public void forgetPlayer(CommandSender s, UUID target, String name) { plugin.memory().forgetPlayer(s, target, name); }

    public void statsReport(CommandSender s) {
        s.sendMessage(plugin.stats().report());
        s.sendMessage(plugin.selfTest() + (plugin.offReason() == null ? "" : " / " + plugin.offReason()));
        if (plugin.corePath() != null) s.sendMessage(plugin.corePath().describe());
        for (World world : Bukkit.getWorlds()) s.sendMessage(world.getName() + ": " + plugin.paperAntiXray(world));
    }

    public List<String> seeSuggestions(CommandSender sender) {
        List<String> names = new ArrayList<>();
        if (sender instanceof Player && sender.hasPermission(SEE)) names.addAll(List.of("on", "off", "renew"));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (sender instanceof Player viewer && !viewer.canSee(p)) continue;
            if (p.equals(sender) ? sender.hasPermission(SEE) : sender.hasPermission(ADMIN)) names.add(p.getName());
        }
        return names;
    }

    public List<String> forgetSuggestions(String prefix) {
        var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        names.add("all");
        for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
        for (var p : plugin.core().data().knownPlayers().search(prefix, 100)) names.add(p.name());
        return List.copyOf(names);
    }

    /** /antixray forget all from a player without "confirm": the question first. */
    public void bulkWarning(CommandSender s) { plugin.lang().send(s, "bulk-confirm"); }

    public void revealWarning(CommandSender s, String name) {
        plugin.lang().send(s, "menu.players-reveal-question", "player", name);
        plugin.lang().send(s, "reveal-confirm", "player", name);
    }

    public void revealAll(CommandSender s, String name) {
        Player p = Bukkit.getPlayerExact(name);
        Viewer v = p == null ? null : plugin.viewers().get(p.getUniqueId());
        if (v == null) { plugin.lang().send(s, "unknown-player", "player", name); return; }
        v.revealAll = true;
        v.queue.clear();
        plugin.entityHider().showAll(v);
        v.state.clear();
        int n = plugin.resend(v, p);
        plugin.owner().getLogger().info("Anti-xray: everything revealed for " + p.getName() + " by " + s.getName() + " (" + n + " chunks sent again).");
        plugin.lang().send(s, "revealed-all", "player", p.getName(), "chunks", n);
    }

    public void reset(CommandSender s, String name) {
        if (plugin.refuse(s)) return;
        Player p = Bukkit.getPlayerExact(name);
        Viewer v = p == null ? null : plugin.viewers().get(p.getUniqueId());
        if (v == null) { plugin.lang().send(s, "unknown-player", "player", name); return; }
        v.revealAll = false;
        v.queue.clear();
        v.state.clear();
        v.lastEyeCell = Long.MIN_VALUE;
        v.masked = plugin.wantMasked(p);
        int n = plugin.resend(v, p);
        plugin.lang().send(s, "reset-done", "player", p.getName(), "chunks", n);
    }

    public void world(CommandSender s, String world, String state, boolean confirmed) {
        var lang = plugin.lang();
        if (!at.esoren.vystormantixray.see.SeeToggles.isState(state)) { lang.send(s, "world-usage"); return; }
        if (Bukkit.getWorld(world) == null) { lang.send(s, "unknown-world", "world", world); return; }
        boolean on = !state.equalsIgnoreCase("off");
        world = Bukkit.getWorld(world).getName();
        if (s instanceof Player && plugin.lastWorld(world, on) && !confirmed) { lang.send(s, "last-world", "world", world); return; }
        plugin.setWorld(world, on);
        if (plugin.refuse(s)) return;
        if (!plugin.settings().protection()) { lang.send(s, "status.switched-off"); return; }
        lang.send(s, on ? "world-on" : "world-off", "world", world);
    }

    public void prepare(CommandSender sender, int radius) {
        if (plugin.refuse(sender)) return;
        var lang = plugin.lang();
        var prep = plugin.core().survey().precompute();
        for (World world : Bukkit.getWorlds()) {
            if (!plugin.settings().protects(world.getName())) continue;
            var current = prep.job(world).map(job -> job.progress().state()).orElse(null);
            if (current != Vystorm.vystorm_core.survey.SurveyJob.State.RUNNING
                    && current != Vystorm.vystorm_core.survey.SurveyJob.State.PAUSED) {
                Location spawn = world.getSpawnLocation();
                prep.start(world, spawn.getBlockX(), spawn.getBlockZ(), radius,
                        Vystorm.vystorm_core.survey.JobOptions.defaults().withGenerate(false));
                lang.send(sender, "survey-start", "world", world.getName(), "x", spawn.getBlockX(),
                        "z", spawn.getBlockZ(), "radius", radius);
            }
            prep.job(world).ifPresent(job -> {
                var progress = job.progress();
                lang.send(sender, "survey-progress", "world", world.getName(), "done", progress.done(), "total", progress.total());
            });
        }
    }

    /** /antixray status. */
    public void status(CommandSender s) {
        for (String line : statusLines(s)) s.sendMessage(line);
    }

    public List<String> statusLines(CommandSender s) {
        var lang = plugin.lang();
        var settings = plugin.settings();
        var engine = plugin.engine();
        var stats = plugin.stats();
        var corePath = plugin.corePath();
        String offReason = plugin.offReason();
        List<String> out = new ArrayList<>();
        String state = offReason != null ? lang.plain(s, "status.off", "reason", plugin.diagnosis(s))
                : settings.protection() ? lang.plain(s, "status.on") : lang.plain(s, "status.switched-off");
        out.add(lang.plain(s, "status.title", "state", state));
        out.add(lang.plain(s, "status.selftest", "result", offReason != null ? plugin.diagnosis(s) : engine == null ? lang.plain(s, "selftest-pending") : "PASS", "platform", Platform.describe()));
        if (engine == null) return out;
        int masked = 0;
        for (Viewer v : plugin.viewers().values()) if (v.player != null && plugin.masked(v.player)) masked++;
        out.add(lang.plain(s, "status.players", "masked", masked, "online", plugin.viewers().size()));
        out.add(lang.plain(s, "status.see", "players", plugin.seeToggles().names(System.currentTimeMillis(), settings.seeMaxMinutes())));
        List<String> repairs = plugin.viewers().values().stream().filter(v -> v.revealAll).map(v -> v.name)
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        if (!repairs.isEmpty()) out.add(lang.plain(s, "repair-overrides", "players", String.join(", ", repairs)));
        var mem = engine.memory;
        if (mem == null) out.add(lang.plain(s, "status.memory-off"));
        else { int ch = 0; for (UUID id : mem.loaded()) ch += mem.chunks(id); out.add(lang.plain(s, "status.memory", "players", mem.players(), "chunks", ch, "hits", stats.get("chunksFromMemory"))); }
        long before = corePath != null ? corePath.bytesBefore() : stats.get("bytesBefore"), after = corePath != null ? corePath.bytesAfter() : stats.get("bytesAfter");
        Stats.Samples ns = stats.samples("chunkNanosNetty");
        String micros = corePath != null ? corePath.micros() : ns == null ? "-" : String.format(Locale.ROOT, "%.0f/%.0f", ns.percentile(.5) / 1e3, ns.percentile(.95) / 1e3);
        out.add(lang.plain(s, "status.chunks", "chunks", stats.get("chunksMasked"), "failClosed", stats.get("chunksFailClosed"),
                "held", stats.get("chunksHeld"), "timeouts", stats.get("holdTimeouts"),
                "saved", before == 0 ? "0 %" : String.format(Locale.ROOT, "%.0f %%", 100.0 * (before - after) / before),
                "micros", micros));
        double ms = plugin.cost().millisPerSecond();
        out.add(lang.plain(s, "status.cost", "ms", String.format(Locale.ROOT, "%.1f", ms),
                "share", String.format(Locale.ROOT, "%.2f %%", ms / 10.0),
                "perPlayer", masked == 0 ? "-" : String.format(Locale.ROOT, "%.2f", ms / masked)));
        out.add(lang.plain(s, "status.reveals", "pairs", stats.get("pairsQueued"), "cells", stats.get("revealCells"),
                "kb", stats.get("revealBytes") / 1024, "digs", stats.get("digReveals"), "rescues", stats.get("stuckRescues"),
                "corrections", stats.get("corrections")));
        var core = plugin.core();
        for (World w : Bukkit.getWorlds()) {
            core.survey().precompute().job(w).ifPresent(job -> {
                var progress = job.progress();
                out.add(lang.plain(s, "survey-progress", "world", w.getName(), "done", progress.done(), "total", progress.total()));
            });
            WorldMasks wm = engine.world(w.getUID());
            int loaded = w.getLoadedChunks().length;
            out.add(lang.plain(s, "status.world", "world", w.getName(), "state", lang.plain(s, plugin.offReason() == null && settings.protection() && settings.protects(w.getName()) ? "status.protected" : "status.unprotected"),
                    "surveyed", wm == null ? 0 : wm.size(), "loaded", loaded, "cells", core.survey().openCells().tracked(w),
                    "paper", lang.plain(s, plugin.paperState(w))));
        }
        String conflict = plugin.conflicts();
        if (!conflict.isEmpty()) out.add(lang.plain(s, "activation-conflict", "names", conflict));
        String compat = plugin.integrations(s);
        if (!compat.isEmpty()) out.add(lang.plain(s, "status.compat", "notes", compat));
        return out;
    }
}
