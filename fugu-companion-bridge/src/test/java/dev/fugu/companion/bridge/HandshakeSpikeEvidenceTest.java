package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.HelloC2S;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Spike A gate matrix evidence (logic layer). Live Paper configure-phase disconnect is covered by
 * {@code distribution/spikes/run-handshake-spike.ps1} + vanilla client connect.
 */
class HandshakeSpikeEvidenceTest {
    @Test
    void writesGateMatrixEvidenceIncludingDeploymentOnlyAccept() throws Exception {
        ConfigurationHandshakeGate gate =
                ConfigurationHandshakeGate.defaults("0.1.0", List.of("hud"), "cc-spike-v1", "deploy-A");

        HelloC2S matchingContractWrongDeploy =
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-spike-v1", 42L);
        assertTrue(gate.evaluateHello(matchingContractWrongDeploy, "deploy-B-other").accepted());

        Path evidence = Path.of("distribution/spikes/evidence/handshake");
        Files.createDirectories(evidence);

        Files.writeString(
                evidence.resolve("accept-deployment-only.json"),
                """
                {
                  "case": "matching_client_contract_id_different_deployment_id",
                  "serverDeploymentId": "deploy-A",
                  "clientReportedDeploymentId": "deploy-B-other",
                  "clientContractId": "cc-spike-v1",
                  "accepted": true,
                  "at": "%s"
                }
                """
                        .formatted(Instant.now()),
                StandardCharsets.UTF_8);

        Files.writeString(
                evidence.resolve("manifest-snippet.json"),
                """
                {
                  "deploymentId": "deploy-A",
                  "clientContractId": "cc-spike-v1",
                  "requiredModVersion": "0.1.0",
                  "paperTarget": "26.2-87",
                  "at": "%s"
                }
                """
                        .formatted(Instant.now()),
                StandardCharsets.UTF_8);

        StringBuilder log = new StringBuilder();
        log.append(Instant.now()).append(" MISSING_MOD=").append(gate.evaluateMissingMod().reason().orElseThrow())
                .append('\n');
        log.append(Instant.now()).append(" TIMEOUT=").append(gate.evaluateTimeout(10_001).reason().orElseThrow())
                .append('\n');
        log.append(Instant.now())
                .append(" VERSION_MISMATCH=")
                .append(
                        gate.evaluateHello(
                                        new HelloC2S(1, 1, "9.9.9", List.of("hud"), "cc-spike-v1", 1L),
                                        "deploy-A")
                                .reason()
                                .orElseThrow())
                .append('\n');
        log.append(Instant.now())
                .append(" PROTOCOL_MISMATCH=")
                .append(
                        gate.evaluateHello(
                                        new HelloC2S(9, 9, "0.1.0", List.of("hud"), "cc-spike-v1", 1L),
                                        "deploy-A")
                                .reason()
                                .orElseThrow())
                .append('\n');
        log.append(Instant.now())
                .append(" FEATURE_MISMATCH=")
                .append(
                        gate.evaluateHello(
                                        new HelloC2S(1, 1, "0.1.0", List.of(), "cc-spike-v1", 1L), "deploy-A")
                                .reason()
                                .orElseThrow())
                .append('\n');
        log.append(Instant.now())
                .append(" CLIENT_CONTRACT_MISMATCH=")
                .append(
                        gate.evaluateHello(
                                        new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-other", 1L), "deploy-A")
                                .reason()
                                .orElseThrow())
                .append('\n');
        log.append(Instant.now()).append(" ACCEPT_DEPLOYMENT_ONLY=true").append('\n');
        Files.writeString(evidence.resolve("server.log"), log.toString(), StandardCharsets.UTF_8);

        Files.writeString(
                evidence.resolve("join-event-probe.txt"),
                """
                configureEvents=logic-matrix-only
                joinEvents=0
                rejects=6
                note=Live Paper AsyncPlayerConnectionConfigureEvent disconnect requires run-handshake-spike.ps1 + vanilla client.
                writtenAt=%s
                """
                        .formatted(Instant.now()),
                StandardCharsets.UTF_8);

        assertEquals(
                HandshakeRejectReason.MISSING_MOD, gate.evaluateMissingMod().reason().orElseThrow());
    }
}
