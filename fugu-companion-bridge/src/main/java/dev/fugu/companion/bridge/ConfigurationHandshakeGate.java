package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.HelloS2C;
import dev.fugu.companion.protocol.ProtocolCodecs;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Configuration-phase gate. Rejects missing mod / timeout / version / protocol / feature /
 * client_contract_id mismatch. Does <strong>not</strong> reject on deployment_id-only drift.
 */
public final class ConfigurationHandshakeGate {
    public static final int DEFAULT_TIMEOUT_MILLIS = 10_000;

    private final int serverProtocolMin;
    private final int serverProtocolMax;
    private final String requiredModVersion;
    private final List<String> requiredFeatures;
    private final String acceptedClientContractId;
    private final String deploymentIdDiagnostic;
    private final int timeoutMillis;
    private final Set<Long> issuedNonces = ConcurrentHashMap.newKeySet();
    private volatile boolean challengeIssued;

    public ConfigurationHandshakeGate(
            int serverProtocolMin,
            int serverProtocolMax,
            String requiredModVersion,
            List<String> requiredFeatures,
            String acceptedClientContractId,
            String deploymentIdDiagnostic,
            int timeoutMillis) {
        if (serverProtocolMin < 0 || serverProtocolMax < serverProtocolMin) {
            throw new IllegalArgumentException("Invalid server protocol range");
        }
        this.serverProtocolMin = serverProtocolMin;
        this.serverProtocolMax = serverProtocolMax;
        this.requiredModVersion = Objects.requireNonNull(requiredModVersion, "requiredModVersion");
        this.requiredFeatures = List.copyOf(Objects.requireNonNull(requiredFeatures, "requiredFeatures"));
        this.acceptedClientContractId =
                Objects.requireNonNull(acceptedClientContractId, "acceptedClientContractId");
        this.deploymentIdDiagnostic = Objects.requireNonNull(deploymentIdDiagnostic, "deploymentIdDiagnostic");
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        this.timeoutMillis = timeoutMillis;
    }

    public static ConfigurationHandshakeGate defaults(
            String requiredModVersion,
            List<String> requiredFeatures,
            String acceptedClientContractId,
            String deploymentIdDiagnostic) {
        return new ConfigurationHandshakeGate(
                ProtocolCodecs.PROTOCOL_VERSION,
                ProtocolCodecs.PROTOCOL_VERSION,
                requiredModVersion,
                requiredFeatures,
                acceptedClientContractId,
                deploymentIdDiagnostic,
                DEFAULT_TIMEOUT_MILLIS);
    }

    public HelloS2C createChallenge(long nonce) {
        if (nonce == 0L) {
            throw new IllegalArgumentException("challenge nonce must be non-zero");
        }
        challengeIssued = true;
        issuedNonces.add(nonce);
        return new HelloS2C(
                serverProtocolMin,
                serverProtocolMax,
                requiredFeatures,
                acceptedClientContractId,
                nonce,
                timeoutMillis,
                deploymentIdDiagnostic);
    }

    /** Revokes an unconsumed challenge nonce on timeout or disconnect (BUG-059). */
    public void revokeChallenge(long nonce) {
        issuedNonces.remove(nonce);
    }

    public HandshakeOutcome evaluateMissingMod() {
        return HandshakeOutcome.reject(HandshakeRejectReason.MISSING_MOD);
    }

    public HandshakeOutcome evaluateTimeout(long elapsedMillis) {
        if (elapsedMillis > timeoutMillis) {
            return HandshakeOutcome.reject(HandshakeRejectReason.TIMEOUT);
        }
        return HandshakeOutcome.awaitingMore();
    }

    /**
     * Evaluates a client hello against an explicit per-connection expected challenge nonce,
     * consuming the nonce once to prevent replay (BUG-059).
     *
     * @param clientReportedDeploymentId ignored for admit/reject (diagnostic only)
     */
    public HandshakeOutcome evaluateHello(
            HelloC2S hello, String clientReportedDeploymentId, long expectedNonce) {
        Objects.requireNonNull(hello, "hello");
        if (expectedNonce == 0L
                || hello.serverNonce() != expectedNonce
                || !issuedNonces.remove(expectedNonce)) {
            return HandshakeOutcome.reject(HandshakeRejectReason.NONCE_MISMATCH);
        }
        return evaluateHelloFields(hello, clientReportedDeploymentId);
    }

    /**
     * @param clientReportedDeploymentId ignored for admit/reject (diagnostic only)
     */
    public HandshakeOutcome evaluateHello(HelloC2S hello, String clientReportedDeploymentId) {
        Objects.requireNonNull(hello, "hello");
        if (hello.serverNonce() == 0L) {
            return HandshakeOutcome.reject(HandshakeRejectReason.NONCE_MISMATCH);
        }
        if (challengeIssued && !issuedNonces.remove(hello.serverNonce())) {
            return HandshakeOutcome.reject(HandshakeRejectReason.NONCE_MISMATCH);
        }
        return evaluateHelloFields(hello, clientReportedDeploymentId);
    }

    private HandshakeOutcome evaluateHelloFields(HelloC2S hello, String clientReportedDeploymentId) {
        // deployment_id-only differences must not reject.
        Objects.requireNonNullElse(clientReportedDeploymentId, "");

        if (!requiredModVersion.equals(hello.modVersion())) {
            return HandshakeOutcome.reject(HandshakeRejectReason.VERSION_MISMATCH);
        }
        if (!protocolOverlaps(hello.protocolMin(), hello.protocolMax())) {
            return HandshakeOutcome.reject(HandshakeRejectReason.PROTOCOL_MISMATCH);
        }
        if (!featuresSatisfied(hello.features())) {
            return HandshakeOutcome.reject(HandshakeRejectReason.FEATURE_MISMATCH);
        }
        if (!acceptedClientContractId.equals(hello.clientContractId())) {
            return HandshakeOutcome.reject(HandshakeRejectReason.CLIENT_CONTRACT_MISMATCH);
        }
        return HandshakeOutcome.accept();
    }

    private boolean protocolOverlaps(int clientMin, int clientMax) {
        return clientMin <= serverProtocolMax && serverProtocolMin <= clientMax;
    }

    private boolean featuresSatisfied(List<String> clientFeatures) {
        Set<String> provided = new HashSet<>(clientFeatures);
        for (String required : requiredFeatures) {
            if (!provided.contains(required)) {
                return false;
            }
        }
        return true;
    }

    public record HandshakeOutcome(boolean accepted, boolean awaiting, Optional<HandshakeRejectReason> reason) {
        public static HandshakeOutcome accept() {
            return new HandshakeOutcome(true, false, Optional.empty());
        }

        public static HandshakeOutcome awaitingMore() {
            return new HandshakeOutcome(false, true, Optional.empty());
        }

        public static HandshakeOutcome reject(HandshakeRejectReason reason) {
            return new HandshakeOutcome(false, false, Optional.of(reason));
        }
    }
}
