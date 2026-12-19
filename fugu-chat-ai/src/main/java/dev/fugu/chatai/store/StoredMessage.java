package dev.fugu.chatai.store;

import java.util.Objects;
import java.util.UUID;

/** One persisted local conversation row ({@code chat_messages}). */
public record StoredMessage(
        long id,
        UUID playerId,
        String requestId,
        Role role,
        String content,
        String dayKey,
        long createdAtMs) {

    public enum Role {
        USER("user"),
        ASSISTANT("assistant");

        private final String dbValue;

        Role(String dbValue) {
            this.dbValue = dbValue;
        }

        public String dbValue() {
            return dbValue;
        }

        public static Role fromDbValue(String value) {
            for (Role role : values()) {
                if (role.dbValue.equals(value)) {
                    return role;
                }
            }
            throw new IllegalArgumentException("unknown stored message role");
        }
    }

    public StoredMessage {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(role, "role");
        requestId = requestId == null ? "" : requestId;
        content = content == null ? "" : content;
        dayKey = dayKey == null ? "" : dayKey;
    }
}
