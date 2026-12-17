package at.esoren.vystormantixray.platform;

import static at.esoren.vystormantixray.platform.Nms.cls;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;

/**
 * The server's own packet codecs, reached by reflection for the startup self-test ({@link SelfTest}): a packet body as
 * the server writes it, and back. Server thread only (it reads the server's registry access).
 */
final class NmsCodec {
    private NmsCodec() { }

    static Object registryAccess() throws ReflectiveOperationException {
        Object server = cls("org.bukkit.craftbukkit.CraftServer").getMethod("getServer").invoke(org.bukkit.Bukkit.getServer());
        return server.getClass().getMethod("registryAccess").invoke(server);
    }

    /** The packet's body as the server's codec writes it (no packet id). */
    static byte[] encode(Object packet) throws ReflectiveOperationException {
        Object codec = packet.getClass().getField("STREAM_CODEC").get(null);
        ByteBuf raw = Unpooled.buffer();
        try {
            Object buf = friendly(raw);
            Method enc = cls("net.minecraft.network.codec.StreamEncoder").getMethod("encode", Object.class, Object.class);
            enc.invoke(codec, buf, packet);
            byte[] out = new byte[raw.readableBytes()];
            raw.readBytes(out);
            return out;
        } finally { raw.release(); }
    }

    /** Decodes a body with the server's codec; throws when bytes are left over. */
    static Object decode(Class<?> type, byte[] body) throws ReflectiveOperationException {
        Object codec = type.getField("STREAM_CODEC").get(null);
        ByteBuf raw = Unpooled.wrappedBuffer(body);
        Object buf = friendly(raw);
        Method dec = cls("net.minecraft.network.codec.StreamDecoder").getMethod("decode", Object.class);
        Object out = dec.invoke(codec, buf);
        if (raw.readableBytes() != 0) throw new IllegalStateException(type.getSimpleName() + ": " + raw.readableBytes() + " bytes left after decode");
        return out;
    }

    private static Object friendly(ByteBuf raw) throws ReflectiveOperationException {
        Class<?> rfb = cls("net.minecraft.network.RegistryFriendlyByteBuf");
        return rfb.getConstructor(ByteBuf.class, cls("net.minecraft.core.RegistryAccess")).newInstance(raw, registryAccess());
    }

    static Object stateAt(Object section, int x, int y, int z) throws ReflectiveOperationException {
        return section.getClass().getMethod("getBlockState", int.class, int.class, int.class).invoke(section, x, y, z);
    }
}
