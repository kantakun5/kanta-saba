package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MarketBookTest {
    private final UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private MarketBook book;
    private long now;
    private String day;

    @BeforeEach
    void setUp() {
        book = new MarketBook();
        now = MarketDay.atTokyo(2026, 10, 12, 15);
        day = MarketDay.dayKey(now);
        book.ensure(day);
    }

    @Test
    void buyThenSellUsesTheConfirmedIndex() {
        MarketRules rules = quiet();
        book.adminFx("USDJPY", "150", now, rules);
        MarketBook.Order buy = accept(player, "USDJPY", MarketBook.Side.BUY, 100, rules, null);
        assertEquals(50L, buy.feeMinor);
        assertEquals(MarketBook.Status.BUY_OPEN, buy.status);
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertTrue(book.markDebited(buy.id));
        assertTrue(book.applyBuy(buy.id));
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));
        assertEquals(10_000L, book.escrowMinor());

        book.adminFx("USDJPY", "156", now + 1_000, rules);
        MarketBook.Order sell = accept(player, "USDJPY", MarketBook.Side.SELL, 100, rules, null);
        assertEquals(10_400L, sell.proceedsMinor);
        assertEquals(52L, sell.feeMinor);
        assertEquals(348L, sell.profitMinor);
        assertEquals(10_000L, sell.fromEscrowMinor);
        assertEquals(400L, sell.issueMinor);
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertEquals(0L, book.escrowMinor());
        assertEquals(400L, book.issuedMinor());
    }

    @Test
    void capsRefuseTheWholeOrder() {
        MarketRules rules = quiet(15_000L, 15_000L, 100_000L, 200_000L, 4_000_000L);
        accept(player, "FUGU", MarketBook.Side.BUY, 100, rules, null);
        MarketBook.Order buy = book.inFlight();
        book.markDebited(buy.id);
        book.applyBuy(buy.id);
        assertEquals(MarketBook.Refuse.CAP_INSTRUMENT, acceptRefuse("FUGU", MarketBook.Side.BUY, 100, rules));
        assertEquals(10_000L, book.positionCost(player, "FUGU"));

        MarketRules room = quiet(1_000_000L, 15_000L, 100_000L, 200_000L, 4_000_000L);
        assertEquals(MarketBook.Refuse.CAP_PLAYER, acceptRefuse("SAKURA", MarketBook.Side.BUY, 100, room));

        MarketRules server = quiet(1_000_000L, 2_000_000L, 100_000L, 200_000L, 15_000L);
        assertEquals(MarketBook.Refuse.CAP_SERVER, acceptRefuse("SAKURA", MarketBook.Side.BUY, 100, server));
        assertEquals(MarketBook.Refuse.CAP_ORDER, acceptRefuse("SAKURA", MarketBook.Side.BUY, 6_000, quiet()));
    }

    @Test
    void profitCapAndIssueCapDoNotTrim() {
        MarketRules rules = quiet(1_000_000L, 2_000_000L, 100L, 5_000L, 4_000_000L);
        book.adminFx("USDJPY", "150", now, rules);
        fillBuy("USDJPY", 100, rules);
        book.adminFx("USDJPY", "300", now + 1_000, rules);
        assertEquals(MarketBook.Refuse.CAP_PROFIT, acceptRefuse("USDJPY", MarketBook.Side.SELL, 100, rules));
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));

        MarketRules issue = quiet(1_000_000L, 2_000_000L, 100_000L, 5_000L, 4_000_000L);
        assertEquals(MarketBook.Refuse.CAP_ISSUE, acceptRefuse("USDJPY", MarketBook.Side.SELL, 100, issue));
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));
    }

    @Test
    void profitCapAccumulatesAcrossSells() {
        MarketRules rules = quiet(1_000_000L, 2_000_000L, 10_000L, 200_000L, 4_000_000L);
        book.adminFx("USDJPY", "150", now, rules);
        fillBuy("USDJPY", 100, rules);
        book.adminFx("USDJPY", "300", now + 1_000, rules);
        MarketBook.Order sell = accept(player, "USDJPY", MarketBook.Side.SELL, 100, rules, null);
        assertEquals(9_900L, sell.profitMinor);
        book.markSellEscrowPaid(sell.id);
        book.markSellGrossPaid(sell.id);
        assertEquals(0L, book.beginSweep(sell.id, rules));

        book.adminFx("USDJPY", "150", now + 2_000, rules);
        fillBuy("USDJPY", 100, rules);
        book.adminFx("USDJPY", "300", now + 3_000, rules);
        assertEquals(MarketBook.Refuse.CAP_PROFIT, acceptRefuse("USDJPY", MarketBook.Side.SELL, 100, rules));
    }

    @Test
    void quoteMustMatchAndShortsAreRefused() {
        MarketRules rules = quiet();
        long generation = book.instrument("FUGU").generation;
        book.move("FUGU", 100, now, day, rules);
        assertEquals(
                MarketBook.Refuse.QUOTE_CHANGED,
                book.tryAccept(player, "FUGU", MarketBook.Side.BUY, 100, now + 1, day, rules, generation).refuse());
        assertEquals(MarketBook.Refuse.POSITION, acceptRefuse("FUGU", MarketBook.Side.SELL, 100, rules));
        MarketBook.Order buy = accept(player, "FUGU", MarketBook.Side.BUY, 100, rules, book.instrument("FUGU").generation);
        assertEquals(MarketBook.Status.BUY_OPEN, buy.status);
    }

    @Test
    void cooldownAndBlackout() {
        MarketRules cooled = rules(0, 15, 0);
        accept(player, "FUGU", MarketBook.Side.BUY, 100, cooled, null);
        MarketBook.Order buy = book.inFlight();
        book.markDebited(buy.id);
        book.applyBuy(buy.id);
        assertEquals(MarketBook.Refuse.COOLDOWN, acceptRefuse("FUGU", MarketBook.Side.BUY, 100, cooled));
        assertEquals(
                MarketBook.Refuse.OK,
                book.tryAccept(player, "FUGU", MarketBook.Side.BUY, 100, now + 16_000, day, cooled, null).refuse());

        MarketBook fresh = new MarketBook();
        fresh.ensure(day);
        MarketRules blackout = rules(60, 0, 0);
        fresh.move("SAKURA", 0, now, day, blackout);
        assertEquals(
                MarketBook.Refuse.BLACKOUT,
                fresh.tryAccept(player, "SAKURA", MarketBook.Side.BUY, 100, now + 1_000, day, blackout, null).refuse());
        assertEquals(
                MarketBook.Refuse.OK,
                fresh.tryAccept(player, "SAKURA", MarketBook.Side.BUY, 100, now + 61_000, day, blackout, null).refuse());
    }

    @Test
    void staleAndJumpHaltFx() {
        MarketRules rules = quiet();
        book.noteOfficial("USDJPY", new FxPrint("100", MarketMath.scaleRate("100"), now, "2026-10-12"), rules, now);
        assertEquals(10_000L, book.instrument("USDJPY").index);
        book.instrument("USDJPY").quotedAtMs = now - 5L * 86_400_000L - 1;
        book.instrument("USDJPY").updatedAtMs = 0;
        assertEquals(MarketBook.Refuse.STALE, book.tradable(book.instrument("USDJPY"), now, rules));
        book.instrument("USDJPY").admin = true;
        assertEquals(MarketBook.Refuse.OK, book.tradable(book.instrument("USDJPY"), now, rules));

        MarketBook halted = new MarketBook();
        halted.ensure(day);
        halted.noteOfficial("USDJPY", new FxPrint("100", MarketMath.scaleRate("100"), now, "2026-10-12"), rules, now);
        halted.noteOfficial("USDJPY", new FxPrint("110", MarketMath.scaleRate("110"), now, "2026-10-12"), rules, now + 1);
        assertTrue(halted.instrument("USDJPY").halted);
        assertEquals(10_000L, halted.instrument("USDJPY").index);
        assertEquals(MarketBook.Refuse.HALTED, halted.tradable(halted.instrument("USDJPY"), now + 120_000, rules));
    }

    @Test
    void fictionalWalkUsesSignalsDailyBandAndFloor() {
        MarketRules rules = quiet();
        book.tickFiction(now, day, 3, 500, rules);
        assertEquals(10_006L, book.instrument("FUGU").index);
        assertEquals(9_994L, book.instrument("MOCHI").index);
        assertEquals(10_005L, book.instrument("NEON").index);
        assertEquals(10_005L, book.instrument("TSUKI").index);
        assertEquals(10_000L, book.instrument("SAKURA").index);
        assertEquals(1L, book.instrument("SAKURA").generation);

        book.tickFiction(now + 1, day, 100, 0, rules);
        assertEquals(10_046L, book.instrument("FUGU").index);

        book.move("YAMA", 900, now, day, rules);
        assertEquals(10_800L, book.instrument("YAMA").index);
        book.move("YAMA", 900, now + 2, day, rules);
        assertEquals(10_800L, book.instrument("YAMA").index);

        MarketBook.Inst yama = book.instrument("YAMA");
        yama.index = 2_100L;
        yama.dayOpen = 2_100L;
        book.move("YAMA", -9_000, now + 3, day, rules);
        assertEquals(2_000L, yama.index);
    }

    @Test
    void salesSignalAddsToActivityAndStopsAtTheCap() {
        MarketRules rules = quiet();
        book.tickFiction(
                now, day, 3, 500, Map.of("FUGU", 250L, "MOCHI", 1_000L, "SAKURA", 9_999L), rules);
        assertEquals(10_008L, book.instrument("FUGU").index);
        assertEquals(10_004L, book.instrument("MOCHI").index);
        assertEquals(10_006L, book.instrument("YAMA").index);
        assertEquals(10_005L, book.instrument("NEON").index);
        assertEquals(10_005L, book.instrument("TSUKI").index);
        assertEquals(10_000L, book.instrument("SAKURA").index);
        assertEquals(10_000L, book.instrument("KAZE").index);
        assertEquals(10_000L, book.instrument("HOSHI").index);

        MarketBook capped = new MarketBook();
        capped.ensure(day);
        capped.tickFiction(now, day, 100, 0, Map.of("FUGU", 10_000L), rules);
        assertEquals(10_040L, capped.instrument("FUGU").index);

        MarketBook off = new MarketBook();
        off.ensure(day);
        off.tickFiction(now, day, 3, 0, Map.of("FUGU", 10_000L), withSales(false, 100L));
        assertEquals(10_006L, off.instrument("FUGU").index);

        MarketBook bare = new MarketBook();
        bare.ensure(day);
        bare.tickFiction(now, day, 3, 0, null, rules);
        assertEquals(10_006L, bare.instrument("FUGU").index);
    }

    @Test
    void jobsSampleResetsOnTheTokyoDay() {
        assertEquals(0L, book.consumeJobsCoins(day, 50_000L));
        assertEquals(300L, book.consumeJobsCoins(day, 80_000L));
        String next = MarketDay.dayKey(MarketDay.atTokyo(2026, 10, 13, 3));
        assertEquals(0L, book.consumeJobsCoins(next, 80_000L));
    }

    @Test
    void failedSellGivesThePositionBack() {
        MarketRules rules = quiet();
        book.adminFx("USDJPY", "150", now, rules);
        fillBuy("USDJPY", 100, rules);
        book.adminFx("USDJPY", "156", now + 1_000, rules);
        MarketBook.Order sell = accept(player, "USDJPY", MarketBook.Side.SELL, 100, rules, null);
        assertTrue(book.failSell(sell.id));
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));
        assertEquals(10_000L, book.escrowMinor());
        assertEquals(0L, book.issuedMinor());
        assertNull(book.inFlight());
    }

    @Test
    void jobsGrossRaisesTheProfitCapAndALossDoesNotGiveItBack() {
        MarketRules rules = quiet(1_000_000L, 2_000_000L, 100_000L, 200_000L, 4_000_000L);
        int ratio = MarketRules.defaults().capProfitJobsRatioScaled();
        assertEquals(100_000L, MarketMath.profitCapMinor(rules.capProfitMinor(), 0L, ratio));
        long raised = MarketMath.profitCapMinor(rules.capProfitMinor(), 400_000L, ratio);
        assertEquals(200_000L, raised);

        book.adminFx("USDJPY", "150", now, rules);
        fillBuy("USDJPY", 1_000, rules);
        book.adminFx("USDJPY", "300", now + 1_000, rules);
        MarketBook.Order first = acceptCap("USDJPY", MarketBook.Side.SELL, 1_000, rules, raised);
        assertEquals(99_000L, first.profitMinor);
        finishSell(first, rules);
        assertEquals(99_000L, book.profitMinor.get(MarketBook.key(player, day)));

        book.adminFx("USDJPY", "300", now + 2_000, rules);
        fillBuy("USDJPY", 100, rules);
        book.adminFx("USDJPY", "150", now + 3_000, rules);
        MarketBook.Order loss = acceptCap("USDJPY", MarketBook.Side.SELL, 100, rules, raised);
        assertEquals(0L, loss.profitMinor);
        finishSell(loss, rules);
        assertEquals(99_000L, book.profitMinor.get(MarketBook.key(player, day)));

        book.adminFx("USDJPY", "150", now + 4_000, rules);
        fillBuy("USDJPY", 1_000, rules);
        book.adminFx("USDJPY", "300", now + 5_000, rules);
        assertEquals(
                MarketBook.Refuse.CAP_PROFIT,
                book.tryAccept(player, "USDJPY", MarketBook.Side.SELL, 1_000, now, day, rules, null, 100_000L).refuse());
        assertEquals(99_000L, book.profitMinor.get(MarketBook.key(player, day)));
        assertEquals(100_000L, book.positionCost(player, "USDJPY"));

        MarketBook.Order second = acceptCap("USDJPY", MarketBook.Side.SELL, 1_000, rules, raised);
        assertEquals(99_000L, second.profitMinor);
    }

    @Test
    void customAmountUsesTheSameOrderCap() {
        MarketRules rules = quiet();
        assertEquals(MarketBook.Refuse.CAP_ORDER, acceptRefuse("FUGU", MarketBook.Side.BUY, 5_001, rules));
        MarketBook.Order custom = accept(player, "FUGU", MarketBook.Side.BUY, 250, rules, null);
        assertEquals(25_000L, custom.amountMinor);
        assertEquals(MarketAmount.Kind.OK, MarketAmount.parse("250", 5_000).kind());
        assertEquals(250L, MarketAmount.parse("250", 5_000).coins());
        assertEquals(MarketAmount.Kind.OVER_ORDER, MarketAmount.parse("5001", 5_000).kind());
        assertEquals(MarketAmount.Kind.CANCEL, MarketAmount.parse("cancel", 5_000).kind());
        assertEquals(MarketAmount.Kind.CANCEL, MarketAmount.parse("キャンセル", 5_000).kind());
        assertEquals(MarketAmount.Kind.BAD, MarketAmount.parse("12.50", 5_000).kind());
    }

    @Test
    void fictionBandHaltsUntilTheNextMorning() {
        MarketRules rules = quiet();
        book.move("FUGU", 900, now, day, rules);
        MarketBook.Inst fugu = book.instrument("FUGU");
        long until = MarketDay.nextRolloverMs(now);
        assertEquals(10_800L, fugu.index);
        assertFalse(fugu.halted);
        assertEquals(until, fugu.bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.BAND, book.tradable(fugu, now + 1_000, rules));
        assertEquals(MarketBook.Refuse.BAND, acceptRefuse("FUGU", MarketBook.Side.BUY, 100, rules));

        book.move("FUGU", -50, now + 2_000, day, rules);
        assertTrue(fugu.index < 10_800L);
        assertEquals(until, fugu.bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.BAND, book.tradable(fugu, until - 1, rules));
        assertEquals(MarketBook.Refuse.OK, book.tradable(fugu, until, rules));

        book.move("SAKURA", -900, now, day, rules);
        assertEquals(9_200L, book.instrument("SAKURA").index);
        assertEquals(until, book.instrument("SAKURA").bandHaltUntilMs);

        assertTrue(book.clearBandHalt("FUGU", now + 1_000));
        assertEquals(0L, fugu.bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.OK, book.tradable(fugu, now + 1_000, rules));

        long nextAt = MarketDay.atTokyo(2026, 10, 13, 3);
        String next = MarketDay.dayKey(nextAt);
        book.move("SAKURA", 0, nextAt, next, rules);
        assertEquals(0L, book.instrument("SAKURA").bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.OK, book.tradable(book.instrument("SAKURA"), nextAt, rules));

        book.noteOfficial("USDJPY", new FxPrint("100", MarketMath.scaleRate("100"), now, "2026-10-12"), rules, now);
        book.noteOfficial("USDJPY", new FxPrint("110", MarketMath.scaleRate("110"), now, "2026-10-12"), rules, now + 1);
        assertTrue(book.instrument("USDJPY").halted);
        assertEquals(0L, book.instrument("USDJPY").bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.HALTED, book.tradable(book.instrument("USDJPY"), now + 120_000, rules));
        assertFalse(book.clearBandHalt("USDJPY", now + 120_000));
        assertTrue(book.instrument("USDJPY").halted);
    }

    @Test
    void dayRollResetsTheOpenBeforeTheMove() {
        MarketRules rules = quiet();
        String next = MarketDay.dayKey(MarketDay.atTokyo(2026, 10, 13, 3));
        book.move("FUGU", 500, now, next, rules);
        assertEquals(next, book.instrument("FUGU").dayKey);
        assertEquals(10_000L, book.instrument("FUGU").dayOpen);
        assertEquals(10_500L, book.instrument("FUGU").index);
    }

    private MarketBook.Order accept(
            UUID who, String id, MarketBook.Side side, long coins, MarketRules rules, Long generation) {
        MarketBook.Attempt attempt = book.tryAccept(who, id, side, coins, now, day, rules, generation);
        assertEquals(MarketBook.Refuse.OK, attempt.refuse());
        return attempt.order();
    }

    private MarketBook.Order acceptCap(String id, MarketBook.Side side, long coins, MarketRules rules, long cap) {
        MarketBook.Attempt attempt = book.tryAccept(player, id, side, coins, now, day, rules, null, cap);
        assertEquals(MarketBook.Refuse.OK, attempt.refuse());
        return attempt.order();
    }

    private void finishSell(MarketBook.Order sell, MarketRules rules) {
        assertTrue(book.markSellEscrowPaid(sell.id));
        assertTrue(book.markSellGrossPaid(sell.id));
        assertEquals(0L, book.beginSweep(sell.id, rules));
        assertNull(book.inFlight());
    }

    private MarketBook.Refuse acceptRefuse(String id, MarketBook.Side side, long coins, MarketRules rules) {
        return book.tryAccept(player, id, side, coins, now, day, rules, null).refuse();
    }

    private void fillBuy(String id, long coins, MarketRules rules) {
        MarketBook.Order buy = accept(player, id, MarketBook.Side.BUY, coins, rules, null);
        assertTrue(book.markDebited(buy.id));
        assertTrue(book.applyBuy(buy.id));
    }

    private static MarketRules quiet() {
        return quiet(1_000_000L, 2_000_000L, 100_000L, 200_000L, 4_000_000L);
    }

    private static MarketRules quiet(long instrument, long playerCap, long profit, long issue, long server) {
        MarketRules defaults = MarketRules.defaults();
        return new MarketRules(
                defaults.feeBps(),
                defaults.treasurySharePercent(),
                defaults.baseUnitMinor(),
                instrument,
                playerCap,
                defaults.capOrderMinor(),
                server,
                profit,
                issue,
                defaults.surplusCeilingMinor(),
                0,
                defaults.dailyMoveBps(),
                defaults.floorIndex(),
                defaults.signalCapBps(),
                defaults.mobBpsPerKill(),
                defaults.jobsBpsPer100(),
                0,
                0,
                defaults.fxMaxAgeDays(),
                defaults.fxMaxJumpBps(),
                defaults.historyLimit(),
                defaults.capProfitJobsRatioScaled(),
                defaults.salesSignalEnabled(),
                defaults.salesCoinsPerBp());
    }

    private static MarketRules withSales(boolean enabled, long coinsPerBp) {
        MarketRules rules = quiet();
        return new MarketRules(
                rules.feeBps(),
                rules.treasurySharePercent(),
                rules.baseUnitMinor(),
                rules.capInstrumentMinor(),
                rules.capPlayerMinor(),
                rules.capOrderMinor(),
                rules.capServerMinor(),
                rules.capProfitMinor(),
                rules.capIssueMinor(),
                rules.surplusCeilingMinor(),
                rules.noiseBps(),
                rules.dailyMoveBps(),
                rules.floorIndex(),
                rules.signalCapBps(),
                rules.mobBpsPerKill(),
                rules.jobsBpsPer100(),
                rules.blackoutSeconds(),
                rules.cooldownSeconds(),
                rules.fxMaxAgeDays(),
                rules.fxMaxJumpBps(),
                rules.historyLimit(),
                rules.capProfitJobsRatioScaled(),
                enabled,
                coinsPerBp);
    }

    private static MarketRules rules(int blackout, int cooldown, int noise) {
        MarketRules defaults = quiet();
        return new MarketRules(
                defaults.feeBps(),
                defaults.treasurySharePercent(),
                defaults.baseUnitMinor(),
                defaults.capInstrumentMinor(),
                defaults.capPlayerMinor(),
                defaults.capOrderMinor(),
                defaults.capServerMinor(),
                defaults.capProfitMinor(),
                defaults.capIssueMinor(),
                defaults.surplusCeilingMinor(),
                noise,
                defaults.dailyMoveBps(),
                defaults.floorIndex(),
                defaults.signalCapBps(),
                defaults.mobBpsPerKill(),
                defaults.jobsBpsPer100(),
                blackout,
                cooldown,
                defaults.fxMaxAgeDays(),
                defaults.fxMaxJumpBps(),
                defaults.historyLimit(),
                defaults.capProfitJobsRatioScaled(),
                defaults.salesSignalEnabled(),
                defaults.salesCoinsPerBp());
    }
}
