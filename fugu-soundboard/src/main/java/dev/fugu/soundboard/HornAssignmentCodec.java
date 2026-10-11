package dev.fugu.soundboard;

import java.util.Locale;

/**
 * String form stored in a goat horn's PDC, and the listener volume stored on a player.
 * No Bukkit types: the plugin writes the encoded string and the clamped integer.
 */
public final class HornAssignmentCodec {
    private HornAssignmentCodec() {}

    public static String canonicalSoundKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        int colon = trimmed.indexOf(':');
        if (colon >= 0) {
            if (trimmed.indexOf(':', colon + 1) >= 0) {
                return null;
            }
            String namespace = trimmed.substring(0, colon);
            String path = trimmed.substring(colon + 1);
            if (!validNamespace(namespace) || !validPath(path)) {
                return null;
            }
            return trimmed;
        }
        if (!validPath(trimmed)) {
            return null;
        }
        return trimmed;
    }

    public static String encodeSoundKey(String raw) {
        return canonicalSoundKey(raw);
    }

    public static String decodeSoundKey(String stored) {
        return canonicalSoundKey(stored);
    }

    /**
     * Halfwidth integer in range, inclusive. Decimals, signs, and surrounding junk are rejected.
     * Leading zeros are accepted ({@code 050} is 50).
     */
    public static Integer parseVolume(String raw, int min, int max) {
        if (raw == null || min > max) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 6) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        int value;
        try {
            value = Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (value < min || value > max) {
            return null;
        }
        return value;
    }

    public static int decodeVolume(Integer stored, int fallback, int min, int max) {
        int low = Math.min(min, max);
        int high = Math.max(min, max);
        int value = stored == null ? fallback : stored;
        if (value < low) {
            return low;
        }
        if (value > high) {
            return high;
        }
        return value;
    }

    private static boolean validNamespace(String namespace) {
        return scan(namespace, false);
    }

    private static boolean validPath(String path) {
        return scan(path, true);
    }

    private static boolean scan(String body, boolean allowSlash) {
        if (body.isEmpty() || body.length() > 256) {
            return false;
        }
        boolean alnum = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            boolean letter = c >= 'a' && c <= 'z';
            boolean ok = letter || digit || c == '_' || c == '.' || c == '-' || (allowSlash && c == '/');
            if (!ok) {
                return false;
            }
            if (letter || digit) {
                alnum = true;
            }
        }
        return alnum;
    }
}
