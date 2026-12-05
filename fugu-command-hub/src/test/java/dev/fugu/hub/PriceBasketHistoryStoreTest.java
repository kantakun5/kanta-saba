package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PriceBasketHistoryStoreTest {
    @Test
    void cachesInMemoryAndSerializesAtomicAsyncWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(PriceBasketHistory.FILE_NAME);
        LocalDate day1 = LocalDate.of(2026, 10, 11);
        LocalDate day2 = LocalDate.of(2026, 10, 12);

        PriceBasketHistory initial =
                PriceBasketHistory.empty().withDay(day1, Map.of("minecraft:bread", 300L));
        PriceBasketHistory.write(file, initial, 2);

        PriceBasketHistoryStore store =
                new PriceBasketHistoryStore(file, 2, Logger.getAnonymousLogger());
        PriceBasketHistory.LoadedFile loaded = store.preload(2);
        assertTrue(loaded.writable());
        assertEquals(300L, loaded.history().units(day1).orElseThrow().get("minecraft:bread"));

        // Identical save is a no-op
        store.saveAsync(initial, 2).get(5, TimeUnit.SECONDS);

        // Burst updates serialize and persist the latest state without leaving .tmp files
        PriceBasketHistory next = initial;
        CompletableFuture<Void> last = CompletableFuture.completedFuture(null);
        for (long price = 310L; price <= 350L; price += 10L) {
            next = next.withDay(day2, Map.of("minecraft:bread", price));
            last = store.saveAsync(next, 2);
        }
        assertEquals(350L, store.current(2).history().units(day2).orElseThrow().get("minecraft:bread"));
        last.get(5, TimeUnit.SECONDS);
        store.flushAndClose();

        assertFalse(Files.exists(dir.resolve(PriceBasketHistory.FILE_NAME + ".tmp")));
        PriceBasketHistory.LoadedFile reloaded = PriceBasketHistory.load(file, 2);
        assertEquals(300L, reloaded.history().units(day1).orElseThrow().get("minecraft:bread"));
        assertEquals(350L, reloaded.history().units(day2).orElseThrow().get("minecraft:bread"));

        // Saves after flushAndClose are ignored cleanly
        PriceBasketHistory afterClose = next.withDay(day2, Map.of("minecraft:bread", 999L));
        store.saveAsync(afterClose, 2).get(5, TimeUnit.SECONDS);
        assertEquals(350L, PriceBasketHistory.load(file, 2).history().units(day2).orElseThrow().get("minecraft:bread"));
    }
}
