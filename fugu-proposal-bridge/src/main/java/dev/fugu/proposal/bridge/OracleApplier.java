package dev.fugu.proposal.bridge;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;
import org.bukkit.Bukkit;

/** Applies a verified proposal to PriceOracle (guardrail clamped only after bootstrap). */
final class OracleApplier {
    private OracleApplier() {}

    static PriceOracleService.ApplyResult apply(ProposalDocument doc, String actorNote) {
        PriceOracleService svc =
                Bukkit.getServer() == null
                        ? null
                        : Bukkit.getServicesManager().load(PriceOracleService.class);
        return apply(doc, actorNote, svc);
    }

    static PriceOracleService.ApplyResult apply(
            ProposalDocument doc, String actorNote, PriceOracleService svc) {
        ProposalSchemaValidator.Result schema = ProposalSchemaValidator.validateDocument(doc);
        if (!schema.ok()) {
            return PriceOracleService.ApplyResult.fail(schema.code(), schema.detail());
        }
        if (svc == null) {
            return PriceOracleService.ApplyResult.fail("NO_ORACLE", "PriceOracleService missing");
        }
        double maxDelta = ProposalSchemaValidator.effectiveMaxPriceDeltaRatio();
        List<PriceOracleService.PriceChange> changes = new ArrayList<>();
        for (ProposalDocument.PriceProposal p : doc.proposals()) {
            if (!"price".equals(p.targetType())) {
                return PriceOracleService.ApplyResult.fail("PROP_TYPE", p.targetType());
            }
            if (!Double.isFinite(p.current())
                    || !Double.isFinite(p.proposed())
                    || p.current() <= 0.0
                    || p.proposed() <= 0.0
                    || p.current() > ProposalSchemaValidator.MAX_PRICE
                    || p.proposed() > ProposalSchemaValidator.MAX_PRICE) {
                return PriceOracleService.ApplyResult.fail("BAD_NUM", p.targetId());
            }
            // Rebase onto live catalog so worker hard-coded anchors stay valid after seed/apply.
            Optional<PriceOracleService.Quote> liveQuote = svc.getQuote(p.targetId());
            if (liveQuote.isEmpty()) {
                return PriceOracleService.ApplyResult.fail("NO_QUOTE", p.targetId());
            }
            double live = liveQuote.get().price();
            if (!Double.isFinite(live) || live <= 0.0 || live > ProposalSchemaValidator.MAX_PRICE) {
                return PriceOracleService.ApplyResult.fail("BAD_LIVE", p.targetId());
            }
            double ratio = p.proposed() / p.current();
            if (!Double.isFinite(ratio) || ratio <= 0.0) {
                return PriceOracleService.ApplyResult.fail("BAD_NUM", p.targetId());
            }
            double candidate = live * ratio;
            double to;
            if (Double.isFinite(maxDelta)) {
                Double rounded = ProposalDocument.roundInsideGuardrail(live, candidate);
                if (rounded == null) {
                    continue;
                }
                to = rounded;
            } else {
                if (!Double.isFinite(candidate)
                        || candidate <= 0.0
                        || candidate > ProposalSchemaValidator.MAX_PRICE) {
                    continue;
                }
                to = ProposalDocument.round2(candidate);
                if (!Double.isFinite(to) || to <= 0.0 || Math.abs(to - live) < 1e-9) {
                    continue;
                }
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
        if (Bukkit.getServer() == null) {
            return;
        }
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

}
