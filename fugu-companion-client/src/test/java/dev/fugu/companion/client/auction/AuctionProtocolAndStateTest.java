package dev.fugu.companion.client.auction;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.auction.AuctionSnapshot.HistoryView;
import dev.fugu.companion.client.auction.AuctionSnapshot.ListingView;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AuctionProtocolAndStateTest {

    @AfterEach
    void tearDown() {
        AuctionClientState.get().reset();
    }

    @Test
    void snapshotS2CRoundTripPreservesJapaneseEnchantsAffixesCursedAndHistory() {
        ListingView l1 =
                new ListingView(
                        "lst-0001-uuid",
                        "A1B2",
                        "FuguSeller",
                        false,
                        "netherite_sword",
                        "伝説のふぐ剣 \"極\"",
                        "WEAPON",
                        1,
                        "ダメージ増加 V, 修繕, 耐久力 III",
                        "伝説: 攻撃力+12%, 会心率+5%",
                        true,
                        100_000L,
                        250_000L,
                        262_500L,
                        600_000L,
                        "Bidder太郎",
                        4,
                        86_340L);
        ListingView l2 =
                new ListingView(
                        "lst-0002-uuid",
                        "C3D4",
                        "OwnPlayer",
                        true,
                        "diamond",
                        "ダイヤモンド原石\\束",
                        "MATERIAL",
                        64,
                        "",
                        "",
                        false,
                        12_000L,
                        0L,
                        12_000L,
                        30_000L,
                        "",
                        0,
                        750L);
        HistoryView h1 =
                new HistoryView(
                        "修繕の本",
                        "enchanted_book",
                        1,
                        "Alice",
                        "Bob",
                        150_000L,
                        true,
                        1_765_000_000_000L);
        HistoryView h2 =
                new HistoryView(
                        "エメラルドブロック",
                        "emerald_block",
                        16,
                        "Carol",
                        "Dave",
                        45_050L,
                        false,
                        1_764_999_000_000L);
        AuctionSnapshot orig =
                new AuctionSnapshot(
                        true,
                        AuctionSnapshot.TAB_BROWSE,
                        AuctionSnapshot.CATEGORY_WEAPON,
                        AuctionSnapshot.SORT_PRICE_ASC,
                        "ふぐ剣",
                        1,
                        3,
                        1_234_550L,
                        2,
                        2,
                        3,
                        5,
                        5,
                        true,
                        "ネザライトの塊 現在 ¥5,000",
                        "入札を受け付けました\n残高更新済み",
                        List.of(l1, l2),
                        List.of(h1, h2));

        byte[] wire = AuctionProtocolCodec.encodeSnapshotS2C(orig);
        assertTrue(wire.length > AuctionProtocolCodec.HEADER_BYTES);
        assertEquals('F', (char) wire[0]);
        assertEquals('A', (char) wire[1]);
        assertEquals('H', (char) wire[2]);
        assertEquals('1', (char) wire[3]);
        assertEquals(AuctionProtocolCodec.PROTOCOL_VERSION, Byte.toUnsignedInt(wire[4]));

        AuctionSnapshot decoded = AuctionProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
    }

    @Test
    void actionC2SRoundTripForAllValidActionTypesAndHeaderBytes() {
        List<AuctionAction> actions =
                List.of(
                        AuctionAction.open(),
                        AuctionAction.tab("MINE"),
                        AuctionAction.filter("BOOK"),
                        AuctionAction.sort("ENDING_SOON"),
                        AuctionAction.search("修繕"),
                        AuctionAction.search(""),
                        AuctionAction.page(2),
                        AuctionAction.bid("lst-1", 26_250L),
                        AuctionAction.buyNow("lst-1"),
                        AuctionAction.cancel("lst-2"),
                        AuctionAction.claim(),
                        AuctionAction.post(10_000L, 0L, 24),
                        AuctionAction.post(10_000L, 25_000L, 72),
                        AuctionAction.classic(),
                        AuctionAction.close());

        for (AuctionAction action : actions) {
            assertTrue(action.isValid(), () -> "Expected valid action: " + action);
            byte[] wire = AuctionProtocolCodec.encodeActionC2S(action);
            assertEquals('F', (char) wire[0]);
            assertEquals('A', (char) wire[1]);
            assertEquals('A', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(AuctionProtocolCodec.PROTOCOL_VERSION, Byte.toUnsignedInt(wire[4]));
            AuctionAction decoded = AuctionProtocolCodec.decodeActionC2S(wire);
            assertEquals(action, decoded);
        }
    }

    @Test
    void rejectsBadMagicVersionOversizeMalformedUtf8TrailingGarbageAndDeepNesting() {
        byte[] validS2C = AuctionProtocolCodec.encodeSnapshotS2C(AuctionSnapshot.EMPTY);
        byte[] validC2S = AuctionProtocolCodec.encodeActionC2S(AuctionAction.open());

        // Null and short payloads
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(new byte[5]));
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeActionC2S(new byte[0]));

        // Swapped magic
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(validC2S));
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeActionC2S(validS2C));

        // Wrong version
        byte[] badVer = validS2C.clone();
        badVer[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(badVer));
        byte[] zeroVer = validC2S.clone();
        zeroVer[4] = 0;
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeActionC2S(zeroVer));

        // Oversize payloads
        byte[] hugeS2C = new byte[AuctionProtocolCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(hugeS2C).putInt(AuctionProtocolCodec.MAGIC_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(hugeS2C));

        byte[] hugeC2S = new byte[AuctionProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(hugeC2S).putInt(AuctionProtocolCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeActionC2S(hugeC2S));

        // Malformed UTF-8
        byte[] badUtf8 = new byte[] {'F', 'A', 'H', '1', 1, '{', '"', (byte) 0xFF, (byte) 0xFE, '"', '}'};
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(badUtf8));

        // Trailing garbage
        byte[] trailing = rawFrame(AuctionProtocolCodec.MAGIC_S2C, "{\"open\":true} garbage");
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(trailing));

        // Non-object JSON root
        byte[] arrayRoot = rawFrame(AuctionProtocolCodec.MAGIC_S2C, "[1,2,3]");
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(arrayRoot));

        // Excessive nesting depth (>16)
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            deep.append("{\"a\":");
        }
        deep.append("1");
        for (int i = 0; i < 20; i++) {
            deep.append('}');
        }
        byte[] deepFrame = rawFrame(AuctionProtocolCodec.MAGIC_S2C, deep.toString());
        assertThrows(IllegalArgumentException.class, () -> AuctionProtocolCodec.decodeSnapshotS2C(deepFrame));
    }

    @Test
    void actionValidationEnforcesBoundsAndRequiredFields() {
        assertFalse(new AuctionAction("", "", "", 0L, 0L, 0).isValid());
        assertFalse(new AuctionAction("UNKNOWN", "", "", 0L, 0L, 0).isValid());
        assertFalse(AuctionAction.bid("", 100L).isValid());
        assertFalse(AuctionAction.bid("id1", 0L).isValid());
        assertFalse(AuctionAction.bid("id1", -10L).isValid());
        assertFalse(AuctionAction.buyNow("").isValid());
        assertFalse(AuctionAction.cancel("   ").isValid());
        assertFalse(AuctionAction.tab("").isValid());
        assertFalse(AuctionAction.filter("").isValid());
        assertFalse(AuctionAction.sort("").isValid());
        assertFalse(AuctionAction.post(0L, 0L, 24).isValid());
        assertFalse(AuctionAction.post(10_000L, 10_000L, 24).isValid());
        assertFalse(AuctionAction.post(10_000L, 9_999L, 24).isValid());
        assertFalse(AuctionAction.post(10_000L, 20_000L, -1).isValid());
        assertFalse(AuctionAction.post(10_000L, 20_000L, AuctionAction.MAX_DURATION_HOURS + 1).isValid());
        assertTrue(AuctionAction.post(10_000L, 20_000L, AuctionAction.MAX_DURATION_HOURS).isValid());

        String id64 = "a".repeat(AuctionAction.MAX_ID_CHARS);
        String id65 = "a".repeat(AuctionAction.MAX_ID_CHARS + 1);
        assertTrue(AuctionAction.buyNow(id64).isValid());
        assertFalse(AuctionAction.buyNow(id65).isValid());

        String arg128 = "b".repeat(AuctionAction.MAX_ARG_CHARS);
        String arg129 = "b".repeat(AuctionAction.MAX_ARG_CHARS + 1);
        assertTrue(AuctionAction.search(arg128).isValid());
        assertFalse(AuctionAction.search(arg129).isValid());

        assertThrows(
                IllegalArgumentException.class,
                () -> AuctionProtocolCodec.encodeActionC2S(AuctionAction.bid("", 100L)));
    }

    @Test
    void clientStateTracksSelectionBuyoutArmingExpiryAndReset() {
        AuctionClientState state = AuctionClientState.get();
        state.reset();
        assertEquals(AuctionSnapshot.EMPTY, state.snapshot());
        assertEquals("", state.selectedListingId());

        ListingView normal = sampleListing("id-normal", 100_000L, false);
        ListingView highValue = sampleListing("id-high", 500_000L, false);
        ListingView cursedLow = sampleListing("id-cursed", 50_000L, true);
        assertFalse(AuctionClientState.needsBuyoutConfirm(normal));
        assertFalse(AuctionClientState.needsBuyoutConfirm(null));
        assertTrue(AuctionClientState.needsBuyoutConfirm(highValue));
        assertTrue(AuctionClientState.needsBuyoutConfirm(cursedLow));

        AuctionSnapshot openSnap =
                new AuctionSnapshot(
                        true,
                        AuctionSnapshot.TAB_BROWSE,
                        AuctionSnapshot.CATEGORY_ALL,
                        AuctionSnapshot.SORT_NEWEST,
                        "",
                        0,
                        1,
                        900_000L,
                        2,
                        1,
                        0,
                        5,
                        5,
                        false,
                        "",
                        "OK",
                        List.of(normal, highValue, cursedLow),
                        List.of());
        state.onSnapshotBytes(AuctionProtocolCodec.encodeSnapshotS2C(openSnap));
        assertEquals(openSnap, state.snapshot());
        // First open auto-pins index 0 so a prepended listing on live refresh cannot hijack selection
        assertEquals("id-normal", state.selectedListingId());
        ListingView prepended = sampleListing("id-newest", 50_000L, false);
        AuctionSnapshot prependedSnap =
                new AuctionSnapshot(
                        true,
                        AuctionSnapshot.TAB_BROWSE,
                        AuctionSnapshot.CATEGORY_ALL,
                        AuctionSnapshot.SORT_NEWEST,
                        "",
                        0,
                        1,
                        900_000L,
                        2,
                        1,
                        0,
                        5,
                        5,
                        false,
                        "",
                        "",
                        List.of(prepended, normal, highValue, cursedLow),
                        List.of());
        state.onSnapshotBytes(AuctionProtocolCodec.encodeSnapshotS2C(prependedSnap));
        assertEquals("id-normal", state.selectedListingId());

        // Selection & 2-click buyout arming window (8,000ms)
        state.selectListing("id-high");
        assertEquals("id-high", state.selectedListingId());
        assertFalse(state.isBuyoutArmed("id-high", 1_000L));

        state.armBuyout("id-high", 1_000L);
        assertTrue(state.isBuyoutArmed("id-high", 1_000L));
        assertTrue(state.isBuyoutArmed("id-high", 8_999L));
        assertFalse(state.isBuyoutArmed("id-cursed", 2_000L));
        assertFalse(state.isBuyoutArmed("id-high", 9_000L)); // expired

        // Re-arm then verify clearBuyoutArm & selection switch clears arm
        state.armBuyout("id-high", 10_000L);
        assertTrue(state.isBuyoutArmed("id-high", 11_000L));
        state.selectListing("id-cursed");
        assertFalse(state.isBuyoutArmed("id-high", 11_000L));

        state.armBuyout("id-cursed", 12_000L);
        state.clearBuyoutArm();
        assertFalse(state.isBuyoutArmed("id-cursed", 12_500L));

        // Vanished listing clears stale selection and arm
        state.selectListing("id-cursed");
        state.armBuyout("id-cursed", 20_000L);
        AuctionSnapshot updated =
                new AuctionSnapshot(
                        true,
                        AuctionSnapshot.TAB_BROWSE,
                        AuctionSnapshot.CATEGORY_ALL,
                        AuctionSnapshot.SORT_NEWEST,
                        "",
                        0,
                        1,
                        900_000L,
                        2,
                        0,
                        0,
                        5,
                        5,
                        false,
                        "",
                        "",
                        List.of(normal),
                        List.of());
        state.onSnapshotBytes(AuctionProtocolCodec.encodeSnapshotS2C(updated));
        assertEquals("", state.selectedListingId());
        assertFalse(state.isBuyoutArmed("id-cursed", 21_000L));

        // Reset wipes everything
        state.selectListing("id-normal");
        state.armBuyout("id-normal", 30_000L);
        state.reset();
        assertEquals(AuctionSnapshot.EMPTY, state.snapshot());
        assertEquals("", state.selectedListingId());
        assertFalse(state.isBuyoutArmed("id-normal", 30_100L));
    }

    @Test
    void formattingAndCoinParsingHelpersMatchExpectedFormats() {
        assertEquals("0", AuctionSnapshot.formatCoins(0L, 2));
        assertEquals("120", AuctionSnapshot.formatCoins(12_000L, 2));
        assertEquals("120.50", AuctionSnapshot.formatCoins(12_050L, 2));
        assertEquals("120.05", AuctionSnapshot.formatCoins(12_005L, 2));
        assertEquals("-120.50", AuctionSnapshot.formatCoins(-12_050L, 2));
        assertEquals("500", AuctionSnapshot.formatCoins(500L, 0));

        assertEquals("¥12,345", AuctionSnapshot.formatYen(1_234_500L, 2));
        assertEquals("¥12,345.50", AuctionSnapshot.formatYen(1_234_550L, 2));

        assertEquals("¥0", AuctionSnapshot.formatCompactPrice(0L, 2));
        assertEquals("¥120", AuctionSnapshot.formatCompactPrice(12_000L, 2));
        assertEquals("¥0.50", AuctionSnapshot.formatCompactPrice(50L, 2));
        assertEquals("¥12.5k", AuctionSnapshot.formatCompactPrice(1_250_000L, 2));
        assertEquals("¥250k", AuctionSnapshot.formatCompactPrice(25_000_000L, 2));
        assertEquals("¥1.2M", AuctionSnapshot.formatCompactPrice(120_000_000L, 2));

        assertEquals("終了", AuctionSnapshot.formatRemaining(0L));
        assertEquals("終了", AuctionSnapshot.formatRemaining(-10L));
        assertEquals("45s", AuctionSnapshot.formatRemaining(45L));
        assertEquals("12m30s", AuctionSnapshot.formatRemaining(750L));
        assertEquals("23h59m", AuctionSnapshot.formatRemaining(86_340L));

        assertEquals(12_000L, AuctionSnapshot.parseCoinsToMinor("120", 2));
        assertEquals(12_050L, AuctionSnapshot.parseCoinsToMinor("120.5", 2));
        assertEquals(12_050L, AuctionSnapshot.parseCoinsToMinor("120.50", 2));
        assertEquals(120_000L, AuctionSnapshot.parseCoinsToMinor("¥1,200", 2));
        assertEquals(-1L, AuctionSnapshot.parseCoinsToMinor("", 2));
        assertEquals(-1L, AuctionSnapshot.parseCoinsToMinor("0", 2));
        assertEquals(-1L, AuctionSnapshot.parseCoinsToMinor("-10", 2));
        assertEquals(-1L, AuctionSnapshot.parseCoinsToMinor("12.345", 2));
        assertEquals(-1L, AuctionSnapshot.parseCoinsToMinor("abc", 2));

        assertEquals("武器", AuctionSnapshot.categoryLabel("WEAPON"));
        assertEquals("WEAPON", AuctionSnapshot.nextCategory("ALL"));
        assertEquals("ALL", AuctionSnapshot.nextCategory("OTHER"));
        assertEquals("安い順", AuctionSnapshot.sortLabel("PRICE_ASC"));
        assertEquals("PRICE_ASC", AuctionSnapshot.nextSort("NEWEST"));
        assertEquals("NEWEST", AuctionSnapshot.nextSort("ENDING_SOON"));
    }

    private static ListingView sampleListing(String id, long buyoutMinor, boolean cursed) {
        return new ListingView(
                id,
                id.substring(0, Math.min(4, id.length())),
                "Seller",
                false,
                "diamond_sword",
                "ダイヤの剣",
                "WEAPON",
                1,
                "",
                "",
                cursed,
                10_000L,
                0L,
                10_000L,
                buyoutMinor,
                "",
                0,
                3_600L);
    }

    private static byte[] rawFrame(int magic, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(AuctionProtocolCodec.HEADER_BYTES + body.length);
        buf.putInt(magic);
        buf.put((byte) AuctionProtocolCodec.PROTOCOL_VERSION);
        buf.put(body);
        return buf.array();
    }
}
