package dev.fugu.market;

import java.util.Locale;

/** Market news item archived in SQLite {@code market_news} and pushed to opted-in players. */
public final class MarketNews {
    public enum Category {
        MOVE("値動き"),
        BAND_HALT("値幅停止"),
        REGIME("相場局面"),
        FX("為替公表"),
        FX_HALT("為替急変"),
        DIVIDEND("日次配当"),
        EARNINGS("決算"),
        BULLETIN("市場速報");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Category parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return BULLETIN;
            }
            try {
                return Category.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return BULLETIN;
            }
        }
    }

    public enum Severity {
        INFO,
        HIGH;

        public static Severity parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return INFO;
            }
            try {
                return Severity.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return INFO;
            }
        }
    }

    public record Entry(
            long id,
            Category category,
            String instrument,
            Severity severity,
            String headline,
            String detail,
            int deltaBps,
            long createdAtMs) {}

    /** Hook interface for Phase 3 Companion toast delivery or external subscribers. */
    @FunctionalInterface
    public interface Listener {
        void onNewsPublished(Entry entry);
    }

    private MarketNews() {}
}
