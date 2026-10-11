package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                defaults.historyLimit());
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
                defaults.historyLimit());
    }
}
