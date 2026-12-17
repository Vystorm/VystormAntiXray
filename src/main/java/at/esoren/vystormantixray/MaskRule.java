package at.esoren.vystormantixray;

import at.esoren.vystormantixray.see.SeeToggles;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Who gets the masked world (pure, so the rule is tested without a server). Nobody is exempt by permission, op or
 * game mode: ops and admins are masked like every player, also in spectator mode. Only a player's own
 * {@code /antixray see} switch gives him the real world.
 */
final class MaskRule {
    private MaskRule() {}

    /**
     * @param working        the plugin runs (self-test passed, no breakdown)
     * @param worldProtected the player's world is in the list (or the list is empty)
     * @param protection     the master switch
     * @param seeing         the player switched {@code /antixray see} on
     */
    static boolean masked(boolean working, boolean worldProtected, boolean protection, boolean seeing) {
        return working && worldProtected && protection && !seeing;
    }

    /** For a viewer by id. The world is checked per chunk by the filter. */
    static boolean masked(UUID id, boolean working, boolean protection, SeeToggles see) {
        return masked(working, true, protection, see.has(id));
    }

    /** For a player: only his id counts; permissions, op and game mode are never asked. */
    static boolean masked(Player p, boolean working, boolean protection, SeeToggles see) {
        return masked(p.getUniqueId(), working, protection, see);
    }
}
