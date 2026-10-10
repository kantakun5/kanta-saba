package dev.fugu.companion.bridge;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClientContractId;
import java.util.Objects;
import java.util.Set;

/** Configuration-phase Companion handshake gate. */
public final class HandshakeGate {
    public enum DisconnectReason {
        OK,
        MISSING_MOD,
        TIMEOUT,
        VERSION_MISMATCH,
        PROTOCOL_MISMATCH,
        FEATURE_MISMATCH,
        CLIENT_CONTRACT_MISMATCH
    }

    public record ServerContract(
            ClientContractId clientContractId,
            int minProtocol,
            int maxProtocol,
            String requiredModVersion,
            Set<String> requiredFeatures) {}

    public record HelloMessage(
            boolean modPresent,
            boolean helloReceived,
            String modVersion,
            int protocol,
            Set<String> features,
            ClientContractId clientContractId,
            String deploymentId) {}

    public record HandshakeResult(FuguErrorCode errorCode, DisconnectReason reason) {
        public boolean accepted() {
            return errorCode.isOk() && reason == DisconnectReason.OK;
        }
    }

    public HandshakeResult evaluate(HelloMessage hello, ServerContract contract) {
        Objects.requireNonNull(hello, "hello");
        Objects.requireNonNull(contract, "contract");

        if (!hello.modPresent()) {
            return reject(DisconnectReason.MISSING_MOD);
        }
        if (!hello.helloReceived()) {
            return reject(DisconnectReason.TIMEOUT);
        }
        if (!contract.requiredModVersion().equals(hello.modVersion())) {
            return reject(DisconnectReason.VERSION_MISMATCH);
        }
        if (hello.protocol() < contract.minProtocol() || hello.protocol() > contract.maxProtocol()) {
            return reject(DisconnectReason.PROTOCOL_MISMATCH);
        }
        if (!hello.features().containsAll(contract.requiredFeatures())) {
            return reject(DisconnectReason.FEATURE_MISMATCH);
        }
        if (!contract.clientContractId().equals(hello.clientContractId())) {
            return reject(DisconnectReason.CLIENT_CONTRACT_MISMATCH);
        }
        // deployment_id drift alone must not reject when client_contract_id matches.
        return new HandshakeResult(FuguErrorCode.OK, DisconnectReason.OK);
    }

    private static HandshakeResult reject(DisconnectReason reason) {
        return new HandshakeResult(FuguErrorCode.ADMISSION_REJECTED, reason);
    }
}
