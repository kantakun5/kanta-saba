package dev.fugu.contracts.blocks;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.regex.Pattern;

/**
 * Canonical positive decimal strings for the only two non-integer quantities on the
 * Block Studio wire: {@code launchSpeed} and {@code teleportDistance} (B-233b design 5.2).
 *
 * <p>The strict wire JSON grammar stays integer-only, so these two fields travel as
 * strings matching exactly
 * {@code ^(?:0\.[0-9]*[1-9]|[1-9][0-9]*(?:\.[0-9]*[1-9])?)$}: finite, unsigned, no
 * exponent, no leading zeroes (except {@code 0.xxx}), no trailing fraction zeroes and
 * no zero value itself. Anything else (including JSON numbers) is rejected fail-closed.
 */
public final class CanonicalDecimal {
    public static final Pattern PATTERN =
            Pattern.compile("^(?:0\\.[0-9]*[1-9]|[1-9][0-9]*(?:\\.[0-9]*[1-9])?)$");

    /** Bounds mirrored from {@link BlockScriptAst} (approval-locked argument bounds). */
    public static final BigDecimal MAX_LAUNCH_SPEED = new BigDecimal("1.6");
    public static final BigDecimal MAX_TELEPORT_DISTANCE = new BigDecimal("8.0");

    private CanonicalDecimal() {}

    public static boolean isCanonical(String value) {
        return value != null && PATTERN.matcher(value).matches();
    }

    public static String requireCanonical(String value, String field) {
        if (!isCanonical(value)) {
            throw new IllegalArgumentException(field + " must be a canonical positive decimal string: " + value);
        }
        return value;
    }

    /** Parses a canonical string exactly. The result is always {@code > 0}. */
    public static BigDecimal parse(String value) {
        requireCanonical(value, "decimal");
        return new BigDecimal(value);
    }

    /** Canonical form of an exact decimal: trailing zeroes stripped, plain (non-exponent) text. */
    public static String format(BigDecimal value) {
        if (value == null) {
            throw new IllegalArgumentException("decimal value must not be null");
        }
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("decimal value must be > 0: " + value);
        }
        BigDecimal stripped = value.stripTrailingZeros();
        // Guard against absurd digit counts the regex alone would accept.
        if (stripped.precision() > 64) {
            throw new IllegalArgumentException("decimal value exceeds 64 significant digits");
        }
        String text = stripped.toPlainString();
        requireCanonical(text, "decimal");
        return text;
    }

    /** Canonical form of a finite positive {@code double} via its shortest round-trip text. */
    public static String format(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value) || value <= 0.0) {
            throw new IllegalArgumentException("decimal value must be finite and > 0: " + value);
        }
        return format(BigDecimal.valueOf(value));
    }

    /** Validates a canonical {@code launchSpeed} string: canonical and {@code <= 1.6}. */
    public static String requireLaunchSpeed(String value) {
        BigDecimal parsed = parse(value);
        if (parsed.compareTo(MAX_LAUNCH_SPEED) > 0) {
            throw new IllegalArgumentException("launchSpeed must be <= 1.6: " + value);
        }
        return value;
    }

    /** Validates a canonical {@code teleportDistance} string: canonical and {@code <= 8}. */
    public static String requireTeleportDistance(String value) {
        BigDecimal parsed = parse(value);
        if (parsed.compareTo(MAX_TELEPORT_DISTANCE) > 0) {
            throw new IllegalArgumentException("teleportDistance must be <= 8: " + value);
        }
        return value;
    }

    /** Exact {@code double} for a previously bounded canonical string (never overflows). */
    public static double toDoubleBounded(String value) {
        BigDecimal parsed = parse(value);
        // Values passing the launch/teleport bounds are far from overflow; this guard
        // keeps the conversion total for any canonical input.
        if (parsed.compareTo(new BigDecimal(BigInteger.valueOf(1_000_000))) > 0) {
            throw new IllegalArgumentException("decimal value too large to convert exactly: " + value);
        }
        return parsed.doubleValue();
    }
}
