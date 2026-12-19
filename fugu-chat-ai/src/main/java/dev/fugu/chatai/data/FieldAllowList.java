package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The typed projection gate (additional-design section 2): a field may reach the model only
 * when its category is allowed for the route scope, approved by the player (external personal
 * data), needed by the question, and carrying a {@link TypedValue} of the permitted kind.
 * Names, UUIDs, coordinates, custom item names, Lore, book text and NBT have no category and
 * can never pass.
 */
public final class FieldAllowList {

    public static final int MAX_SNAPSHOT_CHARS = 8000;

    public record AllowedField(ConsentPolicy.Category category, String key, TypedValue value) {}

    public FieldAllowList() {}

    /** Validates one candidate field; empty when the key/kind is not allow-listed. */
    public static Optional<AllowedField> of(ConsentPolicy.Category category, String key, TypedValue value) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public static boolean isAllowed(ConsentPolicy.Category category, String key) {
        return false;
    }

    /** Allow-listed keys for a category (empty set in this L0 stub). */
    public static Set<String> keysFor(ConsentPolicy.Category category) {
        return Set.of();
    }

    /**
     * Projects fields for one send: local-verified keeps the full allow-list; external keeps
     * only {@code approvedExternalCategories} intersected with {@code neededCategories}.
     */
    public static List<AllowedField> filter(
            List<AllowedField> fields,
            ConsentPolicy.Scope scope,
            Set<ConsentPolicy.Category> approvedExternalCategories,
            Set<ConsentPolicy.Category> neededCategories) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
