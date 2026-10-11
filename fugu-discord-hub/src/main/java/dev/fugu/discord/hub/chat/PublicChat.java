package dev.fugu.discord.hub.chat;

/** Public chat lines worth keeping. Commands and blanks are not. */
public final class PublicChat {
    private PublicChat() {}

    public static boolean keep(String message) {
        if (message == null) {
            return false;
        }
        String trimmed = message.strip();
        return !trimmed.isEmpty() && !trimmed.startsWith("/");
    }
}
