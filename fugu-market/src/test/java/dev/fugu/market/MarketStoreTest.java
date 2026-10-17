package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketStoreTest {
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
        Path file = dir.resolve("market.book");
        MarketStore store = new MarketStore(file);
        store.save(book);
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
        Path file = dir.resolve("market.book");
        new MarketStore(file).save(book);
        MarketBook loaded = new MarketStore(file).load(day);
        assertEquals(book.instrument("FUGU").bandHaltUntilMs, loaded.instrument("FUGU").bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.BAND, loaded.tradable(loaded.instrument("FUGU"), now + 120_000L, rules));

        Path oldFile = dir.resolve("old.book");
        Files.writeString(
                oldFile,
                "v1\nI FUGU 10000 10000 2026-10-12 1 0 0 0 0 0 0 0 - - 0 0\nH FUGU 10000\n");
        MarketBook old = new MarketStore(oldFile).load(day);
        assertEquals(0L, old.instrument("FUGU").bandHaltUntilMs);
        assertEquals(MarketBook.Refuse.OK, old.tradable(old.instrument("FUGU"), now, rules));
    }

    @Test
    void unreadableBookThrows() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-bad");
        Path file = dir.resolve("market.book");
        Files.writeString(file, "nope\n");
        assertThrows(Exception.class, () -> new MarketStore(file).load("2026-10-12"));
    }

    @Test
    void sparklineUsesTheEndsOfTheRange() {
        String line = Sparkline.of(java.util.List.of(1L, 2L, 3L, 4L));
        assertTrue(line.startsWith("▁"));
        assertTrue(line.endsWith("█"));
    }
}
