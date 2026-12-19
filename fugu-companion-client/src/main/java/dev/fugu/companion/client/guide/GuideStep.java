package dev.fugu.companion.client.guide;

import java.util.regex.Pattern;

/**
 * One step of an adventure-guide chapter (B-287): immutable, self-validating.
 *
 * <p>{@code id} is {@code ch<1-7>/<step>} (at most 32 chars), {@code title} at most 48 chars,
 * {@code hint} at most 120 chars and {@code command} at most 64 chars. The command is either a
 * slash command matching {@code ^/[a-z0-9 _-]*$} (what the server sends, e.g. {@code /menu}) or a
 * non-empty display-only short text that does not start with {@code /}. Control characters are
 * rejected in every text field.
 */
public record GuideStep(String id, String title, String hint, String command, boolean done) {
    public static final int MAX_ID_LENGTH = 32;
    public static final int MAX_TITLE_LENGTH = 48;
    public static final int MAX_HINT_LENGTH = 120;
    public static final int MAX_COMMAND_LENGTH = 64;

    private static final Pattern STEP_ID_PATTERN = Pattern.compile("^ch[1-7]/[a-z0-9_]+$");
    private static final Pattern SLASH_COMMAND_PATTERN = Pattern.compile("^/[a-z0-9 _-]*$");

    public GuideStep {
        if (id == null || id.length() > MAX_ID_LENGTH || !STEP_ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid guide step id: " + id);
        }
        requireText(title, MAX_TITLE_LENGTH, "title");
        requireText(hint, MAX_HINT_LENGTH, "hint");
        requireCommand(command);
    }

    static void requireText(String value, int maxLength, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(
                    field + " exceeds " + maxLength + " chars: " + value.length());
        }
        requireNoControlChars(value, field);
    }

    static void requireCommand(String command) {
        if (command == null) {
            throw new IllegalArgumentException("command must not be null");
        }
        if (command.length() > MAX_COMMAND_LENGTH) {
            throw new IllegalArgumentException(
                    "command exceeds " + MAX_COMMAND_LENGTH + " chars: " + command.length());
        }
        requireNoControlChars(command, "command");
        if (command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        // Slash commands are restricted to the server-issued shape; anything else must be a
        // display-only text (non-empty and not slash-prefixed), never a disguised command.
        if (!SLASH_COMMAND_PATTERN.matcher(command).matches() && command.startsWith("/")) {
            throw new IllegalArgumentException("invalid guide step command: " + command);
        }
    }

    static void requireNoControlChars(String value, String field) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(field + " contains a control character");
            }
        }
    }
}
