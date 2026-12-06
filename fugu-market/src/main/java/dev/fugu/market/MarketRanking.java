package dev.fugu.market;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Deterministic, read-only investor & top-shareholder ranking calculator.
 * Pure Java (no Bukkit runtime dependency) for direct unit testing.
 */
public final class MarketRanking {
    public record InvestorEntry(
            int rank,
            UUID player,
            long totalValuationMinor,
            long totalCostMinor,
            long totalPnlMinor,
            int positionCount,
            int topHolderCount) {}

    public record TopHolderEntry(
            String instrumentId,
            String instrumentName,
            UUID player,
            long valuationMinor,
            long costMinor,
            long basisMinor,
            long firstBoughtAtMs) {}

    public record Snapshot(
            List<InvestorEntry> investors,
            Map<String, TopHolderEntry> topHoldersByInstrument) {
        public Snapshot {
            investors = investors == null ? List.of() : List.copyOf(investors);
            topHoldersByInstrument =
                    topHoldersByInstrument == null ? Map.of() : Map.copyOf(topHoldersByInstrument);
        }

        public TopHolderEntry topHolderOf(String instrumentId) {
            if (instrumentId == null || instrumentId.isBlank()) {
                return null;
            }
            MarketCatalog.Def def = MarketCatalog.find(instrumentId);
            return def == null ? null : topHoldersByInstrument.get(def.id());
        }

        public boolean isTopHolder(String instrumentId, UUID player) {
            if (player == null) {
                return false;
            }
            TopHolderEntry top = topHolderOf(instrumentId);
            return top != null && player.equals(top.player());
        }

        public InvestorEntry investorOf(UUID player) {
            if (player == null) {
                return null;
            }
            for (InvestorEntry e : investors) {
                if (player.equals(e.player())) {
                    return e;
                }
            }
            return null;
        }
    }

    private static final class Accumulator {
        final UUID player;
        long totalValuationMinor;
        long totalCostMinor;
        int positionCount;
        int topHolderCount;

        Accumulator(UUID player) {
            this.player = player;
        }
    }

    private MarketRanking() {}

    /**
     * Computes a deterministic ranking snapshot across all open positions in {@code book}.
     * Top-shareholder crowns are awarded only on fictional companies and require at least
     * {@code rules.perkTier1Minor()} in conservative basis {@code min(cost, valuation)} to prevent
     * 1-coin squatting.
     */
    public static Snapshot compute(MarketBook book, MarketRules rules) {
        if (book == null || rules == null) {
            return new Snapshot(List.of(), Map.of());
        }
        long base = rules.baseUnitMinor();
        long minCrownBasis = Math.max(1L, rules.perkTier1Minor());

        Map<UUID, Accumulator> accByPlayer = new LinkedHashMap<>();
        Map<String, TopHolderEntry> bestByInstrument = new LinkedHashMap<>();

        for (MarketBook.Pos pos : book.positions.values()) {
            if (pos == null || pos.player == null || pos.unitsScaled <= 0L || pos.costMinor <= 0L) {
                continue;
            }
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            if (def == null) {
                continue;
            }
            MarketBook.Inst inst = book.instrument(def.id());
            long valuation =
                    (inst != null && inst.index > 0L)
                            ? MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index)
                            : pos.costMinor;
            long basis = Math.max(0L, Math.min(pos.costMinor, valuation));

            Accumulator acc = accByPlayer.computeIfAbsent(pos.player, Accumulator::new);
            acc.totalValuationMinor = safeAdd(acc.totalValuationMinor, valuation);
            acc.totalCostMinor = safeAdd(acc.totalCostMinor, pos.costMinor);
            acc.positionCount++;

            if (def.kind() == MarketCatalog.Kind.FICTION && basis >= minCrownBasis) {
                TopHolderEntry candidate =
                        new TopHolderEntry(
                                def.id(),
                                def.name(),
                                pos.player,
                                valuation,
                                pos.costMinor,
                                basis,
                                pos.firstBoughtAtMs);
                TopHolderEntry current = bestByInstrument.get(def.id());
                if (current == null || isBetterTopHolder(candidate, current)) {
                    bestByInstrument.put(def.id(), candidate);
                }
            }
        }

        for (TopHolderEntry crown : bestByInstrument.values()) {
            Accumulator acc = accByPlayer.get(crown.player());
            if (acc != null) {
                acc.topHolderCount++;
            }
        }

        List<Accumulator> sorted = new ArrayList<>(accByPlayer.values());
        sorted.sort(
                Comparator.comparingLong((Accumulator a) -> a.totalValuationMinor)
                        .reversed()
                        .thenComparing(Comparator.comparingLong((Accumulator a) -> a.totalCostMinor).reversed())
                        .thenComparing(a -> a.player.toString()));

        List<InvestorEntry> entries = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            Accumulator a = sorted.get(i);
            entries.add(
                    new InvestorEntry(
                            i + 1,
                            a.player,
                            a.totalValuationMinor,
                            a.totalCostMinor,
                            a.totalValuationMinor - a.totalCostMinor,
                            a.positionCount,
                            a.topHolderCount));
        }

        Map<String, TopHolderEntry> orderedCrowns = new LinkedHashMap<>();
        for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
            TopHolderEntry e = bestByInstrument.get(def.id());
            if (e != null) {
                orderedCrowns.put(def.id(), e);
            }
        }
        return new Snapshot(entries, orderedCrowns);
    }

    private static boolean isBetterTopHolder(TopHolderEntry cand, TopHolderEntry cur) {
        if (cand.valuationMinor() != cur.valuationMinor()) {
            return cand.valuationMinor() > cur.valuationMinor();
        }
        if (cand.costMinor() != cur.costMinor()) {
            return cand.costMinor() > cur.costMinor();
        }
        long cFirst = cand.firstBoughtAtMs() > 0L ? cand.firstBoughtAtMs() : Long.MAX_VALUE;
        long curFirst = cur.firstBoughtAtMs() > 0L ? cur.firstBoughtAtMs() : Long.MAX_VALUE;
        if (cFirst != curFirst) {
            return cFirst < curFirst;
        }
        return cand.player().toString().compareTo(cur.player().toString()) < 0;
    }

    private static long safeAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }
}
