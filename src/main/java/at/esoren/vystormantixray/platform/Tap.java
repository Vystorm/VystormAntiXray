package at.esoren.vystormantixray.platform;

import at.esoren.vystormantixray.Engine;
import at.esoren.vystormantixray.Viewer;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The two handlers in one player's connection. {@code OBJECT} sits right before the server's {@code encoder} (and after
 * its {@code unbundler}, so it sees single packets) and sees packet objects: it drops packets that name hidden cells,
 * holds chunk packets whose survey is missing (and every packet behind them, so nothing overtakes a held chunk) for up
 * to the hold time, follows the client's world through the login and respawn packets in the order the client gets
 * them, and tags the packets the byte side must rewrite. {@code BYTES} sits right after the encoder, before
 * compression, and sees encoded buffers: it checks every buffer's packet id, so a buffer some other handler put in
 * between passes unchanged when it is not a chunk, light or section packet, and such a packet is rewritten even when
 * it arrives without the tag. A packet of a protected world that cannot be rewritten is not sent.
 */
public final class Tap {
    public static final String OBJECT = "vystorm_antixray_object", BYTES = "vystorm_antixray_bytes";
    static final String ENCODER = "encoder", UNBUNDLER = "unbundler";

    private final Rules rules;
    private final Engine engine;
    final Viewer viewer;
    /** Set by the object side during its write, read by the byte side (event loop only). */
    private Tag pending;
    private final ArrayDeque<Held> held = new ArrayDeque<>();
    private boolean drainScheduled;
    /** The world of the packets arriving now (after the last login or respawn packet that arrived); event loop only. */
    private UUID arriving;
    final ObjectSide objectSide = new ObjectSide();
    final ByteSide byteSide = new ByteSide();

    /** A packet waiting behind a chunk without survey, with the world it belongs to; {@code own}: a correction, never judged. */
    private record Held(Object msg, ChannelPromise promise, long deadline, UUID world, boolean own) {
        Held(Object msg, ChannelPromise promise, long deadline, UUID world) { this(msg, promise, deadline, world, false); }
    }

    /** What the byte side does with the next buffer of this kind, and the world of the packet. */
    private record Tag(Filter.Kind kind, UUID world) {}

    private Tap(Rules rules, Engine engine, Viewer viewer) {
        this.rules = rules;
        this.engine = engine;
        this.viewer = viewer;
        this.arriving = viewer.state.world();
    }

    /**
     * Puts a new handler pair bound to this viewer into the connection; a pair already there (an earlier join of this
     * connection, or an earlier load of this plugin) is replaced, and packets it still held move over in order, so the
     * connection always ends with exactly one current pair. Runs on the channel's event loop: right now when called
     * there, otherwise queued, which is before any packet written after this call. Returns why not when that is clear
     * at once; a failure found on the event loop goes to {@code onFailure}.
     */
    public static String attach(Rules rules, Engine engine, Viewer viewer, Channel ch, Consumer<String> onFailure) {
        if (!ch.pipeline().names().contains(ENCODER)) return "no encoder in the connection " + ch.pipeline().names();
        Tap t = new Tap(rules, engine, viewer);
        Runnable install = () -> {
            String why;
            try { why = t.install(ch.pipeline()); } catch (RuntimeException e) { why = e.toString(); }
            if (why != null) { viewer.awaitingAttach = true; onFailure.accept(why); }
            else viewer.awaitingAttach = false;
        };
        if (ch.eventLoop().inEventLoop()) install.run(); else ch.eventLoop().execute(install);
        return null;
    }

