package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoungeCommandLegacyMigrationParseTest {

    private static final String SUB = "legacy-migrate-entitlement";

    @Test
    void validFormParsesOpIdEvidenceAndConfirm() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--confirm-undelivered", "--evidence-id", "ev-123"});
        assertNull(parsed.errorOrNull());
        assertEquals(opId, parsed.opId());
        assertEquals("ev-123", parsed.evidenceId());
        assertTrue(parsed.confirmUndelivered());
    }

    @Test
    void optionOrderDoesNotMatter() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--evidence-id", "ev-9", "--confirm-undelivered"});
        assertNull(parsed.errorOrNull());
        assertEquals("ev-9", parsed.evidenceId());
        assertTrue(parsed.confirmUndelivered());
    }

    @Test
    void missingEvidenceIdIsRejected() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--confirm-undelivered"});
        assertEquals("missing-evidence-id", parsed.errorOrNull());
    }

    @Test
    void missingEvidenceValueIsRejected() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--confirm-undelivered", "--evidence-id"});
        assertEquals("missing-evidence-id-value", parsed.errorOrNull());
    }

    @Test
    void blankEvidenceIdIsRejected() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--confirm-undelivered", "--evidence-id", "  "});
        assertEquals("missing-evidence-id-value", parsed.errorOrNull());
    }

    @Test
    void missingConfirmFlagIsRejected() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--evidence-id", "ev-1"});
        assertEquals("missing-confirm-undelivered", parsed.errorOrNull());
        assertFalse(parsed.confirmUndelivered());
    }

    @Test
    void invalidOpIdIsRejected() {
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, "not-a-uuid", "--confirm-undelivered", "--evidence-id", "ev-1"});
        assertEquals("invalid-op-id", parsed.errorOrNull());
    }

    @Test
    void unknownOptionIsRejected() {
        UUID opId = UUID.randomUUID();
        var parsed = LoungeCommand.parseLegacyMigrationArgs(
                new String[] {"admin", SUB, opId.toString(), "--confirm-undelivered", "--evidence-id", "ev-1", "--bogus"});
        assertEquals("unknown-option:--bogus", parsed.errorOrNull());
    }

    @Test
    void missingOpIdIsRejected() {
        var parsed = LoungeCommand.parseLegacyMigrationArgs(new String[] {"admin", SUB});
        assertEquals("missing-op-id", parsed.errorOrNull());
    }
}
