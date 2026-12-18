package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabWireFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure coordinate masking for TAB (B-134 §7.3). Kept free of Bukkit so every privacy rule can be
 * unit tested.
 *
 * <p>Rules:
 *
 * <ul>
 *   <li>Spectator, vanish (explicit vanish metadata), and a disallowed world are {@link
 *       TabFieldValue#hidden} (no world name, no coordinates).
 *   <li>Only an explicitly listed NORMAL world may be shown. Custom worlds are hidden by default.
 *   <li>{@code PUBLIC} keeps the existing precision. {@code APPROXIMATE} floors every axis to a
 *       100-block cell, matching the existing {@code fugucoords} behaviour instead of inventing a
 *       second rounding rule.
 * </ul>
 *
 * <p>{@code vanished} is not {@code Player#isInvisible()}: a plain invisibility potion must not hide
 * the row or the coordinates by itself. See {@link TabVanishState}.
 */
public final class TabCoordinatePolicy {
    public enum Mode {
        PUBLIC,
        APPROXIMATE,
        HIDDEN
    }

    public record Input(
            boolean spectator,
            boolean vanished,
            boolean worldAllowed,
            Mode mode,
            String worldName,
            double x,
            double y,
            double z) {
        public Input {
            Objects.requireNonNull(mode, "mode");
        }
    }

    private TabCoordinatePolicy() {}

    /** Spectator and vanished rows are not shown to a normal viewer. */
    public static boolean concealed(boolean spectator, boolean vanished) {
        return spectator || vanished;
    }

    public static TabFieldValue evaluate(Input input, long nowEpochMs) {
        Objects.requireNonNull(input, "input");
        long at = Math.max(1L, nowEpochMs);
        if (concealed(input.spectator(), input.vanished())) {
            return TabFieldValue.hidden(TabFieldKind.COORDINATES, at);
        }
        if (!input.worldAllowed() || input.mode() == Mode.HIDDEN) {
            return TabFieldValue.hidden(TabFieldKind.COORDINATES, at);
        }
        String world = safeWorldName(input.worldName());
        if (world.isEmpty()) {
            return TabFieldValue.hidden(TabFieldKind.COORDINATES, at);
        }
        double x = input.x();
        double y = input.y();
        double z = input.z();
        if (input.mode() == Mode.APPROXIMATE) {
            x = cell100(x);
            y = cell100(y);
            z = cell100(z);
        }
        return TabFieldValue.visibleText(
                TabFieldKind.COORDINATES,
                world + " " + format(x) + " " + format(y) + " " + format(z),
                at);
    }

    /** Same floor-to-100 rule as {@code CoordinateShareService.approximate}. */
    public static double cell100(double value) {
        return Math.floor(value / 100.0) * 100.0;
    }

    /**
     * Trims and escapes a world display name with the same rules as the wire format, so a world name
     * can never add a separator or a placeholder marker. An empty result hides the field.
     */
    public static String safeWorldName(String raw) {
        if (raw == null) {
            return "";
        }
        return TabWireFormat.sanitizeFieldText(raw.strip());
    }

    private static String format(double value) {
        String text = String.format(Locale.ROOT, "%.0f", value);
        // %.0f can produce "-0" for a value that rounds to zero; keep the value but drop the sign.
        return "-0".equals(text) ? "0" : text;
    }
}
