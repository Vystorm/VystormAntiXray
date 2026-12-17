package at.esoren.vystormantixray.connection;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.platform.Tap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The viewers and their connections: a viewer per player at join, the handlers in his connection (or Core's packet
 * view), the retries and disconnects when they cannot go in, the world change and teleport checks, and the setup hint
 * for admins. Server thread (the player's own thread on Folia) unless a method says otherwise. Internal, not API.
 */
public final class Connections {
    private final FullMode plugin;

    public Connections(FullMode plugin) { this.plugin = plugin; }

    /**
     * A new viewer for a player and a new handler pair in his connection (replacing one already there: a repeated join
     * of the same connection after a reconfiguration, or a reload). {@code resend}: the client already holds chunks
     * (a player online before this plugin started), a masked viewer gets them again through the new pair.
     */
    public Viewer join(Player p, boolean resend) { return join(p, resend, 0); }

    private Viewer join(Player p, boolean resend, int attempt) {
        var engine = plugin.engine();
        var nms = plugin.nms();
        var viewers = plugin.viewers();
        var corePath = plugin.corePath();
        // The previous session may have quit after this connection's async pre-login.
        plugin.memory().loadIfMissing(engine.memory, p.getUniqueId());
        World w = p.getWorld();
        Viewer v = new Viewer(p, w.getUID(), w.getMinHeight(), (w.getMaxHeight() - w.getMinHeight()) >> 4, packet -> nms.send(p, packet));
        Viewer old = viewers.put(p.getUniqueId(), v);
        if (old != null) old.queue.clear();
        if (old != null) {
            v.heldChunks.addAll(old.heldChunks);
            v.awaitingAttach = old.awaitingAttach || !old.tapped;
        }
        if (resend && corePath == null) {
            try { v.heldChunks.addAll(p.getSentChunkKeys()); }
            catch (LinkageError unavailable) {
                // Older Spigot has no sent-chunk query. Bootstrap already-online clients on reload.
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                int distance = Bukkit.getViewDistance();
                for (int x = cx - distance; x <= cx + distance; x++)
                    for (int z = cz - distance; z <= cz + distance; z++)
                        if (w.isChunkLoaded(x, z)) v.heldChunks.add(ViewerState.key(x, z));
            }
        }
        v.tapped = true;
        v.masked = plugin.wantMasked(p); // before the pair goes in: its very first packet sees the right state
        v.cells.on(plugin.clientBlocksInUse());
        if (corePath != null) {
            // Core puts its handlers in (at its own join handler, after this one); a failure comes back as notTappedByCore
            corePath.joined(v, p);
            if (resend && v.masked) plugin.resend(v, p);
            return v;
        }
        Consumer<String> failed = why -> plugin.tasks().entity(p, () -> notTapped(p, v, why, attempt));
        try {
            String why = Tap.attach(plugin.filter(), engine, v, nms.channel(p), failed);
            if (why != null) { v.tapped = false; v.masked = false; failed.accept(why); }
        } catch (RuntimeException e) { v.tapped = false; v.masked = false; failed.accept(e.toString()); }
        if (attempt > 0 && v.tapped) {
            // The attach and this callback are ordered on the same connection loop.
            try {
                nms.channel(p).eventLoop().execute(() -> {
                    if (!v.awaitingAttach) plugin.owner().getLogger().info("Anti-xray connection filter recovered for " + v.name);
                });
            } catch (RuntimeException gone) { /* Connection already closed after attach. */ }
        }
        if (resend && v.masked && plugin.sender() != null) plugin.resend(v, p);
        return v;
    }

    /** Core could not reach a player's connection (three tries): a player who is to be masked is disconnected. */
    public void notTappedByCore(Player p, String why) {
        Viewer v = plugin.viewers().get(p.getUniqueId());
        if (v != null) { v.tapped = false; v.masked = false; }
        if (plugin.wantMasked(p) && plugin.settings().protects(p.getWorld().getName())) {
            recordFailure(why, p.getName(), "disconnected from protected world");
            p.kickPlayer(plugin.lang().plain(p, "filter-disconnect"));
        } else recordFailure(why, p.getName(), "admitted without masking");
    }

    /**
     * The handlers could not go into a player's connection (server thread): tried again three times a second apart;
     * then a player who is to be masked is disconnected rather than given the real world.
     */
    private record FailureGroup(String cause, String outcome) {}
    private final Map<FailureGroup, Map<String, Integer>> failures = new java.util.HashMap<>();

    /** Logs the first failure of a kind at once and counts the rest for {@link #reportFailures} (any thread). */
    public synchronized void recordFailure(String cause, String player, String outcome) {
        var group = new FailureGroup(cause, outcome);
        var counts = failures.computeIfAbsent(group, key -> new java.util.TreeMap<>());
        if (counts.isEmpty()) plugin.owner().getLogger().warning("Anti-xray: " + cause + " (" + player + ", " + outcome + ")");
        counts.merge(player, 1, Integer::sum);
    }

    /** Every minute and at the stop: one line per kind of failure with the players and how often. */
    public synchronized void reportFailures() {
        failures.forEach((group, players) -> plugin.owner().getLogger().warning("Anti-xray: " + group.cause()
                + " / " + group.outcome() + " / players and occurrences " + players));
        failures.clear();
    }

    private void notTapped(Player p, Viewer v, String why, int attempt) {
        v.tapped = false;
        v.masked = false;
        if (!p.isOnline() || plugin.viewers().get(p.getUniqueId()) != v) return;
        if (attempt < 3) {
            recordFailure(why, p.getName(), "retrying connection filter");
            plugin.tasks().entityLater(p, 20, () -> { if (p.isOnline() && plugin.viewers().get(p.getUniqueId()) == v) join(p, true, attempt + 1); });
            return;
        }
        if (plugin.wantMasked(p) && plugin.settings().protects(p.getWorld().getName())) {
            recordFailure(why, p.getName(), "disconnected from protected world");
            p.kickPlayer(plugin.lang().plain(p, "filter-disconnect"));
        } else recordFailure(why, p.getName(), "admitted without masking");
    }

    /** A teleport into a protected world of a player whose handlers are not in yet: the handlers go in first (PROTECT stage). */
    public void beforeTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Location dest = event.getTo();
        Viewer v = plugin.viewers().get(player.getUniqueId());
        if (dest == null || dest.getWorld() == player.getWorld() || v == null || (v.tapped && !v.awaitingAttach)
                || !plugin.wantMasked(player) || !plugin.settings().protects(dest.getWorld().getName())) return;
        event.setCancelled(true);
        if (plugin.corePath() == null) join(player, false);
        else player.kickPlayer(plugin.lang().plain(player, "filter-disconnect"));
    }

    /** A player left: his memory is written, see ends, and the others forget what was hidden of him. */
    public void quit(Player player) {
        var engine = plugin.engine();
        Viewer v = plugin.viewers().remove(player.getUniqueId());
        if (v != null && engine != null && engine.memory != null) plugin.memory().quit(v);
        plugin.seeing().seeOff(player.getUniqueId(), "left the server"); // after the removal: nothing is sent to a leaving client
        if (v != null) v.queue.clear();
        for (Viewer o : plugin.viewers().values()) { o.hiddenEntities.remove(player.getUniqueId()); o.hiddenPlayers.remove(player.getUniqueId()); }
    }

    /** A player changed the world: a player whose handlers are not in is disconnected from a protected world. */
    public void worldChanged(Player player) {
        Viewer v = plugin.viewers().get(player.getUniqueId());
        if (v == null) return;
        // the viewer's state follows the client's world on the network side (respawn packet, in the order the client
        // gets it), not here: this event can run before or after the packets of the old world went out
        v.queue.clear();
        v.masked = v.tapped && plugin.wantMasked(player);
        if (!v.tapped && plugin.wantMasked(player) && plugin.settings().protects(player.getWorld().getName()))
            player.kickPlayer(plugin.lang().plain(player, "filter-disconnect"));
    }

    private final Set<UUID> hinted = ConcurrentHashMap.newKeySet();

    /** Once per start, admins hear that the plugin is installed but off; a granted 0.1.0 bypass node is named in the log. */
    public void hint(Player p) {
        for (String node : FullMode.OLD_NODES)
            if (p.isPermissionSet(node) && p.hasPermission(node) && hinted.add(new UUID(p.getUniqueId().getMostSignificantBits(), node.hashCode())))
                plugin.owner().getLogger().info("Anti-xray: " + p.getName() + " is granted " + node + ", which exempts nobody since 0.1.1 (" + p.getName()
                        + " is masked like every player). The real world is now switched on per player with /antixray see (permission " + FullMode.SEE + ").");
        var lang = plugin.lang();
        if (lang == null || !p.hasPermission(FullMode.ADMIN)) return;
        var key = new org.bukkit.NamespacedKey(plugin.owner(), "setup-notice");
        var data = p.getPersistentDataContainer();
        String reason = plugin.offReason() != null ? plugin.offReason() : plugin.settings().protection() ? null : "disabled";
        if (reason == null) { data.remove(key); return; }
        var type = org.bukkit.persistence.PersistentDataType.STRING;
        if (reason.equals(data.get(key, type))) return;
        data.set(key, type, reason);
        if (plugin.offReason() != null) lang.send(p, "hint-broken", "reason", plugin.diagnosis(p));
        else if (!plugin.settings().protection()) lang.send(p, "hint-off", "world", p.getWorld().getName());
    }
}
