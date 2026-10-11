package dev.fugu.playerux;

import java.util.Locale;

/** Short decimal text for percents and damage bonuses. */
public final class PetNumbers {
    private PetNumbers() {}

    public static String format(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        double rounded = Math.round(value * 100.0d) / 100.0d;
        if (Math.abs(rounded - Math.rint(rounded)) < 1.0e-9) {
            return Long.toString((long) Math.rint(rounded));
        }
        String text = String.format(Locale.ROOT, "%.2f", rounded);
        if (text.endsWith("0")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }
}
