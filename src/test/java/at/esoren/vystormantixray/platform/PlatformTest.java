package at.esoren.vystormantixray.platform;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.platform.Platform.Kind;
import org.junit.jupiter.api.Test;

/** Which server and version pass the first gate (the self-test decides after it). */
class PlatformTest {
    @Test void paperAndPurpur26() {
        for (String mc : new String[] {"26.2", "26.2.1", "26.3", "26.3.2", "26.4", "26.4.1", "26.20"}) {
            assertNull(Platform.check(Kind.PAPER, "Paper", mc), mc);
            assertNull(Platform.check(Kind.PAPER, "Purpur", mc), mc);
        }
    }

    @Test void spigot26() {
        assertNull(Platform.check(Kind.SPIGOT, "CraftBukkit", "26.3"));
        assertNull(Platform.check(Kind.SPIGOT, "CraftBukkit", "26.3.1"));
        assertNull(Platform.check(Kind.SPIGOT, "CraftBukkit", "26.2"));
    }

    @Test void olderVersionsStayOffAndNameWhatIsSupported() {
        String paper1206 = Platform.check(Kind.PAPER, "Paper", "1.20.6");
        assertNotNull(paper1206);
        assertTrue(paper1206.startsWith(Platform.SUPPORTED), paper1206);
        assertTrue(paper1206.contains("1.20.6"), paper1206);
        assertNotNull(Platform.check(Kind.SPIGOT, "CraftBukkit", "1.21.11"));
        assertNotNull(Platform.check(Kind.PAPER, "Paper", "26.1"));
        assertNotNull(Platform.check(Kind.PAPER, "Paper", "27.1"));
        assertNotNull(Platform.check(Kind.PAPER, "Paper", "26"));
        assertNotNull(Platform.check(Kind.PAPER, "Paper", "26.x"));
    }

    @Test void unknownServersStayOff() {
        String r = Platform.check(Kind.OTHER, "Glowstone", "26.3");
        assertNotNull(r);
        assertTrue(r.startsWith(Platform.SUPPORTED) && r.contains("Glowstone"), r);
    }

    @Test void theLineNamesEveryPlatform() {
        assertTrue(Platform.SUPPORTED.contains("Paper") && Platform.SUPPORTED.contains("Purpur") && Platform.SUPPORTED.contains("Spigot"));
        assertTrue(Platform.SUPPORTED.contains("26.2"));
    }
}
