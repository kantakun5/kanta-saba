package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProposalSchemaValidatorTest {
    @Test
    void acceptsFixture() {
        ProposalDocument doc =
                ProposalDocument.fixtureSigned("secret", "deploy-s3-paper-26.2-87", 1_700_000_000L);
        assertTrue(ProposalSchemaValidator.validateDocument(doc).ok());
    }

    @Test
    void rejectsOverGuardrail() {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                ProposalSchemaValidator.bootstrapActive(),
                "±% guardrail off during bootstrap until 2026-08-12 02:00 JST");
        var obs = List.of(new ProposalDocument.Observation("gini", 0.5, 0.9));
        var props =
                List.of(
                        new ProposalDocument.PriceProposal(
                                "price", "minecraft:diamond", 100.0, 110.0, "low"));
        ProposalSchemaValidator.Result r =
                ProposalSchemaValidator.validate("live-day", obs, props, List.of(), "");
        assertFalse(r.ok());
        assertEquals("GUARDRAIL", r.code());
    }

    @Test
    void bootstrapAllowsLargeDelta() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                ProposalSchemaValidator.bootstrapActive(),
                "only meaningful during bootstrap");
        var obs = List.of(new ProposalDocument.Observation("gini", 0.5, 0.9));
        var props =
                List.of(
                        new ProposalDocument.PriceProposal(
                                "price", "minecraft:diamond", 100.0, 150.0, "high"));
        assertTrue(ProposalSchemaValidator.validate("live-day", obs, props, List.of(), "").ok());
    }

    @Test
    void rejectsForbiddenUrl() {
        var obs = List.of(new ProposalDocument.Observation("gini", 0.5, 0.9));
        ProposalSchemaValidator.Result r =
                ProposalSchemaValidator.validate(
                        "see https://evil.example", obs, List.of(), List.of(), "hold");
        assertEquals("FORBIDDEN", r.code());
    }

    @Test
    void fromAnalysisSignedVerifies() {
        var obs = List.of(new ProposalDocument.Observation("gini", 0.5, 0.9));
        var props =
                List.of(
                        new ProposalDocument.PriceProposal(
                                "price", "minecraft:iron_ingot", 10.0, 10.2, "low"));
        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        "secret",
                        "deploy-s3-paper-26.2-87",
                        1_700_000_000L,
                        "kimi-day",
                        obs,
                        props,
                        List.of("kimi"),
                        "");
        assertTrue(ProposalSchemaValidator.validateDocument(doc).ok());
        ProposalVerifier v = new ProposalVerifier("secret", "deploy-s3-paper-26.2-87");
        assertTrue(v.verify(doc, 1_700_000_000L).ok());
    }

    @Test
    void rejectsNonFiniteAndExtremePrices() {
        var obs = List.of(new ProposalDocument.Observation("gini", 0.5, 0.9));
        assertEquals(
                "PROP_NUM",
                ProposalSchemaValidator.validate(
                                "live-day",
                                obs,
                                List.of(
                                        new ProposalDocument.PriceProposal(
                                                "price",
                                                "minecraft:diamond",
                                                Double.POSITIVE_INFINITY,
                                                100.0,
                                                "low")),
                                List.of(),
                                "")
                        .code());
        assertEquals(
                "PROP_NUM",
                ProposalSchemaValidator.validate(
                                "live-day",
                                obs,
                                List.of(
                                        new ProposalDocument.PriceProposal(
                                                "price",
                                                "minecraft:diamond",
                                                100.0,
                                                Double.NaN,
                                                "low")),
                                List.of(),
                                "")
                        .code());
        assertEquals(
                "PROP_NUM",
                ProposalSchemaValidator.validate(
                                "live-day",
                                obs,
                                List.of(
                                        new ProposalDocument.PriceProposal(
                                                "price",
                                                "minecraft:diamond",
                                                Double.MAX_VALUE,
                                                Double.MAX_VALUE,
                                                "low")),
                                List.of(),
                                "")
                        .code());
        assertEquals(
                "PROP_NUM",
                ProposalSchemaValidator.validate(
                                "live-day",
                                obs,
                                List.of(
                                        new ProposalDocument.PriceProposal(
                                                "price",
                                                "minecraft:diamond",
                                                100.0,
                                                ProposalSchemaValidator.MAX_PRICE + 1.0,
                                                "low")),
                                List.of(),
                                "")
                        .code());
        assertEquals(
                "OBS_VALUE",
                ProposalSchemaValidator.validate(
                                "live-day",
                                List.of(
                                        new ProposalDocument.Observation(
                                                "gini", Double.POSITIVE_INFINITY, 0.9)),
                                List.of(),
                                List.of(),
                                "hold")
                        .code());
    }
}
