package dev.fugu.api.entitlement;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Pins the verifier boundary records (design §3.3, §2.1 source 3): verified payloads accept only
 * contract version 1, unit bytes are defensively copied, and a decode failure always yields an
 * empty origin set so callers fail closed.
 */
class MailboxItemPayloadVerifierTest {

    @Test
    void verifiedPayloadRequiresContractVersionOne() {
        VerifiedItemPayload payload = VerifiedItemPayload.of(
                4671, "EQ:fugu-combat:training_dummy", "", "{}", "a".repeat(64), "seal");
        assertEquals(1, payload.contractVersion());
        assertThrows(
                IllegalArgumentException.class,
                () -> new VerifiedItemPayload(2, 4671, "EQ:x", "", "{}", "a".repeat(64), "seal"));
        assertThrows(
                IllegalArgumentException.class,
                () -> VerifiedItemPayload.of(0, "EQ:x", "", "{}", "a".repeat(64), "seal"));
    }

    @Test
    void verifiedItemSealRoundTripsAndRejectsTampering() {
        byte[] secret = new byte[32];
        java.util.Arrays.fill(secret, (byte) 7);
        String canonical = "{\"id\":\"minecraft:stone\",\"count\":1}";
        String sha = "a".repeat(64);
        String seal = VerifiedItemPayload.computeItemSeal(
                secret, 4671, "EQ:fugu-lounge:billiards", "", canonical, sha);
        VerifiedItemPayload payload = VerifiedItemPayload.of(
                4671, "EQ:fugu-lounge:billiards", "", canonical, sha, seal);
        assertTrue(payload.verifySeal(secret));
        assertEquals(seal, payload.computeSeal(secret));

        // Wrong secret, empty/null secret, and tampered payload fields all fail closed.
        byte[] otherSecret = new byte[32];
        java.util.Arrays.fill(otherSecret, (byte) 9);
        assertFalse(payload.verifySeal(otherSecret));
        assertFalse(payload.verifySeal(null));
        assertFalse(payload.verifySeal(new byte[0]));
        VerifiedItemPayload tampered = VerifiedItemPayload.of(
                4671, "EQ:fugu-lounge:billiards", "", "{\"id\":\"minecraft:dirt\"}", sha, seal);
        assertFalse(tampered.verifySeal(secret));
        VerifiedItemPayload forged = VerifiedItemPayload.of(
                4671, "EQ:fugu-lounge:billiards", "", canonical, sha, "test-seal");
        assertFalse(forged.verifySeal(secret));
    }

    @Test
    void itemVerifyRequestCopiesBytesBothWays() {
        byte[] bytes = {1, 2, 3};
        MailboxItemPayloadVerifier.ItemVerifyRequest request =
                new MailboxItemPayloadVerifier.ItemVerifyRequest(
                        "EQ:fugu-market:board_1x1", "FUGU", "order:abc", bytes);
        bytes[0] = 99;
        assertArrayEquals(new byte[] {1, 2, 3}, request.unitItemBytes());
        byte[] leaked = request.unitItemBytes();
        leaked[0] = 42;
        assertArrayEquals(new byte[] {1, 2, 3}, request.unitItemBytes());
        assertEquals(
                request,
                new MailboxItemPayloadVerifier.ItemVerifyRequest(
                        "EQ:fugu-market:board_1x1", "FUGU", "order:abc", new byte[] {1, 2, 3}));
    }

    @Test
    void availableDummyOriginsDecodeFailureClearsOrigins() {
        MailboxItemPayloadVerifier.AvailableDummyOriginsResult failed =
                new MailboxItemPayloadVerifier.AvailableDummyOriginsResult(
                        true, Set.of("order:must-not-leak"), "bad b64");
        assertTrue(failed.decodeFailed());
        assertEquals(Set.of(), failed.activeOriginKeys());

        MailboxItemPayloadVerifier.AvailableDummyOriginsResult ok =
                MailboxItemPayloadVerifier.AvailableDummyOriginsResult.ok(Set.of("order:a"));
        assertFalse(ok.decodeFailed());
        assertEquals(Set.of("order:a"), ok.activeOriginKeys());
        assertEquals(null, ok.failureReasonOrNull());
    }

    @Test
    void verifierDefaultsFailClosed() {
        MailboxItemPayloadVerifier verifier = new MailboxItemPayloadVerifier() {};
        assertThrows(
                UnsupportedOperationException.class,
                () -> verifier.verifyItem(
                        new MailboxItemPayloadVerifier.ItemVerifyRequest("EQ:x", "", new byte[] {1})));
        assertThrows(
                UnsupportedOperationException.class,
                () -> verifier.inspectAvailableDummyOriginsAsync(
                        new PlayerId("player-1"),
                        new ControlContext(new DeploymentId("dep-1"), 1L)));
    }
}
