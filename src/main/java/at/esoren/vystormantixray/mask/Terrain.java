package at.esoren.vystormantixray.mask;

import java.util.Locale;
import java.util.Set;

/**
 * The terrain surface of a chunk, found from its blocks (pure, no server). Every block type has one kind:
 *
 * <ul>
 *   <li>{@link #TREE}: natural logs, wood, stems and hyphae (not stripped ones), leaves, huge-mushroom blocks, wart
 *   blocks, shroomlights, bee nests, creaking hearts, mangrove roots. The sky passes through them: a tree is never a
 *   roof.</li>
 *   <li>{@link #GROUND}: natural terrain (stone and its kinds, deepslate, dirt, grass, sand, gravel, clay, mud,
 *   terracotta, snow blocks, packed and blue ice, ores, netherrack, end stone, bedrock ...).</li>
 *   <li>{@link #BUILT}: every other full opaque block (planks, cobblestone, bricks, glass blocks are not opaque ...).</li>
 *   <li>{@link #OPEN}: air, fluids and every block that is not opaque.</li>
 * </ul>
 *
 * Per column two heights follow (as an index from the bottom of the world, the first cell above the block):
 * {@code top}, above the highest opaque block that is not part of a tree (what covers the column once trees are
 * looked through), and {@code ground}, above the highest natural ground block (the terrain surface: everything above it
 * stands on the land, such as trees, houses and towers; everything below it is underground).
 *
 * <p>Logs are also building blocks, so a column counts as covered only by a tree ({@link #settle}) when leaves (or a
 * huge-mushroom cap) lie above its cover and its cover is not far below the ground around it: a log cabin without leaves
 * on its roof, or a shaft or pit dug into the ground and capped with logs and leaves, keep the survey's answer. In the
 * same way a column's ground is never taken lower than the ground around it (minus a few blocks): a dug-out space under a
 * building lid stays underground and is sent as stone.
 */
public final class Terrain {
    private Terrain() {}

    /** {@link #LEAF}: leaves and the caps of huge mushrooms and fungi (a tree's crown). */
    public static final byte OPEN = 0, TREE = 1, GROUND = 2, BUILT = 3, LEAF = 4;

    private static final Set<String> TREE_NAMES = Set.of("mushroom_stem", "bee_nest", "creaking_heart", "mangrove_roots",
            "muddy_mangrove_roots");

    private static final Set<String> LEAF_NAMES = Set.of("brown_mushroom_block", "red_mushroom_block", "nether_wart_block",
            "warped_wart_block", "shroomlight");

    private static final Set<String> GROUND_NAMES = Set.of("stone", "deepslate", "granite", "diorite", "andesite", "tuff",
            "calcite", "dripstone_block", "grass_block", "dirt", "coarse_dirt", "rooted_dirt", "podzol", "mycelium",
            "dirt_path", "farmland", "mud", "clay", "sand", "red_sand", "suspicious_sand", "gravel", "suspicious_gravel",
            "sandstone", "red_sandstone", "terracotta", "snow_block", "powder_snow", "packed_ice", "blue_ice", "moss_block",
            "pale_moss_block", "amethyst_block", "budding_amethyst", "smooth_basalt", "basalt", "blackstone", "netherrack",
            "soul_sand", "soul_soil", "magma_block", "end_stone", "bedrock", "sculk", "sculk_catalyst",
            "raw_iron_block", "raw_copper_block", "ancient_debris");

    /** The kind of a block type by its name (lower or upper case, without namespace). */
    public static byte kind(String name, boolean air, boolean occluding) {
        if (air) return OPEN;
        String n = name.toLowerCase(Locale.ROOT);
        int colon = n.indexOf(':');
        if (colon >= 0) n = n.substring(colon + 1);
        if (n.endsWith("_leaves") || LEAF_NAMES.contains(n)) return LEAF;
        if (isTree(n)) return TREE;
        if (!occluding) return OPEN;
        if (isGround(n)) return GROUND;
        return BUILT;
    }

    static boolean isTree(String n) {
        if (n.startsWith("stripped_")) return false;
        return n.endsWith("_log") || n.endsWith("_wood") || n.endsWith("_hyphae")
                || (n.endsWith("_stem") && !n.endsWith("pumpkin_stem") && !n.endsWith("melon_stem")) || TREE_NAMES.contains(n);
    }

    static boolean isGround(String n) {
        if (GROUND_NAMES.contains(n)) return true;
        if (n.endsWith("_ore") || n.endsWith("_nylium") || n.startsWith("infested_")) return true;
        return n.endsWith("_terracotta") && !n.contains("glazed");
    }

