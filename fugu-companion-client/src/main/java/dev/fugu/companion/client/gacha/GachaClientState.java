package dev.fugu.companion.client.gacha;

/**
 * Connection-scoped client-side holder for the latest {@link GachaSnapshot} plus the B-248
 * server-originated-open bootstrap state machine (design contract 6):
 *
 * <pre>
 *   UNESTABLISHED --(E&gt;0, gen==0)--> ESTABLISHING --(E, pendingGen)--> ESTABLISHED
 *   UNESTABLISHED --(legacy tail defaults)--> LEGACY_SERVER (fixed)
 *   ESTABLISHED --screen reopen--> ESTABLISHING (pendingGen = ++nextScreenGen)
 * </pre>
 *
 * <p>Acceptance is strict: once ESTABLISHED only {@code (activeEpoch, currentScreenGen,
 * seq &gt; lastAppliedSeq)} snapshots apply (late/foreign/future generations are discarded and
 * never downgrade to LEGACY_SERVER); LEGACY_SERVER only accepts legacy-shaped snapshots. The
 * durable in-flight lock is cleared only by a matching {@code lastAckRequestId}, by screen
 * (re)open, or by {@link #reset()} (disconnect hook) — never by elapsed time (design contract 4.4:
 * a timeout must never free the lock for a fresh UUID, which could double-execute a durable op
 * whose original request is still in flight server-side). Legacy servers have no {@code lastAck}
 * channel, so any accepted legacy push is their completion signal.
 */
public final class GachaClientState {
    private static final GachaClientState INSTANCE = new GachaClientState();

    public enum BootstrapPhase {
        UNESTABLISHED,
        ESTABLISHING,
        ESTABLISHED,
        LEGACY_SERVER
    }

    private GachaSnapshot current = GachaSnapshot.EMPTY;
    private BootstrapPhase phase = BootstrapPhase.UNESTABLISHED;
    private long activeConnectionEpoch = 0L;
    private long currentScreenGen = 0L;
    private long pendingScreenGen = 0L;
    private long nextScreenGen = 0L;
    private long openSentGen = 0L;
    private long lastAppliedSeq = -1L;
    private String inFlightRequestId = null;
    private String lastAckStatus = "";

    private GachaClientState() {}

    public static GachaClientState get() {
        return INSTANCE;
    }

    public synchronized GachaSnapshot snapshot() {
        return current;
    }

    /**
     * Decodes and offers a snapshot to the bootstrap machine. Returns the accepted snapshot, or
     * {@code null} when it was discarded (stale seq, foreign/pending generation mismatch, legacy
     * anomaly). Malformed wire bytes still throw {@link IllegalArgumentException} from the codec.
     */
    public synchronized GachaSnapshot onSnapshotBytes(byte[] bytes) {
        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(bytes);
        return acceptSnapshot(decoded) ? decoded : null;
    }

