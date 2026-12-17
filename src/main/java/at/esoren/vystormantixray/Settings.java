package at.esoren.vystormantixray;

import at.esoren.vystormantixray.reveal.RevealSearch;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The values of config.yml, read once per (re)load; bad numbers are clamped to sane ranges. Immutable, any thread.
 * Internal, not API.
 */
public record Settings(boolean protection, Set<String> worlds, Set<String> exclusions, boolean entities, boolean stuckCheck, int holdMillis,
                RevealSearch.Settings reveal, int bytesPerTick, int stuckSeconds, int seeMaxMinutes, int reminderSeconds,
                boolean memory, int memoryMaxChunks, int memoryMaxDays) {

    static final Settings DEFAULT = new Settings(false, Set.of(), Set.of(), true, true, 0, RevealSearch.Settings.DEFAULT, 49152, 3, 30, 0, true, 4096, 30);

    static Settings read(ConfigurationSection c) {
        if (c == null) return DEFAULT;
        Set<String> worlds = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        List<String> list = c.getStringList("protection.worlds");
        for (String w : list) if (w != null && !w.isBlank()) worlds.add(w.trim());
        return new Settings(
                Feature.PROTECTION.on(c), Set.copyOf(worlds.stream().map(w -> w.toLowerCase(Locale.ROOT)).toList()),
                Set.copyOf(c.getStringList("protection.excluded-worlds").stream().map(w -> w.trim().toLowerCase(Locale.ROOT)).toList()),
                Feature.ENTITIES.on(c), Feature.STUCK_CHECK.on(c),
                clamp(c.getInt("hold-millis", 0), 0, 3000),
                new RevealSearch.Settings(c.getInt("reveal.lead", 24), c.getInt("reveal.sight-range", 48), c.getInt("reveal.rays", 384), c.getInt("reveal.reach", 3)),
                clamp(c.getInt("reveal.bytes-per-tick", 49152), 4096, 1 << 22),
                clamp(c.getInt("stuck-check.seconds", 3), 1, 30),
                clamp(c.getInt("see.max-minutes", 30), 0, 1440), Math.max(0, c.getInt("see.reminder-seconds", 0)),
                Feature.SEEN_MEMORY.on(c), clamp(c.getInt("memory.max-chunks", 4096), 16, 1 << 20), clamp(c.getInt("memory.max-days", 30), 0, 3650));
    }

    void reportClamps(ConfigurationSection config, java.util.function.Consumer<String> log) {
        java.util.Map<String, Integer> effective = java.util.Map.of(
                "hold-millis", holdMillis, "stuck-check.seconds", stuckSeconds, "see.max-minutes", seeMaxMinutes,
                "reveal.lead", reveal.lead(), "reveal.sight-range", reveal.range(), "reveal.rays", reveal.rays(),
                "reveal.reach", reveal.reach(), "reveal.bytes-per-tick", bytesPerTick,
                "memory.max-days", memoryMaxDays, "memory.max-chunks", memoryMaxChunks);
        List<String> changed = new java.util.ArrayList<>();
        effective.forEach((key, value) -> {
            Object entered = config.get(key);
            if (entered != null && !value.toString().equals(entered.toString()))
                changed.add(key + " " + entered + " -> " + value);
        });
        Object interval = config.get("see.reminder-seconds");
        if (interval != null && !interval.toString().equals(String.valueOf(reminderSeconds)))
            changed.add("see.reminder-seconds " + interval + " -> " + reminderSeconds);
        if (!changed.isEmpty()) log.accept("AntiXray effective settings: " + String.join(", ", changed));
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    /** An empty list means every world. Internal, not API. */
    public boolean protects(String world) { return worlds.isEmpty() ? !exclusions.contains(world.toLowerCase(Locale.ROOT)) : worlds.contains(world.toLowerCase(Locale.ROOT)); }
}
