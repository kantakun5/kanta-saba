package dev.fugu.companion.protocol;

/**
 * Companion custom-payload channel identifiers (configuration + play).
 */
public enum CompanionChannel {
    HELLO_C2S("fugu:hello_c2s", (short) 1),
    HELLO_S2C("fugu:hello_s2c", (short) 2),
    STATE_S2C("fugu:state_s2c", (short) 3),
    ACTION_C2S("fugu:action_c2s", (short) 4),
    NOTICE_S2C("fugu:notice_s2c", (short) 5),
    FOV_S2C("fugu:fov_s2c", (short) 6);

    private final String namespacedId;
    private final short wireId;

    CompanionChannel(String namespacedId, short wireId) {
        this.namespacedId = namespacedId;
        this.wireId = wireId;
    }

    public String namespacedId() {
        return namespacedId;
    }

    public short wireId() {
        return wireId;
    }

    public static CompanionChannel fromWireId(short wireId) {
        for (CompanionChannel channel : values()) {
            if (channel.wireId == wireId) {
                return channel;
            }
        }
        throw new IllegalArgumentException("Unknown companion channel wire id: " + wireId);
    }
}
