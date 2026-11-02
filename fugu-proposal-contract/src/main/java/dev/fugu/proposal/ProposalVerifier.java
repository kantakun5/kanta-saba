package dev.fugu.proposal;

import java.time.Instant;
import java.util.Objects;

/** Deterministic Paper-side checks — no AI trust. */
public final class ProposalVerifier {
    /** Worker proposals are 1h; allow clock skew but never multi-day signatures. */
    public static final long MAX_TTL_SEC = 7_200L;
    public static final long MAX_FUTURE_SKEW_SEC = 300L;

    public record Result(boolean ok, String code, String detail) {
        static Result fail(String code, String detail) {
            return new Result(false, code, detail);
        }

        static Result success() {
            return new Result(true, "OK", "valid");
        }
    }

    private final String sharedSecret;
    private final String expectedDeploymentId;

    public ProposalVerifier(String sharedSecret, String expectedDeploymentId) {
        this.sharedSecret = Objects.requireNonNull(sharedSecret);
        this.expectedDeploymentId = Objects.requireNonNull(expectedDeploymentId);
    }

    public Result verify(ProposalDocument doc) {
        return verify(doc, Instant.now().getEpochSecond());
    }

    public Result verify(ProposalDocument doc, long nowEpochSec) {
        if (doc == null) {
            return Result.fail("NULL", "no document");
        }
        if (doc.schemaVersion() != ProposalDocument.SCHEMA_VERSION) {
            return Result.fail("SCHEMA", "unsupported schemaVersion=" + doc.schemaVersion());
        }
        if (doc.proposalId() == null || doc.proposalId().isBlank()) {
            return Result.fail("NO_ID", "proposalId missing");
        }
        if (!expectedDeploymentId.equals(doc.deploymentId())) {
            return Result.fail("BAD_DEPLOYMENT", "deployment mismatch");
        }
        if (nowEpochSec > doc.expiresEpochSec()) {
            return Result.fail("EXPIRED", "proposal expired");
        }
        if (doc.createdEpochSec() > nowEpochSec + MAX_FUTURE_SKEW_SEC) {
            return Result.fail("CREATED_FUTURE", "createdEpochSec is in the future");
        }
        long ttl = doc.expiresEpochSec() - doc.createdEpochSec();
        if (ttl <= 0 || ttl > MAX_TTL_SEC) {
            return Result.fail("TTL", "proposal ttl out of range: " + ttl);
        }
        if (containsForbidden(doc)) {
            return Result.fail("FORBIDDEN_CONTENT", "command/sql/url-like content rejected");
        }
        ProposalSchemaValidator.Result schema = ProposalSchemaValidator.validateDocument(doc);
        if (!schema.ok()) {
            return Result.fail(schema.code(), schema.detail());
        }
        if (!ProposalDocument.ProposalSigner.verify(doc, sharedSecret)) {
            return Result.fail("BAD_SIG", "hmac mismatch (forged or wrong secret)");
        }
        return Result.success();
    }

    private static boolean containsForbidden(ProposalDocument doc) {
        String blob =
                doc.analysisPeriod()
                        + " "
                        + doc.noChangeReason()
                        + " "
                        + String.join(" ", doc.warnings());
        for (ProposalDocument.PriceProposal p : doc.proposals()) {
            blob += " " + p.targetId() + " " + p.risk();
        }
        return ProposalSchemaValidator.containsForbidden(blob);
    }
}
