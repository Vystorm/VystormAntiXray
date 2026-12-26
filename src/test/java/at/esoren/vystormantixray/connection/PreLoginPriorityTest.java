package at.esoren.vystormantixray.connection;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.junit.jupiter.api.Test;

/** The seen memory is loaded only after ban and whitelist plugins decided: otherwise a refused login leaks memory. */
class PreLoginPriorityTest {
    @Test void preLoginRunsAtMonitorAfterEveryOtherPlugin() throws Exception {
        EventHandler handler = ViewerListener.class.getMethod("onPreLogin", AsyncPlayerPreLoginEvent.class).getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, handler.priority());
    }
}
