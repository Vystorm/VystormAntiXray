package at.esoren.vystormantixray.live;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * Entities in cells a viewer does not see are hidden from him (players keep their tab list entry), and shown again when
 * their cell opens or the viewer is unmasked. The timer runs on the server thread; each viewer's entities are handled
 * on his own thread (Folia; at once elsewhere). Internal, not API.
 */
public final class EntityHider {
    private final FullMode plugin;

    public EntityHider(FullMode plugin) { this.plugin = plugin; }

    /** Shows every entity hidden from the viewer again, on the player's own thread (Folia; at once elsewhere). */
    public void showAll(Viewer v) {
        if (v.player == null) return;
        plugin.forPlayer(v.player, () -> showAllNow(v));
    }

    /**
     * Player's thread. On Folia an entity in another region cannot be shown from here: it stays in the hidden list
     * and {@link #entities()} shows it once it is near the player (on Paper, Purpur and Spigot every entity is owned).
     */
    private void showAllNow(Viewer v) {
        if (v.player == null) return;
        var owner = plugin.owner();
        boolean kept = false;
        for (UUID id : new ArrayList<>(v.hiddenEntities)) {
            Entity e = Bukkit.getEntity(id);
            if (e != null && !Vystorm.vystorm_core.schedule.TaskGroup.owns(e)) { kept = true; continue; }
            if (e != null) v.player.showEntity(owner, e);
            v.hiddenEntities.remove(id);
            v.hiddenPlayers.remove(id);
        }
        if (!kept) {
            v.hiddenEntities.clear();
            v.hiddenPlayers.clear();
        }
        Set<Integer> missing;
        synchronized (v.suppressedAdds) {
            missing = Set.copyOf(v.suppressedAdds);
            v.suppressedAdds.clear();
        }
        if (!missing.isEmpty()) {
            for (Entity entity : v.player.getWorld().getEntities()) {
                // Folia: even the entity id of another region's entity is off limits; those (far away) stay unsent
                if (Vystorm.vystorm_core.schedule.TaskGroup.owns(entity) && !v.player.equals(entity) && missing.contains(entity.getEntityId())) {
                    v.player.hideEntity(owner, entity);
                    v.player.showEntity(owner, entity);
                }
            }
        }
    }

    /** Entities in cells a viewer does not see are hidden from him (players keep their tab list entry). */
    public void entities() {
        if (plugin.offReason() != null || !plugin.settings().entities()) return;
        var viewers = plugin.viewers();
        long t0 = System.nanoTime();
        for (Viewer v : viewers.values()) {
            Player p = v.player;
            if (p == null || !p.isOnline()) continue;
            if (!v.masked || v.revealAll) { if (!v.hiddenEntities.isEmpty() || !v.suppressedAdds.isEmpty()) showAll(v); continue; }
            // entities are looked at and hidden on the player's own thread (Folia; at once on the main thread elsewhere)
            plugin.forPlayer(p, () -> entitiesOf(v, p));
        }
        if (!viewers.isEmpty()) plugin.stats().sample("entityMillis", (System.nanoTime() - t0) / 1e6);
    }

    /** One viewer's entities (his thread). */
    private void entitiesOf(Viewer v, Player p) {
        if (!p.isOnline()) return;
        var owner = plugin.owner();
        var stats = plugin.stats();
        List<Entity> near;
        try { near = p.getNearbyEntities(96, 96, 96); }
        catch (IllegalStateException otherRegion) {
            // Folia: the box reaches into chunks of another region; the next round looks again
            plugin.engine().warn("entities off region", "Anti-xray: the entities around " + p.getName() + " could not be read from his region this time (" + otherRegion.getMessage() + ").");
            return;
        }
        for (Entity e : near) {
                if (!Vystorm.vystorm_core.schedule.TaskGroup.owns(e)) continue; // Folia: another region's entity (next round)
                Location l = e.getLocation();
                boolean hide = v.state.hidden(l.getBlockX(), l.getBlockY(), l.getBlockZ()) && v.state.hidden(l.getBlockX(), l.getBlockY() + 1, l.getBlockZ());
                UUID id = e.getUniqueId();
                if (hide) {
                    if (v.hiddenEntities.add(id)) {
                        if (e instanceof Player) v.hiddenPlayers.add(id);
                        p.hideEntity(owner, e);
                        stats.inc("entityHides");
                    }
                } else if (v.hiddenEntities.remove(id)) {
                    p.showEntity(owner, e);
                    v.hiddenPlayers.remove(id);
                    stats.inc("entityShows");
                } else if (v.suppressedAdds.remove(e.getEntityId())) {
                    p.hideEntity(owner, e); // its spawn packet was dropped while its cell was hidden: send it now
                    p.showEntity(owner, e);
                    stats.inc("entityResends");
                }
        }
    }
}
