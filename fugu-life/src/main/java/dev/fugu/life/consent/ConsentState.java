package dev.fugu.life.consent;

/** Consent states with their FLF1 0x04 wire values (spec 3.6.2). */
public enum ConsentState {
    PENDING(1),
    APPROVED(2),
    DENIED(3),
    REVOKED(4),
    REVOKED_STOPPED(5),
    EXPIRED(6),
    CONSUMED(7),
    ACTIVE_CONTINUOUS(8),
    COMPLETED_EXPIRED(9);

    private final int wireState;

    ConsentState(int wireState) {
        this.wireState = wireState;
    }

    public int wireState() {
        return wireState;
    }

    public boolean isTerminal() {
        return this == DENIED || this == REVOKED || this == REVOKED_STOPPED
            || this == EXPIRED || this == CONSUMED || this == COMPLETED_EXPIRED;
    }

    public boolean isNonTerminal() {
        return !isTerminal();
    }

    /** Terminal state produced by an epoch-advance trigger for this state. */
    public ConsentState revokedTerminalState() {
        return this == ACTIVE_CONTINUOUS ? REVOKED_STOPPED : REVOKED;
    }
}
