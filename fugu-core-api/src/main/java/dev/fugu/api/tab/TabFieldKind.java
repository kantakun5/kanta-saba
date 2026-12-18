package dev.fugu.api.tab;

/**
 * One value that a provider can contribute to a TAB row or detail.
 *
 * <p>The declaration order is the wire order. The set is deliberately small and flat; providers
 * must not invent a second model for the same data.
 */
public enum TabFieldKind {
    /** Discord presence name: ONLINE / IDLE / DND / OFFLINE. Never the Discord user id. */
    PRESENCE(ValueType.TEXT),
    /** Voice channel state: IN_VOICE / NOT_IN_VOICE. The channel name is never exposed. */
    VOICE(ValueType.TEXT),
    /** Minecraft activity: ACTIVE / AFK. Independent from Discord IDLE. */
    AFK(ValueType.TEXT),
    /** Already formatted public location: world display name and coordinates, or an approx cell. */
    COORDINATES(ValueType.TEXT),
    /** Combat class display name. There is no level field. */
    COMBAT_CLASS(ValueType.TEXT),
    /** The one representative Jobs label, for example {@code 鉱夫 Lv12}. */
    JOBS_PRIMARY(ValueType.TEXT),
    /** Number of jobs other than the representative one. */
    JOBS_DETAIL(ValueType.NUMBER),
    /** Cash in minor units. Detail only; never put this on an all-player row. */
    CASH_MINOR(ValueType.NUMBER),
    /** Lifetime XP. Detail only; never put this on an all-player row. */
    LIFETIME_XP(ValueType.NUMBER),
    /** Co-op state: same-world visibility only, respecting vanish/spectator/private world protection. */
    COOP(ValueType.TEXT);

    /** Payload type of a visible value. */
    public enum ValueType {
        TEXT,
        NUMBER
    }

    private final ValueType valueType;

    TabFieldKind(ValueType valueType) {
        this.valueType = valueType;
    }

    public ValueType valueType() {
        return valueType;
    }

    /** True for fields that belong only to a single-target detail response. */
    public boolean isDetailOnly() {
        return this == CASH_MINOR || this == LIFETIME_XP;
    }
}
