package dev.fugu.signshop;

/** How a shop resolves unit price. Old shops.yml without the field → MANUAL. */
public enum PricingMode {
    MANUAL,
    ORACLE;

    public static PricingMode fromStored(String raw) {
        if (raw == null || raw.isBlank()) {
            return MANUAL;
        }
        try {
            return PricingMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return MANUAL;
        }
    }

    public static boolean isOracleToken(String raw) {
        if (raw == null) {
            return false;
        }
        String t = raw.trim().toLowerCase();
        return t.equals("oracle") || t.equals("オラクル") || t.equals("or");
    }
}
