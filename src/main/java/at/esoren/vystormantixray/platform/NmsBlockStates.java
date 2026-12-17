package at.esoren.vystormantixray.platform;

import static at.esoren.vystormantixray.platform.Nms.call;
import static at.esoren.vystormantixray.platform.Nms.cls;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * The server's global block state registry, looked up by reflection for {@link Nms}: the air, fluid and terrain tables,
 * default state ids, and the conversions between state ids, Bukkit block data and block update packets.
 * The tables are built on the server thread; the id conversions work on any thread.
 */
final class NmsBlockStates {
    private final Class<?> blockUpdate;
    private final Object stateRegistry;
    private final Method registrySize, registryById, registryId, isAir, fluidState, fluidEmpty, defaultState;
    private final Class<?> blocks;

    /** Looks the registry up in the order {@link Nms} always did; throws with the first missing name. */
    NmsBlockStates(Class<?> blockUpdate) throws ReflectiveOperationException {
        this.blockUpdate = blockUpdate;
        Class<?> block = cls("net.minecraft.world.level.block.Block"), state = cls("net.minecraft.world.level.block.state.BlockState");
        stateRegistry = block.getField("BLOCK_STATE_REGISTRY").get(null);
        Class<?> idMapper = stateRegistry.getClass();
        registrySize = idMapper.getMethod("size");
        registryById = idMapper.getMethod("byId", int.class);
        registryId = block.getMethod("getId", state);
        Class<?> stateBase = cls("net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase");
        isAir = stateBase.getMethod("isAir");
        fluidState = stateBase.getMethod("getFluidState");
        fluidEmpty = cls("net.minecraft.world.level.material.FluidState").getMethod("isEmpty");
        defaultState = block.getMethod("defaultBlockState");
        blocks = cls("net.minecraft.world.level.block.Blocks");
    }

    /** Number of global block states. */
    int size() { return (int) call(registrySize, stateRegistry); }

    /** The block state with this global id (null when unknown). */
    Object byId(int id) { return call(registryById, stateRegistry, id); }

    /** Air and fluid flags of every global block state id, in {@code air} and {@code fluid}. */
    void airAndFluid(boolean[] air, boolean[] fluid) {
        for (int i = 0; i < air.length; i++) {
            Object s = byId(i);
            if (s == null) { air[i] = true; continue; }
            air[i] = (boolean) call(isAir, s);
            fluid[i] = !(boolean) call(fluidEmpty, call(fluidState, s));
        }
    }

    /** The terrain kind of every state by its Bukkit block type, and what a hidden cell above the ground is sent as. */
    at.esoren.vystormantixray.wire.BlockTables terrain(at.esoren.vystormantixray.wire.BlockTables plain, int n, boolean[] air, boolean[] fluid)
            throws ReflectiveOperationException {
        // CraftMagicNumbers.getMaterial(Block) exists on Paper, Purpur and Spigot alike (CraftBlockData's factory does not)
        Method material = cls("org.bukkit.craftbukkit.util.CraftMagicNumbers").getMethod("getMaterial", cls("net.minecraft.world.level.block.Block"));
        Class<?> base = cls("net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase");
        Method blockOf = base.getMethod("getBlock"), hasEntity = base.getMethod("hasBlockEntity"), light = base.getMethod("getLightEmission");
        Class<?> property = cls("net.minecraft.world.level.block.state.properties.Property");
        Object open = cls("net.minecraft.world.level.block.state.properties.BlockStateProperties").getField("OPEN").get(null);
        Class<?> holder = cls("net.minecraft.world.level.block.state.StateHolder");
        Method hasProperty = holder.getMethod("hasProperty", property), getValue = holder.getMethod("getValue", property);
        byte[] kinds = new byte[n];
        boolean[] floor = new boolean[n], passes = new boolean[n], opener = new boolean[n];
        for (int i = 0; i < n; i++) {
            Object s = call(registryById, stateRegistry, i);
            if (s == null || air[i]) { kinds[i] = at.esoren.vystormantixray.mask.Terrain.OPEN; passes[i] = true; continue; }
            org.bukkit.Material m = (org.bukkit.Material) material.invoke(null, blockOf.invoke(s));
            if (m == null) throw new IllegalStateException("no block type for state " + i);
            String name = m.name();
            byte kind = at.esoren.vystormantixray.mask.Terrain.kind(name, false, m.isOccluding());
            kinds[i] = kind;
            boolean door = org.bukkit.Tag.DOORS.isTagged(m) || org.bukkit.Tag.TRAPDOORS.isTagged(m);
            boolean isOpen = (boolean) hasProperty.invoke(s, open) && (boolean) getValue.invoke(s, open);
            // a player looks through every block that is not opaque, except a closed door or trapdoor
            passes[i] = (kind == at.esoren.vystormantixray.mask.Terrain.OPEN || kind == at.esoren.vystormantixray.mask.Terrain.LEAF) && (!door || isOpen);
            opener[i] = isOpen && (door || org.bukkit.Tag.FENCE_GATES.isTagged(m));
            floor[i] = (kind == at.esoren.vystormantixray.mask.Terrain.BUILT || kind == at.esoren.vystormantixray.mask.Terrain.GROUND)
                    && !fluid[i] && !at.esoren.vystormantixray.mask.Terrain.isValuable(name)
                    && !(boolean) hasEntity.invoke(s) && (int) light.invoke(s) == 0;
        }
        return plain.withTerrain(kinds, floor, passes, opener);
    }