    /** Event loop. */
    private String install(ChannelPipeline p) {
        // nothing is touched when the pair cannot go in (an old pair stays as it is, with what it holds)
        if (p.get(ENCODER) == null) return "no encoder in the connection " + p.names();
        ChannelHandler oldObject = p.get(OBJECT), oldBytes = p.get(BYTES);
        if (oldObject instanceof ObjectSide o && o.tap() != this) {
            held.addAll(o.tap().held);
            o.tap().held.clear();
        }
        // a pair of another load of this plugin (another class) is removed too; its own code releases what it held
        if (oldObject != null) try { p.remove(oldObject); } catch (RuntimeException gone) { }
        if (oldBytes != null) try { p.remove(oldBytes); } catch (RuntimeException gone) { }
        try {
            // the byte side first: an object side never runs without a byte side behind it
            p.addBefore(ENCODER, BYTES, byteSide);
            p.addAfter(ENCODER, OBJECT, objectSide);
        } catch (RuntimeException failure) {
            if (p.get(OBJECT) == objectSide) try { p.remove(objectSide); } catch (RuntimeException gone) { }
            if (p.get(BYTES) == byteSide) try { p.remove(byteSide); } catch (RuntimeException gone) { }
            releaseHeld();
            return "the handlers could not be added (" + failure + ")";
        }
        repairOrder(p);
        if (!held.isEmpty()) schedule(p.context(objectSide));
        // answers about Core client blocks are applied on this connection's event loop, in order with its packets
        io.netty.channel.EventLoop loop = p.channel().eventLoop();
        viewer.cells.poster(a -> loop.execute(() -> answer(a)));
        return null;
    }

    /** Event loop: the server thread's answers about Core client blocks; corrections go out behind what is held. */
    void answer(at.esoren.vystormantixray.mask.ClientCells.Answers a) {
        ChannelHandlerContext ctx;
        try { ctx = objectSide.ctx(); } catch (RuntimeException gone) { return; }
        if (ctx == null || ctx.isRemoved()) return;
        List<Object> out;
        try { out = rules.answer(viewer, a); }
        catch (RuntimeException e) { engine.warn("client blocks", "Anti-xray: applying the client block answers for " + viewer.name + " failed: " + e); return; }
        if (out.isEmpty()) return;
        if (!ctx.channel().isActive()) { for (Object o : out) ReferenceCountUtil.release(o); return; }
        if (!held.isEmpty()) {
            for (Object o : out) held.add(new Held(o, ctx.newPromise(), 0, a.world(), true));
            schedule(ctx);
            return;
        }
        for (Object o : out) ctx.write(o, ctx.voidPromise());
        ctx.flush();
    }

    /**
     * Takes the handlers out (plugin stop). Held packets go out first, in order and through the filter as it decides
     * now (a masked viewer's chunk without survey goes out fail-closed, as at the end of the hold time).
     */
    public static void detach(Channel ch) {
        Runnable r = () -> {
            ChannelPipeline p = ch.pipeline();
            ChannelHandlerContext oc = p.context(OBJECT);
            if (oc != null && oc.handler() instanceof ObjectSide o) o.tap().flushHeld(oc);
            for (String n : List.of(OBJECT, BYTES)) try { if (p.get(n) != null) p.remove(n); } catch (RuntimeException ignored) { }
        };
        if (ch.eventLoop().inEventLoop()) r.run(); else ch.eventLoop().execute(r);
    }

    /**
     * The server puts its {@code unbundler} back right after the {@code encoder} when a connection returns to play
     * from configuration, which is between the encoder and the object side; this moves the object side to the head side
     * of the unbundler again, so bundled packets are taken apart before the filter sees them (the server's handlers stay
     * where they are; what the object side holds stays held). True if it moved.
     */
    boolean repairOrder(ChannelPipeline p) {
        List<String> names = p.names();
        int o = names.indexOf(OBJECT), u = names.indexOf(UNBUNDLER);
        if (o < 0 || u < 0 || u > o || p.get(OBJECT) != objectSide) return false;
        moving = true;
        try {
            p.remove(objectSide);
            p.addBefore(UNBUNDLER, OBJECT, objectSide);
        } finally { moving = false; }
        if (!held.isEmpty()) { drainScheduled = false; schedule(p.context(objectSide)); }
        return true;
    }

    /** Whether the server's unbundler runs before the object side (its normal place: nearer the tail). */
    static boolean unbundlerOnTailSide(ChannelPipeline p) {
        List<String> names = p.names();
        int o = names.indexOf(OBJECT), u = names.indexOf(UNBUNDLER);
        return o >= 0 && u > o;
    }

    /** True while the object side is taken out and put back by {@link #repairOrder} (its held packets stay). */
    private boolean moving;

    /** Sharable only so that {@link #repairOrder} can put the same instance back; it is in one pipeline at a time. */
    @ChannelHandler.Sharable
    final class ObjectSide extends ChannelOutboundHandlerAdapter {
        private volatile ChannelHandlerContext ctx;

        Tap tap() { return Tap.this; }

        /** Its current context (null before it went in). */
        ChannelHandlerContext ctx() { return ctx; }

