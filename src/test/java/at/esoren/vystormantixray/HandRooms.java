package at.esoren.vystormantixray;

import Vystorm.vystorm_core.survey.internal.CellClass;

/**
 * The hand-made test area (like the spike's test A, smaller): flat ground with its top block at y 39 over chunks
 * 0..3 x 0..2; a sealed cave S1; a shaft from the surface down to a tunnel that ends in room R (R crosses the section
 * border at y 16 and the chunk border at x 48); a second sealed room S2 behind a one-block wall at x 51 (also across
 * y 16); a closed hut on the surface with an interior.
 */
public final class HandRooms {
    public static final int MIN_Y = -64, HEIGHT = 128, GROUND = 39;
    public static final int[] S1 = {6, 10, 6, 12, 14, 12};
    public static final int[] SHAFT = {24, 20, 24, 25, 39, 25};
    public static final int[] TUNNEL = {26, 20, 24, 40, 22, 25};
    public static final int[] R = {41, 14, 20, 50, 20, 30};
    public static final int[] S2 = {52, 14, 22, 55, 19, 26};
    public static final int[] WALL = {51, 17, 24};
    public static final int[] HUT = {4, 40, 36, 10, 44, 42}, HUT_AIR = {5, 40, 37, 9, 43, 41};
    public static final int[] ORE = {8, 5, 8};

    public static SurveyWorld build() {
        SurveyWorld w = new SurveyWorld(MIN_Y, HEIGHT);
        w.sky(0, 0, 3, 2, GROUND + 1);
        box(w, S1, CellClass.AIR);
        box(w, SHAFT, CellClass.AIR);
        box(w, TUNNEL, CellClass.AIR);
        box(w, R, CellClass.AIR);
        box(w, S2, CellClass.AIR);
        box(w, HUT, CellClass.OPAQUE);
        box(w, HUT_AIR, CellClass.AIR);
        return w.survey(0, 0, 3, 2);
    }

    static void box(SurveyWorld w, int[] b, byte cls) { w.box(b[0], b[1], b[2], b[3], b[4], b[5], cls); }

    public static boolean in(int[] b, int x, int y, int z) { return x >= b[0] && x <= b[3] && y >= b[1] && y <= b[4] && z >= b[2] && z <= b[5]; }
}
