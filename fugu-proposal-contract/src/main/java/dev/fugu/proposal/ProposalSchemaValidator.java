package dev.fugu.proposal;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Deterministic schema / guardrail checks for proposal analysis (S10-2). Used by worker before
 * signing and by Paper verifier after ingest.
 */
public final class ProposalSchemaValidator {
    public static final double MAX_PRICE_DELTA_RATIO = 0.03;
    /** Early-game: until 2026-08-12 02:00 JST, price ±% guardrail is off. */
    public static final Instant BOOTSTRAP_UNTIL = Instant.parse("2026-08-11T17:00:00Z");

    private static final int MAX_OBS = 24;
    private static final int MAX_PROPS = 12;
    private static final int MAX_WARNINGS = 16;
    private static final int MAX_TEXT = 200;
    private static final Pattern METRIC = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");
    private static final Pattern TARGET_ID = Pattern.compile("^[a-z0-9_.:\\-/]{1,96}$");

    public record Result(boolean ok, String code, String detail) {
        static Result fail(String code, String detail) {
            return new Result(false, code, detail);
        }

        static Result success() {
            return new Result(true, "OK", "valid");
        }
    }

    private ProposalSchemaValidator() {}

    public static boolean bootstrapActive() {
        return Instant.now().isBefore(BOOTSTRAP_UNTIL);
    }

    /** ∞ during bootstrap (no ±% cap); else D-047 3%. */
    public static double effectiveMaxPriceDeltaRatio() {
        return bootstrapActive() ? Double.POSITIVE_INFINITY : MAX_PRICE_DELTA_RATIO;
    }

    public static Result validateDocument(ProposalDocument doc) {
        if (doc == null) {
            return Result.fail("NULL", "no document");
        }
        if (doc.schemaVersion() != ProposalDocument.SCHEMA_VERSION) {
            return Result.fail("SCHEMA", "unsupported schemaVersion=" + doc.schemaVersion());
        }
        return validate(
                doc.analysisPeriod(),
                doc.observations(),
                doc.proposals(),
                doc.warnings(),
                doc.noChangeReason());
    }

    public static Result validate(
            String analysisPeriod,
            List<ProposalDocument.Observation> observations,
            List<ProposalDocument.PriceProposal> proposals,
            List<String> warnings,
            String noChangeReason) {
        if (analysisPeriod == null || analysisPeriod.isBlank() || analysisPeriod.length() > MAX_TEXT) {
            return Result.fail("PERIOD", "analysisPeriod missing or too long");
        }
        if (containsForbidden(analysisPeriod)) {
            return Result.fail("FORBIDDEN", "analysisPeriod");
        }
        String noChg = noChangeReason == null ? "" : noChangeReason;
        if (noChg.length() > MAX_TEXT) {
            return Result.fail("NOCHG", "noChangeReason too long");
        }
        if (containsForbidden(noChg)) {
            return Result.fail("FORBIDDEN", "noChangeReason");
        }
        if (observations == null || observations.isEmpty() || observations.size() > MAX_OBS) {
            return Result.fail("OBS", "observations size");
        }
        if (proposals == null || proposals.size() > MAX_PROPS) {
            return Result.fail("PROPS", "proposals size");
        }
        if (warnings == null || warnings.size() > MAX_WARNINGS) {
            return Result.fail("WARN", "warnings size");
        }
        if (proposals.isEmpty() && noChg.isBlank()) {
            return Result.fail("EMPTY", "need proposals or noChangeReason");
        }
        for (ProposalDocument.Observation o : observations) {
            Result r = validateObservation(o);
            if (!r.ok()) {
                return r;
            }
        }
        for (ProposalDocument.PriceProposal p : proposals) {
            Result r = validateProposal(p);
            if (!r.ok()) {
                return r;
            }
        }
        for (String w : warnings) {
            if (w == null || w.isBlank() || w.length() > MAX_TEXT) {
                return Result.fail("WARN", "bad warning");
            }
            if (containsForbidden(w)) {
                return Result.fail("FORBIDDEN", "warning");
            }
        }
        return Result.success();
    }

    private static Result validateObservation(ProposalDocument.Observation o) {
        if (o == null) {
            return Result.fail("OBS", "null");
        }
        if (o.metric() == null || !METRIC.matcher(o.metric()).matches()) {
            return Result.fail("OBS_METRIC", String.valueOf(o.metric()));
        }
        if (!Double.isFinite(o.value())) {
            return Result.fail("OBS_VALUE", o.metric());
        }
        if (!Double.isFinite(o.confidence()) || o.confidence() < 0.0 || o.confidence() > 1.0) {
            return Result.fail("OBS_CONF", o.metric());
        }
        return Result.success();
    }

    private static Result validateProposal(ProposalDocument.PriceProposal p) {
        if (p == null) {
            return Result.fail("PROP", "null");
        }
        if (!"price".equals(p.targetType())) {
            return Result.fail("PROP_TYPE", String.valueOf(p.targetType()));
        }
        if (p.targetId() == null || !TARGET_ID.matcher(p.targetId()).matches()) {
            return Result.fail("PROP_ID", String.valueOf(p.targetId()));
        }
        String risk = p.risk() == null ? "" : p.risk().toLowerCase(Locale.ROOT);
        if (!risk.equals("low") && !risk.equals("medium") && !risk.equals("high")) {
            return Result.fail("PROP_RISK", String.valueOf(p.risk()));
        }
        final double maxSafePrice = 1_000_000_000_000.0d;
        if (!Double.isFinite(p.current())
                || !Double.isFinite(p.proposed())
                || p.current() <= 0
                || p.current() > maxSafePrice) {
            return Result.fail("PROP_NUM", p.targetId());
        }
        if (p.proposed() <= 0 || p.proposed() > maxSafePrice) {
            return Result.fail("PROP_NUM", p.targetId() + " proposed out of range");
        }
        double ratio = p.proposed() / p.current();
        if (!Double.isFinite(ratio) || ratio <= 0.0 || ratio > maxSafePrice) {
            return Result.fail("PROP_NUM", p.targetId() + " ratio overflow");
        }
        double maxDelta = effectiveMaxPriceDeltaRatio();
        if (Double.isFinite(maxDelta)) {
            double delta = Math.abs(p.proposed() - p.current()) / p.current();
            if (!Double.isFinite(delta) || delta > maxDelta + 1e-9) {
                return Result.fail(
                        "GUARDRAIL", p.targetId() + " delta=" + delta + " > " + maxDelta);
            }
        }
        if (containsForbidden(p.targetId()) || containsForbidden(p.risk())) {
            return Result.fail("FORBIDDEN", p.targetId());
        }
        return Result.success();
    }

    static boolean containsForbidden(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("http://")
                || lower.contains("https://")
                || lower.contains(" drop ")
                || lower.contains("insert ")
                || lower.contains("delete ")
                || lower.contains(";/")
                || lower.contains("javascript:")
                || lower.contains("${");
    }
}