    /** The global id of a block's default state by its field name in Blocks (e.g. "STONE"). */
    int defaultId(String blockField) {
        try { return (int) call(registryId, null, call(defaultState, blocks.getField(blockField).get(null))); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(blockField, e); }
    }

    /** The global id of a block state object. */
    int stateId(Object state) { return (int) call(registryId, null, state); }

    // ---- client blocks (found on first use; a server without them keeps the plugin running) ------------------------

    private volatile Constructor<?> blockUpdateCtor, blockPosCtor;
    private final Map<Class<?>, Method> dataState = new java.util.concurrent.ConcurrentHashMap<>();

    /** A block update packet that sets one cell to a global state id (any thread); null when it cannot be built here. */
    Object blockUpdate(int x, int y, int z, int stateId) {
        try {
            if (blockUpdateCtor == null) {
                Class<?> pos = cls("net.minecraft.core.BlockPos"), state = cls("net.minecraft.world.level.block.state.BlockState");
                blockPosCtor = pos.getConstructor(int.class, int.class, int.class);
                blockUpdateCtor = blockUpdate.getConstructor(pos, state);
            }
            Object s = call(registryById, stateRegistry, stateId);
            if (s == null) return null;
            return blockUpdateCtor.newInstance(blockPosCtor.newInstance(x, y, z), s);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) { return null; }
    }

    private volatile Method dataFactory;

    /**
     * Bukkit block data of a global state id (CraftBlockData.createData on Paper and Purpur, fromData on Spigot); null
     * when the id is unknown or the factory cannot be found.
     */
    org.bukkit.block.data.BlockData data(int stateId) {
        Object s = call(registryById, stateRegistry, stateId);
        if (s == null) return null;
        try {
            Method m = dataFactory;
            if (m == null) {
                Class<?> c = cls("org.bukkit.craftbukkit.block.data.CraftBlockData"), state = cls("net.minecraft.world.level.block.state.BlockState");
                try { m = c.getMethod("createData", state); } catch (NoSuchMethodException spigot) { m = c.getMethod("fromData", state); }
                dataFactory = m;
            }
            return (org.bukkit.block.data.BlockData) m.invoke(null, s);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) { return null; }
    }

    /** The global state id of Bukkit block data (CraftBlockData.getState on Paper, Purpur and Spigot). */
    int dataId(org.bukkit.block.data.BlockData data) {
        Method m = dataState.computeIfAbsent(data.getClass(), c -> {
            try { return c.getMethod("getState"); } catch (NoSuchMethodException e) { throw new IllegalStateException("no getState on " + c.getName(), e); }
        });
        return (int) call(registryId, null, call(m, data));
    }
}