        @Override public void handlerAdded(ChannelHandlerContext ctx) { this.ctx = ctx; }

        @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            UUID world = arriving;
            try { UUID next = rules.worldOf(viewer, msg); if (next != null) arriving = next; }
            catch (RuntimeException e) { engine.warn("world", "Anti-xray: the world of a " + msg.getClass().getSimpleName() + " could not be read: " + e); }
            boolean hold;
            try { hold = engine.holdNanos > 0 && rules.mustHold(viewer, msg, world); }
            catch (RuntimeException e) { engine.warn("hold", "Anti-xray: the hold check failed (" + e + "); the chunk goes out masked without waiting"); hold = false; }
            // the wait of a held chunk counts from the moment it was written, so a burst of chunks without survey
            // waits about the hold time in all, not the hold time per chunk
            long deadline = 0;
            if (hold) {
                int[] p = rules.chunkPos(msg);
                engine.want(world, p[0], p[1]);
                deadline = System.nanoTime() + engine.holdNanos;
                engine.stats.inc("chunksHeld");
            }
            if (held.isEmpty() && deadline == 0) { process(ctx, msg, promise, world, true); return; }
            held.add(new Held(msg, promise, deadline, world));
            schedule(ctx);
        }

        /** Removed by someone else than {@link #detach}: what is held goes out in order (a chunk only if the byte side is still there). */
        @Override public void handlerRemoved(ChannelHandlerContext ctx) { if (!moving) flushHeld(ctx); }

