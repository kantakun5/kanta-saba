package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.IOException;

import dev.fugu.market.MarketBoardGeometry.BoardRecord;
import dev.fugu.market.MarketBoardGeometry.Facing;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketStoreBoardMigrationTest {
    @TempDir
    Path tempDir;

    @Test
    void freshDbUsesSchemaV3AndPersistsBoardsAcrossBookSaves() throws Exception {
        Path dbPath = tempDir.resolve("market.db");
        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook book = store.load("2026-12-06");
            store.save(book);
            assertTrue(store.integrityCheck());
            assertEquals(MarketDb.SCHEMA_VERSION, readUserVersion(dbPath));

            UUID owner = UUID.randomUUID();
            BoardRecord b1 = new BoardRecord(
                    UUID.randomUUID().toString(),
                    owner,
                    "world",
                    12, 65, -8,
                    Facing.SOUTH,
                    MarketBoardSize.SIZE_4X4,
                    "FUGU",
                    "10m",
                    "candle",
                    false,
                    List.of(10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25),
                    1_000L,
                    1_000L);
            BoardRecord b2 = new BoardRecord(
                    UUID.randomUUID().toString(),
                    owner,
                    "world",
                    25, 70, 4,
                    Facing.NORTH,
                    MarketBoardSize.SIZE_6X2,
                    "",
                    "1h",
                    "line",
                    true,
                    List.of(30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41),
                    2_000L,
                    2_000L);
            store.upsertBoard(b1);
            store.upsertBoard(b2);

            // Saving MarketBook must never wipe market_boards.
            store.save(book);
            List<BoardRecord> loaded = store.listBoards();
            assertEquals(2, loaded.size());
            assertEquals(b1, loaded.get(0));
            assertEquals(b2, loaded.get(1));

            // Update display settings via upsert.
            BoardRecord updated = b1.withDisplay("USDJPY", "1d", "line", false, 3_000L);
            store.upsertBoard(updated);
            List<BoardRecord> afterUpdate = store.listBoards();
            assertEquals("USDJPY", afterUpdate.get(0).instrument());
            assertEquals("1d", afterUpdate.get(0).timeframe());
            assertEquals("line", afterUpdate.get(0).chartStyle());
            assertEquals(3_000L, afterUpdate.get(0).updatedAtMs());

            assertTrue(store.deleteBoard(b1.id()));
            assertFalse(store.deleteBoard(b1.id()));
            assertEquals(1, store.listBoards().size());
        }
    }

    @Test
    void migratesSchemaV2ToV3Losslessly() throws Exception {
        Path dbPath = tempDir.resolve("legacy-v2.db");
        // Seed a realistic v2 DB by creating latest, dropping market_boards, and downgrading user_version to 2.
        UUID player = UUID.randomUUID();
        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook book = store.load("2026-12-06");
            book.instrument("FUGU").index = 123_456L;
            MarketBook.Pos pos = new MarketBook.Pos(player, "FUGU");
            pos.unitsScaled = 500_000L;
            pos.costMinor = 50_000L;
            pos.firstBoughtAtMs = 1_700_000_000_000L;
            book.positions.put(MarketBook.key(player, "FUGU"), pos);
            store.save(book);
            store.insertNews(MarketNews.Category.BULLETIN, "FUGU", MarketNews.Severity.INFO, "既存ニュース", "本文", 0, 1_700_000_000_000L);
        }

        try (Connection conn = openRaw(dbPath); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE market_boards");
            st.execute("DROP TABLE market_perk_claims");
            st.execute("DROP TABLE market_earnings_history");
            st.execute("PRAGMA user_version = 2");
        }
        assertEquals(2, readUserVersion(dbPath));

        // Re-open with latest MarketStore -> automatic lossless migration.
        try (MarketStore store = new MarketStore(dbPath, null)) {
            MarketBook migrated = store.load("2026-12-06");
            assertTrue(store.integrityCheck());
            assertEquals(MarketDb.SCHEMA_VERSION, readUserVersion(dbPath));
            assertEquals(123_456L, migrated.instrument("FUGU").index);
            assertEquals(50_000L, migrated.positionOf(player, "FUGU").costMinor);
            assertEquals(1, store.listRecentNews(5).size());
            assertEquals(0, store.listBoards().size());

            BoardRecord rec = new BoardRecord(
                    UUID.randomUUID().toString(),
                    player,
                    "world",
                    1, 64, 1,
                    Facing.EAST,
                    MarketBoardSize.SIZE_2X6,
                    "EURUSD",
                    "1d",
                    "candle",
                    false,
                    List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
                    10L,
                    10L);
            store.upsertBoard(rec);
            assertEquals(1, store.listBoards().size());
        }
    }

    @Test
    void closedStoreRefusesSubsequentQueriesInsteadOfReopening() throws Exception {
        Path dbPath = tempDir.resolve("closed-check.db");
        MarketStore store = new MarketStore(dbPath, null);
        store.load("2026-12-06");
        store.close();
        assertThrows(IOException.class, store::listBoards);
        assertThrows(IOException.class, () -> store.listRecentNews(5));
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
