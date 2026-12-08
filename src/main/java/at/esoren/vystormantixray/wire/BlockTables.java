package at.esoren.vystormantixray.wire;

/**
 * Facts about the server's global block state ids that the section format needs: which ids are air (they do not count
 * as blocks), which hold a fluid, and how many bits a direct (paletteless) container uses. With terrain facts
 * ({@link #withTerrain}) also the {@link at.esoren.vystormantixray.mask.Terrain} kind of every id, which ids may fill a
 * hidden room above the ground ({@link #floor}), which ids a player can look through ({@link #passes}: closed doors and
 * trapdoors not) and which ids open a room when a block changes to them ({@link #opener}: open doors, trapdoors and
 * fence gates); without them every hidden cell is sent as the fill block and no room is opened.
 */
public final class BlockTables {
    final boolean[] air, fluid;
    final int directBits;
    final byte[] kinds;
    final boolean[] floor, passes, opener;

    public BlockTables(boolean[] air, boolean[] fluid) { this(air, fluid, null, null, null, null); }

    private BlockTables(boolean[] air, boolean[] fluid, byte[] kinds, boolean[] floor, boolean[] passes, boolean[] opener) {
        if (air.length != fluid.length || air.length < 2) throw new IllegalArgumentException("tables of different size");
        if (kinds != null && (kinds.length != air.length || floor.length != air.length || passes.length != air.length || opener.length != air.length))
            throw new IllegalArgumentException("terrain tables of another size");
        this.air = air;
        this.fluid = fluid;
        this.directBits = 32 - Integer.numberOfLeadingZeros(air.length - 1);
        this.kinds = kinds;
        this.floor = floor;
        this.passes = passes;
        this.opener = opener;
    }

    /** The same tables with the terrain facts per id. */
    public BlockTables withTerrain(byte[] kinds, boolean[] floor, boolean[] passes, boolean[] opener) {
        return new BlockTables(air, fluid, kinds.clone(), floor.clone(), passes.clone(), opener.clone());
    }

    public boolean hasTerrain() { return kinds != null; }

    public int size() { return air.length; }

    public boolean air(int id) { return air[id]; }

    public boolean fluid(int id) { return fluid[id]; }

    public int directBits() { return directBits; }

    public byte kind(int id) { return kinds == null ? 0 : kinds[id]; }

    /** Whether this id may fill a hidden room above the ground. */
    public boolean floor(int id) { return floor != null && floor[id]; }

    /** Whether a block changing to this id may open a room (an open door, trapdoor or fence gate). */
    public boolean opener(int id) { return opener != null && id >= 0 && id < opener.length && opener[id]; }

    /** Per id whether a player can look through it (null without terrain facts). */
    public boolean[] passes() { return passes; }
}