    /**
     * Blocks a hidden room must never be filled with (they would tell or tempt: ores, valuable and secret blocks).
     * Block entities and light sources are excluded by the server tables, not by name.
     */
    public static boolean isValuable(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int colon = n.indexOf(':');
        if (colon >= 0) n = n.substring(colon + 1);
        return n.endsWith("_ore") || n.equals("ancient_debris") || n.startsWith("raw_") || n.startsWith("infested_")
                || n.contains("diamond") || n.contains("emerald") || n.contains("gold") || n.contains("netherite")
                || n.contains("lapis") || n.equals("redstone_block") || n.equals("iron_block") || n.equals("coal_block")
                || n.contains("amethyst") || n.equals("tnt") || n.equals("spawner") || n.equals("trial_spawner")
                || n.equals("reinforced_deepslate") || n.equals("bedrock") || n.contains("command_block")
                || n.equals("barrier") || n.equals("structure_block") || n.equals("jigsaw") || n.contains("copper")
                || n.contains("obsidian") || n.contains("quartz") || n.equals("respawn_anchor") || n.equals("redstone_lamp")
                || n.equals("observer") || n.contains("sponge") || n.equals("target") || n.equals("note_block") || n.equals("crafter")
                || n.contains("shulker") || n.equals("sculk_catalyst") || n.equals("lodestone");
    }

    /** The block ids of one section, decoded on demand. */
    public interface Sections {
        /** The one id of a uniform section, or -1. */
        int uniform(int sec);

        /** The 4096 ids of a section that is not uniform ({@code k = y << 8 | z << 4 | x}). */
        int[] ids(int sec);
    }

    /**
     * Per column (index {@code z << 4 | x}), as an index from the world's bottom: the first cell above the cover
     * ({@code top}, trees looked through), above the natural ground ({@code ground}) and above the highest block that is not
     * open ({@code roof}, the column's top, leaves included); {@code leafy}: leaves lie above the cover.
     */
    public record Columns(int[] top, int[] ground, int[] roof, boolean[] leafy) {
        /** The lowest ground of all columns. */
        public int minGround() { int m = Integer.MAX_VALUE; for (int g : ground) m = Math.min(m, g); return m; }

        /** {@link #top} as absolute y. */
        public int[] topsAbsolute(int minY) { int[] out = new int[256]; for (int i = 0; i < 256; i++) out[i] = minY + top[i]; return out; }
    }

    /**
     * The raw heights of every column, read from the top down; a column without ground has ground 0 (the world's
     * bottom). Stops as soon as every column has found its ground. {@link #settle} applies the tree and ground rules.
     */
    public static Columns scan(Sections s, int sections, byte[] kinds) {
        int[] top = new int[256], ground = new int[256], roof = new int[256];
        boolean[] topDone = new boolean[256], groundDone = new boolean[256], roofDone = new boolean[256], leafy = new boolean[256];
        int left = 256;
        for (int sec = sections - 1; sec >= 0 && left > 0; sec--) {
            int u = s.uniform(sec);
            if (u >= 0) {
                byte k = kinds[u];
                if (k == OPEN) continue;
                int y = sec * 16 + 16;
                for (int c = 0; c < 256; c++) {
                    if (groundDone[c]) continue;
                    if (!roofDone[c]) { roofDone[c] = true; roof[c] = y; }
                    if (k == LEAF) { if (!topDone[c]) leafy[c] = true; continue; }
                    if (k == TREE) continue;
                    if (!topDone[c]) { topDone[c] = true; top[c] = y; }
                    if (k == GROUND) { groundDone[c] = true; ground[c] = y; left--; }
                }
                continue;
            }
            int[] ids = s.ids(sec);
            for (int c = 0; c < 256; c++) {
                if (groundDone[c]) continue;
                for (int ly = 15; ly >= 0; ly--) {
                    byte k = kinds[ids[ly << 8 | c]];
                    if (k == OPEN) continue;
                    int y = sec * 16 + ly + 1;
                    if (!roofDone[c]) { roofDone[c] = true; roof[c] = y; }
                    if (k == LEAF) { if (!topDone[c]) leafy[c] = true; continue; }
                    if (k == TREE) continue;
                    if (!topDone[c]) { topDone[c] = true; top[c] = y; }
                    if (k == GROUND) { groundDone[c] = true; ground[c] = y; left--; break; }
                }
            }
        }
        return new Columns(top, ground, roof, leafy);
    }

    /** How far a tree's cover may lie below the ground around it, and how far a column's ground. */
    static final int TREE_SLACK = 6, GROUND_SLACK = 3;
    /** A cover at most this far above the land around it counts as ground (paving), not as a roof. */
    static final int PAVING = 2;

