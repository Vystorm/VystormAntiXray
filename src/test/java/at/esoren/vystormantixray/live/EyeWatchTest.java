package at.esoren.vystormantixray.live;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.Viewer;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The stuck rescue of {@link EyeWatch} (moved from AnnoyanceTest). */
class EyeWatchTest {
    @Test void occupiedCorrectionOnlyRevealsPassableCells() {
        var viewer = new Viewer(UUID.randomUUID(), "Alex", null, UUID.randomUUID(), 0, 1, packet -> {});
        viewer.state.sent(0, 0, new long[][]{new long[64]}, false);
        var world = org.mockito.Mockito.mock(org.bukkit.World.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        org.mockito.Mockito.when(world.getBlockAt(2, 4, 6).isPassable()).thenReturn(true);
        var cells = new at.esoren.vystormantixray.reveal.RevealSearch.Expansion();
        EyeWatch.revealPassable(viewer, world, cells, 2, 4, 6);
        long bits = cells.sections.values().stream().flatMapToLong(java.util.Arrays::stream).map(Long::bitCount).sum();
        assertEquals(1, bits);
    }

}
