package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.market.MarketBoardGeometry.BoardRecord;
import dev.fugu.market.MarketBoardGeometry.Facing;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketPerksAndRankingTest {
    private static final long BASE_NOW = 1_796_518_800_000L;
    private static final long HOUR_MS = 3_600_000L;

    @TempDir
    Path tempDir;

    @Test
    void allEightFictionalStocksHaveDistinctPerksAndFxIsExcluded() {
        assertEquals(8, MarketPerks.all().size());
        for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
            MarketPerks.PerkDef perk = MarketPerks.find(def.id());
            assertNotNull(perk, "missing perk for " + def.id());
            assertFalse(perk.tier1Effects().isEmpty());
            assertFalse(perk.tier2Effects().isEmpty());
            assertFalse(perk.summarizeEffects(MarketPerks.Tier.STANDARD).isBlank());
            assertFalse(perk.summarizeEffects(MarketPerks.Tier.MAJOR).isBlank());
        }
        for (MarketCatalog.Def fx : MarketCatalog.fxDefs()) {
            assertNull(MarketPerks.find(fx.id()));
        }
    }

    @Test
    void rankingDeterminismAndTopHolderAutoPromotesPerkToTier2() {
        MarketRules rules = MarketRules.defaults();
        MarketBook book = new MarketBook();
        book.ensure("2026-12-06");
        book.instrument("FUGU").index = 10_000L;
        book.instrument("YAMA").index = 12_000L;

        UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000010");
        UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID tiny = UUID.fromString("00000000-0000-0000-0000-000000000030");

        // Alice holds 4,000 coins of FUGU (below 15,000 tier2 threshold, but #1 holder -> TOP_HOLDER Tier 2)
        seedPosAtIndex(book, rules, alice, "FUGU", 400_000L, 10_000L, BASE_NOW - 15L * HOUR_MS);
        // Bob holds 3,500 coins of FUGU (Tier 1 STANDARD) and 20,000 coins of YAMA (Tier 2 MAJOR & Top Holder)
        seedPosAtIndex(book, rules, bob, "FUGU", 350_000L, 10_000L, BASE_NOW - 15L * HOUR_MS);
        seedPosAtIndex(book, rules, bob, "YAMA", 2_000_000L, 12_000L, BASE_NOW - 15L * HOUR_MS);
        // Tiny holds 100 coins of SAKURA -> below minCrownBasis (3,000 coins), must NOT receive crown
        seedPosAtIndex(book, rules, tiny, "SAKURA", 10_000L, 10_000L, BASE_NOW - 24L * HOUR_MS);

        MarketRanking.Snapshot rank = MarketRanking.compute(book, rules);
        assertEquals(3, rank.investors().size());
        assertEquals(bob, rank.investors().get(0).player());
        assertEquals(1, rank.investors().get(0).rank());
        assertEquals(1, rank.investors().get(0).topHolderCount());
        assertEquals(alice, rank.investors().get(1).player());
        assertEquals(1, rank.investors().get(1).topHolderCount());
        assertEquals(tiny, rank.investors().get(2).player());
        assertEquals(0, rank.investors().get(2).topHolderCount());

        assertTrue(rank.isTopHolder("FUGU", alice));
        assertTrue(rank.isTopHolder("YAMA", bob));
        assertNull(rank.topHolderOf("SAKURA"));

        // Alice is promoted to TOP_HOLDER (level 2) on FUGU despite holding 4,000 < 15,000.
        MarketPerks.Eligibility aliceFugu =
                MarketPerks.evaluate(alice, "FUGU", book, rules, rank, false, BASE_NOW);
        assertTrue(aliceFugu.eligible());
        assertEquals(MarketPerks.Tier.TOP_HOLDER, aliceFugu.tier());
        assertEquals(2, aliceFugu.tier().level());
        assertTrue(aliceFugu.topHolder());

        // Bob gets STANDARD (level 1) on FUGU, and TOP_HOLDER (level 2) on YAMA.
        MarketPerks.Eligibility bobFugu =
                MarketPerks.evaluate(bob, "FUGU", book, rules, rank, false, BASE_NOW);
        assertTrue(bobFugu.eligible());
        assertEquals(MarketPerks.Tier.STANDARD, bobFugu.tier());
        assertEquals(1, bobFugu.tier().level());

        // Tiny is refused on SAKURA due to below min basis.
        MarketPerks.Eligibility tinySakura =
                MarketPerks.evaluate(tiny, "SAKURA", book, rules, rank, false, BASE_NOW);
        assertFalse(tinySakura.eligible());
        assertEquals(MarketPerks.RefuseReason.BELOW_MIN_BASIS, tinySakura.reason());
    }

    @Test
    void perkGuardChecksConservativeBasisHoldTimeFxAndAlreadyClaimed() {
        MarketRules rules = MarketRules.defaults();
        MarketBook book = new MarketBook();
        book.ensure("2026-12-06");
        UUID player = UUID.randomUUID();

        // FX rejected.
        MarketPerks.Eligibility fx =
                MarketPerks.evaluate(player, "USDJPY", book, rules, MarketRanking.compute(book, rules), false, BASE_NOW);
        assertEquals(MarketPerks.RefuseReason.FICTION_ONLY, fx.reason());

        // Bought 3,500 coins at index 10,000, then stock crashed 50% -> valuation 1,750 < 3,000 -> basis uses min(cost, val) -> refused!
        book.instrument("NEON").index = 5_000L;
        seedPosAtIndex(book, rules, player, "NEON", 350_000L, 10_000L, BASE_NOW - 24L * HOUR_MS);
        MarketPerks.Eligibility crashed =
                MarketPerks.evaluate(player, "NEON", book, rules, MarketRanking.compute(book, rules), false, BASE_NOW);
        assertFalse(crashed.eligible());
        assertEquals(MarketPerks.RefuseReason.BELOW_MIN_BASIS, crashed.reason());

        // Bought 5,000 coins only 2 hours ago -> refused with ~10h remaining.
        book.instrument("MOCHI").index = 10_000L;
        seedPosAtIndex(book, rules, player, "MOCHI", 500_000L, 10_000L, BASE_NOW - 2L * HOUR_MS);
        MarketPerks.Eligibility tooNew =
                MarketPerks.evaluate(player, "MOCHI", book, rules, MarketRanking.compute(book, rules), false, BASE_NOW);
        assertFalse(tooNew.eligible());
        assertEquals(MarketPerks.RefuseReason.HOLD_TIME_SHORT, tooNew.reason());
        assertEquals(10L * HOUR_MS, tooNew.holdRemainingMs());

        // Held 12h+ but already claimed today -> ALREADY_CLAIMED.
        seedPosAtIndex(book, rules, player, "MOCHI", 500_000L, 10_000L, BASE_NOW - 12L * HOUR_MS);
        MarketPerks.Eligibility claimed =
                MarketPerks.evaluate(player, "MOCHI", book, rules, MarketRanking.compute(book, rules), true, BASE_NOW);
        assertFalse(claimed.eligible());
        assertEquals(MarketPerks.RefuseReason.ALREADY_CLAIMED, claimed.reason());
    }

    @Test
    void migratesSchemaV3ToV4LosslesslyAndEnforcesAtomicPerkClaims() throws Exception {
        Path dbPath = tempDir.resolve("legacy-v3.db");
        UUID player = UUID.randomUUID();
        String boardId = UUID.randomUUID().toString();
        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook book = store.load("2026-12-06");
            seedPos(book, player, "FUGU", 500_000L, 50_000L, BASE_NOW - 20L * HOUR_MS);
            store.save(book);
            store.upsertBoard(new BoardRecord(
                    boardId,
                    player,
                    "world",
                    5, 65, 5,
                    Facing.SOUTH,
                    MarketBoardSize.SIZE_2X2,
                    "FUGU",
                    "10m",
                    "candle",
                    false,
                    List.of(10, 11, 12, 13),
                    1_000L,
                    1_000L));
        }
        // Simulate an existing v3 database from B-166.
        try (Connection conn = openRaw(dbPath); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE market_perk_claims");
            st.execute("DROP TABLE market_earnings_history");
            st.execute("PRAGMA user_version = 3");
        }
        assertEquals(3, readUserVersion(dbPath));

        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook migrated = store.load("2026-12-06");
            assertTrue(store.integrityCheck());
            assertEquals(4, readUserVersion(dbPath));
            // Pre-migration backup must exist and still be schema v3 for clean rollback.
            Path backupsDir = tempDir.resolve("backups");
            Path preV4;
            try (Stream<Path> s = Files.list(backupsDir)) {
                preV4 = s.filter(p -> p.getFileName().toString().startsWith("market-pre-v4-from-v3-"))
                        .findFirst()
                        .orElse(null);
            }
            assertNotNull(preV4, "missing pre-v4 rollback backup");
            assertEquals(3, readUserVersion(preV4));
            assertEquals(500_000L, migrated.positionOf(player, "FUGU").costMinor);
            assertEquals(1, store.listBoards().size());
            assertEquals(boardId, store.listBoards().get(0).id());

            // Atomic daily claim idempotency.
            assertTrue(store.tryInsertPerkClaim(new MarketPerks.ClaimRecord("2026-12-06", player, "FUGU", 2, BASE_NOW)));
            assertFalse(store.tryInsertPerkClaim(new MarketPerks.ClaimRecord("2026-12-06", player, "FUGU", 2, BASE_NOW + 1000L)));
            assertEquals(Set.of("FUGU"), store.listPerkClaimsForPlayerOnDay(player, "2026-12-06"));
            assertEquals(1, store.countPerkClaimsForPlayer(player));

            // Next Tokyo day allows claiming again and increments total stamp count.
            assertTrue(store.tryInsertPerkClaim(new MarketPerks.ClaimRecord("2026-12-07", player, "FUGU", 2, BASE_NOW + 86_400_000L)));
            assertEquals(2, store.countPerkClaimsForPlayer(player));

            // Admin reset clears only that day.
            assertEquals(1, store.deletePerkClaimsForPlayerOnDay(player, "2026-12-06"));
            assertTrue(store.listPerkClaimsForPlayerOnDay(player, "2026-12-06").isEmpty());
            assertEquals(1, store.countPerkClaimsForPlayer(player));
        }
    }

    @Test
    void raidEntryTrackingSurvivesRelogAndRestartAndPreservesBrewedPotions() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = tempDir.resolve("perk-raid-rehydrate.db");
        try (MarketStore store = new MarketStore(dbPath, null)) {
            store.load("2026-12-06");
            assertTrue(store.tryInsertPerkClaim(new MarketPerks.ClaimRecord("2026-12-06", player, "TSUKI", 2, BASE_NOW)));
            MarketPerkService.recordGrants(player, MarketPerks.find("TSUKI").effectsFor(MarketPerks.Tier.MAJOR), BASE_NOW);

            // Relog simulation: pruneStaleTracking within 24h MUST NOT wipe the player's tracking.
            MarketPerkService.pruneStaleTracking(BASE_NOW + 30L * 60_000L);
            assertFalse(MarketPerkService.snapshotGrants(player).isEmpty());

            // Full restart simulation: clear memory completely, then rehydrate from SQLite.
            MarketPerkService.clearTracking(player);
            assertTrue(MarketPerkService.snapshotGrants(player).isEmpty());
            MarketPerkService.hydrateFromStore(player, store, BASE_NOW + 2L * HOUR_MS);
            var hydrated = MarketPerkService.snapshotGrants(player);
            assertFalse(hydrated.isEmpty());
            MarketPerkService.TrackedGrant res = hydrated.get(MarketPerks.EffectKind.RESISTANCE);
            assertNotNull(res);

            // Ambient perk buff within granted amplifier & duration -> STRIPPED.
            assertTrue(MarketPerkService.shouldStripOnRaidEntry(true, 0, 12_000, res));
            // Brewed non-ambient potion -> PRESERVED.
            assertFalse(MarketPerkService.shouldStripOnRaidEntry(false, 0, 12_000, res));
            // Stronger amplifier -> PRESERVED.
            assertFalse(MarketPerkService.shouldStripOnRaidEntry(true, res.amplifier() + 1, 12_000, res));
            // Much longer custom duration -> PRESERVED.
            assertFalse(MarketPerkService.shouldStripOnRaidEntry(true, 0, res.maxDurationTicks() + 1_000, res));

            // Stale entry older than 24h is pruned cleanly.
            MarketPerkService.pruneStaleTracking(BASE_NOW + 25L * HOUR_MS);
            assertTrue(MarketPerkService.snapshotGrants(player).isEmpty());

            assertEquals("2026-12-06 決算特別配当(ふぐ水産)", MarketCommand.formatDividendKeyLabel("2026-12-06#E-12-FUGU"));
            assertEquals("2026-12-06", MarketCommand.formatDividendKeyLabel("2026-12-06"));
        } finally {
            MarketPerkService.clearTracking(player);
        }
    }

    private static void seedPosAtIndex(
            MarketBook book, MarketRules rules, UUID player, String inst, long costMinor, long buyIndex, long boughtAt) {
        long unitPrice = MarketMath.unitMinor(rules.baseUnitMinor(), buyIndex);
        long units = MarketMath.unitsForCost(costMinor, unitPrice);
        seedPos(book, player, inst, costMinor, units, boughtAt);
    }

    private static void seedPos(MarketBook book, UUID player, String inst, long costMinor, long unitsScaled, long boughtAt) {
        MarketBook.Pos pos = new MarketBook.Pos(player, inst);
        pos.costMinor = costMinor;
        pos.unitsScaled = unitsScaled;
        pos.firstBoughtAtMs = boughtAt;
        book.positions.put(MarketBook.key(player, inst), pos);
    }

    private static Connection openRaw(Path dbPath) throws Exception {
        Driver driver = (Driver) Class.forName("org.sqlite.JDBC").getDeclaredConstructor().newInstance();
        return driver.connect("jdbc:sqlite:" + dbPath.toAbsolutePath(), new Properties());
    }

    private static int readUserVersion(Path dbPath) throws Exception {
        try (Connection conn = openRaw(dbPath);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
