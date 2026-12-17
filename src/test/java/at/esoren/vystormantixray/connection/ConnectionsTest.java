package at.esoren.vystormantixray.connection;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import at.esoren.vystormantixray.FullMode;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The failure log of {@link Connections}: the first of a kind at once, the rest counted for the minute report. */
class ConnectionsTest {
    private final List<String> lines = new ArrayList<>();
    private Connections connections;

    @BeforeEach void setup() {
        Logger log = Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        log.addHandler(new Handler() {
            @Override public void publish(LogRecord r) { lines.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        JavaPlugin owner = mock(JavaPlugin.class);
        when(owner.getLogger()).thenReturn(log);
        FullMode plugin = mock(FullMode.class);
        when(plugin.owner()).thenReturn(owner);
        connections = new Connections(plugin);
    }

    @Test
    void givenANewKindOfFailure_whenItIsRecordedTwice_thenOnlyTheFirstIsLoggedAtOnce() {
        connections.recordFailure("encoder unavailable", "Alex", "admitted without masking");
        connections.recordFailure("encoder unavailable", "Bea", "admitted without masking");
        assertEquals(List.of("Anti-xray: encoder unavailable (Alex, admitted without masking)"), lines);
    }

    @Test
    void givenRecordedFailures_whenReported_thenOneLinePerKindWithCountsAndTheListIsEmptyAfterwards() {
        connections.recordFailure("encoder unavailable", "Alex", "admitted without masking");
        connections.recordFailure("encoder unavailable", "Alex", "admitted without masking");
        connections.recordFailure("encoder unavailable", "Bea", "admitted without masking");
        lines.clear();
        connections.reportFailures();
        assertEquals(List.of("Anti-xray: encoder unavailable / admitted without masking / players and occurrences {Alex=2, Bea=1}"), lines);
        lines.clear();
        connections.reportFailures();
        assertTrue(lines.isEmpty());
    }

    @Test
    void givenTheSameCauseWithAnotherOutcome_whenRecorded_thenItIsLoggedAsANewKind() {
        connections.recordFailure("encoder unavailable", "Alex", "retrying connection filter");
        connections.recordFailure("encoder unavailable", "Alex", "disconnected from protected world");
        assertEquals(2, lines.size());
    }
}
