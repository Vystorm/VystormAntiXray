package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class WorldsAfterTest {
    static final List<String> LOADED = List.of("world", "world_nether", "world_the_end");

    @Test
    void givenEveryWorldWhenOneIsSwitchedOnThenEveryWorldStaysProtected() {
        assertEquals(List.of(), FullMode.worldsAfter(List.of(), LOADED, "world_nether", true));
    }

    @Test
    void givenEveryWorldWhenOneIsSwitchedOffThenTheOthersStay() {
        assertEquals(List.of("world", "world_the_end"), FullMode.worldsAfter(List.of(), LOADED, "world_nether", false));
    }

    @Test
    void givenSomeWorldsWhenTheMissingOneIsSwitchedOnThenTheListMeansEveryWorldAgain() {
        assertEquals(List.of(), FullMode.worldsAfter(List.of("world", "world_the_end"), LOADED, "World_Nether", true));
    }

    @Test
    void givenOneWorldWhenAnotherIsSwitchedOnThenBothAreListed() {
        assertEquals(List.of("world", "world_nether"), FullMode.worldsAfter(List.of("world"), LOADED, "world_nether", true));
    }

    @Test
    void givenTheLastProtectedWorldWhenItIsSwitchedOffThenNoListIsReturned() {
        assertNull(FullMode.worldsAfter(List.of("world"), LOADED, "world", false));
        assertNull(FullMode.worldsAfter(List.of(), List.of("world"), "WORLD", false));
    }
}