    /**
     * The rules on the raw heights: {@code top} stays the tree-looked-through cover only for a column with leaves above
     * it whose cover is at most {@link #TREE_SLACK} below the ground around it (the median of a 9x9 window inside the
     * chunk); every other column gets its {@code roof} (trees not looked through, as before). {@code ground} is raised to
     * the ground around it minus {@link #GROUND_SLACK}. A chunk whose ground varies by at most {@link #GROUND_SLACK}
     * needs no window.
     */
    public static Columns settle(Columns raw) {
        int[] g = raw.ground(), top = raw.top().clone(), ground = g.clone();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int v : g) { min = Math.min(min, v); max = Math.max(max, v); }
        boolean flat = max - min <= GROUND_SLACK;
        int[] around = flat ? null : around(g);
        for (int c = 0; c < 256; c++) {
            int near = flat ? min : around[c];
            if (!raw.leafy()[c] || top[c] < near - TREE_SLACK) top[c] = Math.max(top[c], raw.roof()[c]);
            ground[c] = Math.max(ground[c], near - GROUND_SLACK);
            // a cover at the level of the land around it (paving, a plaza, a lid over a dug-out base) is the ground: what
            // is below it is underground, also when no natural block lies between
            if (raw.top()[c] <= near + PAVING) ground[c] = Math.max(ground[c], raw.top()[c]);
        }
        return new Columns(top, ground, raw.roof(), raw.leafy());
    }

    /**
     * Per column the ground around it: the median of every second column of the 9x9 window inside the chunk (25
     * values, clamped at the chunk's edge), computed only for a column that lies more than {@link #GROUND_SLACK} below
     * the highest ground of its window; for the others their own ground (which the rules never lower).
     */
    static int[] around(int[] g) {
        int[] rowMax = new int[256], winMax = new int[256], out = new int[256];
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int m = Integer.MIN_VALUE;
                for (int dx = Math.max(0, x - 4); dx <= Math.min(15, x + 4); dx++) m = Math.max(m, g[z << 4 | dx]);
                rowMax[z << 4 | x] = m;
            }
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int m = Integer.MIN_VALUE;
                for (int dz = Math.max(0, z - 4); dz <= Math.min(15, z + 4); dz++) m = Math.max(m, rowMax[dz << 4 | x]);
                winMax[z << 4 | x] = m;
            }
        int[] buf = new int[25];
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int c = z << 4 | x;
                if (g[c] >= winMax[c] - GROUND_SLACK) { out[c] = g[c]; continue; }
                int n = 0;
                for (int dz = -4; dz <= 4; dz += 2)
                    for (int dx = -4; dx <= 4; dx += 2) {
                        int xx = Math.max(0, Math.min(15, x + dx)), zz = Math.max(0, Math.min(15, z + dz));
                        buf[n++] = g[zz << 4 | xx];
                    }
                java.util.Arrays.sort(buf, 0, n);
                out[c] = buf[n / 2];
            }
        return out;
    }

    private static final long LANE_LOW = 0x0001_0001_0001_0001L, LANE_HIGH = 0x8000_8000_8000_8000L;

    /**
     * The mask with every cell of a tree-covered column shown from its cover {@code top} up to its {@code roof} (the
     * cells only trees lie above: {@link #settle} gives every column that is not tree-covered a top at its roof) and
     * their six neighbours inside the chunk. The cells from the roof up are the survey's sky column already. Returns {@code shown} itself when no column is tree-covered;
     * never writes into it.
     *
     * @param roof per column, as an index from the world's bottom
     */
    public static long[][] trees(long[][] shown, int[] top, int[] roof) {
        int sections = shown.length, lo = Integer.MAX_VALUE, hi = -1;
        for (int c = 0; c < 256; c++)
            if (top[c] < roof[c]) { lo = Math.min(lo, top[c]); hi = Math.max(hi, roof[c]); }
        if (hi < 0) return shown;
        long[][] region = new long[sections][];
        for (int y = lo; y < hi; y++) {
            int sec = y >> 4;
            if (sec >= sections) break;
            long[] w = region[sec];
            if (w == null) region[sec] = w = new long[Cells.WORDS];
            int ly = y & 15;
            for (int c = 0; c < 256; c++) if (y >= top[c] && y < roof[c]) { int k = ly << 8 | c; w[k >>> 6] |= 1L << (k & 63); }
        }
        long[][] out = shown.clone();
        for (int sec = 0; sec < sections; sec++) {
            long[] below = sec > 0 ? region[sec - 1] : null, here = region[sec], above = sec + 1 < sections ? region[sec + 1] : null;
            if (here == null && below == null && above == null) continue;
            long[] d = new long[Cells.WORDS];
            for (int i = 0; i < Cells.WORDS; i++) {
                long w = here == null ? 0 : here[i];
                long acc = w;
                if (w != 0) {
                    acc |= (w << 1) & ~LANE_LOW;
                    acc |= (w >>> 1) & ~LANE_HIGH;
                    acc |= w << 16;
                    acc |= w >>> 16;
                }
                if (here != null) {
                    if ((i & 3) != 0) acc |= here[i - 1] >>> 48; // z - 1 row of the previous word moves to z
                    if ((i & 3) != 3) acc |= here[i + 1] << 48;
                    if (i >= 4) acc |= here[i - 4];
                    if (i < 60) acc |= here[i + 4];
                }
                if (i < 4 && below != null) acc |= below[i + 60];
                if (i >= 60 && above != null) acc |= above[i - 60];
                d[i] = acc;
            }
            out[sec] = Cells.or(shown[sec], d);
        }
        return out;
    }
}
