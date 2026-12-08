package at.esoren.vystormantixray.platform;

import at.esoren.vystormantixray.ChunkMasks;
import at.esoren.vystormantixray.Engine;
import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.WorldMasks;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.Terrain;
import at.esoren.vystormantixray.wire.SectionIndex;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.wire.Bytes;
import at.esoren.vystormantixray.wire.ChunkPacket;
import at.esoren.vystormantixray.wire.SmallPackets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * The per-viewer packet filter. {@link #decide} runs on the packet object right before the encoder: it drops packets
 * that name hidden cells and tells which packets the byte side must rewrite. {@link #rewrite} runs on the encoded
 * bytes of those packets (packet id plus body) and returns new bytes; the packet objects are never changed.
 */
public final class Filter implements Rules {
    /** What the byte side does with the next encoded buffer. */
    public enum Kind { CHUNK, LIGHT, SECTION }

    /** Marker: drop the packet. */
    public static final Object DROP = new Object();

    private final Nms nms;
    private final Engine engine;
    /** How this server writes bitsets (found by the self-test). */
    private final boolean bitsetBytes;

    public Filter(Nms nms, Engine engine, boolean bitsetBytes) {
        this.nms = nms;
        this.engine = engine;
        this.bitsetBytes = bitsetBytes;
        this.blockPacket = nms == null ? (x, y, z, s) -> null : nms::blockUpdate;
    }

    /** Builds a block update packet for one cell and a global state id (null when it cannot be built). */
    public interface BlockPacket { Object make(int x, int y, int z, int state); }

    private BlockPacket blockPacket;

    /** Tests: block update packets without a server. */
    public Filter blockPackets(BlockPacket p) { blockPacket = p; return this; }

    public Nms nms() { return nms; }

    /** Whether this viewer's packets are filtered at all: masked and not under a one-time reveal-all. */
    public static boolean filters(Viewer v) { return v.masked && !v.revealAll; }

    @Override public boolean filtering(Viewer v) { return engine.broken() == null && filters(v); }

    @Override public Kind kindOf(int id) {
        return id < 0 ? null : id == nms.chunkId ? Kind.CHUNK : id == nms.lightId ? Kind.LIGHT : id == nms.sectionId ? Kind.SECTION : null;
    }

    /** The packet itself (pass), {@link #DROP}, a {@link Kind} (pass to the encoder, rewrite the bytes) or a smaller bundle. */
    @Override public Object decide(Viewer v, Object msg) {
        Class<?> c = msg.getClass();
        if (c == nms.chunkPacket) {
            int[] at = nms.chunkPacketPos(msg);
            v.heldChunks.add(ViewerState.key(at[0], at[1]));
        }
        if (c == nms.forgetChunk) {
            int[] p = nms.forgetPos(msg);
            v.heldChunks.remove(ViewerState.key(p[0], p[1]));
            ChunkMasks.forgotten(engine, v, p[0], p[1]); // what he had revealed there is kept (seen memory)
            return msg;
        }
        if (engine.broken() != null || !filters(v)) return msg;
        if (c == nms.chunkPacket) return Kind.CHUNK;
        if (c == nms.lightPacket) return Kind.LIGHT;
        if (c == nms.sectionPacket) return Kind.SECTION;
        if (c == nms.blockUpdate) {
            int[] p = nms.blockUpdatePos(msg);
            // a door, trapdoor or fence gate that opens: the chunk goes out again, so a room behind it opens
            if (ChunkMasks.opens(engine, nms.blockUpdateState(msg)) && !v.state.hidden(p[0], p[1], p[2]))
                engine.resend(v.state.world(), p[0] >> 4, p[2] >> 4);
            if (!v.state.hidden(p[0], p[1], p[2])) return msg;
            int[] at = p;
            return hiddenBlock(v, p[0], p[1], p[2], nms.blockUpdateState(msg), msg, s -> blockPacket.make(at[0], at[1], at[2], s));
        }
        if (c == nms.blockEntityData) return drop(v, nms.blockEntityPos(msg), "BlockEntityData", msg);
        if (c == nms.blockEvent) return drop(v, nms.blockEventPos(msg), "BlockEvent", msg);
        if (c == nms.blockDestruction) return drop(v, nms.blockDestructionPos(msg), "BlockDestruction", msg);
        if (c == nms.levelEvent) { int[] p = nms.levelEventPos(msg); return p == null ? msg : drop(v, p, "LevelEvent", msg); }
        if (c == nms.sound) return drop(v, floor(nms.soundPos(msg)), "Sound", msg);
        if (c == nms.particles) return drop(v, floor(nms.particlePos(msg)), "Particles", msg);
        if (c == nms.addEntity) {
            if (!engine.hideEntities) return msg;
            int[] p = floor(nms.addEntityPos(msg));
            if (v.state.hidden(p[0], p[1], p[2]) || v.state.hidden(p[0], p[1] + 1, p[2])) {
                if (!engine.suppressSpawn(v, nms.addEntityId(msg))) return msg;
                engine.stats.inc("dropped.AddEntity");
                return DROP;
            }
            return msg;
        }
        if (c == nms.playerInfoRemove) {
            for (UUID u : nms.profileIds(msg)) if (v.hiddenPlayers.contains(u)) { engine.stats.inc("dropped.PlayerInfoRemove"); return DROP; }
            return msg;
        }
        if (c == nms.bundlePacket) {
            // only when the server's unbundler sits behind this filter (it moves it back right after): the bundled
            // packets are judged one by one, chunk, light and section packets in it are rewritten by their bytes
            engine.stats.inc("bundlesFiltered");
            List<Object> keep = keep(nms.subPackets(msg), sub -> decide(v, sub));
            if (keep == null) return msg;
            if (keep.isEmpty()) return DROP;
            return nms.bundle(keep);
        }
        return msg;
    }

    /** The packets of a bundle that pass (packets themselves, also those to rewrite); null when none is dropped. */
    public static List<Object> keep(List<Object> subs, Function<Object, Object> decide) {
        List<Object> out = new ArrayList<>(subs.size());
        boolean changed = false;
        for (Object s : subs) {
            Object d = decide.apply(s);
            if (d == DROP) { changed = true; continue; }
            if (d instanceof Kind || d == s) out.add(s);
            else { out.add(d); changed = true; }
        }
        return changed ? out : null;
    }

    /**
     * A block update with {@code state} at a cell hidden for this viewer: passes when it is the Core client block the
     * viewer is shown there, becomes the cell's mask block when it ends one (a restore), is dropped otherwise (as every
     * update at a hidden cell before 0.2.2). {@code withState} builds the replacement packet.
     */
    public Object hiddenBlock(Viewer v, int x, int y, int z, int state, Object msg, java.util.function.IntFunction<Object> withState) {
        ViewerState.Layer layer = v.state.layer();
        // a cell hidden again before a plugin restored what was hidden there: the client still shows it as it was, so
        // the restore's own update becomes the mask block (never the restored block)
        ViewChunk covered = layer.chunk(x >> 4, z >> 4);
        if (covered != null && covered.takeCoverPending((y - layer.minY()) >> 4, at.esoren.vystormantixray.mask.Cells.index(x, y, z))) {
            Object masked = withState.apply(maskOrFill(layer, x, y, z));
            engine.stats.inc("covered.masked");
            return masked == null ? DROP : masked;
        }
        int out = v.cells.decide(x, y, z, state, () -> maskId(layer, x, y, z));
        if (out == state) { engine.stats.inc("clientBlocks.passed"); return msg; }
        if (out < 0) { engine.stats.inc("dropped.BlockUpdate"); return DROP; }
        Object masked = withState.apply(out);
        if (masked == null) { engine.stats.inc("dropped.BlockUpdate"); return DROP; } // never the real block
        engine.stats.inc("clientBlocks.masked");
        return masked;
    }

    /** The block a hidden cell was sent as, or its world's fill block when that is not known. */
    int maskOrFill(ViewerState.Layer layer, int x, int y, int z) { return maskOrFill(engine, layer, x, y, z); }

    /** As {@link #maskOrFill(ViewerState.Layer, int, int, int)}, for both paths (the Core path has no filter of its own). */
    public static int maskOrFill(Engine engine, ViewerState.Layer layer, int x, int y, int z) {
        int m = maskId(layer, x, y, z);
        if (m >= 0) return m;
        WorldMasks wm = engine.world(layer.world());
        int sec = (y - layer.minY()) >> 4;
        return wm == null || sec < 0 || sec >= wm.fill().length ? -1 : wm.fill()[sec];
    }

    /** The block a hidden cell was sent as with its chunk, -1 when not known. */
    public static int maskId(ViewerState.Layer layer, int x, int y, int z) {
        ViewChunk vc = layer.chunk(x >> 4, z >> 4);
        if (vc == null) return -1;
        return vc.maskId((y - layer.minY()) >> 4, at.esoren.vystormantixray.mask.Cells.index(x, y, z));
    }

    @Override public List<Object> answer(Viewer v, at.esoren.vystormantixray.mask.ClientCells.Answers a) {
        ViewerState.Layer layer = v.state.layer();
        if (engine.broken() != null || !filters(v) || !a.world().equals(layer.world())) return List.of();
        List<Object> out = new ArrayList<>();
        v.cells.apply(a.cells(), a.states(), new at.esoren.vystormantixray.mask.ClientCells.Client() {
            @Override public boolean hidden(int x, int y, int z) { return layer.hidden(x, y, z); }
            @Override public int mask(int x, int y, int z) { return maskId(layer, x, y, z); }
            @Override public void send(int x, int y, int z, int state) {
                Object p = blockPacket.make(x, y, z, state);
                if (p != null) out.add(p);
            }
        });
        if (!out.isEmpty()) engine.stats.add("clientBlocks.corrected", out.size());
        return out;
    }

    private Object drop(Viewer v, int[] p, String what, Object msg) {
        if (!v.state.hidden(p[0], p[1], p[2])) return msg;
        engine.stats.inc("dropped." + what);
        return DROP;
    }

    static int[] floor(double[] d) { return new int[] {(int) Math.floor(d[0]), (int) Math.floor(d[1]), (int) Math.floor(d[2])}; }

    @Override public UUID worldOf(Viewer v, Object msg) {
        Class<?> c = msg.getClass();
        if (c != nms.respawnPacket && c != nms.loginPacket) return null;
        Object key = nms.dimensionOf(msg);
        Engine.Dim d = engine.dimension(key);
        if (d != null) return d.world();
        // a world this plugin could not map at load: found by its key's name, else (last resort) the player's world
        org.bukkit.World byKey = nms.worldByKey(key);
        if (byKey != null) return byKey.getUID();
        return v.player == null ? null : v.player.getWorld().getUID();
    }

    @Override public void passing(Viewer v, Object msg) {
        Class<?> c = msg.getClass();
        if (c == nms.startConfiguration) { v.heldChunks.clear(); ChunkMasks.reset(engine, v); return; } // the client drops its world when it goes back to configuration
        if (c != nms.respawnPacket && c != nms.loginPacket) return;
        UUID w = worldOf(v, msg);
        if (w == null || w.equals(v.state.world())) return;
        v.heldChunks.clear();
        ChunkMasks.worldChanged(engine, v); // before the old world's chunks are dropped (seen memory)
        Engine.Dim d = engine.dimension(nms.dimensionOf(msg));
        if (d != null) { v.state.world(w, d.minY(), d.sections()); return; }
        WorldMasks wm = engine.world(w);
        if (wm != null) { v.state.world(w, wm.minY(), wm.sections()); return; }
        org.bukkit.World bw = org.bukkit.Bukkit.getWorld(w);
        if (bw != null) v.state.world(w, bw.getMinHeight(), (bw.getMaxHeight() - bw.getMinHeight()) >> 4);
    }

    @Override public boolean isBundle(Object msg) { return msg.getClass() == nms.bundlePacket; }

    @Override public boolean pipelineEvent(Object msg) { return msg.getClass() == nms.bundlePacket || !nms.packetBase.isInstance(msg); }

    /** Whether a chunk packet of this world must wait for its survey. */
    @Override public boolean mustHold(Viewer v, Object msg, UUID world) {
        if (engine.broken() != null || !filters(v) || msg.getClass() != nms.chunkPacket) return false;
        WorldMasks wm = engine.protectedWorld(world != null ? world : playerWorld(v));
        if (wm == null) return false;
        int[] p = nms.chunkPacketPos(msg);
        return wm.record(p[0], p[1]) == null;
    }

    @Override public int[] chunkPos(Object msg) { return nms.chunkPacketPos(msg); }

    static UUID playerWorld(Viewer v) { return v.player == null ? v.state.world() : v.player.getWorld().getUID(); }

    /** For the proofs: rewrites with the viewer's current world. */
    public byte[] rewrite(Viewer v, Kind kind, byte[] whole) { return rewrite(v, kind, whole, v.state.world()); }

    /**
     * New bytes for an encoded packet of the given kind and world; {@code whole} starts with the packet id. Returns
     * the same array when nothing changes and null when the packet is to be dropped. A packet that cannot be read is
     * passed unchanged only in a world that is not protected; in a protected world it is dropped (fail-closed, for this
     * packet and player only).
     */
    @Override public byte[] rewrite(Viewer v, Kind kind, byte[] whole, UUID world) {
        if (engine.broken() != null) return whole;
        UUID w = world != null ? world : playerWorld(v);
        try {
            Bytes.Reader r = new Bytes.Reader(whole, 0);
            r.varint();
            int from = r.p;
            return switch (kind) {
                case CHUNK -> chunk(v, whole, from, w);
                case LIGHT -> light(v, whole, from, w);
                case SECTION -> section(v, whole, from, w);
            };
        } catch (RuntimeException bad) {
            if (engine.protectedWorld(w) == null) return whole; // nothing of an unprotected world is hidden
            engine.stats.inc("dropped.unreadable." + kind);
            boolean logged = engine.unreadable(v, kind.name().toLowerCase(java.util.Locale.ROOT), w, kind == Kind.CHUNK ? chunkPosOf(whole) : null, String.valueOf(bad.getMessage() != null ? bad.getMessage() : bad));
            if (logged) SelfTest.dump("unreadable-" + kind.name().toLowerCase(java.util.Locale.ROOT), whole); // as often as the console line
            return null;
        }
    }

    /** Chunk x and z from the first bytes of an encoded chunk packet, null when it is too short. */
    static int[] chunkPosOf(byte[] whole) {
        try {
            Bytes.Reader r = new Bytes.Reader(whole, 0);
            r.varint();
            return new int[] {r.s32(), r.s32()};
        } catch (RuntimeException tooShort) { return null; }
    }

    private byte[] chunk(Viewer v, byte[] b, int from, UUID world) {
        long t0 = System.nanoTime();
        WorldMasks wm = engine.protectedWorld(world);
        if (wm == null) return b; // a world that is not protected: the real chunk, nothing tracked
        ChunkPacket p = ChunkPacket.parse(b, from, bitsetBytes);
        int minY = wm.minY(), sections = wm.sections();
        // the terrain surface from the chunk's own blocks: trees are looked through, hidden cells above the ground are
        // never sent as stone (without terrain tables: the heightmaps and the fill, as before)
        SectionIndex index = engine.tables.hasTerrain() ? p.index(sections) : null;
        Terrain.Columns cols = index == null ? null : index.columns(engine.tables);
        // the same decision as on the Core path (CoreViewHook): one function for both
        ChunkMasks.Decision d = ChunkMasks.decide(engine, v, wm, world, p.x, p.z, index, cols, () -> p.tops(minY, sections * 16));
        ChunkPacket.Rewrite rw = p.rewrite(d.chunk().effective(), wm.fill(), engine.tables, minY, d.ground(), index);
        // what the hidden cells were sent as (room floors), Core client blocks and covers of this chunk: as on the Core path
        ChunkMasks.written(engine, v, d, p.x, p.z, rw.sections.floorCells, rw.sections.floorIds, rw.sections.floors);
        engine.stats.add("bytesBefore", b.length);
        engine.stats.add("bytesAfter", rw.bytes.length);
        engine.stats.add("cellsHidden", rw.sections.cellsHidden);
        engine.stats.add("blockEntitiesRemoved", rw.blockEntitiesRemoved);
        engine.stats.add("lightArraysZeroed", rw.lightArraysZeroed);
        String thread = Thread.currentThread().getName().toLowerCase(java.util.Locale.ROOT);
        engine.stats.sample(thread.contains("netty") || thread.contains("epoll") || thread.contains("nio") ? "chunkNanosNetty" : "chunkNanosOther", System.nanoTime() - t0);
        return rw.bytes;
    }

    private byte[] light(Viewer v, byte[] b, int from, UUID world) {
        SmallPackets.LightUpdate u = SmallPackets.LightUpdate.parse(b, from, bitsetBytes);
        ViewerState.Layer layer = v.state.layer();
        if (!world.equals(layer.world())) return engine.protectedWorld(world) == null ? b : null; // which cells are hidden is not known: not sent
        ViewChunk vc = layer.chunk(u.x(), u.z());
        if (vc == null) return b;
        byte[] out = u.zero(b, vc.effective());
        if (out != b) engine.stats.inc("lightUpdatesZeroed");
        return out;
    }

    private byte[] section(Viewer v, byte[] b, int from, UUID world) {
        SmallPackets.SectionUpdate u = SmallPackets.SectionUpdate.parse(b, from);
        for (long e : u.entries()) if (ChunkMasks.opens(engine, (int) (e >>> 12))) { engine.resend(world, u.sx(), u.sz()); break; }
        ViewerState.Layer layer = v.state.layer();
        if (!world.equals(layer.world())) return engine.protectedWorld(world) == null ? b : null;
        ViewChunk vc = layer.chunk(u.sx(), u.sz());
        if (vc == null) return b;
        int sec = u.sy() - (layer.minY() >> 4);
        byte[] out;
        if (!v.cells.on() && !vc.coverPending(sec)) out = u.trim(b, k -> !vc.shown(sec, k));
        else {
            // entries at hidden cells: a Core client block for this viewer passes, its restore becomes the mask block;
            // a covered cell (hidden again before a plugin restored it) gets its mask block once
            int bx = u.sx() << 4, by = u.sy() << 4, bz = u.sz() << 4;
            int[] counts = new int[3];
            out = u.edit(b, (k, state) -> {
                if (vc.shown(sec, k)) return state;
                if (vc.takeCoverPending(sec, k)) { counts[2]++; return maskOrFill(layer, bx + (k & 15), by + (k >>> 8), bz + ((k >>> 4) & 15)); }
                if (!v.cells.on()) return at.esoren.vystormantixray.mask.ClientCells.NONE;
                int now = v.cells.decide(bx + (k & 15), by + (k >>> 8), bz + ((k >>> 4) & 15), state, () -> vc.maskId(sec, k));
                if (now == state) counts[0]++; else if (now >= 0) counts[1]++;
                return now;
            });
            if (counts[0] > 0) engine.stats.add("clientBlocks.passed", counts[0]);
            if (counts[1] > 0) engine.stats.add("clientBlocks.masked", counts[1]);
            if (counts[2] > 0) engine.stats.add("covered.masked", counts[2]);
        }
        if (out != b) engine.stats.inc(out == null ? "dropped.SectionUpdate" : "trimmed.SectionUpdate");
        return out;
    }
}
