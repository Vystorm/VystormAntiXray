package at.esoren.vystormantixray.memory;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The seen memory's files (moved from AnnoyanceTest with {@link SeenStore}). */
class SeenStoreTest {
    @Test void emptyMemoryRemovesOldFile(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        var id = UUID.randomUUID();
        Files.write(store.file(id), new byte[]{1});
        store.write(id, new byte[0]);
        assertFalse(Files.exists(store.file(id)));
    }

    @Test void failedWriteKeepsLatestSnapshotForReconnect(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        UUID id = UUID.randomUUID(), world = UUID.randomUUID();
        var memory = new at.esoren.vystormantixray.reveal.SeenMemory(16, 0);
        long[][] words = {new long[64]};
        words[0][0] = 5;
        memory.record(id, world, 0, 0, 3, 5, new long[4], words, 1);
        store.stage(id, memory.snapshot(id));
        store.flush(id);
        assertTrue(store.pendingIds().contains(id));
        memory.unload(id);
        store.load(memory, id);
        assertEquals(2, memory.cells(id));
        store.stage(id, () -> null);
        store.flush(id);
        assertTrue(store.pendingIds().isEmpty());
    }


    @Test void cleanupPreservesRecentAndPendingFiles(@TempDir Path dir) throws Exception {
        var store = new SeenStore(null, dir, java.util.logging.Logger.getAnonymousLogger());
        var old = store.file(UUID.randomUUID());
        var recent = store.file(UUID.randomUUID());
        Files.write(old, new byte[]{1});
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.fromMillis(1));
        Files.write(recent, new byte[]{1});
        UUID pending = UUID.randomUUID();
        Files.createFile(store.file(pending));
        store.stage(pending, () -> new byte[]{1});
        store.retire(10);
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(recent));
        assertTrue(Files.exists(store.file(pending)));
    }

}
