package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class AuctionLogicTest {
    @Test
    void parsesPositiveAsciiIntegersOnly() {
        assertEquals(1L, AuctionLogic.parseMajor("1"));
        assertEquals(10L, AuctionLogic.parseMajor("10"));
        assertEquals(500L, AuctionLogic.toMinor(5L, 2));
        assertEquals(500L, AuctionLogic.parseBidMinor("5", 2, 1_000_000_000L));
        assertNull(AuctionLogic.parseMajor(null));
        assertNull(AuctionLogic.parseMajor(""));
        assertNull(AuctionLogic.parseMajor("0"));
        assertNull(AuctionLogic.parseMajor("01"));
        assertNull(AuctionLogic.parseMajor("1.5"));
        assertNull(AuctionLogic.parseMajor("1.0"));
        assertNull(AuctionLogic.parseMajor("1,000"));
        assertNull(AuctionLogic.parseMajor("+1"));
        assertNull(AuctionLogic.parseMajor("-3"));
        assertNull(AuctionLogic.parseMajor("1 "));
        assertNull(AuctionLogic.parseMajor(" 1"));
        assertNull(AuctionLogic.parseMajor("１"));
        assertNull(AuctionLogic.parseMajor("①"));
        assertNull(AuctionLogic.parseMajor("1コイン"));
        assertNull(AuctionLogic.parseBidMinor("999999999999", 2, 1_000_000_000L));
    }

    @Test
    void taxFloorTwoPercentAndNet() {
        assertEquals(0L, AuctionLogic.taxMinor(0, 2));
        assertEquals(0L, AuctionLogic.taxMinor(49, 2));
        assertEquals(1L, AuctionLogic.taxMinor(50, 2));
        assertEquals(2L, AuctionLogic.taxMinor(100, 2));
        assertEquals(10L, AuctionLogic.taxMinor(500, 2));
        assertEquals(490L, AuctionLogic.netMinor(500, 2));
        assertEquals(0L, AuctionLogic.taxMinor(500, 0));
        assertEquals(0L, AuctionLogic.treasuryMinor(1, 50));
        assertEquals(1L, AuctionLogic.burnMinor(1, 50));
        assertEquals(1L, AuctionLogic.treasuryMinor(3, 50));
        assertEquals(2L, AuctionLogic.burnMinor(3, 50));
        assertEquals(5L, AuctionLogic.treasuryMinor(10, 50));
        assertEquals(5L, AuctionLogic.burnMinor(10, 50));
        assertEquals("税の半分は国庫へ、半分は消える", AuctionLogic.TAX_DESTINATION);
        assertEquals("4.9", AuctionLogic.formatMinor(490, 2));
        assertEquals("0.1", AuctionLogic.formatMinor(10, 2));
        assertEquals("5", AuctionLogic.formatMinor(500, 2));
        assertEquals("0", AuctionLogic.formatMinor(0, 2));
    }

    @Test
    void treasuryFailureBurnsOddRemainderAndSkipsASecondPayout() {
        TaxSplit.FallbackMark mark = TaxSplit.FallbackMark.memory();
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult burned =
                TaxSplit.route(
                                10L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(burned.ok());
        assertTrue(burned.treasuryFellBack());
        assertEquals(0L, burned.treasuryPaid());
        assertEquals(10L, burned.burned());
        assertEquals(List.of("burn:5", "treasury:5", "fallback:5"), calls);

        calls.clear();
        TaxSplit.RouteResult retry =
                TaxSplit.route(
                                10L,
                                50,
                                minor -> {
                                    calls.add("treasury");
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertEquals(List.of("burn:5", "fallback:5"), calls);
        assertEquals(0L, retry.treasuryPaid());
        assertEquals(10L, retry.burned());
    }

    @Test
    void heldTreasuryShareIsNotBurnedAgain() {
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult stuck =
                TaxSplit.route(
                                3L,
                                50,
                                minor -> CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_HELD),
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                TaxSplit.FallbackMark.memory())
                        .join();
        assertTrue(stuck.ok());
        assertTrue(stuck.treasuryStuck());
        assertEquals(0L, stuck.treasuryPaid());
        assertEquals(2L, stuck.burned());
        assertEquals(List.of("burn:2"), calls);
    }

    @Test
    void debounceHalfSecondInclusive() {
        assertFalse(AuctionLogic.debounced(0, 1_000, 500));
        assertTrue(AuctionLogic.debounced(1_000, 1_000, 500));
        assertTrue(AuctionLogic.debounced(1_000, 1_500, 500));
        assertFalse(AuctionLogic.debounced(1_000, 1_501, 500));
    }

    @Test
    void extensionAddsFifteenSecondsWithoutCap() {
        long end = 40_000L;
        assertEquals(40_000L, AuctionLogic.applyExtension(end, 0L, 10_000L, 15_000L));
        assertEquals(40_000L, AuctionLogic.applyExtension(end, 29_999L, 10_000L, 15_000L));
        end = AuctionLogic.applyExtension(end, 30_000L, 10_000L, 15_000L);
        assertEquals(55_000L, end);
        end = AuctionLogic.applyExtension(end, 45_000L, 10_000L, 15_000L);
        assertEquals(70_000L, end);
        end = AuctionLogic.applyExtension(end, 60_001L, 10_000L, 15_000L);
        assertEquals(85_000L, end);
        assertEquals(85_000L, AuctionLogic.applyExtension(end, 85_000L, 10_000L, 15_000L));
    }

    @Test
    void sellerCannotBidAndLowBidIsRejected() {
        assertEquals(
                "seller",
                AuctionLogic.rejectBid(true, true, true, 500, 200, 0, 0, 1_000, 500));
        assertEquals(
                "outsider",
                AuctionLogic.rejectBid(false, false, true, 500, 200, 0, 0, 1_000, 500));
        assertEquals(
                "debounce",
                AuctionLogic.rejectBid(false, true, true, 500, 200, 0, 1_000, 1_200, 500));
        assertEquals(
                "min",
                AuctionLogic.rejectBid(false, true, true, 100, 200, 0, 0, 2_000, 500));
        assertEquals(
                "low",
                AuctionLogic.rejectBid(false, true, true, 400, 200, 400, 0, 3_000, 500));
        assertNull(AuctionLogic.rejectBid(false, true, true, 500, 200, 400, 0, 3_000, 500));
        assertEquals(
                "closed",
                AuctionLogic.rejectBid(false, true, false, 500, 200, 0, 0, 3_000, 500));
    }

    @Test
    void onlyParticipantIntegersAreConsumed() {
        assertTrue(AuctionLogic.consumeChat(true, true, false, "12"));
        assertFalse(AuctionLogic.consumeChat(true, false, false, "12"));
        assertTrue(AuctionLogic.consumeChat(true, true, true, "12"));
        assertFalse(AuctionLogic.consumeChat(false, true, false, "12"));
        assertTrue(AuctionLogic.consumeChat(true, true, false, "1.5"));
        assertFalse(AuctionLogic.consumeChat(true, true, false, "hello"));
        assertFalse(AuctionLogic.consumeChat(true, true, false, "25 だよ"));
    }

    @Test
    void numberLikeLinesAreClassified() {
        assertEquals(AuctionLogic.ChatKind.BID, AuctionLogic.classifyChat("25"));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat("２５"));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat("2.5"));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat("1,000"));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat("25!"));
        assertEquals(AuctionLogic.ChatKind.PLAIN, AuctionLogic.classifyChat("25 だよ"));
        assertEquals(AuctionLogic.ChatKind.PLAIN, AuctionLogic.classifyChat("hello"));
        assertEquals(AuctionLogic.ChatKind.PLAIN, AuctionLogic.classifyChat(""));
        assertEquals(AuctionLogic.ChatKind.PLAIN, AuctionLogic.classifyChat(null));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat(" 25"));
        assertEquals(AuctionLogic.ChatKind.MALFORMED, AuctionLogic.classifyChat("0"));
        assertEquals(AuctionLogic.ChatKind.PLAIN, AuctionLogic.classifyChat("."));
    }

    @Test
    void formatsCoinsClockAndHighAnnounceGap() {
        assertEquals("1,000", AuctionLogic.formatGroupedNumber(100_000L, 2));
        assertEquals("5", AuctionLogic.formatGroupedNumber(500L, 2));
        assertEquals("10,000,000", AuctionLogic.formatGroupedNumber(1_000_000_000L, 2));
        assertEquals("5コイン", AuctionLogic.formatBidCoins(500L, 2));
        assertEquals("4.90", AuctionLogic.formatExactNumber(490L, 2));
        assertEquals("0.10", AuctionLogic.formatExactNumber(10L, 2));
        assertEquals("5.00", AuctionLogic.formatExactNumber(500L, 2));
        assertEquals("4.90コイン", AuctionLogic.formatSettleCoins(490L, 2));
        assertEquals("0.10コイン", AuctionLogic.formatSettleCoins(10L, 2));
        assertEquals("1:20", AuctionLogic.formatClock(80_000L));
        assertEquals("2:00", AuctionLogic.formatClock(120_000L));
        assertEquals("0:09", AuctionLogic.formatClock(9_000L));
        assertEquals("0:00", AuctionLogic.formatClock(0L));
        assertEquals("2分", AuctionLogic.formatLead(120_000L));
        assertEquals("20秒", AuctionLogic.formatLead(20_000L));
        assertEquals("1分20秒", AuctionLogic.formatLead(80_000L));
        assertTrue(AuctionLogic.highAnnounceDue(0L, 1_000L, 3_000L));
        assertFalse(AuctionLogic.highAnnounceDue(1_000L, 3_999L, 3_000L));
        assertTrue(AuctionLogic.highAnnounceDue(1_000L, 4_000L, 3_000L));
    }

    @Test
    void restartSettlesOnlyExpiredHoldOnSameEpoch() {
        long now = 10_000L;
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.ANNOUNCE, now, 0, false, false, false, 1, true, 1));
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, 5_000, 9_000, true, false, false, 1, true, 1));
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, now, 9_000, false, false, false, 1, true, 1));
        assertEquals(
                AuctionLogic.RestartDecision.SETTLE,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, now, 9_000, true, false, false, 1, true, 1));
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, now, 9_000, true, false, false, 1, true, 2));
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, now, 9_000, true, false, false, 1, false, 1));
        assertEquals(
                AuctionLogic.RestartDecision.SETTLE,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.SETTLING, now, 9_000, true, false, false, 1, true, 1));
        assertEquals(
                AuctionLogic.RestartDecision.CANCEL,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.SETTLING, now, 9_000, true, false, false, 1, true, 9));
        assertEquals(
                AuctionLogic.RestartDecision.SETTLE,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.SETTLING, now, 9_000, true, true, false, 1, true, 9));
        assertEquals(
                AuctionLogic.RestartDecision.SETTLE,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.BIDDING, now, 9_000, true, false, true, 1, false, 1));
        assertEquals(
                AuctionLogic.RestartDecision.NONE,
                AuctionLogic.decideRestart(
                        AuctionLot.Phase.SETTLED, now, 9_000, true, true, true, 1, true, 1));
    }

    @Test
    void idempotencyKeyOmitsClock() {
        UUID lotId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        assertEquals(
                "auction-11111111-2222-3333-4444-555555555555-capture",
                AuctionLogic.idempotencyKey(lotId, "capture"));
        assertFalse(AuctionLogic.idempotencyKey(lotId, "sink").contains("currentTimeMillis"));
        assertThrows(IllegalArgumentException.class, () -> AuctionLogic.idempotencyKey(lotId, " "));
        assertThrows(IllegalArgumentException.class, () -> AuctionLogic.idempotencyKey(null, "sink"));
    }

    @Test
    void filledBagAndFilledContainerRejectedEmptyAllowed() {
        assertFalse(AuctionItemRules.rejectOffer(true, false, false, false));
        assertTrue(AuctionItemRules.rejectOffer(true, true, false, false));
        assertEquals(
                "内容入りバッグは出品できません（空なら可）",
                AuctionItemRules.rejectReason(true, true, false, false));
        assertFalse(AuctionItemRules.rejectOffer(false, false, true, false));
        assertTrue(AuctionItemRules.rejectOffer(false, false, true, true));
        assertTrue(AuctionItemRules.isShulkerOrBundleName("SHULKER_BOX"));
        assertTrue(AuctionItemRules.isShulkerOrBundleName("BLACK_SHULKER_BOX"));
        assertTrue(AuctionItemRules.isShulkerOrBundleName("BUNDLE"));
        assertFalse(AuctionItemRules.isShulkerOrBundleName("DIAMOND"));
        assertNull(AuctionItemRules.rejectReason(false, false, false, false));
    }

    @Test
    void logoutKeepsJoin() {
        AuctionLot lot = new AuctionLot();
        UUID joiner = UUID.randomUUID();
        lot.participants.add(joiner);
        lot.noteLogout(joiner);
        assertTrue(lot.participant(joiner));
    }
}
