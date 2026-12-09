package at.esoren.vystormantixray.wire;

/**
 * The wire layout of a chunk section's biome container on this server (AntiXray 0.4.2, the same detection as Vystorm
 * Core 0.84.0). Up to 26.3 a section holds 4x4x4 biome cells (64 entries, palettes up to 3 bits, quart resolution);
 * 26.4 stores one biome per block (16x16x16 = 4096 entries, palettes up to 8 bits). Read once from the server's own
 * biome {@code Strategy}, so the chunk parsers follow the server instead of a version list. Immutable; any thread.
 *
 * <p>Internal: not part of the public API; may change or disappear in any version.
 *
 * @param entries      biome cells per section (64 or 4096)
 * @param maxIndirect  highest bits value that still carries a palette; above it the ids are global
 * @param perAxis      cells per axis in a section (4 or 16); a cell is {@code 16 / perAxis} blocks wide
 */
public record BiomeLayout(int entries, int maxIndirect, int perAxis) {
    /** 26.2 and 26.3: 4x4x4 cells, palettes up to 3 bits. Also the layout outside a server (unit tests). */
    public static final BiomeLayout QUART = new BiomeLayout(64, 3, 4);
    /** 26.4: one biome per block, palettes up to 8 bits. */
    public static final BiomeLayout BLOCK = new BiomeLayout(4096, 8, 16);

    public BiomeLayout {
        if (perAxis < 1 || perAxis > 16 || 16 % perAxis != 0 || entries != perAxis * perAxis * perAxis)
            throw new IllegalArgumentException("biome layout " + entries + " entries / " + perAxis + " per axis");
        if (maxIndirect < 0 || maxIndirect > 16) throw new IllegalArgumentException("biome palette width " + maxIndirect);
    }

    /** Blocks per cell edge (4 for quart cells, 1 for per-block biomes). */
    public int cellSize() { return 16 / perAxis; }

    private static volatile BiomeLayout current;
    private static volatile String problem;

    /**
     * This server's layout. Outside a Minecraft server (no {@code net.minecraft} classes: unit tests) {@link #QUART}.
     * On a server whose biome strategy cannot be read: {@link #QUART} too, and {@link #problem()} names why; the
     * startup self-test (which parses a real chunk) then decides.
     */
    public static BiomeLayout current() {
        BiomeLayout layout = current;
        if (layout != null) return layout;
        synchronized (BiomeLayout.class) {
            if (current == null) {
                try { current = detect(); }
                catch (ClassNotFoundException noServer) { current = QUART; }
                catch (ReflectiveOperationException | RuntimeException | LinkageError unknown) {
                    current = QUART;
                    problem = "biome container layout unknown (" + unknown.getClass().getSimpleName() + ": " + unknown.getMessage() + ")";
                }
            }
            return current;
        }
    }

    /** Why the layout could not be read from the server, or null when it was (or there is no server). */
    public static String problem() { current(); return problem; }

    /** Tests only: forces a layout (null = detect again). */
    static void force(BiomeLayout layout) { synchronized (BiomeLayout.class) { current = layout; problem = null; } }

    private static BiomeLayout detect() throws ReflectiveOperationException {
        Class<?> factory = Class.forName("net.minecraft.world.level.chunk.PalettedContainerFactory");
        Class<?> registryAccess = Class.forName("net.minecraft.core.RegistryAccess");
        Class<?> serverClass = Class.forName("net.minecraft.server.MinecraftServer");
        Object server = serverClass.getMethod("getServer").invoke(null);
        if (server == null) throw new IllegalStateException("no running server");
        Object access = serverClass.getMethod("registryAccess").invoke(server);
        Object containers = factory.getMethod("create", registryAccess).invoke(null, access);
        Object strategy = factory.getMethod("biomeStrategy").invoke(containers);
        return of(strategy);
    }

    /**
     * The layout of a {@code net.minecraft.world.level.chunk.Strategy}: its entry count and the highest bit count whose
     * configuration is not the global palette.
     */
    static BiomeLayout of(Object strategy) throws ReflectiveOperationException {
        Class<?> type = Class.forName("net.minecraft.world.level.chunk.Strategy");
        int entries = (int) type.getMethod("entryCount").invoke(strategy);
        java.lang.reflect.Method config = type.getDeclaredMethod("getConfigurationForBitCount", int.class);
        config.setAccessible(true);
        Class<?> global = Class.forName("net.minecraft.world.level.chunk.Configuration$Global");
        int maxIndirect = 0;
        for (int bits = 1; bits <= 16; bits++) {
            if (global.isInstance(config.invoke(strategy, bits))) break;
            maxIndirect = bits;
        }
        int perAxis = (int) Math.round(Math.cbrt(entries));
        return new BiomeLayout(entries, maxIndirect, perAxis);
    }
}
