package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProposalVerifierTest {
    private static final String SECRET = "secret";
    private static final String DEPLOYMENT = "deploy-s3-paper-26.2-87";

    @Test
    void acceptsFreshSignedProposal() {
        ProposalDocument doc = ProposalDocument.fixtureSigned(SECRET, DEPLOYMENT, 1_700_000_000L);
        assertTrue(new ProposalVerifier(SECRET, DEPLOYMENT).verify(doc, 1_700_000_000L).ok());
    }

    @Test
    void rejectsExpiredProposal() {
        ProposalDocument doc = ProposalDocument.fixtureSigned(SECRET, DEPLOYMENT, 1_700_000_000L);
        assertEquals(
                "EXPIRED",
                new ProposalVerifier(SECRET, DEPLOYMENT)
                        .verify(doc, 1_700_000_000L + 7L * 24L * 60L * 60L)
                        .code());
    }

    @Test
    void rejectsWrongSecretAndDeployment() {
        ProposalDocument doc = ProposalDocument.fixtureSigned(SECRET, DEPLOYMENT, 1_700_000_000L);
        assertEquals(
                "BAD_DEPLOYMENT",
                new ProposalVerifier(SECRET, "other").verify(doc, 1_700_000_000L).code());
        assertEquals(
                "BAD_SIG",
                new ProposalVerifier("other-secret", DEPLOYMENT)
                        .verify(doc, 1_700_000_000L)
                        .code());
    }

    @Test
    void rejectsAProposalThatLivesTooLong() {
        ProposalDocument base = ProposalDocument.fixtureSigned(SECRET, DEPLOYMENT, 1_700_000_000L);
        ProposalDocument longLived =
                new ProposalDocument(
                        base.schemaVersion(),
                        base.proposalId(),
                        base.deploymentId(),
                        1_700_000_000L,
                        1_700_000_000L + 86_400L,
                        base.analysisPeriod(),
                        base.observations(),
                        base.proposals(),
                        base.warnings(),
                        base.noChangeReason(),
                        "");
        ProposalDocument signed = ProposalDocument.ProposalSigner.sign(longLived, SECRET);
        assertEquals(
                "TTL",
                new ProposalVerifier(SECRET, DEPLOYMENT)
                        .verify(signed, 1_700_000_000L)
                        .code());
    }

    @Test
    void rejectsCreatedInTheFuture() {
        ProposalDocument base = ProposalDocument.fixtureSigned(SECRET, DEPLOYMENT, 1_700_000_000L);
        ProposalDocument future =
                new ProposalDocument(
                        base.schemaVersion(),
                        base.proposalId(),
                        base.deploymentId(),
                        1_700_000_000L + 3_600L,
                        1_700_000_000L + 7_200L,
                        base.analysisPeriod(),
                        base.observations(),
                        base.proposals(),
                        base.warnings(),
                        base.noChangeReason(),
                        "");
        ProposalDocument signed = ProposalDocument.ProposalSigner.sign(future, SECRET);
        assertEquals(
                "CREATED_FUTURE",
                new ProposalVerifier(SECRET, DEPLOYMENT)
                        .verify(signed, 1_700_000_000L)
                        .code());
    }
}
