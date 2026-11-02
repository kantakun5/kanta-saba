package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProposalSecretPolicyTest {
    @Test
    void devSecretNeedsExplicitVerifyOptIn() {
        assertFalse(ProposalSecretPolicy.allowed("dev-only-change-me", false, false));
        assertTrue(ProposalSecretPolicy.allowed("dev-only-change-me", true, false));
        assertFalse(ProposalSecretPolicy.allowed("dev-only-change-me", true, true));
    }

    @Test
    void blankIsAlwaysRefused() {
        assertFalse(ProposalSecretPolicy.allowed("", true, false));
        assertFalse(ProposalSecretPolicy.allowed(null, true, false));
    }

    @Test
    void realSecretIsAccepted() {
        assertTrue(ProposalSecretPolicy.allowed("a-real-secret-0123456789", false, true));
        assertTrue(ProposalSecretPolicy.allowed("a-real-secret-0123456789", false, false));
    }

    @Test
    void productionRejectsShortOrNonAsciiSecrets() {
        assertFalse(ProposalSecretPolicy.allowed("short", false, true));
        assertFalse(ProposalSecretPolicy.allowed("a-real-secret-0123456789\n", false, true));
    }
}
