package at.esoren.vystormantixray;

import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.RevealQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.entity.Player;

/**
 * One viewer: a player's client (in unit tests also a viewer without a player): what his client holds, his
 * reveal queue, the entities hidden from him and whether he is masked at all.
 */
public final class Viewer {
    public final UUID id;
    public final String name;
    /** Null for a viewer without a player (unit tests). */
    public final Player player;
    public final ViewerState state;
    /** Vystorm Core client blocks at cells this client has hidden (portal views and other preview blocks). */
    public final at.esoren.vystormantixray.mask.ClientCells cells = new at.esoren.vystormantixray.mask.ClientCells();
    public final RevealQueue queue = new RevealQueue();
    /** Light updates waiting for the server's light engine after a block change (server thread only). */
    public final at.esoren.vystormantixray.reveal.LightLater lightLater = new at.esoren.vystormantixray.reveal.LightLater();
    /** How packets reach this viewer's client (a real player: the server connection, through the filter). */
    public final Consumer<Object> sink;
    /** Whether this viewer's chunks are masked at all (decided on the server thread, read on the Netty thread). */
    public volatile boolean awaitingAttach;
    public volatile boolean masked;
    public final Set<Long> heldChunks = ConcurrentHashMap.newKeySet();
    /** Repair: everything shown (until masked again from scratch). */
    public volatile boolean revealAll;
    public final Set<Integer> suppressedAdds = ConcurrentHashMap.newKeySet();
    public final Set<UUID> hiddenEntities = ConcurrentHashMap.newKeySet();
    public final Set<UUID> hiddenPlayers = ConcurrentHashMap.newKeySet();
    /** How often a chunk that could not be rewritten was asked again (chunk key to count). */
    public final java.util.Map<Long, Integer> retried = new ConcurrentHashMap<>();
    /** Whether a reveal search runs for this viewer. Internal, not API. */
    public final AtomicBoolean searching = new AtomicBoolean();
    /** The latest eye position (and look) for the next search. Internal, not API. */
    public volatile double[] pendingEye;
    /** Written on the player's own thread (Folia) and read by the timers: volatile. Internal, not API. */
    public volatile long lastEyeCell = Long.MIN_VALUE, lastSearchMillis;
    /** Since when the player stands in cells his client has as stone (0: not). Internal, not API. */
    public volatile long stuckSince;
    /** Whether the filter is in this viewer's connection. Internal, not API. */
    public volatile boolean tapped;

    public Viewer(Player p, UUID world, int minY, int sections, Consumer<Object> sink) {
        this(p.getUniqueId(), p.getName(), p, world, minY, sections, sink);
    }

    public Viewer(UUID id, String name, Player p, UUID world, int minY, int sections, Consumer<Object> sink) {
        this.id = id;
        this.name = name;
        this.player = p;
        this.state = new ViewerState(world, minY, sections);
        this.sink = sink;
    }
}
