package dev.fugu.life.quest;

/**
 * Integer status of one daily-quest slot in {@code life_daily_quests.status} (DB CHECK 0..5).
 * Only {@link #ACTIVE} slots may be rerolled and only {@link #COMPLETED} slots may be claimed.
 */
public enum QuestSlotStatus {
    ACTIVE(0),
    COMPLETED(1),
    CLAIMING(2),
    CLAIMED(3),
    UNKNOWN_PENDING(4),
    QUARANTINED(5);

    private final int code;

    QuestSlotStatus(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static QuestSlotStatus fromCode(int code) {
        for (QuestSlotStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("quest slot status code must be 0..5: " + code);
    }
}
