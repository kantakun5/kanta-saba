package dev.fugu.paper.companion;

import java.util.Locale;

/** Outgoing hit readout for world holograms / Companion. */
public final class DamageNumbers {
    private DamageNumbers() {}

    public record Hit(double amount, boolean crit, boolean fatal) {}

    public static String formatAmount(double amount) {
        if (amount <= 0) {
            return "0";
        }
        if (Math.abs(amount - Math.rint(amount)) < 0.05) {
            return String.format(Locale.ROOT, "%.0f", amount);
        }
        return String.format(Locale.ROOT, "%.1f", amount);
    }

    public static String formatHit(Hit hit) {
        String body = formatAmount(hit.amount());
        if (hit.fatal()) {
            return body + "!";
        }
        if (hit.crit()) {
            return body + " ✦";
        }
        return body;
    }

    public static String wire(Hit hit) {
        return formatAmount(hit.amount())
                + (hit.crit() ? "|crit" : "")
                + (hit.fatal() ? "|kill" : "");
    }

    public static Hit parseWire(String wire) {
        if (wire == null || wire.isBlank()) {
            return new Hit(0, false, false);
        }
        String[] parts = wire.split("\\|");
        double amount = 0;
        try {
            amount = Double.parseDouble(parts[0]);
        } catch (NumberFormatException ignored) {
            return new Hit(0, false, false);
        }
        boolean crit = false;
        boolean fatal = false;
        for (int i = 1; i < parts.length; i++) {
            if ("crit".equals(parts[i])) {
                crit = true;
            } else if ("kill".equals(parts[i])) {
                fatal = true;
            }
        }
        return new Hit(amount, crit, fatal);
    }

    public static float hologramScale(Hit hit) {
        return hit.fatal() ? 0.55f : 0.9f;
    }

    /** 0–127 so the Bukkit byte stays in the signed-positive range. */
    public static int hologramTextOpacity(Hit hit) {
        return hit.fatal() ? 112 : 127;
    }
}
