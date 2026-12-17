package at.esoren.vystormantixray;

import at.esoren.vystormantixray.see.SeeToggles;
import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormantixray.platform.FakeWire;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.platform.Rules;
import at.esoren.vystormantixray.platform.Tap;
import at.esoren.vystormantixray.wire.BlockTables;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * An op's connection with the real handlers on a Netty test channel: the viewer's masked state comes from the mask
 * rule, the packet gate is the filter's own ({@link Filter#filters}); packet "objects" are strings ("chunk:..." is a
 * chunk packet, "sound:..." a sound in a hidden cell), the fake encoder writes a packet id plus the text ({@link FakeWire}).
 */
class SeeConnectionTest {
    /** Rewrites chunks to "masked ..." and drops sounds, but only for viewers the real filter gate filters. */
    static final class GatedRules implements Rules {
        @Override public boolean mustHold(Viewer v, Object msg, java.util.UUID world) { return false; }

        @Override public Filter.Kind kindOf(int id) { return FakeWire.kind(id); }

        @Override public boolean filtering(Viewer v) { return Filter.filters(v); }

        @Override public int[] chunkPos(Object msg) { return new int[] {0, 0}; }

        @Override public Object decide(Viewer v, Object msg) {
            if (!Filter.filters(v)) return msg;
            String s = (String) msg;
            if (s.startsWith("sound:")) return Filter.DROP;
            if (s.startsWith("chunk:")) return Filter.Kind.CHUNK;
            return msg;
        }

        @Override public byte[] rewrite(Viewer v, Filter.Kind kind, byte[] whole, java.util.UUID world) {
            return FakeWire.bytes(whole[0], "masked " + FakeWire.text(whole));
        }
    }

    static List<String> send(EmbeddedChannel ch, String... packets) {
        for (String p : packets) ch.writeAndFlush(p);
        return FakeWire.drain(ch);
    }

    @Test
    void givenAnOpInSpectator_thenHisConnectionGetsTheMaskedWorld_untilHeSwitchesSeeOn_andAgainAfterOff() {
        Player op = MaskRuleTest.op("Admin");
        SeeToggles see = new SeeToggles();
        Engine engine = new Engine(new BlockTables(new boolean[] {true, false}, new boolean[2]), new Stats(), why -> { });
        Viewer v = new Viewer(op.getUniqueId(), "Admin", null, java.util.UUID.randomUUID(), -64, 24, p -> { });
        EmbeddedChannel ch = new EmbeddedChannel();
        ch.pipeline().addLast("encoder", new FakeWire.Encoder());
        assertNull(Tap.attach(new GatedRules(), engine, v, ch, why -> fail(why)));

        v.masked = MaskRule.masked(op, true, true, see);
        assertEquals(List.of("masked chunk:a", "keepalive"), send(ch, "chunk:a", "sound:cave", "keepalive"), "masked like every player");

        see.switchOn(op.getUniqueId(), "Admin", "Admin", 0);
        v.masked = MaskRule.masked(op, true, true, see);
        assertEquals(List.of("chunk:a", "sound:cave"), send(ch, "chunk:a", "sound:cave"), "see on: the real chunk and the sound");

        see.switchOff(op.getUniqueId());
        v.masked = MaskRule.masked(op, true, true, see);
        assertEquals(List.of("masked chunk:a"), send(ch, "chunk:a", "sound:cave"), "see off: masked again");
    }

    @Test
    void givenRevealAll_thenTheGateLetsEverythingThrough_butOnlyUntilTheViewerIsMaskedAgain() {
        Viewer v = new Viewer(java.util.UUID.randomUUID(), "t", null, java.util.UUID.randomUUID(), -64, 24, p -> { });
        v.masked = true;
        assertTrue(Filter.filters(v));
        v.revealAll = true;
        assertFalse(Filter.filters(v), "the one-time repair");
        v.masked = false;
        v.revealAll = false;
        assertFalse(Filter.filters(v));
    }
}
