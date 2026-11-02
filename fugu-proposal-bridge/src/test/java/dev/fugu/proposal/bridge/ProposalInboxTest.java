package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProposalInboxTest {
    @Test
    void reopenAllowsAdditionalApprovals() {
        ProposalInbox inbox = new ProposalInbox();
        inbox.putPending("p", "{}");
        var first = java.util.UUID.randomUUID();
        assertEquals(
                ProposalInbox.Status.ACCEPTED_STUB,
                inbox.approve("p", first, 1).orElseThrow().status());
        assertEquals(
                ProposalInbox.Status.APPROVED_PARTIAL,
                inbox.reopen("p").orElseThrow().status());
        assertEquals(
                ProposalInbox.Status.ACCEPTED_STUB,
                inbox.approve("p", java.util.UUID.randomUUID(), 2)
                        .orElseThrow()
                        .status());
    }

    @Test
    void duplicateDoesNotEvictAnotherEntryWhenFull() {
        ProposalInbox inbox = new ProposalInbox();
        for (int i = 0; i < 500; i++) {
            assertTrue(inbox.putPending("p" + i, "{}"));
        }
        assertFalse(inbox.putPending("p0", "{\"new\":true}"));
        assertEquals(500, inbox.size());
        assertTrue(inbox.get("p0").isPresent());
    }

    @Test
    void concurrentApprovalsDoNotLoseVotes() throws Exception {
        ProposalInbox inbox = new ProposalInbox();
        inbox.putPending("p", "{}");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 2; i++) {
                tasks.add(
                        pool.submit(
                                () ->
                                        inbox.approve(
                                                "p",
                                                java.util.UUID.randomUUID(),
                                                2)));
            }
            for (var task : tasks) {
                task.get();
            }
            ProposalInbox.Entry entry = inbox.get("p").orElseThrow();
            assertEquals(ProposalInbox.Status.ACCEPTED_STUB, entry.status());
            assertEquals(2, entry.approvers().size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void capsTheInboxSize() {
        ProposalInbox inbox = new ProposalInbox();
        for (int i = 0; i < 501; i++) {
            inbox.putPending("p" + i, "{}");
        }
        assertEquals(500, inbox.size());
        assertTrue(inbox.get("p500").isPresent());
    }

    @Test
    void rePutDoesNotResetAppliedStatus() {
        ProposalInbox inbox = new ProposalInbox();
        assertTrue(inbox.putPending("p", "{\"v\":1}"));
        inbox.markApplied("p", "done");
        assertFalse(inbox.putPending("p", "{\"v\":1}"));
        assertEquals(ProposalInbox.Status.APPLIED, inbox.get("p").orElseThrow().status());
        assertFalse(inbox.putPending("p", "{\"v\":2}"));
        assertEquals(ProposalInbox.Status.APPLIED, inbox.get("p").orElseThrow().status());
        assertEquals("{\"v\":1}", inbox.get("p").orElseThrow().json());
    }

    @Test
    void approveIsIdempotentPerActor() {
        ProposalInbox inbox = new ProposalInbox();
        inbox.putPending("p", "{}");
        var actor = java.util.UUID.randomUUID();
        assertEquals(
                ProposalInbox.Status.APPROVED_PARTIAL,
                inbox.approve("p", actor, 2).orElseThrow().status());
        assertEquals(
                ProposalInbox.Status.APPROVED_PARTIAL,
                inbox.approve("p", actor, 2).orElseThrow().status());
        assertEquals(1, inbox.get("p").orElseThrow().approvers().size());
        assertEquals(
                ProposalInbox.Status.ACCEPTED_STUB,
                inbox.approve("p", java.util.UUID.randomUUID(), 2)
                        .orElseThrow()
                        .status());
    }
}
