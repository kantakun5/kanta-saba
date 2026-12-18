package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SellJournalTest {
    private static final String BEFORE_FP = "a".repeat(64);
    private static final String AFTER_FP = "b".repeat(64);
    private static final String PROOF_ID = "c".repeat(64);

    private static SellJournal.Pending pending(
            String op, UUID owner, SellJournal.State state, String proofId) {
        return new SellJournal.Pending(
                op,
                owner,
                "2026-10-11",
                160L,
                "fugu_coin",
                List.of(new SellJournal.Sale("minecraft:diamond", 2, 160L)),
                state,
                proofId,
                "world",
                0,
                0,
                "5,64,5",
                List.of(
                        new SellJournal.SlotEvidence(
                                0, "minecraft:diamond", 5, BEFORE_FP, AFTER_FP)),
                "NONE");
    }

    @Test
    void roundTrip_skipsCorrupt_andDeletes(@TempDir Path dir) throws Exception {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();
        SellJournal.Pending pending = new SellJournal.Pending(op, owner, "2026-10-11", 160L, "fugu_coin");
        assertTrue(journal.write(pending));
        Files.writeString(dir.resolve("corrupt.txt"), "nope");
        assertFalse(journal.write(new SellJournal.Pending("not-an-id", owner, "2026-10-11", 1L, "fugu_coin")));

        var loaded = journal.load();
        assertEquals(1, loaded.size());
        assertEquals(pending, loaded.get(0));

        journal.delete(op);
        assertTrue(journal.load().isEmpty());
        assertTrue(Files.exists(dir.resolve("corrupt.txt")));
    }

    @Test
    void v2Lifecycle_roundTripsSlotsAndProof(@TempDir Path dir) {
        SellJournal journal = new SellJournal(dir.resolve("pending"), Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();

        SellJournal.Pending preparing =
                pending(op, owner, SellJournal.State.PREPARING, SellJournal.NO_PROOF);
        assertTrue(journal.write(preparing));
        assertEquals(preparing, journal.load().get(0));
        assertEquals(AFTER_FP, journal.load().get(0).afterSlotFingerprints().get(0));
        assertEquals(BEFORE_FP, journal.load().get(0).beforeSlotFingerprints().get(0));

        SellJournal.Pending confirmed =
                preparing.withState(SellJournal.State.REMOVED_CONFIRMED, PROOF_ID, "NONE");
        assertTrue(journal.write(confirmed));
        assertEquals(confirmed, journal.load().get(0));
        assertTrue(journal.load().get(0).hasConfirmedProof());

        SellJournal.Pending paid =
                confirmed.withState(SellJournal.State.PAID_PENDING_CLEANUP, "NONE");
        assertTrue(journal.write(paid));
        assertEquals(paid, journal.load().get(0));

        assertTrue(journal.markQuarantined(paid, "PROOF_MISMATCH"));
        SellJournal.Pending quarantined = journal.load().get(0);
        assertEquals(SellJournal.State.QUARANTINED, quarantined.state());
        assertEquals("PROOF_MISMATCH", quarantined.reasonCode());
        assertEquals(PROOF_ID, quarantined.saveProofId());
    }

    @Test
    void proofConsistency_isEnforcedOnWrite(@TempDir Path dir) {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();

        // Confirmed/paid states require a real SHA-256 save proof id.
        assertFalse(journal.write(pending(op, owner, SellJournal.State.REMOVED_CONFIRMED, SellJournal.NO_PROOF)));
        assertFalse(journal.write(pending(op, owner, SellJournal.State.PAID_PENDING_CLEANUP, SellJournal.NO_PROOF)));
        assertFalse(journal.write(pending(op, owner, SellJournal.State.REMOVED_CONFIRMED, "not-a-proof")));
        // Unproven states must not carry one.
        assertFalse(journal.write(pending(op, owner, SellJournal.State.PREPARING, PROOF_ID)));
        assertFalse(journal.write(pending(op, owner, SellJournal.State.REMOVED_UNVERIFIED, PROOF_ID)));
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void legacyV1_isQuarantinedAndRewritten(@TempDir Path dir) throws Exception {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();
        Files.writeString(
                dir.resolve(op + ".txt"),
                String.join(
                        "\n",
                        "v1",
                        "REMOVED",
                        op,
                        owner.toString(),
                        "2026-10-11",
                        "160",
                        "fugu_coin",
                        "sale minecraft:diamond 2 160",
                        ""));

        var loaded = journal.load();
        assertEquals(1, loaded.size());
        assertEquals(SellJournal.State.QUARANTINED, loaded.get(0).state());
        assertEquals("LEGACY_V1_UNPROVEN", loaded.get(0).reasonCode());
        assertEquals(SellJournal.NO_PROOF, loaded.get(0).saveProofId());
        assertEquals(160L, loaded.get(0).amountMinor());
        assertEquals(1, loaded.get(0).sales().size());

        // Rewritten as v2 quarantine: a second load must not resurrect it as payable.
        List<String> rewrittenLines = Files.readAllLines(dir.resolve(op + ".txt"));
        assertEquals("v2", rewrittenLines.get(0));
        assertEquals("QUARANTINED", rewrittenLines.get(1));
        var reloaded = journal.load();
        assertEquals(SellJournal.State.QUARANTINED, reloaded.get(0).state());
        assertEquals("LEGACY_V1_UNPROVEN", reloaded.get(0).reasonCode());
    }

    @Test
    void filenameMismatch_isSkipped(@TempDir Path dir) throws Exception {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();
        assertTrue(journal.write(pending(op, owner, SellJournal.State.PREPARING, SellJournal.NO_PROOF)));
        Files.move(dir.resolve(op + ".txt"), dir.resolve("other-" + op + ".txt"));
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void inconsistentChestBinding_isRejected(@TempDir Path dir) {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();
        // chunk (1,0) does not contain chest block x=5.
        SellJournal.Pending bad =
                new SellJournal.Pending(
                        op, owner, "2026-10-11", 160L, "fugu_coin", List.of(),
                        SellJournal.State.PREPARING, SellJournal.NO_PROOF,
                        "world", 1, 0, "5,64,5", List.of(), "NONE");
        assertFalse(journal.write(bad));
        assertTrue(journal.load().isEmpty());
    }
}
