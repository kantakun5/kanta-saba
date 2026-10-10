package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProposalDocumentTest {
    @Test
    void signAndVerifyRoundTrip() {
        ProposalDocument doc =
                ProposalDocument.fixtureSigned("secret", "deploy-s3-paper-26.2-87", 1_700_000_000L);
        assertTrue(ProposalDocument.ProposalSigner.verify(doc, "secret"));
        ProposalVerifier v = new ProposalVerifier("secret", "deploy-s3-paper-26.2-87");
        assertTrue(v.verify(doc, 1_700_000_000L).ok());
    }

    @Test
    void rejectsForgedSig() {
        ProposalDocument doc =
                ProposalDocument.fixtureSigned("secret", "deploy-s3-paper-26.2-87", 1_700_000_000L);
        ProposalDocument forged = doc.withSig("deadbeef");
        ProposalVerifier v = new ProposalVerifier("secret", "deploy-s3-paper-26.2-87");
        assertEquals("BAD_SIG", v.verify(forged, 1_700_000_000L).code());
    }

    @Test
    void rejectsWrongDeployment() {
        ProposalDocument doc =
                ProposalDocument.fixtureSigned("secret", "deploy-a", 1_700_000_000L);
        ProposalVerifier v = new ProposalVerifier("secret", "deploy-b");
        assertEquals("BAD_DEPLOYMENT", v.verify(doc, 1_700_000_000L).code());
    }

    @Test
    void jsonRoundTripKeepsSigValid() {
        ProposalDocument doc =
                ProposalDocument.fixtureSigned("secret", "deploy-s3-paper-26.2-87", 1_700_000_000L);
        ProposalDocument parsed = ProposalDocument.parseJson(doc.toJson());
        assertEquals(doc.proposalId(), parsed.proposalId());
        assertTrue(ProposalDocument.ProposalSigner.verify(parsed, "secret"));
        assertFalse(ProposalDocument.ProposalSigner.verify(parsed, "other"));
    }

    @Test
    void jsonRoundTripKeepsExponentNumbersSigned() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-s3-paper-26.2-87",
                        1_700_000_000L,
                        0.4,
                        10,
                        100_000_000L,
                        "fixture-day",
                        List.of("fixture-analysis"));

        ProposalDocument parsed = ProposalDocument.parseJson(doc.toJson());

        assertEquals(100_000_000.0, parsed.observations().get(2).value());
        assertTrue(ProposalDocument.ProposalSigner.verify(parsed, "secret"));
    }
}
