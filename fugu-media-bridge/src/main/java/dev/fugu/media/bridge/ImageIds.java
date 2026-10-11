package dev.fugu.media.bridge;

import java.util.Locale;
import java.util.UUID;

/** Id checks that do not touch Bukkit. */
public final class ImageIds {
    private ImageIds() {}

    public static String safeCode(String code) {
        if (code == null || code.isBlank() || code.length() > 40) {
            return "FAIL";
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c != '_' && !Character.isLetterOrDigit(c)) {
                return "FAIL";
            }
        }
        return code;
    }

    /** Canonical lowercase UUID, or null. */
    public static String canonicalUuid(String id) {
        if (id == null) {
            return null;
        }
        String lower = id.trim().toLowerCase(Locale.ROOT);
        try {
            String canonical = UUID.fromString(lower).toString();
            return canonical.equals(lower) ? canonical : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static boolean offerId(String id) {
        return id != null && id.matches("[0-9a-f]{8}");
    }
}
