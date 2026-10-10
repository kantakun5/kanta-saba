package dev.fugu.companion.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class ProtocolGoldenVectorTest {
    @Test
    void helloC2sGoldenVector() {
        HelloC2S packet = new HelloC2S(1, 1, "1.0.0", List.of("hud"), "cc-v1", 42L);
        byte[] encoded = packet.encode();
        String hex = ProtocolCodecs.toHex(encoded);
        assertEquals(
                "4655475500010001000100010005312e302e3000010003687564000563632d7631000000000000002a",
                hex);
        assertEquals(packet, HelloC2S.decode(ProtocolCodecs.fromHex(hex)));
    }

    @Test
    void helloS2cGoldenVector() {
        HelloS2C packet = new HelloS2C(1, 1, List.of("hud"), "cc-v1", 7L, 10_000, "deploy-9");
        byte[] encoded = packet.encode();
        String hex = ProtocolCodecs.toHex(encoded);
        assertEquals(
                "46554755000200010001000100010003687564000563632d763100000000000000070000271000086465706c6f792d39",
                hex);
        assertEquals(packet, HelloS2C.decode(ProtocolCodecs.fromHex(hex)));
    }

    @Test
    void stateS2cGoldenVector() {
        StateS2C packet = new StateS2C(3L, 20.0d, 12.5d, "fugu:coin", 12345L, 1, 1);
        byte[] encoded = packet.encode();
        String hex = ProtocolCodecs.toHex(encoded);
        assertEquals(
                "46554755000300010000000000000003403400000000000040290000000000000009667567753a636f696e00000000000030390000000100000001",
                hex);
        assertEquals(packet, StateS2C.decode(ProtocolCodecs.fromHex(hex)));
    }

    @Test
    void actionC2sGoldenVector() {
        ActionC2S packet = ActionC2S.shareCoordinatesWithClientCoords(5L, 99L, 1.0d, 2.0d, 3.0d);
        byte[] encoded = packet.encode();
        String hex = ProtocolCodecs.toHex(encoded);
        assertEquals(
                "46554755000400010000000000000005001173686172655f636f6f7264696e617465730000000000000063013ff000000000000040000000000000004008000000000000",
                hex);
        ActionC2S decoded = ActionC2S.decode(ProtocolCodecs.fromHex(hex));
        assertEquals(packet, decoded);
        assertEquals(ActionC2S.SHARE_COORDINATES, decoded.actionId());
    }

    @Test
    void noticeS2cGoldenVector() {
        NoticeS2C packet = NoticeS2C.balanceDelta("delta", "fugu:coin", -50L);
        byte[] encoded = packet.encode();
        String hex = ProtocolCodecs.toHex(encoded);
        assertEquals(
                "4655475500050001000d62616c616e63655f64656c7461000564656c74610009667567753a636f696e01ffffffffffffffce",
                hex);
        NoticeS2C decoded = NoticeS2C.decode(ProtocolCodecs.fromHex(hex));
        assertEquals(packet.noticeType(), decoded.noticeType());
        assertEquals(packet.message(), decoded.message());
        assertEquals(packet.currencyIdOrEmpty(), decoded.currencyIdOrEmpty());
        assertEquals(OptionalLong.of(-50L), decoded.deltaMinor());
        assertFalse(NoticeS2C.plain("info", "hi").deltaMinor().isPresent());
    }
}
