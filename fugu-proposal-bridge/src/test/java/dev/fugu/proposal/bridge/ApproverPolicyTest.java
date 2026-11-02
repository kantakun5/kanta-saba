package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApproverPolicyTest {
    @Test
    void emptyAllowlistAllowsAnyActor() {
        assertTrue(ApproverPolicy.allowed(UUID.randomUUID(), List.of()));
        assertTrue(ApproverPolicy.allowed(UUID.randomUUID(), null));
    }

    @Test
    void allowlistRestrictsActors() {
        UUID allowed = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(ApproverPolicy.allowed(allowed, List.of(allowed.toString())));
        assertFalse(ApproverPolicy.allowed(other, List.of(allowed.toString())));
        assertFalse(ApproverPolicy.allowed(null, List.of(allowed.toString())));
    }
}
