package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import Vystorm.vystorm_core.survey.CellKind;
import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.RoomInfo;
import at.esoren.vystormantixray.mask.Cells;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.reveal.RevealSearch;
import at.esoren.vystormantixray.reveal.WorldCells;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.Inflater;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Real chunks from the survey study (Core's fixtures, exported from region files by the study's export-fixtures.js:
 * cell classes of a chunk and its eight neighbours). The centre chunk and its four side neighbours are surveyed with
 * Core's engine (cells beyond the 3x3 grid count as rock).
 */
class RealChunksTest {
    static final String[] NAMES = {"ow-43.241", "ow-35.246", "ow--176.341", "nether--4.-2"};

    record Fixture(String name, int minY, int height, byte[] grid) {}

    static Fixture load(String name) throws Exception {
        try (InputStream in = RealChunksTest.class.getResourceAsStream("/survey/" + name + ".vsfx")) {
            byte[] packed = in.readAllBytes();
            Inflater inf = new Inflater();
            inf.setInput(packed);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            while (!inf.finished()) out.write(buf, 0, inf.inflate(buf));
            inf.end();
            byte[] raw = out.toByteArray();
            ByteBuffer b = ByteBuffer.wrap(raw);
            int height = b.getShort(6) & 0xFFFF, minY = b.getShort(8);
            byte[] grid = new byte[48 * 48 * height];
            System.arraycopy(raw, 32, grid, 0, grid.length);
            return new Fixture(name, minY, height, grid);
        }
    }

    /** The fixture as a world: chunk (0, 0) is the centre, (-1..1, -1..1) around it. */
    static SurveyWorld world(Fixture f) {
        SurveyWorld w = new SurveyWorld(f.minY, f.height);
        for (int y = 0; y < f.height; y++)
            for (int gz = 0; gz < 48; gz++)
                for (int gx = 0; gx < 48; gx++) w.set(gx - 16, f.minY + y, gz - 16, f.grid[(y * 48 + gz) * 48 + gx]);
        return w.survey(0, 0, 0, 0).survey(-1, 0, -1, 0).survey(1, 0, 1, 0).survey(0, -1, 0, -1).survey(0, 1, 0, 1);
    }

    @TestFactory
    Stream<DynamicTest> givenRealChunks_whenMasked_thenNothingEnclosedLeaksAndTheSurfaceIsKept() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (String name : NAMES) {
            Fixture f = load(name);
            tests.add(dynamicTest(name, () -> {
                SurveyWorld w = world(f);
                ChunkSurvey s = w.surveyOf(0, 0);
                long[][] m = w.base(0, 0).shown();
                int hidden = 0, enclosedShown = 0, enclosed = 0;
                for (int y = f.minY; y < f.minY + f.height; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++) {
                            boolean sh = Cells.bit(m[(y - f.minY) >> 4], Cells.index(x, y, z));
                            if (!sh) hidden++;
                            CellKind k = s.kindAt(x, y, z);
                            if (k == CellKind.SURFACE) assertTrue(sh, "surface cell " + x + " " + y + " " + z);
                            boolean touches = touchesSurface(w, x, y, z);
                            if (k != CellKind.SURFACE && !touches) assertFalse(sh, k + " cell without a surface neighbour " + x + " " + y + " " + z);
                            if (k == CellKind.ENCLOSED) { enclosed++; if (sh) enclosedShown++; }
                        }
                System.out.printf("%s: %d of %d cells hidden, %d enclosed (%d of them next to the surface, shown)%n", name, hidden, 256 * f.height, enclosed, enclosedShown);
                assertTrue(hidden > 0);
            }));
            tests.add(dynamicTest(name + " sealed rooms stay hidden from every mouth", () -> {
                SurveyWorld w = world(f);
                ChunkSurvey s = w.surveyOf(0, 0);
                WorldCells cells = w.cells();
                int searched = 0;
                for (RoomInfo room : s.rooms()) {
                    if (!room.mouth()) continue;
                    int local = room.id().local();
                    for (int sec = 0; sec < f.height >> 4 && searched < 6; sec++) {
                        int seed = s.seed(local, (f.minY >> 4) + sec);
                        if (seed < 0) continue;
                        int x = seed & 15, z = (seed >> 4) & 15, y = f.minY + sec * 16 + (seed >> 8);
                        ViewerState v = new ViewerState(SurveyWorld.ID, f.minY, f.height >> 4);
                        for (int cx = -1; cx <= 1; cx++) for (int cz = -1; cz <= 1; cz++) if (w.surveyOf(cx, cz) != null) v.sent(cx, cz, w.base(cx, cz).shown(), false);
                        RevealSearch.Expansion e = RevealSearch.expand(cells, RevealSearch.search(cells, x + 0.5, y + 1.62, z + 0.5, RevealSearch.Settings.DEFAULT), v, p -> false);
                        for (Map.Entry<Long, long[]> sec2 : e.sections.entrySet()) {
                            int cx = RevealSearch.sectionX(sec2.getKey()), cz = RevealSearch.sectionZ(sec2.getKey());
                            ChunkSurvey cs = w.surveyOf(cx, cz);
                            int y0 = f.minY + RevealSearch.sectionIndex(sec2.getKey()) * 16;
                            for (int k = 0; k < 4096; k++) {
                                if (!Cells.bit(sec2.getValue(), k)) continue;
                                int r = cs.roomAt(cx * 16 + (k & 15), y0 + (k >> 8), cz * 16 + ((k >> 4) & 15));
                                if (r > 0) assertFalse(cs.room(r).sealed(), "a cell of a sealed room was revealed from room " + local);
                            }
                        }
                        searched++;
                        break;
                    }
                }
            }));
        }
        return tests.stream();
    }

    static boolean touchesSurface(SurveyWorld w, int x, int y, int z) {
        int[][] six = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : six) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            ChunkSurvey n = w.surveyOf(nx >> 4, nz >> 4);
            if (n != null && n.kindAt(nx, ny, nz) == CellKind.SURFACE) return true;
        }
        return false;
    }
}