    /** Applies the acceptance rules of {@link BootstrapPhase}; returns true when stored. */
    public synchronized boolean acceptSnapshot(GachaSnapshot snap) {
        if (snap == null || snap.seq() <= lastAppliedSeq) {
            return false;
        }
        switch (phase) {
            case UNESTABLISHED -> {
                if (snap.connectionEpoch() > 0L && snap.screenGen() == 0L) {
                    activeConnectionEpoch = snap.connectionEpoch();
                    pendingScreenGen = ++nextScreenGen;
                    openSentGen = 0L;
                    phase = BootstrapPhase.ESTABLISHING;
                    return applyAccepted(snap);
                }
                if (isLegacyShaped(snap)) {
                    phase = BootstrapPhase.LEGACY_SERVER;
                    return applyAccepted(snap);
                }
                return false;
            }
            case ESTABLISHING -> {
                if (snap.connectionEpoch() == activeConnectionEpoch
                        && snap.screenGen() == pendingScreenGen
                        && pendingScreenGen > 0L) {
                    currentScreenGen = pendingScreenGen;
                    pendingScreenGen = 0L;
                    phase = BootstrapPhase.ESTABLISHED;
                    return applyAccepted(snap);
                }
                return false;
            }
            case ESTABLISHED -> {
                if (snap.connectionEpoch() == activeConnectionEpoch
                        && snap.screenGen() == currentScreenGen) {
                    return applyAccepted(snap);
                }
                return false;
            }
            case LEGACY_SERVER -> {
                if (isLegacyShaped(snap)) {
                    return applyAccepted(snap);
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    private boolean isLegacyShaped(GachaSnapshot snap) {
        return snap.connectionEpoch() == 0L
                && snap.screenGen() == 0L
                && !snap.dropPitiesPresent()
                && !snap.upsidePityInclusive();
    }

    private boolean applyAccepted(GachaSnapshot snap) {
        current = snap;
        lastAppliedSeq = snap.seq();
        // Legacy servers have no lastAck channel: any accepted push is the completion signal.
        if (phase == BootstrapPhase.LEGACY_SERVER) {
            inFlightRequestId = null;
        }
        // lastAck correlation: only a matching request id releases the send lock.
        String ackId = snap.lastAckRequestId();
        if (ackId != null && !ackId.isEmpty() && ackId.equals(inFlightRequestId)) {
            inFlightRequestId = null;
            lastAckStatus = snap.lastAckStatus() == null ? "" : snap.lastAckStatus();
        }
        return true;
    }

    public synchronized BootstrapPhase phase() {
        return phase;
    }

    /** True when ordinary (non-OPEN) actions may be sent: ESTABLISHED or fixed LEGACY_SERVER. */
    public synchronized boolean isActionable() {
        return phase == BootstrapPhase.ESTABLISHED || phase == BootstrapPhase.LEGACY_SERVER;
    }

    public synchronized boolean isLegacyServer() {
        return phase == BootstrapPhase.LEGACY_SERVER;
    }

    public synchronized long activeConnectionEpoch() {
        return activeConnectionEpoch;
    }

    public synchronized long currentScreenGen() {
        return currentScreenGen;
    }

    public synchronized long pendingScreenGen() {
        return pendingScreenGen;
    }

    public synchronized long openSentGen() {
        return openSentGen;
    }

    public synchronized long lastAppliedSeq() {
        return lastAppliedSeq;
    }

    public synchronized void markOpenSent(long gen) {
        if (gen > 0L) {
            openSentGen = gen;
        }
    }

    /**
     * Screen (re)open transition: ESTABLISHED allocates the next pending generation and re-enters
     * ESTABLISHING; ESTABLISHING keeps its pending generation. Returns the pending generation the
     * caller must send via {@code OPEN}, or {@code 0} when no new-client bootstrap applies
     * (UNESTABLISHED waits for the server push; LEGACY_SERVER sends a plain gen-0 OPEN). Every
     * (re)open releases the durable in-flight lock (design contract 4.4) — one of only three
     * release paths (matching {@code lastAck}, reopen, disconnect), never a timeout.
     */
    public synchronized long beginReopen() {
        inFlightRequestId = null;
        if (phase == BootstrapPhase.ESTABLISHED) {
            pendingScreenGen = ++nextScreenGen;
            openSentGen = 0L;
            phase = BootstrapPhase.ESTABLISHING;
            return pendingScreenGen;
        }
        if (phase == BootstrapPhase.ESTABLISHING) {
            return pendingScreenGen;
        }
        return 0L;
    }

    /** Screen generation to stamp on ordinary C2S (0 on legacy servers / before establishment). */
    public synchronized long actionScreenGen() {
        return phase == BootstrapPhase.ESTABLISHED ? currentScreenGen : 0L;
    }

    // ---- durable in-flight lock (1 press = 1 UUID) ----

    public synchronized boolean hasInFlightRequest() {
        return inFlightRequestId != null && !inFlightRequestId.isEmpty();
    }

    public synchronized String inFlightRequestId() {
        return inFlightRequestId;
    }

    public synchronized String lastAckStatus() {
        return lastAckStatus;
    }

    /**
     * Records the request id of a durable press; returns false when the lock is already held. The
     * lock is held until a matching {@code lastAckRequestId} snapshot, a screen (re)open, or a
     * disconnect reset — there is deliberately no elapsed-time release, so a slow {@code lastAck}
     * can never let a second press mint a different UUID and double-execute server-side.
     */
    public synchronized boolean tryBeginInFlight(String requestId) {
        if (requestId == null || requestId.isEmpty() || hasInFlightRequest()) {
            return false;
        }
        inFlightRequestId = requestId;
        return true;
    }

    public synchronized void clearInFlight() {
        inFlightRequestId = null;
    }

    /**
     * Test/bootstrap seam: installs a snapshot and moves the machine to the matching stable phase
     * so unit tests can exercise sends without wire round-trips. Also rewinds seq tracking to the
     * installed snapshot so subsequent accepted pushes must be newer.
     */
    public synchronized void setSnapshotForTest(GachaSnapshot snap) {
        current = snap == null ? GachaSnapshot.EMPTY : snap;
        lastAppliedSeq = current.seq();
        if (current.connectionEpoch() > 0L && current.screenGen() > 0L) {
            activeConnectionEpoch = current.connectionEpoch();
            currentScreenGen = current.screenGen();
            pendingScreenGen = 0L;
            phase = BootstrapPhase.ESTABLISHED;
        } else if (isLegacyShaped(current)) {
            phase = BootstrapPhase.LEGACY_SERVER;
        }
    }

    /** Full connection reset (disconnect hook / tests): snapshot, machine, lock, counters. */
    public synchronized void reset() {
        current = GachaSnapshot.EMPTY;
        phase = BootstrapPhase.UNESTABLISHED;
        activeConnectionEpoch = 0L;
        currentScreenGen = 0L;
        pendingScreenGen = 0L;
        nextScreenGen = 0L;
        openSentGen = 0L;
        lastAppliedSeq = -1L;
        inFlightRequestId = null;
        lastAckStatus = "";
    }
}
