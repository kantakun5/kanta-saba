package dev.fugu.hub;

import java.util.Locale;
import java.util.regex.Pattern;

/** Oracle target ids, such as {@code minecraft:bread}. */
final class PriceBasketIds {
    private static final Pattern ITEM = Pattern.compile("^[a-z0-9._-]+:[a-z0-9._/-]+$");

    private PriceBasketIds() {}

    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isItemId(String id) {
        return id != null && ITEM.matcher(id).matches();
    }
}
