package dev.fugu.companion.client.market;

import java.util.Locale;

/** Real-time market NEWS toast notification pushed over {@code fugu:market_toast_s2c} ({@code FMN1} v1). */
public record MarketToast(
        long id,
        String category,
        String categoryLabel,
        String instrumentId,
        String iconMaterial,
        String severity,
        String headline,
        String detail,
        int deltaBps,
        long createdAtMs) {

    public MarketToast {
        category = safe(category).toUpperCase(Locale.ROOT);
        categoryLabel = safe(categoryLabel);
        instrumentId = safe(instrumentId).toUpperCase(Locale.ROOT);
        iconMaterial = safe(iconMaterial).isEmpty() ? "PAPER" : iconMaterial.trim().toUpperCase(Locale.ROOT);
        severity = safe(severity).isEmpty() ? "INFO" : severity.trim().toUpperCase(Locale.ROOT);
        headline = safe(headline);
        detail = safe(detail);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
