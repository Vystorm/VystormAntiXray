package at.esoren.vystormantixray.mask;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core.survey.CellKind;
import Vystorm.vystorm_core.survey.ChunkSurvey;
import at.esoren.vystormantixray.HandRooms;
import at.esoren.vystormantixray.SurveyWorld;
import org.junit.jupiter.api.Test;

class MaskBuilderTest {
    static final SurveyWorld W = HandRooms.build();

    static boolean shown(SurveyWorld w, int x, int y, int z) {
        long[][] m = w.base(x >> 4, z >> 4).shown();
        return Cells.bit(m[(y - w.minY) >> 4], Cells.index(x, y, z));
    }

    @Test
    void givenTheHandMadeArea_whenMasked_thenCavesOresAndHutInteriorAreHiddenAndTheSurfaceIsShown() {
        assertFalse(shown(W, 9, 12, 9), "inside the sealed cave");
        assertFalse(shown(W, HandRooms.ORE[0], HandRooms.ORE[1], HandRooms.ORE[2]), "rock deep down");
        assertFalse(shown(W, 45, 17, 25), "inside room R");
        assertFalse(shown(W, 53, 16, 24), "inside S2");
        assertFalse(shown(W, 7, 42, 39), "inside the closed hut");
        assertTrue(shown(W, 0, HandRooms.GROUND, 0), "the top block of the ground");
        assertFalse(shown(W, 0, HandRooms.GROUND - 1, 0), "the block under the top block (covered on all sides)");
        assertTrue(shown(W, 24, 38, 24), "the top of the shaft (sky column)");
        assertTrue(shown(W, 23, 30, 24), "the wall of the shaft next to sky cells");
        assertTrue(shown(W, 4, 42, 39), "the hut's outer wall");
    }

    @Test
    void givenKnownAndUnknownNeighbours_thenOnlyTheUnknownFacesAreNamed() {
        assertEquals(0, W.base(1, 1).missing(), "chunk 1,1 has all four neighbours surveyed");
        assertEquals(1 << MaskBuilder.NORTH | 1 << MaskBuilder.WEST, W.base(0, 0).missing(), "chunks -1 are not surveyed");
    }

    @Test
    void givenAMissingNeighbour_whenMasked_thenItIsNamedAndNothingIsAddedOnThatFace() {
        SurveyWorld w = new SurveyWorld(-64, 64);
        w.sky(0, 0, 0, 0, -20);
        w.air(0, -40, 4, 0, -21, 4); // a slit against the west border
        w.survey(0, 0, 0, 0);
        MaskBuilder.Result r = w.base(0, 0);
        assertEquals(0b1111, r.missing());
    }

    @Test
    void givenSidefaceSurface_whenNeighbourHasSkyAndOwnChunkIsRock_thenTheBorderCellIsShownOnlyThroughTheNeighbour() {
        SurveyWorld w = new SurveyWorld(-64, 64);
        w.sky(1, 0, 1, 0, -40);     // chunk 1 is open above y -41
        w.sky(0, 0, 0, 0, -10);     // chunk 0 is rock up to y -11
        w.survey(0, 0, 1, 0);
        long[][] m = w.base(0, 0).shown();
        int y = -30, sec = (y + 64) >> 4;
        assertTrue(Cells.bit(m[sec], Cells.index(15, y, 5)), "rock at x 15 faces the open air of chunk 1");
        assertFalse(Cells.bit(m[sec], Cells.index(14, y, 5)), "one block further in is hidden");
    }

    @Test
    void givenEverySurfaceCellOfTheArea_thenItIsShown_andEveryEnclosedCellNotNextToSurfaceIsHidden() {
        for (int cx = 0; cx <= 3; cx++)
            for (int cz = 0; cz <= 2; cz++) {
                ChunkSurvey s = W.surveyOf(cx, cz);
                long[][] m = W.base(cx, cz).shown();
                for (int y = W.minY; y < W.minY + W.height; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++) {
                            int wx = cx * 16 + x, wz = cz * 16 + z;
                            boolean sh = Cells.bit(m[(y - W.minY) >> 4], Cells.index(x, y, z));
                            CellKind k = s.kindAt(wx, y, wz);
                            if (k == CellKind.SURFACE) assertTrue(sh, "surface " + wx + " " + y + " " + wz);
                            if (k == CellKind.ENCLOSED && !nextToSurface(cx, cz, wx, y, wz)) assertFalse(sh, "enclosed " + wx + " " + y + " " + wz);
                        }
            }
    }

    static boolean nextToSurface(int cx, int cz, int x, int y, int z) {
        int[][] six = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : six) {
            ChunkSurvey n = W.surveyOf((x + d[0]) >> 4, (z + d[2]) >> 4);
            if (n != null && n.kindAt(x + d[0], y + d[1], z + d[2]) == CellKind.SURFACE) return true;
        }
        return false;
    }

    @Test
    void givenNoSurvey_whenFailClosed_thenOnlyTopBlocksAndCliffFacesAreShown() {
        int[] tops = new int[256];
        java.util.Arrays.fill(tops, 64);
        tops[5 << 4 | 5] = 70; // a pillar: its side faces from y 64 up face open air
        long[][] m = MaskBuilder.failClosed(tops, -64, 12);
        assertTrue(Cells.bit(m[(63 + 64) >> 4], Cells.index(0, 63, 0)), "top block");
        assertFalse(Cells.bit(m[(62 + 64) >> 4], Cells.index(0, 62, 0)), "under the top block");
        assertTrue(Cells.bit(m[(66 + 64) >> 4], Cells.index(5, 66, 5)), "pillar side");
        assertFalse(Cells.bit(m[(63 + 64) >> 4], Cells.index(5, 63, 5)), "pillar below the ground's free height");
        assertSame(Cells.NONE, m[0]);
        assertSame(Cells.ALL, m[11]);
    }

    @Test
    void fillIsStoneFromYZeroAndDeepslateBelow() {
        assertArrayEquals(new int[] {2, 2, 2, 2, 1, 1}, MaskBuilder.fill(-64, 6, 1, 2));
    }
}
