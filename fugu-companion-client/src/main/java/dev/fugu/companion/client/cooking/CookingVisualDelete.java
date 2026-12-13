package dev.fugu.companion.client.cooking;

/** Tombstone moderation notice synced via {@code VISUAL_DELETE}. */
public record CookingVisualDelete(String visualKey, int revision, String reason) {

    public CookingVisualDelete {
        visualKey = visualKey == null ? "" : visualKey.trim();
        revision = Math.max(0, revision);
        reason = reason == null ? "" : reason;
    }
}
