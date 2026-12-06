package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketEarningsTest {
    private static final long BASE_NOW = 1_796_518_800_000L;
    private static final long HOUR_MS = 3_600_000L;

    @TempDir
    Path tempDir;

    @Test
    void automaticScheduleFlowsWaitToPreviewToAnnounceAndRotatesCompanies() {
        MarketRules base = MarketRules.defaults();
        // Interval=6 ticks, lead=2 ticks -> 4 wait ticks -> preview (2 ticks) -> announce
        MarketRules fast = withEarnings(base, true, 6, 2, 30_000L, 40);
        MarketBook book = new MarketBook();
        book.ensure("2026-12-06");

        MarketEarnings.StepOutcome preview = null;
        MarketEarnings.StepOutcome announced = null;
        int previewAt = -1;
        int announceAt = -1;
        for (int t = 1; t <= 10; t++) {
            MarketBook.TickSummary sum =
                    book.tickFiction(BASE_NOW + t * 600_000L, "2026-12-06", 0L, 0L, fast);
            MarketEarnings.StepOutcome eo = sum.earningsOutcome();
            if (eo.kind() == MarketEarnings.OutcomeKind.PREVIEW_STARTED) {
                preview = eo;
                previewAt = t;
            } else if (eo.kind() == MarketEarnings.OutcomeKind.ANNOUNCED) {
                announced = eo;
                announceAt = t;
                break;
            }
        }
        assertEquals(4, previewAt);
        assertEquals(6, announceAt);
        assertEquals("FUGU", preview.instrument());
        assertEquals("FUGU", announced.instrument());
        assertEquals(preview.cycleId(), announced.cycleId());
        assertFalse(book.earningsState().hasActivePreview());
        assertEquals("SAKURA", MarketEarnings.nextScheduledInstrument(book.earningsState()));
    }

    @Test
    void surpriseDistributionPreventsDeterministicArbitrage() {
        MarketRandom rng = new MarketRandom(123456789L);
        Map<MarketEarnings.Grade, Integer> bullishCounts = new EnumMap<>(MarketEarnings.Grade.class);
        Map<MarketEarnings.Grade, Integer> cautiousCounts = new EnumMap<>(MarketEarnings.Grade.class);
        for (int i = 0; i < 600; i++) {
            MarketEarnings.Grade gb = MarketEarnings.rollGrade(MarketEarnings.Outlook.BULLISH, MarketRegime.NORMAL, rng);
            bullishCounts.merge(gb, 1, Integer::sum);
            MarketEarnings.Grade gc = MarketEarnings.rollGrade(MarketEarnings.Outlook.CAUTIOUS, MarketRegime.NORMAL, rng);
            cautiousCounts.merge(gc, 1, Integer::sum);
        }
        // Even under BULLISH consensus, MISS surprises happen; under CAUTIOUS, BEAT_BIG surprises happen.
        assertTrue(bullishCounts.getOrDefault(MarketEarnings.Grade.BEAT_BIG, 0) > 40);
        assertTrue(bullishCounts.getOrDefault(MarketEarnings.Grade.MISS, 0) > 100);
        assertTrue(cautiousCounts.getOrDefault(MarketEarnings.Grade.MISS, 0) > 160);
        assertTrue(cautiousCounts.getOrDefault(MarketEarnings.Grade.BEAT_BIG, 0) > 35);
    }

    @Test
    void expectedValueNeverBeatsRoundTripFeeAcrossAllOutlooksAndRegimes() {
        double roundTripFeeBps = MarketRules.defaults().feeBps() * 2.0;
        MarketRandom rng = new MarketRandom(987654321L);
        for (MarketEarnings.Outlook outlook : MarketEarnings.Outlook.values()) {
            for (MarketRegime regime : MarketRegime.values()) {
                double theoreticalEv = MarketEarnings.theoreticalExpectedDeltaBps(outlook, regime);
                assertTrue(
                        theoreticalEv < roundTripFeeBps - 25.0,
                        "theoretical EV too high for " + outlook + "/" + regime + ": " + theoreticalEv + " bps");
                long sumDelta = 0L;
                int trials = 4_000;
                for (int i = 0; i < trials; i++) {
                    MarketEarnings.Grade g = MarketEarnings.rollGrade(outlook, regime, rng);
                    sumDelta += MarketEarnings.rollDeltaBps(g, rng);
                }
                double empiricalEv = sumDelta / (double) trials;
                assertTrue(
                        empiricalEv < roundTripFeeBps - 15.0,
                        "empirical EV too high for " + outlook + "/" + regime + ": " + empiricalEv + " bps");
            }
        }
        // Unconditional NORMAL average across outlooks must stay near zero or slightly conservative (non-inflationary).
        double avgNormal = (MarketEarnings.theoreticalExpectedDeltaBps(MarketEarnings.Outlook.BULLISH, MarketRegime.NORMAL)
                + MarketEarnings.theoreticalExpectedDeltaBps(MarketEarnings.Outlook.STEADY, MarketRegime.NORMAL)
                + MarketEarnings.theoreticalExpectedDeltaBps(MarketEarnings.Outlook.CAUTIOUS, MarketRegime.NORMAL)) / 3.0;
        assertTrue(avgNormal <= 10.0 && avgNormal >= -60.0, "unconditional NORMAL EV drift out of bounds: " + avgNormal);
    }

    @Test
    void earningsAnnouncementPaysSpecialDividendRespectsCapsHoldTimeAndPersists() throws Exception {
        Path dbPath = tempDir.resolve("market.db");
        MarketRules rules = MarketRules.defaults();
        UUID veteran = UUID.randomUUID();
        UUID newcomer = UUID.randomUUID();
        AtomicInteger sourceCalls = new AtomicInteger(0);
        List<String> messages = new ArrayList<>();

        MarketEconomy.Ledger stubLedger = new MarketEconomy.Ledger() {
            @Override
            public UUID escrowId() {
                return UUID.fromString(MarketSettings.DEFAULT_ESCROW);
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> hold(UUID orderId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good("hold-" + orderId));
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> capture(UUID orderId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> release(UUID orderId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<MarketEconomy.HoldLookup> holdStatus(String holdOperationId) {
                return CompletableFuture.completedFuture(MarketEconomy.HoldLookup.COMMITTED);
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> source(UUID orderId, String step, UUID to, long minor) {
                sourceCalls.incrementAndGet();
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String step, UUID from, long minor) {
                return CompletableFuture.completedFuture(new FeeSplit.RouteResult(true, minor, 0L, false, false));
            }
        };

        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook book = store.load("2026-12-06");
            book.instrument("FUGU").index = 10_000L;
            book.instrument("FUGU").dayOpen = 10_000L;
            book.instrument("FUGU").dayKey = "2026-12-06";

            // Veteran held 20,000 coins for 24h -> eligible, 0.40% = 80 coins (8,000 minor) <= 300 coin cap.
            long unitAt10k = MarketMath.unitMinor(rules.baseUnitMinor(), 10_000L);
            MarketBook.Pos vetPos = new MarketBook.Pos(veteran, "FUGU");
            vetPos.costMinor = 2_000_000L;
            vetPos.unitsScaled = MarketMath.unitsForCost(vetPos.costMinor, unitAt10k);
            vetPos.firstBoughtAtMs = BASE_NOW - 24L * HOUR_MS;
            book.positions.put(MarketBook.key(veteran, "FUGU"), vetPos);

            // Newcomer bought 10,000 coins 1 hour ago -> excluded by 12h hold guard.
            MarketBook.Pos newPos = new MarketBook.Pos(newcomer, "FUGU");
            newPos.costMinor = 1_000_000L;
            newPos.unitsScaled = MarketMath.unitsForCost(newPos.costMinor, unitAt10k);
            newPos.firstBoughtAtMs = BASE_NOW - 1L * HOUR_MS;
            book.positions.put(MarketBook.key(newcomer, "FUGU"), newPos);

            store.save(book);
            MarketBroker broker =
                    new MarketBroker(
                            book,
                            store,
                            stubLedger,
                            () -> rules,
                            () -> true,
                            Runnable::run,
                            (u, m) -> messages.add(u + ":" + m),
                            Logger.getAnonymousLogger(),
                            () -> BASE_NOW);

            MarketEarnings.StepOutcome prev = book.adminStartEarningsPreview("FUGU", rules);
            assertEquals(MarketEarnings.OutcomeKind.PREVIEW_STARTED, prev.kind());
            broker.save();
            broker.handleEarningsOutcome(prev, "2026-12-06");

            long beforeIdx = book.instrument("FUGU").index;
            MarketEarnings.StepOutcome ann =
                    book.adminAnnounceEarnings("FUGU", MarketEarnings.Grade.BEAT_BIG, BASE_NOW, "2026-12-06", rules);
            assertEquals(MarketEarnings.OutcomeKind.ANNOUNCED, ann.kind());
            assertTrue(ann.newIndex() > beforeIdx);
            assertEquals(40, ann.specialDividendBps());
            broker.save();

            MarketBroker.DividendBatchResult res = broker.handleEarningsOutcome(ann, "2026-12-06");
            assertEquals(1, res.players());
            assertEquals(8_000L, res.totalMinor());
            assertEquals(1, sourceCalls.get());
            assertTrue(messages.stream().anyMatch(m -> m.contains("決算特別配当") && m.contains(veteran.toString())));
            assertFalse(messages.stream().anyMatch(m -> m.contains(newcomer.toString())));

            // Re-running with same key must be idempotent (0 duplicate payouts).
            String dupKey = MarketEarnings.specialDividendDayKey("2026-12-06", ann.cycleId(), "FUGU");
            assertTrue(book.planSpecialDividend(dupKey, "FUGU", 40, 30_000L, BASE_NOW, "2026-12-06", rules).isEmpty());

            // Same-day regular daily dividend must NOT be blocked by the earnings special dividend.
            List<MarketBook.DividendPayout> daily = book.planDailyDividends("2026-12-06", BASE_NOW, rules);
            assertEquals(1, daily.size());
            assertNotEquals(dupKey, daily.get(0).dayKey);

            // Earnings history + NEWS persisted in SQLite.
            List<MarketEarnings.HistoryRecord> hist = store.listRecentEarnings(5);
            assertEquals(1, hist.size());
            assertEquals(MarketEarnings.Grade.BEAT_BIG, hist.get(0).grade());
            assertEquals(8_000L, hist.get(0).specialDividendMinor());
            assertTrue(store.listRecentNews(5).stream().anyMatch(n -> n.category() == MarketNews.Category.EARNINGS));
        }

        // Reload confirms earnings schedule state persisted across restart.
        try (MarketStore reopened = new MarketStore(dbPath, null)) {
            MarketBook loaded = reopened.load("2026-12-06");
            assertEquals(1L, loaded.earningsState().cycleId);
            assertEquals("SAKURA", MarketEarnings.nextScheduledInstrument(loaded.earningsState()));
            assertFalse(loaded.earningsState().hasActivePreview());
            assertEquals(1, reopened.listRecentEarnings(5).size());
        }
    }

    private static MarketRules withEarnings(
            MarketRules r, boolean enabled, int interval, int lead, long capMinor, int noiseBps) {
        return new MarketRules(
                r.feeBps(),
                r.treasurySharePercent(),
                r.baseUnitMinor(),
                r.capInstrumentMinor(),
                r.capPlayerMinor(),
                r.capOrderMinor(),
                r.capServerMinor(),
                r.capProfitMinor(),
                r.capIssueMinor(),
                r.surplusCeilingMinor(),
                noiseBps,
                r.dailyMoveBps(),
                r.floorIndex(),
                r.signalCapBps(),
                r.mobBpsPerKill(),
                r.jobsBpsPer100(),
                r.blackoutSeconds(),
                r.cooldownSeconds(),
                r.fxMaxAgeDays(),
                r.fxMaxJumpBps(),
                r.historyLimit(),
                r.capProfitJobsRatioScaled(),
                r.salesSignalEnabled(),
                r.salesCoinsPerBp(),
                r.mobBaselinePerPeriod(),
                r.jobsBaselineCoinsPerPeriod(),
                r.meanReversionDeadbandBps(),
                r.meanReversionStrengthBps(),
                r.meanReversionCapBps(),
                r.fxHaltCooldownMinutes(),
                r.fxSettlementMode(),
                r.fxBojCutoffJst(),
                r.fxEcbCutoffJst(),
                r.sectorCorrelationBps(),
                r.regimeEnabled(),
                r.dividendEnabled(),
                r.dividendYieldBps(),
                r.dividendMinHoldHours(),
                r.dividendDailyCapMinor(),
                r.limitOrdersEnabled(),
                r.limitMaxPerPlayer(),
                r.limitOrderTtlHours(),
                r.newsMoveThresholdBps(),
                r.perksEnabled(),
                r.perkTier1Minor(),
                r.perkTier2Minor(),
                r.perkMinHoldHours(),
                enabled,
                interval,
                lead,
                capMinor);
    }
}
