package at.esoren.vystormantixray.api;

import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * What Vystorm AntiXray shows a player where it hides blocks from him, for plugins that must not see more than he does
 * (a bulk edit that reads the world for him, a clipboard copy, a preview) and for plugins that restore blocks.
 * <p>
 * Get it from Bukkit's services manager ({@code Bukkit.getServicesManager().load(AntiXrayView.class)}); it is
 * registered while the plugin is enabled, also when the protection is off or the plugin stays off on this server (then
 * nothing is hidden). Block states are ids of Vystorm Core's shared state table ({@code api.blocks().states()}).
 * <p>
 * <b>Threads:</b> every method runs on the server thread only. Ask when you read the world (for example when you take
 * a chunk snapshot): what a player is shown changes while he walks and digs.
 *
 * @since 0.2.3
 */
public interface AntiXrayView {
    /** This interface's version; a newer AntiXray may add methods and raises it. */
    int API_VERSION = 1;

    /** {@link #API_VERSION} of the installed AntiXray. */
    int apiVersion();

    /** The installed AntiXray's version (as in plugin.yml). */
    String version();

    /** True while the protection runs (switched on and not off on this server); false: nothing is hidden from anybody. */
    boolean active();

    /**
     * True when blocks of {@code world} are hidden from this player now: the protection runs, the world is protected
     * and he does not have the real world switched on ({@code /antixray see}) or everything revealed.
     */
    boolean hides(Player player, World world);

    /**
     * What the player is shown in one 16 x 16 x 16 section ({@code sectionY} = block y >> 4): null when he sees every
     * cell of it as it is; otherwise 4096 entries, cell index {@code (y & 15) << 8 | (z & 15) << 4 | (x & 15)}, -1 where
     * he sees the real block and, where a block is hidden from him, the state id of the block he is shown instead
     * (stone or deepslate below the ground, a room's floor material in closed rooms above it). For a chunk his client
     * does not hold now: as it would be sent to him (without what he revealed there before). {@code player} null: as a
     * freshly sent chunk shows it to any masked player (for a player who is offline now).
     */
    int[] shownSection(Player player, World world, int chunkX, int sectionY, int chunkZ);

    /**
     * A plugin is about to write these cells of one chunk with states that may hold what was hidden there before (an
     * undo that restores the world). Call it right before the write, in the same tick. Every player who sees one of these
     * cells is shown its mask block there instead (stone below the ground), when the restored block is neither air nor
     * that mask block and lies below the column's top; cells next to an open space he sees are shown for real again
     * once the edit is done ({@link #edited}).
     *
     * @param count    cells used of the arrays
     * @param afterIds the states the cells get (Core state table)
     */
    void restoring(World world, int chunkX, int chunkZ, int count, int[] x, int[] y, int[] z, int[] afterIds);

    /**
     * The bulk edit {@code editId} (the id of its {@code BlocksEditedEvent} chunks) has written all its chunks: what it
     * exposed is revealed now for every player who sees it. Without this call that happens one second after the edit's
     * last chunk.
     */
    void edited(UUID editId);
}
