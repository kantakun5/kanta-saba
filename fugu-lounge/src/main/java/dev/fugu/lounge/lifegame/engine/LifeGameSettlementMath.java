package dev.fugu.lounge.lifegame.engine;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;

/**
 * B-235 Lane A1: pairwise symmetric clamped zero-sum settlement math.
 *
 * <p>Final asset:
 * A_i = cash + goalPrize + pins*15000 + propertyAppraisal
 *     + relicAppraisal * (abyssExplorer ? 1.5 : 1.0)   (floor via integer *3/2)
 *     - promissoryNotes*25000 - (forfeited ? 100000 : 0)</p>
 *
 * <p>Per unordered human pair (i&lt;j), computed exactly once with BigInteger:
 * d_ij = clamp(roundSym(rMinor*(A_i-A_j)/(1000*|H|)), -M, +M),
 * M = capMinor / (|H|-1) (floor). roundSym = sign * floor(|x| + 0.5).
 * net_i = sum_j d_ij; payout_i = effectiveCap + net_i.</p>
 *
 * <p>If |H| &lt;= 1 or tier is FREE, effectiveCap = 0 and every net is 0.</p>
 */
public final class LifeGameSettlementMath {

    public static final long PIN_VALUE = 15_000L;
    public static final long NOTE_REPAYMENT = 25_000L;
    public static final long FORFEIT_DEDUCTION = 100_000L;
    public static final long GOAL_PREDICTION_REWARD = 5_000L;

    private LifeGameSettlementMath() {
    }

    /** Component inputs for one seat. All money values are board dollars. */
    public record ParticipantInput(
            int seatIndex,
            boolean human,
            long cash,
            long goalPrize,
            int pinCount,
            long propertyAppraisal,
            long relicAppraisal,
            int promissoryNotes,
            boolean forfeited,
            boolean abyssExplorer) {

        public ParticipantInput withFinalAssetOnly(long finalAsset) {
            return new ParticipantInput(seatIndex, human, finalAsset, 0L, 0, 0L, 0L, 0, false, false);
        }
    }

    public record ParticipantResult(
            int seatIndex,
            boolean human,
            long finalAsset,
            long netMinor,
            long payoutMinor) {
    }

    /** Amount transferred to one winner from one loser's captured hold. */
    public record WinnerSlice(int winnerSeatIndex, long amountMinor) {
    }

    /**
     * Funding plan for one loser: the full hold is captured; the loser's own
     * payout is refunded after capture and the remainder is sliced to winners.
     * Invariant: refundMinor + sum(slices) == capturedMinor (== effectiveCap).
     */
    public record LoserFunding(
            int seatIndex,
            long capturedMinor,
            long refundMinor,
            long distributableMinor,
            List<WinnerSlice> slices) {

        public LoserFunding {
            slices = List.copyOf(slices);
        }

        public long sliceSum() {
            long s = 0L;
            for (WinnerSlice w : slices) {
                s += w.amountMinor();
            }
            return s;
        }
    }

    public record SettlementPlan(
            RateTier tier,
            long effectiveCapMinor,
            long perPairCapMinor,
            List<ParticipantResult> results,
            List<LoserFunding> loserFunding) {

        public SettlementPlan {
            results = List.copyOf(results);
            loserFunding = List.copyOf(loserFunding);
        }

        public ParticipantResult resultFor(int seatIndex) {
            for (ParticipantResult r : results) {
                if (r.seatIndex() == seatIndex) {
                    return r;
                }
            }
            return null;
        }

        public long totalNetMinor() {
            long s = 0L;
            for (ParticipantResult r : results) {
                s += r.netMinor();
            }
            return s;
        }
    }

    /**
     * Computes A_i from components with BigInteger intermediates, then
     * converts exactly. Game-scale values always fit in a long; extreme test
     * inputs (Long.MAX_VALUE/4 scale) also fit for every component sum used.
     */
    public static long computeFinalAsset(long cash, long goalPrize, int pinCount,
                                         long propertyAppraisal, long relicAppraisal,
                                         int promissoryNotes, boolean forfeited,
                                         boolean abyssExplorer) {
        BigInteger a = BigInteger.valueOf(cash).add(BigInteger.valueOf(goalPrize));
        a = a.add(BigInteger.valueOf(PIN_VALUE).multiply(BigInteger.valueOf(pinCount)));
        a = a.add(BigInteger.valueOf(propertyAppraisal));
        BigInteger relic = BigInteger.valueOf(relicAppraisal);
        if (abyssExplorer) {
            // 1.5x, floor for positive values (relic appraisals are >= 0)
            relic = relic.multiply(BigInteger.valueOf(3L)).divide(BigInteger.valueOf(2L));
        }
        a = a.add(relic);
        a = a.subtract(BigInteger.valueOf(NOTE_REPAYMENT).multiply(BigInteger.valueOf(promissoryNotes)));
        if (forfeited) {
            a = a.subtract(BigInteger.valueOf(FORFEIT_DEDUCTION));
        }
        return a.longValueExact();
    }

    public static long finalAssetOf(ParticipantInput in) {
        Objects.requireNonNull(in, "in");
        return computeFinalAsset(in.cash(), in.goalPrize(), in.pinCount(), in.propertyAppraisal(),
                in.relicAppraisal(), in.promissoryNotes(), in.forfeited(), in.abyssExplorer());
    }

    /** sign(x) * floor(|x| + 0.5) computed exactly: numerator / denominator, denominator &gt; 0. */
    static BigInteger roundSymDiv(BigInteger numerator, BigInteger denominator) {
        int sign = numerator.signum();
        if (sign == 0) {
            return BigInteger.ZERO;
        }
        BigInteger abs = numerator.abs();
        BigInteger q = abs.divide(denominator);
        BigInteger r = abs.remainder(denominator);
        if (r.shiftLeft(1).compareTo(denominator) >= 0) {
            q = q.add(BigInteger.ONE);
        }
        return sign < 0 ? q.negate() : q;
    }