        @Override public void close(ChannelHandlerContext ctx, ChannelPromise promise) throws Exception {
            releaseHeld();
            super.close(ctx, promise);
        }
    }

    /** Filters one packet and passes it on; returns the object side's context to go on with (new after a repair). */
    private ChannelHandlerContext process(ChannelHandlerContext ctx, Object msg, ChannelPromise promise, UUID world, boolean canRewrite) {
        try { rules.passing(viewer, msg); }
        catch (RuntimeException e) { engine.warn("passing", "Anti-xray: following the world of " + viewer.name + " failed on " + msg.getClass().getSimpleName() + ": " + e); }
        Object d;
        try { d = rules.decide(viewer, msg); }
        catch (RuntimeException e) {
            // fail-closed for this packet only: the filter could not tell whether it names a hidden cell
            engine.warn("filter", "Anti-xray: the packet filter failed on " + msg.getClass().getSimpleName() + " (" + e + "); that packet was not sent");
            engine.stats.inc("dropped.filterError");
            d = Filter.DROP;
        }
        if (d instanceof Filter.Kind && !canRewrite) {
            engine.stats.inc("dropped.noByteSide");
            d = Filter.DROP;
        }
        if (d == Filter.DROP) { ReferenceCountUtil.release(msg); promise.trySuccess(); return ctx; }
        if (d instanceof Filter.Kind k) {
            pending = new Tag(k, world);
            try { ctx.write(msg, promise); } finally { pending = null; }
        } else if (rules.isBundle(d) && unbundlerOnTailSide(ctx.pipeline())) {
            // a bundle that waited behind a held chunk while the order was repaired: the unbundler is behind this
            // handler now, so the bundle (already filtered) is taken apart here with the server's own unbundler
            ChannelHandler unbundler = ctx.pipeline().get(UNBUNDLER);
            try { ((io.netty.channel.ChannelOutboundHandler) unbundler).write(ctx, d, promise); }
            catch (Exception e) { ReferenceCountUtil.release(d); promise.tryFailure(e); }
        } else ctx.write(d, promise);
        if (rules.pipelineEvent(msg) && !ctx.isRemoved() && repairOrder(ctx.pipeline())) {
            engine.stats.inc("unbundlerMoved");
            return ctx.pipeline().context(objectSide);
        }
        return ctx;
    }

    private void schedule(ChannelHandlerContext ctx) {
        if (drainScheduled) return;
        drainScheduled = true;
        ctx.executor().schedule(() -> { drainScheduled = false; drain(ctx); }, 50, TimeUnit.MILLISECONDS);
    }

    /** Sends held packets whose survey arrived or whose time is up (then fail-closed), in order. */
    private void drain(ChannelHandlerContext ctx) {
        if (ctx.isRemoved()) {
            ctx = ctx.pipeline().context(objectSide); // put back elsewhere by repairOrder, or gone (moved to a new pair, flushed)
            if (ctx == null) return;
        }
        boolean wrote = false;
        while (!held.isEmpty()) {
            Held h = held.peek();
            if (h.deadline != 0 && System.nanoTime() < h.deadline) {
                boolean still;
                try { still = rules.mustHold(viewer, h.msg, h.world); } catch (RuntimeException e) { still = false; }
                if (still) break;
            }
            held.poll();
            if (h.deadline != 0) engine.stats.sample("holdMillis", Math.max(0, (System.nanoTime() - (h.deadline - engine.holdNanos)) / 1e6));
            if (h.deadline != 0 && System.nanoTime() >= h.deadline) engine.stats.inc("holdTimeouts");
            if (!ctx.channel().isActive()) { ReferenceCountUtil.release(h.msg); h.promise.tryFailure(new ClosedChannelException()); continue; }
            if (h.own) ctx.write(h.msg, h.promise);
            else ctx = process(ctx, h.msg, h.promise, h.world, true);
            wrote = true;
        }
        if (wrote) ctx.flush();
        if (!held.isEmpty()) schedule(ctx);
    }

    /**
     * Everything held goes out now, in order. A packet the byte side would rewrite is dropped instead when the byte side
     * is no longer in the pipeline (nothing could mask it). A closed connection fails the writes and frees the packets.
     */
    void flushHeld(ChannelHandlerContext ctx) {
        if (held.isEmpty()) return;
        if (!ctx.channel().isActive()) { releaseHeld(); return; }
        boolean bytesThere = ctx.pipeline().get(BYTES) == byteSide;
        while (!held.isEmpty()) {
            Held h = held.poll();
            try { if (h.own) ctx.write(h.msg, h.promise); else ctx = process(ctx, h.msg, h.promise, h.world, bytesThere); }
            catch (RuntimeException e) { ReferenceCountUtil.release(h.msg); h.promise.tryFailure(e); }
        }
        ctx.flush();
    }

    private void releaseHeld() {
        while (!held.isEmpty()) {
            Held h = held.poll();
            ReferenceCountUtil.release(h.msg);
            h.promise.tryFailure(new ClosedChannelException());
        }
    }

    /** The packet id at the start of an encoded buffer, -1 when it does not start with one. */
    static int packetId(ByteBuf b) {
        int n = 0, at = b.readerIndex(), end = b.writerIndex();
        for (int i = 0; i < 5; i++) {
            if (at + i >= end) return -1;
            int x = b.getByte(at + i);
            n |= (x & 0x7f) << (7 * i);
            if ((x & 0x80) == 0) return n;
        }
        return -1;
    }

    final class ByteSide extends ChannelOutboundHandlerAdapter {
        @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (!(msg instanceof ByteBuf b)) { ctx.write(msg, promise); return; }
            Filter.Kind kind = rules.kindOf(packetId(b));
            Tag t = pending;
            if (kind == null) {
                // not a chunk, light or section packet: unchanged; a tag stays for its own buffer
                if (t != null) engine.stats.inc("bytes.otherBeforeTagged");
                ctx.write(msg, promise);
                return;
            }
            pending = null;
            UUID world;
            if (t != null && t.kind == kind) world = t.world;
            else {
                // a chunk, light or section packet without the object side's tag: another handler sent it past the
                // object side or out of order; judged here like a tagged one
                if (!rules.filtering(viewer)) { ctx.write(msg, promise); return; }
                engine.stats.inc("bytes.untagged");
                world = viewer.state.world();
            }
            byte[] whole = new byte[b.readableBytes()];
            b.getBytes(b.readerIndex(), whole);
            byte[] out;
            try { out = rules.rewrite(viewer, kind, whole, world); }
            catch (RuntimeException failure) {
                // never the original bytes of a packet that was to be masked, never a half-rewritten one
                engine.warn("rewrite " + kind, "Anti-xray: rewriting a " + kind + " packet for " + viewer.name + " failed (" + failure + "); that packet was not sent");
                engine.stats.inc("dropped.rewriteError");
                out = null;
            }
            if (out == whole) { ctx.write(msg, promise); return; }
            b.release();
            if (out == null) { promise.trySuccess(); return; }
            ByteBuf nb = ctx.alloc().buffer(out.length);
            nb.writeBytes(out);
            ctx.write(nb, promise);
        }
    }
}
