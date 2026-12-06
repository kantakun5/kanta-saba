package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class TradeLogicTest {
    @Test
    void cancelIsOnlySafeBeforeSettlement() {
        assertTrue(TradeLogic.canCancel(TradeSession.Phase.OFFERING));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.SETTLING));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.CAPTURED));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.DONE));
    }

    @Test
    void defaultTaxIsZeroPercentAndTaxFreeSettlementLineIsClean() throws Exception {
        assertEquals(0, TradeLogic.DEFAULT_TAX_PERCENT);
        assertEquals(0L, TradeLogic.taxMinor(10_000L, TradeLogic.DEFAULT_TAX_PERCENT));
        assertEquals(10_000L, TradeLogic.netMinor(10_000L, TradeLogic.DEFAULT_TAX_PERCENT));
        TradeLogic.SettlePlan plan = TradeLogic.SettlePlan.of(10_000L, 5_000L, 0);
        assertEquals(0L, plan.leftTax());
        assertEquals(0L, plan.rightTax());
        assertEquals(10_000L, plan.leftNet());
        assertEquals(5_000L, plan.rightNet());
        assertTrue(plan.coinsInvolved());
        assertEquals("税 0（対面直接取引は非課税）", TradeLogic.settlementTaxLine(0L, 0L, 2));
        String yaml = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(yaml.contains("tax-percent: 0"), yaml);
    }

    @Test
    void taxFloorTwoPercent() {
        assertEquals(0L, TradeLogic.taxMinor(0, 2));
        assertEquals(0L, TradeLogic.taxMinor(1, 2));
        assertEquals(0L, TradeLogic.taxMinor(49, 2));
        assertEquals(1L, TradeLogic.taxMinor(50, 2));
        assertEquals(2L, TradeLogic.taxMinor(100, 2));
        assertEquals(2L, TradeLogic.taxMinor(149, 2));
        assertEquals(3L, TradeLogic.taxMinor(150, 2));
        assertEquals(0L, TradeLogic.netMinor(0, 2));
        assertEquals(98L, TradeLogic.netMinor(100, 2));
        assertEquals(49L, TradeLogic.netMinor(50, 2));
    }

    @Test
    void treasuryShareFloorsHalfAndOddMinorBurns() {
        assertEquals(0L, TradeLogic.treasuryMinor(0, 50));
        assertEquals(0L, TradeLogic.burnMinor(0, 50));
        assertEquals(0L, TradeLogic.treasuryMinor(1, 50));
        assertEquals(1L, TradeLogic.burnMinor(1, 50));
        assertEquals(1L, TradeLogic.treasuryMinor(2, 50));
        assertEquals(1L, TradeLogic.burnMinor(2, 50));
        assertEquals(1L, TradeLogic.treasuryMinor(3, 50));
        assertEquals(2L, TradeLogic.burnMinor(3, 50));
        // 100.00 coin at scale 2 → tax 2.00 → treasury 1.00, burn 1.00, seller net 98.00
        assertEquals(200L, TradeLogic.taxMinor(10_000L, 2));
        assertEquals(100L, TradeLogic.treasuryMinor(200L, 50));
        assertEquals(100L, TradeLogic.burnMinor(200L, 50));
        assertEquals(9_800L, TradeLogic.netMinor(10_000L, 2));
        assertEquals(0L, TradeLogic.treasuryMinor(200L, 0));
        assertEquals(200L, TradeLogic.burnMinor(200L, 0));
        assertEquals(200L, TradeLogic.treasuryMinor(200L, 100));
        assertEquals(0L, TradeLogic.burnMinor(200L, 100));
        assertEquals(
                "税 2.00 / 0.00（半分は国庫へ）",
                TradeLogic.settlementTaxLine(200L, 0L, 2));
    }

    @Test
    void treasuryFailureBurnsTheShareAndRetryDoesNotPayAgain() {
        TaxSplit.FallbackMark mark = TaxSplit.FallbackMark.memory();
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult failed =
                TaxSplit.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor + ":pending=" + mark.pending());
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(failed.ok());
        assertTrue(failed.treasuryFellBack());
        assertFalse(failed.treasuryStuck());
        assertEquals(0L, failed.treasuryPaid());
        assertEquals(3L, failed.burned());
        assertEquals(3L, failed.treasuryPaid() + failed.burned());
        assertTrue(mark.pending());
        assertEquals(
                List.of("burn:2:pending=false", "treasury:1", "fallback:1:pending=true"), calls);

        calls.clear();
        TaxSplit.RouteResult retry =
                TaxSplit.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(retry.ok());
        assertEquals(0L, retry.treasuryPaid());
        assertEquals(3L, retry.burned());
        assertEquals(List.of("burn:2", "fallback:1"), calls);
    }

    @Test
    void burnFailureDoesNotPayTreasury() {
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult result =
                TaxSplit.route(
                                2L,
                                50,
                                minor -> {
                                    calls.add("treasury");
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step);
                                    return CompletableFuture.completedFuture(false);
                                },
                                TaxSplit.FallbackMark.memory())
                        .join();
        assertFalse(result.ok());
        assertEquals(List.of("burn"), calls);
    }

    @Test
    void itemOnlyHasZeroTax() {
        TradeLogic.SettlePlan plan = TradeLogic.SettlePlan.of(0, 0, 2);
        assertEquals(0L, plan.leftTax());
        assertEquals(0L, plan.rightTax());
        assertFalse(plan.coinsInvolved());
    }

    @Test
    void mixedAndOneSidedCoins() {
        TradeLogic.SettlePlan both = TradeLogic.SettlePlan.of(10_000L, 5_000L, 2);
        assertEquals(200L, both.leftTax());
        assertEquals(100L, both.rightTax());
        assertEquals(9_800L, both.leftNet());
        assertEquals(4_900L, both.rightNet());
        TradeLogic.SettlePlan one = TradeLogic.SettlePlan.of(10_000L, 0L, 2);
        assertEquals(200L, one.leftTax());
        assertEquals(0L, one.rightTax());
        assertEquals(0L, one.rightNet());
    }

    @Test
    void finalWindowThreeSeconds() {
        long t0 = 1_000_000L;
        assertFalse(TradeLogic.finalUnlocked(0, t0 + 10_000, 3_000));
        assertFalse(TradeLogic.finalUnlocked(t0, t0 + 2_999, 3_000));
        assertTrue(TradeLogic.finalUnlocked(t0, t0 + 3_000, 3_000));
        assertEquals(1L, TradeLogic.remainingWindowMs(t0, t0 + 2_999, 3_000));
        assertEquals(0L, TradeLogic.remainingWindowMs(t0, t0 + 3_000, 3_000));
    }

    @Test
    void confirmClearsOnOfferChange() {
        TradeLogic.ConfirmState st = new TradeLogic.ConfirmState();
        st.confirm(true, 10);
        st.confirm(false, 11);
        assertTrue(st.bothConfirmed());
        assertTrue(TradeLogic.finalUnlocked(st.bothConfirmedAtMs(), 11 + 3_000, 3_000));
        assertFalse(st.markFinal(true, 11 + 3_000, 3_000));
        assertTrue(st.markFinal(false, 11 + 3_000, 3_000));
        assertTrue(st.bothFinal());
        st.onOfferChanged();
        assertFalse(st.leftConfirmed());
        assertFalse(st.rightConfirmed());
        assertFalse(st.bothFinal());
        assertEquals(0L, st.bothConfirmedAtMs());
        assertFalse(st.markFinal(true, System.currentTimeMillis() + 10_000, 3_000));
    }

    @Test
    void emptyTradeDetected() {
        assertTrue(TradeLogic.bothSidesEmpty(0, 0, 0, 0));
        assertFalse(TradeLogic.bothSidesEmpty(1, 0, 0, 0));
        assertFalse(TradeLogic.bothSidesEmpty(0, 1, 0, 0));
    }

    @Test
    void idempotencyKeysAreStableAndHaveNoMillis() {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-hold-left", TradeLogic.idempotencyKey(id, "hold-left"));
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-sink-right", TradeLogic.idempotencyKey(id, "sink-right"));
        assertThrows(IllegalArgumentException.class, () -> TradeLogic.idempotencyKey(id, ""));
        String key = TradeLogic.idempotencyKey(id, "cap-left");
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-cap-left", key);
        assertEquals(key, TradeLogic.idempotencyKey(id, "cap-left"));
    }

    @Test
    void fingerprintChangesWithCoinsOrItems() {
        byte[] diamond = "diamond".getBytes(StandardCharsets.UTF_8);
        String a = TradeLogic.offerFingerprint(100, java.util.Arrays.asList(diamond, null));
        String b = TradeLogic.offerFingerprint(100, java.util.Arrays.asList(diamond, null));
        String c = TradeLogic.offerFingerprint(101, java.util.Arrays.asList(diamond, null));
        String d =
                TradeLogic.offerFingerprint(
                        100, java.util.Arrays.asList("stone".getBytes(StandardCharsets.UTF_8), null));
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertNotEquals(a, d);
    }

    @Test
    void emptyBagAllowedFilledBagAndNestedForbidden() {
        assertFalse(TradeItemRules.rejectOffer(true, false, true, false));
        assertTrue(TradeItemRules.rejectOffer(true, true, true, false));
        assertTrue(TradeItemRules.rejectOffer(false, false, true, true));
        assertFalse(TradeItemRules.rejectOffer(false, false, true, false));
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false));
        assertEquals("内容入りバッグは取引できません（空なら可）", TradeItemRules.rejectReason(true, true, true, false));
        assertNull(TradeItemRules.rejectReason(true, false, true, false));
        assertTrue(TradeItemRules.isShulkerOrBundleName("RED_SHULKER_BOX"));
        assertTrue(TradeItemRules.isShulkerOrBundleName("BUNDLE"));
        assertTrue(TradeItemRules.isShulkerOrBundleName("WHITE_BUNDLE"));
        assertFalse(TradeItemRules.isShulkerOrBundleName("DIAMOND"));
        assertFalse(TradeItemRules.isShulkerOrBundleName("STONE"));
    }

    @Test
    void ownAndPartnerSlotsDoNotOverlap() {
        for (int i = 0; i < 16; i++) {
            int own = TradeSlots.ownChestSlot(i);
            int partner = TradeSlots.partnerChestSlot(i);
            assertEquals(i, TradeSlots.ownIndex(own));
            assertEquals(i, TradeSlots.partnerIndex(partner));
            assertEquals(-1, TradeSlots.ownIndex(partner));
            assertEquals(-1, TradeSlots.partnerIndex(own));
            assertTrue(TradeSlots.isDivider(own + (4 - own % 9)));
        }
        assertEquals(-1, TradeSlots.ownIndex(45));
        assertEquals(45, TradeSlots.CONFIRM);
        assertEquals(53, TradeSlots.CANCEL);
    }

    @Test
    void sourcesDoNotImportSqlite() throws Exception {
        Path root = Path.of("src/main/java");
        assertTrue(Files.isDirectory(root), root.toAbsolutePath().toString());
        try (Stream<Path> walk = Files.walk(root)) {
            List<String> hits =
                    walk.filter(p -> p.toString().endsWith(".java"))
                            .flatMap(
                                    p -> {
                                        try {
                                            return Files.readAllLines(p).stream()
                                                    .filter(
                                                            line ->
                                                                    line.contains("import org.sqlite")
                                                                            || line.contains("import org.xerial")
                                                                            || line.contains("jdbc:sqlite"));
                                        } catch (Exception ex) {
                                            throw new RuntimeException(ex);
                                        }
                                    })
                            .toList();
            assertTrue(hits.isEmpty(), hits.toString());
        }
    }
}
