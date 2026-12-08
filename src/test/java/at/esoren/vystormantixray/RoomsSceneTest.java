package at.esoren.vystormantixray;

import static at.esoren.vystormantixray.SurfaceSceneTest.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * Rooms above the ground (owner rules 2026-11-27): a room a player can look into (window, open door) is real at once;
 * a closed room is hidden and filled with its own floor, storey by storey; nothing below the ground opens. Whole chunks
 * through Core's survey engine and the filter's byte rewrite, all in chunk (0, 0); ground is grass at y 63.
 */
class RoomsSceneTest {
    static int at(int[][] ids, int x, int y, int z) { return ids[y >> 4][(y & 15) << 8 | z << 4 | x]; }

    static void box(Scene s, int x0, int y0, int z0, int x1, int y1, int z1, int wall) {
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) {
            boolean shell = x == x0 || x == x1 || z == z0 || z == z1 || y == y0 || y == y1;
            s.set(x, y, z, shell ? wall : AIR);
        }
    }

    /** A long house with one window at its west end, an inner wall with a door near its east end, and a vault. */
    static Scene scene(int innerDoor, boolean basement) {
        Scene s = new Scene().ground();
        // the windowed house: x 1..14, z 9..14, y 64..70 (floor 64, roof 70), window at the west end
        box(s, 1, 64, 9, 14, 70, 14, PLANKS);
        s.set(1, 66, 11, GLASS);
        s.set(8, 65, 12, CHEST);
        // an inner wall at x 11 with a door: the back room x 12..13
        for (int z = 10; z <= 13; z++) for (int y = 65; y <= 69; y++) s.set(11, y, z, PLANKS);
        s.set(11, 65, 11, innerDoor);
        s.set(11, 66, 11, innerDoor);
        s.set(13, 65, 12, CHEST);
        // the vault: x 1..13, z 1..9 (wall z 9 shared with the house), two storeys: planks floor 64, stone bricks 68
        box(s, 1, 64, 1, 13, 72, 9, PLANKS);
        for (int x = 2; x <= 12; x++) for (int z = 2; z <= 8; z++) s.set(x, 68, z, BRICKS);
        for (int x = 2; x <= 12; x++) for (int z = 10; z <= 13; z++) s.set(x, 64, z, PLANKS); // the house floor again (box drew the shared wall)
        for (int x = 2; x <= 13; x++) for (int z = 10; z <= 13; z++) for (int y = 65; y <= 69; y++) if (x != 11) s.set(x, y, z, AIR);
        s.set(8, 65, 12, CHEST);
        s.set(13, 65, 12, CHEST);
        s.set(6, 65, 5, CHEST);
        // a stranger's glass on the vault's outside wall
        s.set(0, 66, 4, GLASS);
        s.set(14, 66, 4, GLASS);
        if (basement) {
            // a basement under the house: y 55..58, with a glass shaft from its ceiling up to the house floor
            for (int x = 3; x <= 6; x++) for (int z = 10; z <= 13; z++) for (int y = 55; y <= 58; y++) s.set(x, y, z, AIR);
            for (int y = 59; y <= 63; y++) s.set(4, y, 11, GLASS);
            s.set(4, 64, 11, GLASS);
            s.set(5, 55, 12, CHEST);
        }
        return s;
    }

    @Test
    void givenAWindow_thenTheWholeRoomIsReal_butTheRoomBehindAClosedInnerDoorAndTheVaultStayHiddenAsTheirFloors() {
        Scene s = scene(DOOR, false);
        Outcome o = send(s, s.survey(), terrain(), 0, 0);
        int[][] ids = o.ids();
        assertEquals(CHEST, at(ids, 8, 65, 12), "the chest far from the window is sent");
        assertFalse(o.viewer().state.hidden(9, 67, 12), "the room behind the window is shown");
        assertTrue(o.viewer().state.hidden(13, 65, 12), "the back room behind a closed door is hidden");
        assertEquals(PLANKS, at(ids, 13, 65, 12), "and filled with its floor");
        assertTrue(o.viewer().state.hidden(6, 65, 5), "the vault is hidden although a stranger put glass on its outside walls");
        assertEquals(PLANKS, at(ids, 6, 65, 5), "storey one is filled with planks (its floor), its chest is not sent");
        assertEquals(PLANKS, at(ids, 6, 67, 5));
        assertEquals(BRICKS, at(ids, 6, 69, 5), "storey two is filled with stone bricks (its floor)");
        assertEquals(BRICKS, at(ids, 6, 71, 5));
        for (int y = 64; y < 128; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
            if (at(ids, x, y, z) == STONE && s.get(x, y, z) != STONE) fail("stone above the ground at " + x + " " + y + " " + z);
    }

    @Test
    void givenAnOpenInnerDoor_thenTheBackRoomOpensToo() {
        Scene s = scene(OPEN_DOOR, false);
        Outcome o = send(s, s.survey(), terrain(), 0, 0);
        assertEquals(CHEST, at(o.ids(), 13, 65, 12), "the back room's chest is sent through the open door");
        assertTrue(o.viewer().state.hidden(6, 65, 5), "the vault stays hidden");
    }

    @Test
    void givenABasementWithAGlassShaftUpToTheHouse_thenNothingBelowTheGroundOpens() {
        Scene s = scene(DOOR, true);
        Outcome o = send(s, s.survey(), terrain(), 0, 0);
        assertTrue(o.viewer().state.hidden(5, 55, 12), "the basement stays hidden");
        assertEquals(STONE, at(o.ids(), 5, 55, 12), "as stone");
        assertTrue(o.viewer().state.hidden(1, 22, 8), "the ore in the cave stays hidden");
    }

    @Test
    void givenNoSurvey_thenTheWindowedRoomIsRealAndTheVaultIsItsFloors() {
        Scene s = scene(DOOR, false);
        Outcome o = send(s, null, terrain(), 0, 0);
        assertEquals(CHEST, at(o.ids(), 8, 65, 12), "fail-closed too: the windowed room is real");
        assertEquals(PLANKS, at(o.ids(), 6, 65, 5));
        assertEquals(BRICKS, at(o.ids(), 6, 69, 5));
    }

    @Test
    void givenAFloorOfAValuableBlock_thenTheFillIsTheNextFloorBelowIt() {
        Scene s = new Scene().ground();
        box(s, 2, 64, 2, 10, 70, 10, PLANKS);
        for (int x = 3; x <= 9; x++) for (int z = 3; z <= 9; z++) s.set(x, 64, z, GOLD); // a gold floor on the grass
        Outcome o = send(s, s.survey(), terrain(), 0, 0);
        assertTrue(o.viewer().state.hidden(6, 66, 6));
        assertEquals(GRASS, at(o.ids(), 6, 66, 6), "never gold: the grass below the gold floor fills the room");
        assertNotEquals(GOLD, at(o.ids(), 6, 64, 6), "the hidden gold floor itself is not sent as gold");
    }
}
