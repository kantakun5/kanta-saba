package dev.fugu.discord.hub.summary;

/** Which advancements belong in the absence summary. */
public final class AdvancementSummary {
    private AdvancementSummary() {}

    public static boolean include(String namespacedKey, boolean hasDisplay, boolean announceToChat) {
        if (namespacedKey == null || namespacedKey.isBlank()) {
            return false;
        }
        int colon = namespacedKey.indexOf(':');
        String path = colon < 0 ? namespacedKey : namespacedKey.substring(colon + 1);
        if (path.startsWith("recipes/")) {
            return false;
        }
        return hasDisplay && announceToChat;
    }

    public static String line(String playerName, String title) {
        String name = LifeText.name(playerName);
        String label = ChatLog.clean(title, 64);
        if (label.isEmpty()) {
            return name + "が実績を達成した";
        }
        return name + "が実績「" + label + "」を達成した";
    }
}
