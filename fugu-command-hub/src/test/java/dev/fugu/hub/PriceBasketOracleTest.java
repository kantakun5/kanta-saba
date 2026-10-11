package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PriceBasketOracleTest {
    @Test
    void skipsBlankNanZeroAndThrownQuotes() {
        PriceBasketOracle.Quotes quotes =
                new PriceBasketOracle.Quotes() {
                    @Override
                    public boolean servicePresent() {
                        return true;
                    }

                    @Override
                    public Double major(String id) {
                        if ("minecraft:bread".equals(id)) {
                            return 3.0;
                        }
                        if ("minecraft:coal".equals(id)) {
                            return Double.NaN;
                        }
                        if ("minecraft:oak_log".equals(id)) {
                            throw new IllegalStateException("db");
                        }
                        if ("minecraft:iron_ingot".equals(id)) {
                            return 0.0;
                        }
                        if ("minecraft:ender_pearl".equals(id)) {
                            return -5.0;
                        }
                        return null;
                    }
                };
        PriceBasketOracle.Read read = PriceBasketOracle.read(quotes, PriceBasketSettings.defaults().items());
        assertTrue(read.servicePresent());
        assertEquals(Map.of("minecraft:bread", 3.0), read.majors());
    }

    @Test
    void nullServiceIsNotAListOfMissingItems() {
        PriceBasketOracle.Read read = PriceBasketOracle.read(null, PriceBasketSettings.defaults().items());
        assertFalse(read.servicePresent());
        assertTrue(read.majors().isEmpty());
        assertFalse(PriceBasketOracle.read(PriceBasketOracle.absent(), null).servicePresent());
    }
}
