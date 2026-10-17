package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ShopTaxTest {
    @Test
    void smallPricesFloorTaxToZero() {
        assertEquals(0L, ShopTax.taxMinor(0, 2));
        assertEquals(0L, ShopTax.taxMinor(1, 2));
        assertEquals(0L, ShopTax.taxMinor(49, 2));
        assertEquals(1L, ShopTax.netMinor(1, 2));
        assertEquals(49L, ShopTax.netMinor(49, 2));
        assertEquals(1L, ShopTax.taxMinor(50, 2));
        assertEquals(49L, ShopTax.netMinor(50, 2));
        assertEquals(2L, ShopTax.taxMinor(100, 2));
        assertEquals(98L, ShopTax.netMinor(100, 2));
        assertEquals(0L, ShopTax.taxMinor(100, 0));
        assertEquals(100L, ShopTax.netMinor(100, 0));
    }

    @Test
    void hundredCoinSaleSplitsOneAndOne() {
        // Displayed 100.00 at scale 2. Seller receives 98.00. Treasury 1.00. Burn 1.00.
        long price = 10_000L;
        long tax = ShopTax.taxMinor(price, 2);
        ShopTax.Shares shares = ShopTax.Shares.of(tax, 50);
        assertEquals(200L, tax);
        assertEquals(9_800L, ShopTax.netMinor(price, 2));
        assertEquals(100L, shares.treasuryMinor());
        assertEquals(100L, shares.burnMinor());
        assertEquals(tax, shares.total());
    }

    @Test
    void oddMinorGoesToBurn() {
        ShopTax.Shares one = ShopTax.Shares.of(1, 50);
        assertEquals(0L, one.treasuryMinor());
        assertEquals(1L, one.burnMinor());
        ShopTax.Shares three = ShopTax.Shares.of(3, 50);
        assertEquals(1L, three.treasuryMinor());
        assertEquals(2L, three.burnMinor());
        assertEquals(3L, three.total());
        assertEquals(0L, ShopTax.Shares.of(200, 0).treasuryMinor());
        assertEquals(200L, ShopTax.Shares.of(200, 0).burnMinor());
        assertEquals(200L, ShopTax.Shares.of(200, 150).treasuryMinor());
        assertEquals(0L, ShopTax.Shares.of(200, 150).burnMinor());
    }

    @Test
    void treasuryFailureBurnsTheShare() {
        ShopTax.FallbackMark mark = ShopTax.FallbackMark.memory();
        List<String> calls = new ArrayList<>();
        ShopTax.RouteResult result =
                ShopTax.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.FAILED_SAFE);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor + ":pending=" + mark.pending());
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(result.ok());
        assertTrue(result.treasuryFellBack());
        assertFalse(result.treasuryStuck());
        assertEquals(0L, result.treasuryPaid());
        assertEquals(3L, result.burned());
        assertEquals(3L, result.treasuryPaid() + result.burned());
        assertTrue(mark.pending());
        assertEquals(List.of("burn:2:pending=false", "treasury:1", "fallback:1:pending=true"), calls);
    }

    @Test
    void retryAfterFallbackDoesNotPayTreasury() {
        ShopTax.FallbackMark mark = ShopTax.FallbackMark.memory();
        mark.markPending();
        List<String> calls = new ArrayList<>();
        ShopTax.RouteResult result =
                ShopTax.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(result.ok());
        assertEquals(0L, result.treasuryPaid());
        assertEquals(3L, result.burned());
        assertEquals(List.of("burn:2", "fallback:1"), calls);
    }

    @Test
    void burnFailureDoesNotPayTreasury() {
        List<String> calls = new ArrayList<>();
        ShopTax.RouteResult result =
                ShopTax.route(
                                200L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(false);
                                },
                                ShopTax.FallbackMark.memory())
                        .join();
        assertFalse(result.ok());
        assertEquals(0L, result.treasuryPaid());
        assertEquals(List.of("burn:100"), calls);
    }

    @Test
    void stuckTreasuryHoldIsNotBurned() {
        List<String> calls = new ArrayList<>();
        ShopTax.RouteResult result =
                ShopTax.route(
                                2L,
                                50,
                                minor -> CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.FAILED_HELD),
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                ShopTax.FallbackMark.memory())
                        .join();
        assertTrue(result.ok());
        assertTrue(result.treasuryStuck());
        assertEquals(0L, result.treasuryPaid());
        assertEquals(1L, result.burned());
        assertEquals(List.of("burn:1"), calls);
    }

    @Test
    void zeroTaxPaysNothing() {
        List<String> calls = new ArrayList<>();
        ShopTax.RouteResult result =
                ShopTax.route(
                                0L,
                                50,
                                minor -> {
                                    calls.add("treasury");
                                    return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step);
                                    return CompletableFuture.completedFuture(true);
                                },
                                ShopTax.FallbackMark.memory())
                        .join();
        assertTrue(result.ok());
        assertEquals(0L, result.treasuryPaid() + result.burned());
        assertTrue(calls.isEmpty());
    }

    @Test
    void copyFromTaxDesign() {
        assertEquals("購入: ダイヤモンド ×1  −100.00 ふぐコイン", ShopTexts.bought("ダイヤモンド", 1, "100.00"));
        assertEquals("税の半分は国庫へ、半分は消える", ShopTexts.taxDestination());
        assertFalse(ShopTexts.bought("ダイヤモンド", 1, "100.00").contains("国庫"));
        assertEquals(
                "売上: ダイヤモンド ×1  +98.00 ふぐコイン（税 2%: 2.00）",
                ShopTexts.ownerSold("ダイヤモンド", 1, "98.00", "2.00", 2));
        assertEquals(
                "売却: ダイヤモンド ×1  +98.00 ふぐコイン（税 2%: 2.00）",
                ShopTexts.sold("ダイヤモンド", 1, "98.00", "2.00", 2));
        assertEquals("購入: 石 ×1  −0.49 ふぐコイン", ShopTexts.bought("石", 1, "0.49"));
        assertEquals(
                "売上: 石 ×1  +0.49 ふぐコイン（税 2%: 0.00）",
                ShopTexts.ownerSold("石", 1, "0.49", "0.00", 2));
    }
}
