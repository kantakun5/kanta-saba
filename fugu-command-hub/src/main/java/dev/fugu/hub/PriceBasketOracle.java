package dev.fugu.hub;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns live quotes into a map of majors. A missing service is not the same as a missing item. */
public final class PriceBasketOracle {
    public interface Quotes {
        boolean servicePresent();

        /** Live major, or null when this id has no quote. May throw. */
        Double major(String id);
    }

    public record Read(boolean servicePresent, Map<String, Double> majors) {}

    private static final Quotes ABSENT =
            new Quotes() {
                @Override
                public boolean servicePresent() {
                    return false;
                }

                @Override
                public Double major(String id) {
                    return null;
                }
            };

    private PriceBasketOracle() {}

    public static Quotes absent() {
        return ABSENT;
    }

    public static Read read(Quotes quotes, List<PriceBasketSettings.Item> items) {
        if (quotes == null || !quotes.servicePresent()) {
            return new Read(false, Map.of());
        }
        if (items == null || items.isEmpty()) {
            return new Read(true, Map.of());
        }
        LinkedHashMap<String, Double> majors = new LinkedHashMap<>();
        for (PriceBasketSettings.Item item : items) {
            try {
                Double price = quotes.major(item.id());
                if (price == null || !Double.isFinite(price) || price <= 0d) {
                    continue;
                }
                majors.put(item.id(), price);
            } catch (RuntimeException ex) {
                // one id must not blank the basket
            }
        }
        if (majors.isEmpty()) {
            return new Read(true, Map.of());
        }
        return new Read(true, Collections.unmodifiableMap(majors));
    }
}
