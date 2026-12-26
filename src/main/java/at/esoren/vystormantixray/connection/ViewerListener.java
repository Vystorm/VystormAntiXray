package at.esoren.vystormantixray.connection;

import at.esoren.vystormantixray.FullMode;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.mask.ViewerState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;

/**
 * The plugin's own Bukkit listeners (none of them a shared event of Core's stages): worlds, chunk unloads, joins,
 * quits, world changes, the login of the seen memory and the edits of Core's block writer. Registered once at the
 * start, with the same priorities as before; each handler hands the work to its feature part. Server thread, except
 * the pre-login (async) and Core's block edits (the edit's thread). Internal, not API.
 */
public final class ViewerListener implements Listener {
    private final FullMode plugin;

    public ViewerListener(FullMode plugin) { this.plugin = plugin; }

    @EventHandler public void onWorldLoad(WorldLoadEvent e) { if (plugin.engine() != null) plugin.addWorld(e.getWorld()); }

    @EventHandler public void onUnload(ChunkUnloadEvent e) {
        if (plugin.engine() == null) return;
        WorldMasks wm = plugin.engine().world(e.getWorld().getUID());
        if (wm != null) wm.remove(e.getChunk().getX(), e.getChunk().getZ());
        plugin.watch().forgetAsked(e.getWorld().getUID(), ViewerState.key(e.getChunk().getX(), e.getChunk().getZ()));
    }

    @EventHandler(priority = EventPriority.LOWEST) public void onJoin(PlayerJoinEvent e) { if (plugin.engine() != null) plugin.connections().join(e.getPlayer(), false); plugin.connections().hint(e.getPlayer()); }

    @EventHandler public void onQuit(PlayerQuitEvent e) { plugin.connections().quit(e.getPlayer()); }

    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e) { plugin.connections().worldChanged(e.getPlayer()); }

    /** An edit of Core's block writer (VystormBuild and others). */
    @EventHandler(priority = EventPriority.MONITOR) public void onEdited(Vystorm.vystorm_core.blocks.BlocksEditedEvent e) { plugin.digs().blocksEdited(e); }

    /**
     * Loads a joining player's memory before his first chunks go out (async pre-login thread). MONITOR: only after ban
     * and whitelist plugins decided, and only for a login that stays allowed, so a refused login loads nothing.
     */
    @EventHandler(priority = EventPriority.MONITOR) public void onPreLogin(org.bukkit.event.player.AsyncPlayerPreLoginEvent e) { plugin.memory().preLogin(e); }
}
