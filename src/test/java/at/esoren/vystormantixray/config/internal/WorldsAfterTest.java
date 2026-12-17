package at.esoren.vystormantixray.config.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class WorldsAfterTest {
    static final List<String> LOADED = List.of("world", "world_nether", "world_the_end");

    @Test
    void givenEveryWorldWhenOneIsSwitchedOnThenEveryWorldStaysProtected() {
        assertEquals(List.of(), WorldSelection.worldsAfter(List.of(), LOADED, "world_nether", true));
    }

    @Test
    void givenEveryWorldWhenOneIsSwitchedOffThenTheOthersStay() {
        assertEquals(List.of("world", "world_the_end"), WorldSelection.worldsAfter(List.of(), LOADED, "world_nether", false));
    }

    @Test
    void givenSomeWorldsWhenTheMissingOneIsSwitchedOnThenTheListMeansEveryWorldAgain() {
        assertEquals(List.of(), WorldSelection.worldsAfter(List.of("world", "world_the_end"), LOADED, "World_Nether", true));
    }

    @Test
    void givenOneWorldWhenAnotherIsSwitchedOnThenBothAreListed() {
        assertEquals(List.of("world", "world_nether"), WorldSelection.worldsAfter(List.of("world"), LOADED, "world_nether", true));
    }

    @Test
    void givenTheLastProtectedWorldWhenItIsSwitchedOffThenNoListIsReturned() {
        assertNull(WorldSelection.worldsAfter(List.of("world"), LOADED, "world", false));
        assertNull(WorldSelection.worldsAfter(List.of(), List.of("world"), "WORLD", false));
    }

    @Test
    void givenAListedWorldInOtherCaseWhenItIsSwitchedOnAgainThenItIsListedOnceInTheNewCase() {
        assertEquals(List.of("world", "World_Nether"), WorldSelection.worldsAfter(List.of("world", "world_nether"), LOADED, "World_Nether", true));
    }

    @Test
    void givenAWorldThatIsNotLoadedWhenItIsSwitchedOffThenTheListIsUnchanged() {
        assertEquals(List.of("world"), WorldSelection.worldsAfter(List.of("world"), LOADED, "elsewhere", false));
    }
}
