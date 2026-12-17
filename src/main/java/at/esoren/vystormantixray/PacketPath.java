package at.esoren.vystormantixray;

import org.bukkit.entity.Player;

/**
 * The seam between the plugin and the packet handlers it masks through when Vystorm Core runs them: Core's packet view
 * ({@code api.packages().packetView()}, Core 0.73.0 and newer, {@link CoreViewHook}). Without it (older Core, the view
 * does not run on this server, or the plugin keeps its own handlers, see {@code FullMode.viaCore}) the plugin
 * uses its own handlers in {@code platform}; this interface then has no instance. It names no Core type, so the plugin
 * class stays loadable on every Core. Server thread unless a method says otherwise. Internal, not API.
 */
public interface PacketPath {
    /** A player is followed from now on (server thread). Core attaches its handlers itself. */
    void joined(Viewer v, Player p);

    /** Sends every loaded chunk within the view distance again, through the masks as they decide now (server thread). */
    java.util.Set<Long> held(Player player);

    void resend(Player player, long key);

    /** The hold time for chunks whose survey is missing changed (config reload). */
    void holdMillis(int millis);

    /** The plugin is stopping: entities are shown again from now on (spawn packets are no longer judged). */
    void stopping();

    /** Removes the layer (what Core holds for it goes out masked first). */
    void close();

    /** For /antixray status: bytes of the masked chunks before and after, and the time per chunk (median/95 %). */
    long bytesBefore();

    long bytesAfter();

    String micros();

    /** Server thread, every tick: work the path keeps for the server thread (Core path: opener checks). */
    default void tick() { }

    /** One line for /antixray status. */
    String describe();
}
