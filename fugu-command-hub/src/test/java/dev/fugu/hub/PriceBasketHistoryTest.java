package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PriceBasketHistoryTest {
    @Test
    void sortsDaysAndSkipsBrokenTokens() {
        String text =
                """
                # fugu-bukka 1
                # scale 2
                nope
                2026-10-06 minecraft:bread=0 minecraft:coal=abc minecraft:oak_log=400
                2026-13-40 minecraft:bread=1
                2026-10-04 minecraft:bread=100
                2026-10-06 minecraft:bread=300
                """;
        PriceBasketHistory.LoadedFile loaded = PriceBasketHistory.parse(text, 2);
        assertTrue(loaded.writable());
        assertEquals(100L, loaded.history().units(LocalDate.of(2026, 10, 4)).orElseThrow().get("minecraft:bread"));
        Map<String, Long> sixth = loaded.history().units(LocalDate.of(2026, 10, 6)).orElseThrow();
        assertEquals(300L, sixth.get("minecraft:bread"));
        assertFalse(sixth.containsKey("minecraft:oak_log"));
        String formatted = loaded.history().format(2);
        assertEquals(formatted, PriceBasketHistory.parse(formatted, 2).history().format(2));
        assertTrue(formatted.indexOf("2026-10-04") < formatted.indexOf("2026-10-06"));
    }

    @Test
    void refusesFutureVersionScaleMismatchAndHugeFiles(@TempDir Path dir) throws Exception {
        String future = "# fugu-bukka 2\n2026-10-11 minecraft:bread=300\n";
        PriceBasketHistory.LoadedFile futureFile = PriceBasketHistory.parse(future, 2);
        assertFalse(futureFile.writable());
        assertTrue(futureFile.history().units(LocalDate.of(2026, 10, 11)).isEmpty());

        String wrongScale = "# fugu-bukka 1\n# scale 0\n2026-10-11 minecraft:bread=300\n";
        assertFalse(PriceBasketHistory.parse(wrongScale, 2).writable());

        String bom = "\uFEFF# fugu-bukka 1\n# scale 2\n2026-10-11 minecraft:bread=300\n";
        assertEquals(300L, PriceBasketHistory.parse(bom, 2).history().units(LocalDate.of(2026, 10, 11)).orElseThrow().get("minecraft:bread"));

        assertFalse(PriceBasketHistory.parse("# fugu-bukka 1\n" + "x".repeat(300_000), 2).writable());

        Path file = dir.resolve("bukka-daily.txt");
        PriceBasketHistory history =
                PriceBasketHistory.empty().withDay(LocalDate.of(2026, 10, 11), Map.of("minecraft:bread", 300L));
        PriceBasketHistory.write(file, history, 2);
        assertFalse(Files.exists(dir.resolve("bukka-daily.txt.tmp")));
        PriceBasketHistory.LoadedFile loaded = PriceBasketHistory.load(file, 2);
        assertTrue(loaded.writable());
        assertEquals(300L, loaded.history().units(LocalDate.of(2026, 10, 11)).orElseThrow().get("minecraft:bread"));
        assertFalse(PriceBasketHistory.load(file, 0).writable());
        PriceBasketHistory.LoadedFile missing = PriceBasketHistory.load(dir.resolve("nope.txt"), 2);
        assertTrue(missing.writable());
        assertTrue(missing.history().units(LocalDate.of(2026, 10, 11)).isEmpty());
        assertFalse(PriceBasketHistory.load(dir, 2).writable());
    }

    @Test
    void trimKeepsThreeWeeksAndAFutureDay() {
        LocalDate today = LocalDate.of(2026, 10, 12);
        PriceBasketHistory history = PriceBasketHistory.empty();
        for (int i = 0; i <= 30; i++) {
            history = history.withDay(today.minusDays(i), Map.of("minecraft:bread", 300L));
        }
        history = history.withDay(today.plusDays(2), Map.of("minecraft:bread", 300L));
        PriceBasketHistory trimmed = history.trimmed(today, 21);
        assertTrue(trimmed.units(today.minusDays(20)).isPresent());
        assertTrue(trimmed.units(today.minusDays(21)).isEmpty());
        assertTrue(trimmed.units(today).isPresent());
        assertTrue(trimmed.units(today.plusDays(2)).isPresent());
        assertSame(history, history.withDay(today, Map.of()));
    }
}
