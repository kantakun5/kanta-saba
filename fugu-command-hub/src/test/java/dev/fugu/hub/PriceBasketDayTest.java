package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PriceBasketDayTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    @Test
    void oneThirtyIsThePreviousBusinessDayAndTwoIsToday() {
        ZonedDateTime at0130 = ZonedDateTime.of(2026, 10, 12, 1, 30, 0, 0, TOKYO);
        ZonedDateTime at0200 = ZonedDateTime.of(2026, 10, 12, 2, 0, 0, 0, TOKYO);
        assertEquals(LocalDate.of(2026, 10, 11), PriceBasketDay.businessDay(at0130.toInstant(), TOKYO));
        assertEquals(LocalDate.of(2026, 10, 12), PriceBasketDay.businessDay(at0200.toInstant(), TOKYO));
    }

    @Test
    void historyKeyIsTheBusinessDay() {
        LocalDate day =
                PriceBasketDay.businessDay(
                        ZonedDateTime.of(2026, 10, 12, 1, 30, 0, 0, TOKYO).toInstant(), TOKYO);
        PriceBasketReport.Outcome outcome =
                PriceBasketReport.compose(
                        PriceBasketSettings.defaults(),
                        new PriceBasketOracle.Read(
                                true,
                                Map.of(
                                        "minecraft:bread", 3.0,
                                        "minecraft:oak_log", 4.0,
                                        "minecraft:iron_ingot", 10.0,
                                        "minecraft:coal", 2.0,
                                        "minecraft:ender_pearl", 50.0)),
                        PriceBasketHistory.empty(),
                        true,
                        day);
        assertTrue(outcome.save());
        assertTrue(outcome.history().units(LocalDate.of(2026, 10, 11)).isPresent());
        assertTrue(outcome.history().units(LocalDate.of(2026, 10, 12)).isEmpty());
    }
}