    static long clampTo(BigInteger v, long lo, long hi) {
        BigInteger loB = BigInteger.valueOf(lo);
        BigInteger hiB = BigInteger.valueOf(hi);
        BigInteger c = v.compareTo(loB) < 0 ? loB : (v.compareTo(hiB) > 0 ? hiB : v);
        return c.longValueExact();
    }

    /**
     * Builds the full settlement plan. Bots are carried through with net 0 /
     * payout 0 and never enter the human set H.
     */
    public static SettlementPlan plan(List<ParticipantInput> participants, RateTier tier) {
        Objects.requireNonNull(participants, "participants");
        Objects.requireNonNull(tier, "tier");
        int n = participants.size();

        long[] assets = new long[n];
        List<Integer> humans = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ParticipantInput p = participants.get(i);
            assets[i] = finalAssetOf(p);
            if (p.human()) {
                humans.add(i);
            }
        }
        int h = humans.size();
        boolean forcedFree = h <= 1 || tier == RateTier.FREE || tier.capMinor() == 0L;
        long effectiveCap = forcedFree ? 0L : tier.capMinor();
        long perPairCap = forcedFree ? 0L : effectiveCap / (h - 1L);

        long[] net = new long[n];
        if (!forcedFree) {
            BigInteger denom = BigInteger.valueOf(1000L * h);
            BigInteger rMinor = BigInteger.valueOf(tier.rMinor());
            for (int a = 0; a < h; a++) {
                for (int b = a + 1; b < h; b++) {
                    int i = humans.get(a);
                    int j = humans.get(b);
                    BigInteger diff = BigInteger.valueOf(assets[i]).subtract(BigInteger.valueOf(assets[j]));
                    BigInteger num = rMinor.multiply(diff);
                    long d = clampTo(roundSymDiv(num, denom), -perPairCap, perPairCap);
                    net[i] += d;
                    net[j] -= d;
                }
            }
        }

        List<ParticipantResult> results = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ParticipantInput p = participants.get(i);
            long netI = p.human() ? net[i] : 0L;
            long payout = p.human() ? effectiveCap + netI : 0L;
            results.add(new ParticipantResult(p.seatIndex(), p.human(), assets[i], netI, payout));
        }

        // Winner slices per loser: proportional to winner net, largest-remainder
        // rounding by seat order so the slice sum equals -netLoser exactly.
        List<Integer> winners = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (participants.get(i).human() && net[i] > 0L) {
                winners.add(i);
            }
        }
        List<LoserFunding> funding = new ArrayList<>();
        if (!forcedFree) {
            // Two-pointer water-filling: loser supply (-net) is matched against
            // winner demand (+net) in seat order. This guarantees, identically,
            // refund + sum(slices) == captured == effectiveCap per loser AND
            // sum over losers of slice(loser -> winner) == net[winner] per winner.
            // No multiplication is used, so overflow is impossible.
            long[] remNeed = new long[winners.size()];
            for (int w = 0; w < winners.size(); w++) {
                remNeed[w] = net[winners.get(w)];
            }
            int wIdx = 0;
            for (int i = 0; i < n; i++) {
                if (!participants.get(i).human() || net[i] >= 0L) {
                    continue;
                }
                int loserSeat = participants.get(i).seatIndex();
                long captured = effectiveCap;
                long refund = effectiveCap + net[i];
                long distributable = -net[i];
                List<WinnerSlice> slices = new ArrayList<>();
                long remSupply = distributable;
                while (remSupply > 0L && wIdx < winners.size()) {
                    long take = Math.min(remSupply, remNeed[wIdx]);
                    if (take > 0L) {
                        slices.add(new WinnerSlice(participants.get(winners.get(wIdx)).seatIndex(), take));
                        remNeed[wIdx] -= take;
                        remSupply -= take;
                    }
                    if (remNeed[wIdx] == 0L) {
                        wIdx++;
                    }
                }
                funding.add(new LoserFunding(loserSeat, captured, refund, distributable, slices));
            }
        }
        return new SettlementPlan(tier, effectiveCap, perPairCap, results, funding);
    }

    /** Convenience overload using precomputed final assets (dollars). */
    public static SettlementPlan planFromFinalAssets(List<Long> finalAssetsDollars,
                                                     List<Boolean> humans,
                                                     RateTier tier) {
        Objects.requireNonNull(finalAssetsDollars, "finalAssetsDollars");
        Objects.requireNonNull(humans, "humans");
        if (finalAssetsDollars.size() != humans.size()) {
            throw new IllegalArgumentException("size mismatch");
        }
        List<ParticipantInput> inputs = new ArrayList<>();
        for (int i = 0; i < finalAssetsDollars.size(); i++) {
            inputs.add(new ParticipantInput(i, humans.get(i), finalAssetsDollars.get(i), 0L, 0,
                    0L, 0L, 0, false, false));
        }
        return plan(inputs, tier);
    }

    public static List<ParticipantInput> fromSeats(List<SeatState> seats) {
        List<ParticipantInput> out = new ArrayList<>();
        for (SeatState s : seats) {
            if (s == null) {
                continue;
            }
            out.add(new ParticipantInput(s.seatIndex(), s.human(), s.cash(), s.goalPrize(),
                    s.totalPins(), s.propertyAppraisal(), s.relicAppraisal(), s.promissoryNotes(),
                    s.forfeited(), s.job() == JobType.ABYSS_RAID_EXPLORER));
        }
        return out;
    }
}
