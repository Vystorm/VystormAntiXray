package at.esoren.vystormantixray.live.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class EditBatchTest {
    private final UUID world = UUID.randomUUID();

    @Test
    void givenANewBatchWhenNothingIsAddedThenItIsEmptyOpenAndKeepsItsWorld() {
        EditBatch b = new EditBatch(world);
        assertEquals(0, b.size);
        assertFalse(b.done);
        assertEquals(world, b.world);
        assertEquals(256, b.cells.length);
    }

    @Test
    void givenAFullArrayWhenOneMoreCellIsAddedThenTheArrayDoublesAndKeepsTheOrder() {
        EditBatch b = new EditBatch(world);
        for (long c = 0; c < 257; c++) b.add(c * 3);
        assertEquals(257, b.size);
        assertEquals(512, b.cells.length);
        for (int i = 0; i < 257; i++) assertEquals(i * 3L, b.cells[i]);
    }

    @Test
    void givenTheCellLimitWhenReadThenItIsOneMebiCell() {
        assertEquals(1 << 20, EditBatch.MAX_CELLS);
    }
}
