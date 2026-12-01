package dev.fugu.proposal.bridge;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.logging.Logger;
import org.bukkit.Bukkit;

/** Applies a verified proposal to PriceOracle (guardrail clamped only after bootstrap). */
final class OracleApplier {
    private OracleApplier() {}

    static PriceOracleService.ApplyResult apply(ProposalDocument doc, String actorNote) {
        ProposalSchemaValidator.Result schema = ProposalSchemaValidator.validateDocument(doc);
        if (!schema.ok()) {
            return PriceOracleService.ApplyResult.fail(schema.code(), schema.detail());
        }
        Optional<PriceOracleService> oracle =
                Optional.ofNullable(Bukkit.getServicesManager().load(PriceOracleService.class));
        if (oracle.isEmpty()) {
            return PriceOracleService.ApplyResult.fail("NO_ORACLE", "PriceOracleService missing");
        }
        PriceOracleService svc = oracle.get();
        double maxDelta = ProposalSchemaValidator.effectiveMaxPriceDeltaRatio();
        List<PriceOracleService.PriceChange> changes = new ArrayList<>();
        for (ProposalDocument.PriceProposal p : doc.proposals()) {
            if (!"price".equals(p.targetType())) {
                return PriceOracleService.ApplyResult.fail("PROP_TYPE", p.targetType());
            }
            // Rebase onto live catalog so worker hard-coded anchors stay valid after seed/apply.
            java.util.Optional<PriceOracleService.Quote> liveQuote = svc.getQuote(p.targetId());
            if (liveQuote.isEmpty()) {
                return PriceOracleService.ApplyResult.fail("NO_QUOTE", p.targetId());
            }
            double live = liveQuote.get().price();
            OptionalDouble computed = computeNextPrice(live, p.current(), p.proposed(), maxDelta);
            if (computed.isEmpty()) {
                return PriceOracleService.ApplyResult.fail("INVALID_PRICE", p.targetId());
            }
            double to = computed.getAsDouble();
            if (Math.abs(to - live) < 1e-9) {
                continue;
            }
            changes.add(new PriceOracleService.PriceChange(p.targetId(), live, to));
        }
        if (changes.isEmpty()) {
            String reason =
                    doc.noChangeReason() == null || doc.noChangeReason().isBlank()
                            ? "no-price-change"
                            : doc.noChangeReason();
            return PriceOracleService.ApplyResult.ok(0, "NO_CHANGE:" + reason);
        }
        PriceOracleService.ApplyResult result =
                svc.apply(
                        new PriceOracleService.ApplyRequest(
                                doc.proposalId(),
                                doc.deploymentId(),
                                actorNote == null ? "bridge" : actorNote,
                                changes));
        if (result.ok()) {
            logPriceChanges(actorNote, doc.proposalId(), changes, result.catalogVersion());
        }
        return result;
    }

    /** Console-friendly: 「minecraft:diamond 100.0円 → 115.0円」. */
    static String formatYenLines(List<PriceOracleService.PriceChange> changes) {
        StringBuilder sb = new StringBuilder();
        for (PriceOracleService.PriceChange ch : changes) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(ch.targetId())
                    .append(' ')
                    .append(trimNum(ch.from()))
                    .append("円 → ")
                    .append(trimNum(ch.to()))
                    .append('円');
        }
        return sb.toString();
    }

    /** Parse Core detail `id:from->to;…` into yen lines (for messages that only have detail). */
    static String humanizeDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            return "";
        }
        if (detail.startsWith("NO_CHANGE:")) {
            return "変更なし（" + detail.substring("NO_CHANGE:".length()) + "）";
        }
        StringBuilder sb = new StringBuilder();
        for (String part : detail.split(";")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            int arrow = p.indexOf("->");
            int colon = p.lastIndexOf(':', arrow > 0 ? arrow : p.length());
            if (arrow < 0 || colon < 0) {
                if (sb.length() > 0) {
                    sb.append(" / ");
                }
                sb.append(p);
                continue;
            }
            String id = p.substring(0, colon);
            String from = p.substring(colon + 1, arrow);
            String to = p.substring(arrow + 2);
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(id).append(' ').append(from).append("円 → ").append(to).append('円');
        }
        return sb.toString();
    }

    private static void logPriceChanges(
            String actorNote,
            String proposalId,
            List<PriceOracleService.PriceChange> changes,
            long catalogVersion) {
        Logger log = Bukkit.getLogger();
        String actor = actorNote == null ? "bridge" : actorNote;
        String lines = formatYenLines(changes);
        log.info(
                "[FuguProposalBridge] 相場価格更新 v"
                        + catalogVersion
                        + " by="
                        + actor
                        + " proposalId="
                        + proposalId
                        + " — "
                        + lines);
    }

    private static String trimNum(double v) {
        if (Math.rint(v) == v) {
            return String.valueOf((long) v);
        }
        return String.valueOf(v);
    }

    static final double MAX_SAFE_PRICE = 1_000_000_000_000.0d;

    /**
     * Computes rebased & guardrailed target price with strict finite/overflow checks so
     * extreme values never saturate {@link Math#round(double)} to {@link Long#MAX_VALUE} (BUG-061).
     */
    static OptionalDouble computeNextPrice(
            double live, double current, double proposed, double maxDelta) {
        if (!Double.isFinite(live) || live <= 0.0 || live > MAX_SAFE_PRICE) {
            return OptionalDouble.empty();
        }
        if (!Double.isFinite(proposed) || proposed <= 0.0 || proposed > MAX_SAFE_PRICE) {
            return OptionalDouble.empty();
        }
        if (!Double.isFinite(current) || current < 0.0 || current > MAX_SAFE_PRICE) {
            return OptionalDouble.empty();
        }
        double ratio = current <= 0.0 ? 1.0 : (proposed / current);
        if (!Double.isFinite(ratio) || ratio <= 0.0) {
            return OptionalDouble.empty();
        }
        double raw = live * ratio;
        if (!Double.isFinite(raw) || raw <= 0.0 || raw > MAX_SAFE_PRICE) {
            return OptionalDouble.empty();
        }
        double to = round2(raw);
        if (!Double.isFinite(to) || to <= 0.0 || to > MAX_SAFE_PRICE) {
            return OptionalDouble.empty();
        }
        if (Double.isFinite(maxDelta)) {
            double max = live * (1.0 + maxDelta);
            double min = live * (1.0 - maxDelta);
            if (!Double.isFinite(max) || !Double.isFinite(min)) {
                return OptionalDouble.empty();
            }
            to = Math.min(max, Math.max(min, to));
            to = round2(to);
            if (!Double.isFinite(to) || to <= 0.0 || to > MAX_SAFE_PRICE) {
                return OptionalDouble.empty();
            }
        }
        return OptionalDouble.of(to);
    }

    private static double round2(double v) {
        if (!Double.isFinite(v) || Math.abs(v) > MAX_SAFE_PRICE) {
            return Double.NaN;
        }
        double scaled = v * 100.0;
        if (!Double.isFinite(scaled) || Math.abs(scaled) > Long.MAX_VALUE / 2.0) {
            return Double.NaN;
        }
        return Math.round(scaled) / 100.0;
    }
}
