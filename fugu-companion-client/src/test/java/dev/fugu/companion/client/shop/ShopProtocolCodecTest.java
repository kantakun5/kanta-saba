package dev.fugu.companion.client.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.ChatLine;
import dev.fugu.companion.client.shop.ShopSnapshot.DeliveryCard;
import dev.fugu.companion.client.shop.ShopSnapshot.SellEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.TraderCard;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShopProtocolCodecTest {
    @Test
    void roundTripsFullShopSnapshot() {
        ShopSnapshot snap =
                new ShopSnapshot(
                        true,
                        "BUY",
                        "general",
                        "ポッケ",
                        "旅商人",
                        "general",
                        2,
                        "得意先",
                        75,
                        140,
                        400,
                        250,
                        78,
                        2,
                        4,
                        false,
                        false,
                        "HAPPY",
                        "旅の荷物なら任せてよ！特別に少し負けてあげる！",
                        123_456L,
                        2,
                        "",
                        0,
                        1,
                        "割引適用中",
                        List.of(
                                new TraderCard(
                                        "general",
                                        "ポッケ",
                                        "旅商人",
                                        "BUNDLE",
                                        true,
                                        2,
                                        "得意先",
                                        75,
                                        140,
                                        400,
                                        250,
                                        15,
                                        "納品未",
                                        true)),
                        List.of(
                                new BuyEntry(
                                        0,
                                        "STRING:8",
                                        "糸 ×8",
                                        "STRING",
                                        8,
                                        1_000L,
                                        935L,
                                        "Oracle 10.00 -> 割引 6.5%",
                                        60,
                                        64,
                                        1,
                                        11,
                                        true,
                                        0,
                                        false,
                                        false,
                                        List.of("基本資材"),
                                        "general",
                                        "旅商人 ポッケ",
                                        true)),
                        List.of(
                                new SellEntry(
                                        3,
                                        "革",
                                        "LEATHER",
                                        12,
                                        800L,
                                        800L,
                                        0L,
                                        false,
                                        true,
                                        "")),
                        new DeliveryCard(
                                true,
                                false,
                                "革×8 + 糸×16",
                                "LEATHER",
                                8,
                                4,
                                15_000L,
                                8,
                                "スライムボール×4"),
                        List.of(
                                new ChatLine("あなた", "もう少し安くなりませんか？", true),
                                new ChatLine("ポッケ", "よし、今日だけ特別だ！", false)));

        byte[] wire = ShopProtocolCodec.encodeSnapshotS2C(snap);
        assertEquals(0x46534831, ByteBuffer.wrap(wire).getInt(0));
        assertEquals(1, wire[4]);

        ShopSnapshot decoded = ShopProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(snap, decoded);
        assertTrue(decoded.open());
        assertEquals("HAPPY", decoded.emotion());
        assertEquals(250, decoded.haggleDiscountBps());
        assertEquals(1, decoded.traders().size());
        assertEquals(1, decoded.buyItems().size());
        assertEquals(1, decoded.sellItems().size());
        assertEquals(2, decoded.chatLog().size());
    }

    @Test
    void roundTripsAllShopActions() {
        List<ShopAction> actions =
                List.of(
                        ShopAction.openHub(),
                        ShopAction.openTrader("blackmarket"),
                        ShopAction.tab("potion", "SELL"),
                        ShopAction.buy("general", 4, 1),
                        ShopAction.sell("blackmarket", 12, 8),
                        ShopAction.delivery("general"),
                        ShopAction.talk("general", "旅の話、聞かせてよ！"),
                        ShopAction.search("修繕"),
                        ShopAction.page("general", 1),
                        ShopAction.classic(),
                        ShopAction.close());
        for (ShopAction action : actions) {
            byte[] wire = ShopProtocolCodec.encodeActionC2S(action);
            assertEquals(0x46534131, ByteBuffer.wrap(wire).getInt(0));
            assertEquals(1, wire[4]);
            assertEquals(action, ShopProtocolCodec.decodeActionC2S(wire));
        }
    }

    @Test
    void failsClosedOnBadMagicVersionOrOverflow() {
        byte[] badMagic = new byte[] {'B', 'A', 'D', '1', 1, '{', '}'};
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeActionC2S(badMagic));

        byte[] badVersion = new byte[] {'F', 'S', 'H', '1', 2, '{', '}'};
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeSnapshotS2C(badVersion));

        byte[] badJson = new byte[] {'F', 'S', 'H', '1', 1, '{', 'b', 'a', 'd'};
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeSnapshotS2C(badJson));

        String tooLarge = "{\"speechText\":\"" + "a".repeat(ShopProtocolCodec.MAX_S2C_BYTES) + "\"}";
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.encodeSnapshotJsonS2C(tooLarge));

        byte[] invalidUtf8 = new byte[] {'F', 'S', 'A', '1', 1, (byte) 0xFF, (byte) 0xFE};
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeActionC2S(invalidUtf8));

        assertFalse(ShopAction.talk("general", "   ").isValid());
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.encodeActionC2S(ShopAction.talk("general", "")));
    }

    @Test
    void clientStateTracksAiThinkingAndSnapshot() {
        ShopClientState state = new ShopClientState();
        assertFalse(state.hasSnapshot());
        state.setPendingAiThinking(true);
        assertTrue(state.isAiThinking());

        ShopSnapshot snap = new ShopSnapshot(
                true, "BUY", "general", "ポッケ", "旅商人", "general",
                0, "顔見知り", 0, 20, 0, 100, 60, 1, 4, false, false,
                "HAPPY", "まいど！", 5000L, 2, "", 0, 1, "",
                List.of(), List.of(), List.of(), null, List.of());
        byte[] bytes = ShopProtocolCodec.encodeSnapshotS2C(snap);
        state.onSnapshotBytes(bytes);
        assertTrue(state.hasSnapshot());
        assertFalse(state.isAiThinking());
        assertEquals("まいど！", state.snapshot().speechText());
        state.clear();
        assertFalse(state.hasSnapshot());
    }

    @Test
    void enforcesC2sMax4096Bytes() {
        String longTalk = "あ".repeat(1400); // > 4096 UTF-8 bytes
        byte[] oversized = ("FSA1\u0001{\"type\":\"TALK\",\"traderId\":\"general\",\"arg\":\"" + longTalk + "\",\"index\":0,\"quantity\":0}")
                .getBytes(StandardCharsets.UTF_8);
        assertTrue(oversized.length > ShopProtocolCodec.MAX_C2S_BYTES);
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeActionC2S(oversized));
    }

    @Test
    void rejectsOutOfRangeAndNonIntegerNumbers() {
        byte[] overflowIndex =
                "FSA1\u0001{\"type\":\"BUY\",\"traderId\":\"general\",\"arg\":\"\",\"index\":4294967296,\"quantity\":1}"
                        .getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeActionC2S(overflowIndex));

        byte[] floatQty =
                "FSA1\u0001{\"type\":\"BUY\",\"traderId\":\"general\",\"arg\":\"\",\"index\":0,\"quantity\":1.5}"
                        .getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> ShopProtocolCodec.decodeActionC2S(floatQty));
    }
}
