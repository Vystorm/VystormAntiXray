package at.esoren.vystormantixray.hooks;

import at.esoren.vystormantixray.Stats;
import at.esoren.vystormantixray.Viewer;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.packet.ClientBlocksInterface;
import at.esoren.vystormantixray.mask.ClientCells;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;

/**
 * The server thread's side of Vystorm Core client blocks (Core 0.72.0 and newer, capability {@code client-blocks}):
 * once per tick it asks Core, for the cells the connection filters saw updates at in hidden cells, what Core shows the
 * viewer there ({@code clientBlocks().shown}, server thread only) and sends the answers back to each connection's
 * Netty thread ({@link ClientCells}). Names Core types that older Cores do not have: created only after
 * {@code CoreApi.has("client-blocks")}. Internal, not API.
 */
public final class ClientBlocksHook {
    /** Cells asked per viewer and per tick, and in all per tick (Core's own send budget is 8,192 cells per viewer). */
    static final int PER_VIEWER = 8_192, TOTAL = 32_768;

    private final ClientBlocksInterface blocks;
    private final ToIntFunction<BlockData> ids;
    private final Stats stats;
    private final Consumer<String> warn;
    private boolean failed;

    public ClientBlocksHook(API core, ToIntFunction<BlockData> ids, Stats stats, Consumer<String> warn) {
        this.blocks = core.packages().clientBlocks();
        this.ids = ids;
        this.stats = stats;
        this.warn = warn;
    }

    /** Server thread, every tick. */
    public void tick(Collection<Viewer> viewers) {
        if (failed) return;
        int total = TOTAL;
        for (Viewer v : viewers) {
            if (total <= 0) break;
            Player p = v.player;
            if (p == null || !v.cells.on() || v.cells.waiting() == 0) continue;
            if (!p.isOnline() || !v.masked) { v.cells.takeQuestions(Integer.MAX_VALUE); continue; } // nothing to correct
            long[] cells = v.cells.takeQuestions(Math.min(PER_VIEWER, total));
            if (cells.length == 0) continue;
            total -= cells.length;
            try {
                UUID world = p.getWorld().getUID();
                int[] states = new int[cells.length];
                boolean any = false;
                for (int i = 0; i < cells.length; i++) {
                    long k = cells[i];
                    Optional<BlockData> shown = blocks.shown(p, ClientCells.x(k), ClientCells.y(k), ClientCells.z(k));
                    states[i] = shown.isPresent() ? ids.applyAsInt(shown.get()) : ClientCells.NONE;
                    if (states[i] >= 0) any = true;
                }
                stats.add("clientBlocks.asked", cells.length);
                v.cells.post(new ClientCells.Answers(world, cells, states), any);
            } catch (RuntimeException | LinkageError e) {
                // without answers a client block at a hidden cell is not shown (as before 0.2.2); restores stay masked
                failed = true;
                warn.accept("Anti-xray: Vystorm Core's client blocks could not be asked (" + e + "); preview blocks of other plugins below the ground stay hidden until the next start.");
                return;
            }
        }
    }
}
