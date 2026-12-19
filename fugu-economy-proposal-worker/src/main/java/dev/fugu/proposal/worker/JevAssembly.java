package dev.fugu.proposal.worker;

import dev.fugu.proposal.PriceTradeRules;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps Jev Score answers onto a signed proposal. Pure: no HTTP.
 *
 * <p>Score is an ordered rubric, not a free numeric range
 * (https://docs.typesafe.ai/primitives/score, https://docs.typesafe.ai/api). Seven levels stand
 * for -3% … +3% in 1% steps. The returned {@code score} is a probability-weighted index on 0..6
 * and may fall between levels; this class clamps it onto that index line and converts linearly:
 * {@code percent = -3 + score}.
 *
 * <p>Confidence is the official Score formula
 * (https://docs.typesafe.ai/confidence), computed from {@code probabilities}, not copied from the
 * response field.
 *
 * <p>When {@link TradeSignals} is present, a few-trades gate runs on that percent before the 0.25
 * hold, the confidence cut, rounding, and the top-12 ranking. A gated item is {@code few_trades}
 * and does not take a ranking slot. No signals (a v2 aggregate, no {@code itemFlows}) leaves the
 * percent alone.
 */
final class JevAssembly {
    static final int LEVELS = 7;
    static final double LOW_PERCENT = -3.0;
    static final double HIGH_PERCENT = 3.0;
    /** |percent| below this is left unchanged. 0.25 itself is a real move. */
    static final double HOLD_ABS_PERCENT = 0.25;
    /** Confidence at or above this is risk {@code low}. */
    static final double RISK_LOW_AT = 0.75;
    /** Confidence at or above this (and below {@link #RISK_LOW_AT}) is risk {@code medium}. */
    static final double RISK_MEDIUM_AT = 0.45;
    static final int MAX_PROPOSALS = 12;

    static final String[] CRITERIA =
            new String[] {
                "Cut the price by 3 percent",
                "Cut the price by 2 percent",
                "Cut the price by 1 percent",
                "Leave the price unchanged at 0 percent",
                "Raise the price by 1 percent",
                "Raise the price by 2 percent",
                "Raise the price by 3 percent"
            };

    static final String NO_CHANGE_REASON =
            "held: few trades, abs percent under 0.25, or confidence under 0.45";

    record ScoreAnswer(double score, double[] probabilities) {}

    /**
     * One catalog row from a diagnose pass. {@code hold} is {@code few_trades}, {@code
     * small_change}, {@code low_confidence}, {@code kept}, {@code cut_by_top12}, or {@code
     * rounded_noop}. {@code percent} is the move after the few-trades gate, so a heavy-held cut is
     * already clamped.
     */
    record Diagnosis(
            String id,
            double price,
            double score,
            double[] probabilities,
            double confidence,
            double percent,
            String hold) {}

    record Metrics(
            double gini,
            int playerCount,
            long totalSupplyMinor,
            long sourceVolumeMinor,
            long sinkVolumeMinor,
            double basketIndex) {}

    /**
     * Counts for one item. {@code held} is {@code players + bags + containers} and {@code holders}
     * is the holder count. Both are null when the aggregate has no {@code itemHoldings} array.
     */
    record ItemSignals(long trades, long buyQty, long sellQty, Long held, Long holders) {}

    /** Few-trades thresholds. {@code heavyCutMax} is a percent magnitude in {@code (0, 3]}. */
    record TradeGate(int minTrades, long minQty, long heavyHeld, int heavyHolders, double heavyCutMax) {
        static final TradeGate DEFAULT = new TradeGate(3, 16, 256, 2, 1.0);

        TradeGate {
            if (minTrades < 0) {
                throw new IllegalArgumentException("min-trades");
            }
            if (minQty < 0) {
                throw new IllegalArgumentException("min-qty");
            }
            if (heavyHeld < 0) {
                throw new IllegalArgumentException("heavy-held");
            }
            if (heavyHolders < 0) {
                throw new IllegalArgumentException("heavy-holders");
            }
            if (!Double.isFinite(heavyCutMax) || !(heavyCutMax > 0) || heavyCutMax > 3.0) {
                throw new IllegalArgumentException("heavy-cut-max");
            }
        }
    }

    /**
     * Per-item signals for one aggregate. Null means {@code itemFlows} is absent and the gate is
     * off. {@code holdingsKnown} is false when {@code itemHoldings} is absent, which turns off the
     * heavy-held price-cut exception even if a row carries holding counts.
     */
    record TradeSignals(boolean holdingsKnown, Map<String, ItemSignals> byId, TradeGate gate) {
        TradeSignals {
            if (byId == null || gate == null) {
                throw new IllegalArgumentException("signals");
            }
            byId = Map.copyOf(byId);
        }
    }

    private JevAssembly() {}

    /**
     * Official Score confidence. {@code m} is the lowest index when several levels tie for the
     * highest probability. Probabilities are normalized when they sum to within 0.02 of 1.
     */
    static double scoreConfidence(double[] probabilities) {
        if (probabilities == null || probabilities.length < 2) {
            throw new IllegalArgumentException("probabilities");
        }
        int n = probabilities.length;
        double sum = 0;
        for (double p : probabilities) {
            if (!Double.isFinite(p) || p < -1e-9) {
                throw new IllegalArgumentException("probability");
            }
            sum += p;
        }
        if (!(sum > 0) || Math.abs(sum - 1.0) > 0.02) {
            throw new IllegalArgumentException("probability sum");
        }
        int peak = 0;
        for (int i = 1; i < n; i++) {
            if (probabilities[i] > probabilities[peak]) {
                peak = i;
            }
        }
        double spread = 0;
        for (int i = 0; i < n; i++) {
            spread += (probabilities[i] / sum) * Math.abs(i - peak);
        }
        double even = 0;
        double mid = (n - 1) / 2.0;
        for (int i = 0; i < n; i++) {
            even += Math.abs(i - mid);
        }
        even /= n;
        if (!(even > 0)) {
            return 1.0;
        }
        double confidence = 1.0 - (spread / even);
        if (confidence < 0) {
            return 0;
        }
        if (confidence > 1) {
            return 1;
        }
        return confidence;
    }

    /** Clamp {@code score} onto 0..6, then map linearly onto -3%..+3%. */
    static double percentFromScore(double score) {
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("score");
        }
        double clamped = score;
        if (clamped < 0) {
            clamped = 0;
        } else if (clamped > LEVELS - 1) {
            clamped = LEVELS - 1;
        }
        return LOW_PERCENT + clamped * ((HIGH_PERCENT - LOW_PERCENT) / (LEVELS - 1));
    }

    /** {@code low}, {@code medium}, or null when the item must be left out. */
    static String riskFor(double confidence) {
        if (!Double.isFinite(confidence)) {
            throw new IllegalArgumentException("confidence");
        }
        if (confidence >= RISK_LOW_AT) {
            return "low";
        }
        if (confidence >= RISK_MEDIUM_AT) {
            return "medium";
        }
        return null;
    }

    static List<ProposalDocument.Observation> observations(Metrics metrics) {
        double imbalance =
                metrics.sinkVolumeMinor() <= 0
                        ? (metrics.sourceVolumeMinor() > 0 ? 99.0 : 0.0)
                        : (double) metrics.sourceVolumeMinor() / (double) metrics.sinkVolumeMinor();
        return List.of(
                new ProposalDocument.Observation("gini", round4(metrics.gini()), 0.85),
                new ProposalDocument.Observation("player_count", metrics.playerCount(), 1.0),
                new ProposalDocument.Observation(
                        "total_supply_minor", metrics.totalSupplyMinor(), 1.0),
                new ProposalDocument.Observation(
                        "source_volume_minor", metrics.sourceVolumeMinor(), 1.0),
                new ProposalDocument.Observation("sink_volume_minor", metrics.sinkVolumeMinor(), 1.0),
                new ProposalDocument.Observation("imbalance_ratio", round4(imbalance), 0.8),
                new ProposalDocument.Observation("basket_index", round4(metrics.basketIndex()), 0.7));
    }

    static ProposalDocument assemble(
            String secret,
            String deploymentId,
            long nowSec,
            String analysisPeriod,
            Metrics metrics,
            List<ProposalDocument.CatalogPrice> catalog,
            String model,
            Map<String, ScoreAnswer> answers) {
        return assemble(
                secret, deploymentId, nowSec, analysisPeriod, metrics, catalog, model, answers, null);
    }

    static ProposalDocument assemble(
            String secret,
            String deploymentId,
            long nowSec,
            String analysisPeriod,
            Metrics metrics,
            List<ProposalDocument.CatalogPrice> catalog,
            String model,
            Map<String, ScoreAnswer> answers,
            TradeSignals signals) {
        if (answers == null) {
            throw new IllegalArgumentException("answers");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model");
        }
        Map<String, ProposalDocument.CatalogPrice> byId = new LinkedHashMap<>();
        if (catalog != null) {
            for (ProposalDocument.CatalogPrice item : catalog) {
                if (item != null
                        && item.targetId() != null
                        && !item.targetId().isBlank()
                        && item.price() > 0
                        && Double.isFinite(item.price())) {
                    byId.putIfAbsent(item.targetId(), item);
                }
            }
        }
        List<Candidate> ranked = new ArrayList<>();
        for (Map.Entry<String, ProposalDocument.CatalogPrice> entry : byId.entrySet()) {
            ScoreAnswer answer = answers.get(entry.getKey());
            if (answer == null) {
                throw new IllegalArgumentException("missing answer " + entry.getKey());
            }
            if (answer.probabilities() == null || answer.probabilities().length != LEVELS) {
                throw new IllegalArgumentException("levels " + entry.getKey());
            }
            GatedPercent gated =
                    gate(entry.getKey(), entry.getValue().price(), percentFromScore(answer.score()), signals);
            if (holdBeforeConfidence(gated) != null) {
                continue;
            }
            double confidence = scoreConfidence(answer.probabilities());
            String risk = riskFor(confidence);
            if (risk == null) {
                continue;
            }
            Double proposed = priceAfter(entry.getValue().price(), gated.percent());
            if (proposed == null) {
                continue;
            }
            ranked.add(
                    new Candidate(
                            entry.getKey(),
                            entry.getValue().price(),
                            proposed,
                            gated.percent(),
                            confidence,
                            risk));
        }
        ranked.sort(
                Comparator.comparingDouble((Candidate c) -> Math.abs(c.percent))
                        .reversed()
                        .thenComparing(Comparator.comparingDouble((Candidate c) -> c.confidence).reversed())
                        .thenComparing(c -> c.targetId));
        if (ranked.size() > MAX_PROPOSALS) {
            ranked = new ArrayList<>(ranked.subList(0, MAX_PROPOSALS));
        }
        List<ProposalDocument.PriceProposal> proposals = new ArrayList<>();
        for (Candidate c : ranked) {
            proposals.add(
                    new ProposalDocument.PriceProposal(
                            "price", c.targetId, c.current, c.proposed, c.risk));
        }
        String noChange = proposals.isEmpty() ? NO_CHANGE_REASON : "";
        return ProposalDocument.fromAnalysisSigned(
                secret,
                deploymentId,
                nowSec,
                analysisPeriod,
                observations(metrics),
                proposals,
                List.of(model),
                noChange);
    }

    /**
     * Hold label for every priced catalog id. {@code few_trades} is decided before the other holds
     * so a gated item never reaches the top-12 ranking. The rest matches {@link #assemble}: a move
     * under {@link #HOLD_ABS_PERCENT} is {@code small_change} even when confidence is also low;
     * then confidence under {@link #RISK_MEDIUM_AT}; then a price that rounds back to the current
     * value; then the top {@link #MAX_PROPOSALS} survivors are {@code kept} and the rest {@code
     * cut_by_top12}. A heavy-held cut is clamped before those checks. Null {@code signals} leaves
     * every percent unchanged.
     */
    static List<Diagnosis> classify(
            List<ProposalDocument.CatalogPrice> catalog, Map<String, ScoreAnswer> answers) {
        return classify(catalog, answers, null);
    }

    static List<Diagnosis> classify(
            List<ProposalDocument.CatalogPrice> catalog,
            Map<String, ScoreAnswer> answers,
            TradeSignals signals) {
        if (answers == null) {
            throw new IllegalArgumentException("answers");
        }
        Map<String, ProposalDocument.CatalogPrice> byId = new LinkedHashMap<>();
        if (catalog != null) {
            for (ProposalDocument.CatalogPrice item : catalog) {
                if (item != null
                        && item.targetId() != null
                        && !item.targetId().isBlank()
                        && item.price() > 0
                        && Double.isFinite(item.price())) {
                    byId.putIfAbsent(item.targetId(), item);
                }
            }
        }
        List<Diagnosis> rows = new ArrayList<>();
        List<Integer> pending = new ArrayList<>();
        for (Map.Entry<String, ProposalDocument.CatalogPrice> entry : byId.entrySet()) {
            ScoreAnswer answer = answers.get(entry.getKey());
            if (answer == null) {
                throw new IllegalArgumentException("missing answer " + entry.getKey());
            }
            if (answer.probabilities() == null || answer.probabilities().length != LEVELS) {
                throw new IllegalArgumentException("levels " + entry.getKey());
            }
            GatedPercent gated =
                    gate(entry.getKey(), entry.getValue().price(), percentFromScore(answer.score()), signals);
            double confidence = scoreConfidence(answer.probabilities());
            String early = holdBeforeConfidence(gated);
            String hold;
            if (early != null) {
                hold = early;
            } else if (riskFor(confidence) == null) {
                hold = "low_confidence";
            } else if (priceAfter(entry.getValue().price(), gated.percent()) == null) {
                hold = "rounded_noop";
            } else {
                hold = null;
            }
            rows.add(
                    new Diagnosis(
                            entry.getKey(),
                            entry.getValue().price(),
                            answer.score(),
                            Arrays.copyOf(answer.probabilities(), LEVELS),
                            confidence,
                            gated.percent(),
                            hold));
            if (hold == null) {
                pending.add(rows.size() - 1);
            }
        }
        pending.sort(
                Comparator.comparingDouble((Integer i) -> Math.abs(rows.get(i).percent()))
                        .reversed()
                        .thenComparing(
                                Comparator.comparingDouble((Integer i) -> rows.get(i).confidence())
                                        .reversed())
                        .thenComparing(i -> rows.get(i).id()));
        for (int n = 0; n < pending.size(); n++) {
            int idx = pending.get(n);
            Diagnosis row = rows.get(idx);
            String hold = n < MAX_PROPOSALS ? "kept" : "cut_by_top12";
            rows.set(
                    idx,
                    new Diagnosis(
                            row.id(),
                            row.price(),
                            row.score(),
                            row.probabilities(),
                            row.confidence(),
                            row.percent(),
                            hold));
        }
        return List.copyOf(rows);
    }

    /**
     * Enough trades and quantity keep {@code percent}. Otherwise a negative percent with heavy
     * holdings is clamped to {@code -heavyCutMax} for common items only; every other move is
     * {@code few_trades}. A catalog price of at least {@link PriceTradeRules#RARE_PRICE} needs the
     * rare minimums and never uses the holdings cut. Null signals skips the gate.
     */
    private static GatedPercent gate(String id, double price, double percent, TradeSignals signals) {
        if (signals == null) {
            return new GatedPercent(percent, false);
        }
        ItemSignals row = signals.byId().get(id);
        long trades = row == null ? 0 : row.trades();
        long buyQty = row == null ? 0 : row.buyQty();
        long sellQty = row == null ? 0 : row.sellQty();
        TradeGate limits = signals.gate();
        int minTrades = PriceTradeRules.minTrades(price, limits.minTrades());
        long minQty = PriceTradeRules.minQty(price, limits.minQty());
        if (trades >= minTrades
                && SaturatingMath.saturatedAdd(buyQty, sellQty) >= minQty) {
            return new GatedPercent(percent, false);
        }
        if (!PriceTradeRules.rare(price) && percent < 0 && signals.holdingsKnown() && heavyHeld(row, limits)) {
            return new GatedPercent(Math.max(percent, -limits.heavyCutMax()), false);
        }
        return new GatedPercent(percent, true);
    }

    private static boolean heavyHeld(ItemSignals row, TradeGate limits) {
        long held = row == null || row.held() == null ? 0 : row.held();
        long holders = row == null || row.holders() == null ? 0 : row.holders();
        return held >= limits.heavyHeld() && holders >= limits.heavyHolders();
    }

    /** {@code few_trades} or {@code small_change}, or null when confidence and rounding still apply. */
    private static String holdBeforeConfidence(GatedPercent gated) {
        if (gated.fewTrades()) {
            return "few_trades";
        }
        if (Math.abs(gated.percent()) < HOLD_ABS_PERCENT) {
            return "small_change";
        }
        return null;
    }

    private record GatedPercent(double percent, boolean fewTrades) {}

    /**
     * Round to 0.01 and keep the move inside ±3%. Returns null when the rounded price does not
     * actually change.
     */
    static Double priceAfter(double current, double percent) {
        if (!(current > 0)
                || !Double.isFinite(current)
                || current > ProposalSchemaValidator.MAX_PRICE
                || !Double.isFinite(percent)) {
            return null;
        }
        double proposed = round2(current * (1.0 + percent / 100.0));
        double maxRatio = 0.03;
        if (Math.abs(proposed - current) / current > maxRatio + 1e-9) {
            double bound = percent >= 0 ? current * (1.0 + maxRatio) : current * (1.0 - maxRatio);
            if (percent >= 0) {
                proposed = Math.floor(bound * 100.0 + 1e-9) / 100.0;
            } else {
                proposed = Math.ceil(bound * 100.0 - 1e-9) / 100.0;
            }
        }
        if (!Double.isFinite(proposed)
                || !(proposed > 0)
                || proposed > ProposalSchemaValidator.MAX_PRICE
                || Math.abs(proposed - current) < 1e-9) {
            return null;
        }
        if (Math.abs(proposed - current) / current > maxRatio + 1e-9) {
            return null;
        }
        return proposed;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private record Candidate(
            String targetId,
            double current,
            double proposed,
            double percent,
            double confidence,
            String risk) {}
}
