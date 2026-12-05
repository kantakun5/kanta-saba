package dev.fugu.companion.client.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.market.MarketSnapshot.CandleBar;
import dev.fugu.companion.client.market.MarketSnapshot.DividendSummary;
import dev.fugu.companion.client.market.MarketSnapshot.HoldingRow;
import dev.fugu.companion.client.market.MarketSnapshot.InstrumentRow;
import dev.fugu.companion.client.market.MarketSnapshot.NewsRow;
import dev.fugu.companion.client.market.MarketSnapshot.PendingRow;
import dev.fugu.companion.client.market.MarketSnapshot.TradeRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarketProtocolCodecTest {
    @Test
    void snapshotRoundTripPreservesAllFields() {
        MarketSnapshot orig =
                new MarketSnapshot(
                        true,
                        MarketSnapshot.TAB_CHART,
                        "EURUSD",
                        MarketSnapshot.TF_1D,
                        "BULL",
                        "強気",
                        1_234_500L,
                        2,
                        500_000L,
                        10_000L,
                        100,
                        true,
                        "約定しました",
                        1_760_000_000_000L,
                        List.of(
                                new InstrumentRow(
                                        "EURUSD",
                                        "ユーロドル",
                                        "LAPIS_LAZULI",
                                        "FX_ECB",
                                        "為替",
                                        true,
                                        10_120L,
                                        10_000L,
                                        120,
                                        "+1.2%",
                                        "1.0842",
                                        "2026-12-05",
                                        "Source: ECB statistics",
                                        false,
                                        "次回公表値で約定",
                                        20_000L,
                                        20_240L,
                                        240L,
                                        42L)),
                        List.of(
                                new CandleBar(
                                        1_759_900_000_000L,
                                        "12/05",
                                        10_000L,
                                        10_150L,
                                        9_980L,
                                        10_120L,
                                        50_000L,
                                        "1.0842")),
                        List.of(
                                new HoldingRow(
                                        "FUGU",
                                        "ふぐ水産",
                                        "COD",
                                        false,
                                        100_000L,
                                        112_500L,
                                        12_500L,
                                        1250,
                                        112L,
                                        true,
                                        0)),
                        List.of(
                                new PendingRow(
                                        "11111111-1111-1111-1111-111111111111",
                                        "11111111",
                                        "LIMIT",
                                        "FUGU",
                                        "ふぐ水産",
                                        "指値買い",
                                        30_000L,
                                        9_500L,
                                        "以下",
                                        1_760_100_000_000L,
                                        "12/07 01:00",
                                        true)),
                        List.of(
                                new TradeRow(
                                        7L,
                                        "FUGU",
                                        "ふぐ水産",
                                        "買",
                                        50_000L,
                                        500L,
                                        0L,
                                        "12/06 00:30")),
                        List.of(
                                new NewsRow(
                                        18L,
                                        "MOVE",
                                        "急変動",
                                        "FUGU",
                                        "HIGH",
                                        "ふぐ水産が急騰（+5.4%）",
                                        "現在値 105.40",
                                        540,
                                        "12/06 01:00",
                                        1_760_000_000_000L)),
                        new DividendSummary(true, 10, 12, 50_000L, 112L, 1, 0));

        byte[] wire = MarketProtocolCodec.encodeSnapshotS2C(orig);
        MarketSnapshot decoded = MarketProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertEquals("EURUSD", decoded.selectedInstrument().id());
    }

    @Test
    void actionRoundTripAndValidation() {
        MarketAction buy = MarketAction.buy("fugu", 500L, 9L);
        assertTrue(buy.isValid());
        assertEquals("FUGU", buy.instrumentId());
        MarketAction decodedBuy = MarketProtocolCodec.decodeActionC2S(MarketProtocolCodec.encodeActionC2S(buy));
        assertEquals(buy, decodedBuy);

        MarketAction limit = MarketAction.limitBuy("SAKURA", 300L, "95.50");
        assertTrue(limit.isValid());
        assertEquals(limit, MarketProtocolCodec.decodeActionC2S(MarketProtocolCodec.encodeActionC2S(limit)));

        MarketAction toggle = MarketAction.toggleNewsNotify();
        assertTrue(toggle.isValid());
        assertEquals(toggle, MarketProtocolCodec.decodeActionC2S(MarketProtocolCodec.encodeActionC2S(toggle)));

        assertFalse(new MarketAction("BUY", "FUGU", "", 0L, 0L).isValid());
        assertFalse(new MarketAction("LIMIT_BUY", "FUGU", "", 100L, 0L).isValid());
        assertFalse(new MarketAction("UNKNOWN", "FUGU", "", 100L, 0L).isValid());
        assertThrows(
                IllegalArgumentException.class,
                () -> MarketProtocolCodec.encodeActionC2S(new MarketAction("BUY", "", "", 10L, 0L)));
    }

    @Test
    void toastRoundTripAndRejectsBadMagicOrVersion() {
        MarketToast toast =
                new MarketToast(
                        99L,
                        "FX",
                        "為替公表",
                        "USDJPY",
                        "GOLD_INGOT",
                        "INFO",
                        "ドル円の新規公表値を反映（154.20）",
                        "観測日 2026-12-05 / 出所: 日本銀行",
                        18,
                        1_760_000_000_000L);
        byte[] wire = MarketProtocolCodec.encodeToastS2C(toast);
        assertEquals(toast, MarketProtocolCodec.decodeToastS2C(wire));

        byte[] badMagic = wire.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> MarketProtocolCodec.decodeToastS2C(badMagic));

        byte[] badVersion = wire.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> MarketProtocolCodec.decodeToastS2C(badVersion));

        assertThrows(IllegalArgumentException.class, () -> MarketProtocolCodec.decodeSnapshotS2C(wire));
    }
}
