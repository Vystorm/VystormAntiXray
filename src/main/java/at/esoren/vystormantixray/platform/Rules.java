package at.esoren.vystormantixray.platform;

import at.esoren.vystormantixray.Viewer;
import at.esoren.vystormantixray.mask.ClientCells;
import java.util.List;
import java.util.UUID;

/** What the connection handlers ask the filter ({@link Filter} on a server; a fake in the handler tests). */
public interface Rules {
    /** Whether a packet must wait for its survey (only chunk packets of masked viewers in a protected world). */
    boolean mustHold(Viewer v, Object msg, UUID world);

    /** Chunk x and z of a chunk packet. */
    int[] chunkPos(Object msg);

    /** The packet itself (pass), {@link Filter#DROP}, a {@link Filter.Kind} (pass, rewrite the bytes) or a replacement packet. */
    Object decide(Viewer v, Object msg);

    /** Which kind of packet an encoded buffer is, by its packet id; null for every packet that is never rewritten. */
    Filter.Kind kindOf(int packetId);

    /** Whether this viewer's packets are rewritten now (the plugin is on and the viewer is masked). */
    boolean filtering(Viewer v);

    /**
     * New bytes for an encoded packet (packet id first) of the given world: the same array, new bytes, or null to drop
     * it. Never throws for a packet it cannot read: it decides itself (fail-closed for a protected world).
     */
    byte[] rewrite(Viewer v, Filter.Kind kind, byte[] whole, UUID world);

    /** For a packet that puts the client into a world (login, respawn): that world; null for every other packet. */
    default UUID worldOf(Viewer v, Object msg) { return null; }

    /** Runs right before a packet goes on to the encoder, in the order the client gets them (world switch, leaving play). */
    default void passing(Viewer v, Object msg) { }

    /** Whether the server may have changed the pipeline around this message (a protocol switch, a bundle seen). */
    default boolean pipelineEvent(Object msg) { return false; }

    /** Whether this is a bundle of packets (the server's unbundler takes it apart). */
    default boolean isBundle(Object msg) { return false; }

    /**
     * Applies the server thread's answers about Core client blocks at hidden cells (Netty thread) and returns the
     * block update packets that correct the client, in order (they pass on without being judged again).
     */
    default List<Object> answer(Viewer v, ClientCells.Answers a) { return List.of(); }
}
