package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    void roundInsideGuardrailClampsInsideThreePercentAndSkipsNoopOrNonFinite() {
        assertEquals(0.51, ProposalDocument.roundInsideGuardrail(0.5, 0.5 * 1.03), 1e-9);
        assertEquals(0.49, ProposalDocument.roundInsideGuardrail(0.5, 0.5 * 0.97), 1e-9);
        assertEquals(1.54, ProposalDocument.roundInsideGuardrail(1.5, 1.5 * 1.03), 1e-9);
        assertEquals(1.23, ProposalDocument.roundInsideGuardrail(1.2, 1.2 * 1.03), 1e-9);
        assertNull(ProposalDocument.roundInsideGuardrail(0.2, 0.2 * 1.03));
        assertNull(ProposalDocument.roundInsideGuardrail(0.2, 0.2 * 0.97));
        assertNull(ProposalDocument.roundInsideGuardrail(0.3, 0.3 * 1.03));
        assertNull(ProposalDocument.roundInsideGuardrail(Double.MAX_VALUE, Double.MAX_VALUE));
        assertNull(ProposalDocument.roundInsideGuardrail(100.0, Double.MAX_VALUE));
        assertNull(ProposalDocument.roundInsideGuardrail(Double.MIN_VALUE, Double.MIN_VALUE * 1.03));
        assertNull(ProposalDocument.roundInsideGuardrail(100.0, Double.POSITIVE_INFINITY));
        assertNull(ProposalDocument.roundInsideGuardrail(Double.NaN, 100.0));
        assertNull(ProposalDocument.roundInsideGuardrail(0.0, 1.0));
        assertNull(ProposalDocument.roundInsideGuardrail(1.0, -1.0));
    }

    @Test
    void fromAggregateSignedStaysInsideThreePercentForLowPriceItems() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-s3-paper-26.2-87",
                        1_700_000_000L,
                        0.5,
                        5,
                        500_000L,
                        100_000L,
                        10_000L,
                        1.0,
                        List.of(
                                new ProposalDocument.CatalogPrice("minecraft:cobblestone", 0.5, 1),
                                new ProposalDocument.CatalogPrice("minecraft:wheat", 1.5, 1),
                                new ProposalDocument.CatalogPrice("minecraft:dirt", 0.2, 1),
                                new ProposalDocument.CatalogPrice("minecraft:netherrack", 0.3, 1),
                                new ProposalDocument.CatalogPrice("minecraft:glass", 1.2, 1)),
                        "test",
                        List.of());
        assertTrue(ProposalSchemaValidator.validateDocument(doc).ok());
        for (ProposalDocument.PriceProposal p : doc.proposals()) {
            double delta = Math.abs(p.proposed() - p.current()) / p.current();
            assertTrue(delta <= 0.03 + 1e-9, p.targetId() + " exceeded 3%: " + delta);
        }
    }
}
