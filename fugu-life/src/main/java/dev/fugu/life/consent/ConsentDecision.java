package dev.fugu.life.consent;

/** FLK1 0x04 CONSENT_RESPONSE decisions (spec 3.6.2): 1=APPROVE, 2=DENY, 3=REVOKE. */
public enum ConsentDecision {
    APPROVE(1),
    DENY(2),
    REVOKE(3);

    private final int wire;

    ConsentDecision(int wire) {
        this.wire = wire;
    }

    public int wire() {
        return wire;
    }

    public static ConsentDecision fromWire(int wire) {
        for (ConsentDecision decision : values()) {
            if (decision.wire == wire) {
                return decision;
            }
        }
        throw new IllegalArgumentException("decision wire out of range: " + wire);
    }
}
