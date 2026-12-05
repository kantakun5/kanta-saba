package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketStoreTest {
    @Test
    void emptyLoadReturnsEnsuredBookWithoutCreatingDb() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-empty");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            MarketBook book = store.load("2026-10-12");
            assertEquals(MarketCatalog.ALL.size(), book.instruments.size());
            assertEquals(MarketMath.INDEX_SCALE, book.instrument("FUGU").index);
            assertFalse(Files.exists(dbFile));
        }
    }

    @Test
    void roundTripKeepsAnOpenSell() throws Exception {
        UUID player = UUID.fromString("22222222-2222-2222-2222-222222222222");
        long now = MarketDay.atTokyo(2026, 10, 12, 15);
        String day = MarketDay.dayKey(now);
        MarketBook book = new MarketBook();
        book.ensure(day);
        MarketRules rules = MarketRules.defaults();
        book.adminFx("EURJPY", "177.34", now, rules);
        long buyAt = now + 61_000L;
        MarketBook.Attempt buy =
                book.tryAccept(player, "EURJPY", MarketBook.Side.BUY, 100, buyAt, day, rules, null);
        assertEquals(MarketBook.Refuse.OK, buy.refuse());
        assertTrue(book.markDebited(buy.order().id));
        assertTrue(book.applyBuy(buy.order().id));
        book.adminFx("EURJPY", "180", buyAt + 1_000L, rules);
        long sellAt = buyAt + 70_000L;
        MarketBook.Attempt sell =
                book.tryAccept(player, "EURJPY", MarketBook.Side.SELL, 100, sellAt, day, rules, null);
        assertEquals(MarketBook.Refuse.OK, sell.refuse());

        Path dir = Files.createTempDirectory("fugu-market");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
        }
        try (MarketStore store = new MarketStore(dbFile, null)) {
            MarketBook loaded = store.load(day);
            assertEquals(book.escrowMinor(), loaded.escrowMinor());
            assertEquals(0L, loaded.positionCost(player, "EURJPY"));
            assertEquals(MarketBook.Status.SELL_RESERVED, loaded.inFlight().status);
            assertEquals(sell.order().id, loaded.inFlight().id);
            assertEquals(sell.order().proceedsMinor, loaded.inFlight().proceedsMinor);
            assertEquals("180", loaded.instrument("EURJPY").officialText);
            assertTrue(loaded.instrument("EURJPY").admin);
            assertNull(loaded.order(buy.order().id));
        }
    }

    @Test
    void fullStateRoundTripAndPositionFirstBoughtAtMsAndDeleteReplacement() throws Exception {
        UUID player1 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID player2 = UUID.fromString("33333333-3333-3333-3333-333333333333");
        long now = MarketDay.atTokyo(2026, 10, 12, 15);
        String day = MarketDay.dayKey(now);
        MarketBook book = new MarketBook();
        book.ensure(day);
        book.seed = 987654321L;
        book.escrowMinor = 55_000L;
        book.issueDay = day;
        book.issuedMinor = 1_234L;
        book.jobsDay = day;
        book.jobsSampleMinor = 99_000L;
        book.mobPending = 42L;
        book.rememberPlayer(player1);
        book.rememberPlayer(player2);

        MarketRules rules = MarketRules.defaults();
        book.move("FUGU", 250, now, day, rules);
        MarketBook.Attempt buy1 =
                book.tryAccept(player1, "FUGU", MarketBook.Side.BUY, 100, now + 61_000L, day, rules, null);
        assertEquals(MarketBook.Refuse.OK, buy1.refuse());
        assertTrue(book.markDebited(buy1.order().id));
        assertTrue(book.applyBuy(buy1.order().id));

        MarketBook.Pos posBefore = book.positions.get(MarketBook.key(player1, "FUGU"));
        assertNotNull(posBefore);
        assertTrue(posBefore.firstBoughtAtMs > 0L);
        long firstBought = posBefore.firstBoughtAtMs;

        Thread.sleep(5L);
        MarketBook.Attempt buy2 =
                book.tryAccept(player1, "FUGU", MarketBook.Side.BUY, 50, now + 130_000L, day, rules, null);
        assertEquals(MarketBook.Refuse.OK, buy2.refuse());
        assertTrue(book.markDebited(buy2.order().id));
        assertTrue(book.applyBuy(buy2.order().id));
        assertTrue(posBefore.firstBoughtAtMs >= firstBought);
        firstBought = posBefore.firstBoughtAtMs;

        long wallNow = System.currentTimeMillis();
        book.profitMinor.put(MarketBook.key(player1, day), 7_500L);
        book.cooldownUntilMs.put(MarketBook.key(player1, "NEON"), wallNow + 600_000L);

        Path dir = Files.createTempDirectory("fugu-market-full-rt");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
        }

        MarketBook loaded;
        try (MarketStore store = new MarketStore(dbFile, null)) {
            loaded = store.load(day);
            assertEquals(987654321L, loaded.seed);
            assertEquals(70_000L, loaded.escrowMinor);
            assertEquals(day, loaded.issueDay);
            assertEquals(1_234L, loaded.issuedMinor);
            assertEquals(day, loaded.jobsDay);
            assertEquals(99_000L, loaded.jobsSampleMinor);
            assertEquals(42L, loaded.mobPending);
            assertEquals(List.of(player1.toString(), player2.toString()), loaded.knownPlayerIds());
            assertEquals(book.instrument("FUGU").index, loaded.instrument("FUGU").index);
            assertEquals(book.instrument("FUGU").history, loaded.instrument("FUGU").history);

            MarketBook.Pos loadedPos = loaded.positions.get(MarketBook.key(player1, "FUGU"));
            assertNotNull(loadedPos);
            assertEquals(posBefore.unitsScaled, loadedPos.unitsScaled);
            assertEquals(15_000L, loadedPos.costMinor);
            assertEquals(firstBought, loadedPos.firstBoughtAtMs);
            assertEquals(7_500L, loaded.profitMinor.get(MarketBook.key(player1, day)));
            assertEquals(wallNow + 600_000L, loaded.cooldownUntilMs.get(MarketBook.key(player1, "NEON")));

            // Verify full-replacement tables remove deleted entries on subsequent save
            loaded.positions.clear();
            loaded.profitMinor.clear();
            loaded.cooldownUntilMs.clear();
            loaded.knownPlayers.remove(player2.toString());
            store.save(loaded);
        }

        try (MarketStore store = new MarketStore(dbFile, null)) {
            MarketBook reloaded = store.load(day);
            assertTrue(reloaded.positions.isEmpty());
            assertTrue(reloaded.profitMinor.isEmpty());
            assertTrue(reloaded.cooldownUntilMs.isEmpty());
            assertEquals(List.of(player1.toString()), reloaded.knownPlayerIds());
        }
    }

    @Test
    void bandHaltSurvivesARestartAndOldLinesStayClear() throws Exception {
        long now = MarketDay.atTokyo(2026, 10, 12, 15);
        String day = MarketDay.dayKey(now);
        MarketBook book = new MarketBook();
        book.ensure(day);
        MarketRules rules = MarketRules.defaults(); 
        book.move("FUGU", 100_000, now + 61_000L, day, rules);
        assertTrue(book.instrument("FUGU").bandHaltUntilMs > now);
        Path dir = Files.createTempDirectory("fugu-market-halt");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
            MarketBook loaded = store.load(day);
            assertEquals(book.instrument("FUGU").bandHaltUntilMs, loaded.instrument("FUGU").bandHaltUntilMs);
            assertEquals(MarketBook.Refuse.BAND, loaded.tradable(loaded.instrument("FUGU"), now + 120_000L, rules));
        }

        Path legacyDir = Files.createTempDirectory("fugu-market-legacy-old");
        Path oldDb = legacyDir.resolve("market.db");
        Path oldFile = legacyDir.resolve("old.book");
        Files.writeString(
                oldFile,
                "v1\nI FUGU 10000 10000 2026-10-12 1 0 0 0 0 0 0 0 - - 0 0\nH FUGU 10000\n");
        try (MarketStore oldStore = new MarketStore(oldDb, oldFile)) {
            MarketBook old = oldStore.load(day);
            assertEquals(0L, old.instrument("FUGU").bandHaltUntilMs);
            assertEquals(MarketBook.Refuse.OK, old.tradable(old.instrument("FUGU"), now, rules));
        }
    }

    @Test
    void legacyBookMigratesInOneTransactionAndRenamesToMigrated() throws Exception {
        UUID player = UUID.fromString("44444444-4444-4444-4444-444444444444");
        long now = MarketDay.atTokyo(2026, 10, 12, 15);
        String day = MarketDay.dayKey(now);
        MarketBook source = new MarketBook();
        source.ensure(day);
        source.seed = 424242L;
        source.escrowMinor = 20_000L;
        source.issueDay = day;
        source.issuedMinor = 300L;
        source.jobsDay = day;
        source.jobsSampleMinor = 4_000L;
        source.mobPending = 7L;
        source.rememberPlayer(player);
        MarketRules rules = MarketRules.defaults();
        source.move("FUGU", 120, now + 61_000L, day, rules);
        MarketBook.Pos pos = new MarketBook.Pos(player, "FUGU");
        pos.unitsScaled = 20_000L;
        pos.costMinor = 20_000L;
        source.positions.put(MarketBook.key(player, "FUGU"), pos);
        source.profitMinor.put(MarketBook.key(player, day), 500L);
        long futureCooldown = System.currentTimeMillis() + 300_000L;
        source.cooldownUntilMs.put(MarketBook.key(player, "FUGU"), futureCooldown);

        // Encode legacy 4-column P line (without firstBoughtAtMs)
        String encoded = MarketStore.encode(source).replace(" 20000 20000 0\n", " 20000 20000\n");

        Path dir = Files.createTempDirectory("fugu-market-migrate");
        Path dbFile = dir.resolve("market.db");
        Path legacyFile = dir.resolve("market.book");
        Files.writeString(legacyFile, encoded);

        try (MarketStore store = new MarketStore(dbFile, legacyFile)) {
            MarketBook migrated = store.load(day);
            assertFalse(Files.exists(legacyFile));
            List<Path> migratedFiles;
            try (var stream = Files.list(dir)) {
                migratedFiles = stream
                        .filter(p -> p.getFileName().toString().startsWith("market.book.migrated-"))
                        .toList();
            }
            assertEquals(1, migratedFiles.size());
            assertTrue(Files.exists(dbFile));
            assertEquals(424242L, migrated.seed);
            assertEquals(20_000L, migrated.escrowMinor);
            assertEquals(300L, migrated.issuedMinor);
            assertEquals(4_000L, migrated.jobsSampleMinor);
            assertEquals(7L, migrated.mobPending);
            assertEquals(20_000L, migrated.positionCost(player, "FUGU"));
            assertEquals(0L, migrated.positions.get(MarketBook.key(player, "FUGU")).firstBoughtAtMs);
            assertEquals(500L, migrated.profitMinor.get(MarketBook.key(player, day)));
            assertEquals(futureCooldown, migrated.cooldownUntilMs.get(MarketBook.key(player, "FUGU")));
            assertEquals(source.instrument("FUGU").history, migrated.instrument("FUGU").history);
        }

        // Subsequent load reads from SQLite directly and keeps migrated file untouched
        try (MarketStore store = new MarketStore(dbFile, legacyFile)) {
            MarketBook reloaded = store.load(day);
            assertEquals(20_000L, reloaded.positionCost(player, "FUGU"));
        }
    }

    @Test
    void realProductionFormatMarketBookMigratesCleanly() throws Exception {
        UUID p1 = UUID.fromString("cb6b4337-d129-3943-88eb-75710f561fa2");
        UUID p2 = UUID.fromString("027d603b-0e5e-397e-8a16-c3ecc151901b");
        String realBook =
                "v1\n"
                        + "seed -3571276480417341523\n"
                        + "escrow 109579\n"
                        + "issueDay 2026-12-05\n"
                        + "issued 0\n"
                        + "jobsDay 2026-12-03\n"
                        + "jobsSample 4990\n"
                        + "mob 17\n"
                        + "players " + p1 + "," + p2 + "\n"
                        + "I USDJPY 9487 0 2026-10-11 12 1792258491617 1792258491617 1500000 1581100 0 1 0 150 160.85 1608500 1796198400000 0 0\n"
                        + "H USDJPY 10000,9487\n"
                        + "I FUGU 11575 11603 2026-12-03 977 1796307015371 0 0 0 0 0 0 - - 0 0 0 0\n"
                        + "H FUGU 11585,11575\n"
                        + "P " + p1 + " FUGU 86646 90000\n"
                        + "R " + p1 + " 2026-12-05 20\n";
        Path dir = Files.createTempDirectory("fugu-market-real-legacy");
        Path dbFile = dir.resolve("market.db");
        Path legacyFile = dir.resolve("market.book");
        Files.writeString(legacyFile, realBook);
        try (MarketStore store = new MarketStore(dbFile, legacyFile)) {
            MarketBook migrated = store.load("2026-12-05");
            assertEquals(-3571276480417341523L, migrated.seed);
            assertEquals(109579L, migrated.escrowMinor);
            assertEquals(17L, migrated.mobPending);
            assertEquals(List.of(p1.toString(), p2.toString()), migrated.knownPlayerIds());
            assertEquals(11575L, migrated.instrument("FUGU").index);
            assertEquals(90000L, migrated.positionCost(p1, "FUGU"));
            assertEquals(20L, migrated.profitMinor.get(MarketBook.key(p1, "2026-12-05")));
            assertNotNull(migrated.instrument("EURUSD"));
            assertFalse(Files.exists(legacyFile));
            assertTrue(Files.exists(dbFile));
        }
    }

    @Test
    void badLegacyBookFailsWithoutCreatingDbAndLeavesLegacyIntact() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-bad-legacy");
        Path dbFile = dir.resolve("market.db");
        Path legacyFile = dir.resolve("market.book");
        Files.writeString(legacyFile, "nope\n");
        try (MarketStore store = new MarketStore(dbFile, legacyFile)) {
            assertThrows(IOException.class, () -> store.load("2026-10-12"));
        }
        assertTrue(Files.exists(legacyFile));
        assertEquals("nope\n", Files.readString(legacyFile));
        assertFalse(Files.exists(dbFile));
    }

    @Test
    void corruptDbThrowsIoExceptionAndLeavesExistingFileIntact() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-corrupt-header");
        Path dbFile = dir.resolve("market.db");
        byte[] garbage = "not-a-sqlite-database-at-all".getBytes();
        Files.write(dbFile, garbage);

        try (MarketStore store = new MarketStore(dbFile, null)) {
            assertThrows(IOException.class, () -> store.load("2026-10-12"));
        }
        assertArrayEquals(garbage, Files.readAllBytes(dbFile));
    }

    @Test
    void integrityCheckDetectsCorruptionAndLoadRefusesWithoutModifyingDb() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-corrupt-index");
        Path dbFile = dir.resolve("market.db");
        String day = "2026-10-12";
        MarketBook book = new MarketBook();
        book.ensure(day);
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
            for (int i = 0; i < 400; i++) {
                store.upsertCandle("FUGU", "10m", i * 600_000L, 10_000L, 10_100L, 9_900L, 10_050L, 100L);
            }
            assertTrue(store.integrityCheck());
        }

        // Corrupt a trailing data/index page while keeping page 1 header & sqlite_schema intact
        byte[] raw = Files.readAllBytes(dbFile);
        assertTrue(raw.length > 16_384);
        for (int i = raw.length - 256; i < raw.length; i++) {
            raw[i] ^= (byte) 0xA5;
        }
        Files.write(dbFile, raw);
        byte[] snapshot = Files.readAllBytes(dbFile);

        try (MarketDb db = new MarketDb(dbFile)) {
            assertFalse(db.integrityCheck());
        }
        try (MarketStore store = new MarketStore(dbFile, null)) {
            assertThrows(IOException.class, () -> store.load(day));
        }
        assertArrayEquals(snapshot, Files.readAllBytes(dbFile));
    }

    @Test
    void startupBackupCreatedAndRotatedToTenGenerations() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-backup");
        Path dbFile = dir.resolve("market.db");
        String day = "2026-10-12";
        MarketBook book = new MarketBook();
        book.ensure(day);
        book.escrowMinor = 77_700L;
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
            for (int i = 0; i < 13; i++) {
                store.load(day);
            }
        }

        Path backupsDir = dir.resolve("backups");
        assertTrue(Files.isDirectory(backupsDir));
        List<Path> backups;
        try (var stream = Files.list(backupsDir)) {
            backups = stream.filter(p -> p.getFileName().toString().startsWith("market-")).sorted().toList();
        }
        assertEquals(10, backups.size());

        // Verify the newest backup is a readable SQLite DB with intact state
        Path newest = backups.get(backups.size() - 1);
        try (MarketStore backupStore = new MarketStore(newest, null)) {
            assertTrue(backupStore.integrityCheck());
            MarketBook restored = backupStore.load(day);
            assertEquals(77_700L, restored.escrowMinor);
        }
    }

    @Test
    void candlesUpsertListAndPruneWorkCorrectly() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-candles");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.upsertCandle("FUGU", "10m", 1_000L, 10_000L, 10_000L, 10_000L, 10_000L, 100L);
            store.upsertCandle("FUGU", "10m", 1_000L, 10_200L, 10_500L, 9_900L, 10_300L, 250L);
            store.upsertCandle("FUGU", "10m", 2_000L, 10_300L, 10_400L, 10_100L, 10_200L, 50L);
            store.upsertCandle("SAKURA", "10m", 1_000L, 10_000L, 10_000L, 10_000L, 10_000L, 10L);

            List<MarketStore.Candle> list = store.listCandles("FUGU", "10m", 1_000L, 10);
            assertEquals(2, list.size());
            MarketStore.Candle first = list.get(0);
            assertEquals(10_000L, first.open());
            assertEquals(10_500L, first.high());
            assertEquals(9_900L, first.low());
            assertEquals(10_300L, first.close());
            assertEquals(350L, first.volume());

            assertEquals(1, store.listCandles("FUGU", "10m", 1_000L, 1).size());
            assertEquals(1, store.pruneCandles("FUGU", 1_500L));
            List<MarketStore.Candle> afterPrune = store.listCandles("FUGU", "10m", 0L, 10);
            assertEquals(1, afterPrune.size());
            assertEquals(2_000L, afterPrune.get(0).bucketStartMs());
            assertEquals(1, store.listCandles("SAKURA", "10m", 0L, 10).size());
        }
    }

    @Test
    void fxObservationsIgnoreDuplicates() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-fx-obs");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            assertTrue(store.insertFxObservation("USDJPY", "2026-10-12", "150.12", 1_501_200L, 1_000L, 1_100L));
            assertFalse(store.insertFxObservation("USDJPY", "2026-10-12", "155.00", 1_550_000L, 2_000L, 2_100L));

            List<MarketStore.FxObservation> rows = store.listFxObservations("USDJPY", 10);
            assertEquals(1, rows.size());
            assertEquals("150.12", rows.get(0).token());
            assertEquals(1_501_200L, rows.get(0).rateScaled());
        }
    }

    @Test
    void tradesAreAppendedWithFullFields() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-trades");
        Path dbFile = dir.resolve("market.db");
        UUID order1 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.insertTrade(order1, player, "FUGU", MarketBook.Side.BUY, 10_000L, 10_000L, 10_000L, 50L, 0L, 1_000L);
            store.insertTrade(order2, player, "FUGU", MarketBook.Side.SELL, 10_000L, 10_000L, 10_500L, 52L, 448L, 2_000L);

            List<MarketStore.TradeRecord> trades = store.listRecentTrades(10);
            assertEquals(2, trades.size());
            assertEquals(order2, trades.get(0).orderId());
            assertEquals(MarketBook.Side.SELL, trades.get(0).side());
            assertEquals(448L, trades.get(0).profitMinor());
            assertEquals(order1, trades.get(1).orderId());
            assertEquals(MarketBook.Side.BUY, trades.get(1).side());
        }
    }

    @Test
    void sparklineUsesTheEndsOfTheRange() {
        String line = Sparkline.of(List.of(1L, 2L, 3L, 4L));
        assertTrue(line.startsWith("▁"));
        assertTrue(line.endsWith("█"));
    }

    @Test
    void roundTripKeepsBuyHoldIdAndFxHaltedAtMsAndPrunesStaleData() throws Exception {
        UUID player = UUID.fromString("22222222-2222-2222-2222-222222222222");
        long now = MarketDay.atTokyo(2026, 10, 12, 15);
        String day = MarketDay.dayKey(now);
        MarketBook book = new MarketBook();
        book.ensure(day);
        MarketRules rules = MarketRules.defaults();

        book.noteOfficial("USDJPY", new FxPrint("150", MarketMath.scaleFxRate("150"), now, day), rules, now);
        book.noteOfficial("USDJPY", new FxPrint("180", MarketMath.scaleFxRate("180"), now + 1000, day), rules, now + 5000);
        assertTrue(book.instrument("USDJPY").halted);
        assertEquals(now + 5000, book.instrument("USDJPY").fxHaltedAtMs);

        MarketBook.Attempt buy = book.tryAccept(player, "FUGU", MarketBook.Side.BUY, 100, now + 61_000, day, rules, null);
        assertEquals(MarketBook.Refuse.OK, buy.refuse());
        assertTrue(book.markBuyHeld(buy.order().id, "hold-op-123"));

        long wallNow = System.currentTimeMillis();
        book.profitMinor.put(MarketBook.key(player, "2026-09-11"), 5_000L);
        book.profitMinor.put(MarketBook.key(player, "2026-09-12"), 6_000L);
        book.cooldownUntilMs.put(MarketBook.key(player, "SAKURA"), wallNow - 10_000L);
        book.cooldownUntilMs.put(MarketBook.key(player, "NEON"), wallNow + 600_000L);

        Path dir = Files.createTempDirectory("fugu-market-fx-hold");
        Path dbFile = dir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbFile, null)) {
            store.save(book);
            MarketBook loaded = store.load(day);

            assertEquals(now + 5000, loaded.instrument("USDJPY").fxHaltedAtMs);
            assertEquals(MarketBook.Status.BUY_HELD, loaded.inFlight().status);
            assertEquals("hold-op-123", loaded.inFlight().holdOperationId);
            assertNull(loaded.profitMinor.get(MarketBook.key(player, "2026-09-11")));
            assertEquals(6_000L, loaded.profitMinor.get(MarketBook.key(player, "2026-09-12")));
            assertNull(loaded.cooldownUntilMs.get(MarketBook.key(player, "SAKURA")));
            assertEquals(wallNow + 600_000L, loaded.cooldownUntilMs.get(MarketBook.key(player, "NEON")));
        }
    }
}
