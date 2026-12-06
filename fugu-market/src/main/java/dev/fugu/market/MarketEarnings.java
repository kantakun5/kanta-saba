package dev.fugu.market;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java Earnings Season state machine and outcome calculator for the 8 fictional stocks.
 * Two-phase flow: PREVIEW (market consensus hint + NEWS) -> ANNOUNCED (move + optional special dividend).
 */
public final class MarketEarnings {
    public enum Outlook {
        BULLISH("強気観測", "業績好調の兆し"),
        STEADY("堅調観測", "おおむね計画通り"),
        CAUTIOUS("慎重観測", "コスト増の懸念");

        private final String label;
        private final String note;

        Outlook(String label, String note) {
            this.label = label;
            this.note = note;
        }

        public String label() {
            return label;
        }

        public String note() {
            return note;
        }

        public static Outlook parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return Outlook.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    public enum Grade {
        BEAT_BIG("上方修正・大好決算", 420, 680, 40, true),
        BEAT("好決算・増収増益", 150, 300, 20, false),
        INLINE("計画通り・出尽くし", -110, 50, 0, false),
        MISS("下方修正・減益", -600, -320, 0, true);

        private final String label;
        private final int minBps;
        private final int maxBps;
        private final int specialDividendBps;
        private final boolean highSeverity;

        Grade(String label, int minBps, int maxBps, int specialDividendBps, boolean highSeverity) {
            this.label = label;
            this.minBps = minBps;
            this.maxBps = maxBps;
            this.specialDividendBps = specialDividendBps;
            this.highSeverity = highSeverity;
        }

        public String label() {
            return label;
        }

        public int minBps() {
            return minBps;
        }

        public int maxBps() {
            return maxBps;
        }

        public int specialDividendBps() {
            return specialDividendBps;
        }

        public boolean highSeverity() {
            return highSeverity;
        }

        public static Grade parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return Grade.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    public enum OutcomeKind {
        NONE,
        PREVIEW_STARTED,
        ANNOUNCED
    }

    /** Mutable persisted earnings schedule state stored inside {@link MarketBook} and SQLite {@code meta}. */
    public static final class State {
        public long cycleId;
        public int ticksUntilNextPreview = -1;
        public int nextCompanyCursor;
        public String previewInstrument = "";
        public Outlook previewOutlook;
        public int previewTicksLeft;

        public boolean hasActivePreview() {
            return previewInstrument != null && !previewInstrument.isBlank() && previewTicksLeft > 0;
        }

        public void clearPreview() {
            previewInstrument = "";
            previewOutlook = null;
            previewTicksLeft = 0;
        }
    }

    public record StepOutcome(
            OutcomeKind kind,
            long cycleId,
            String instrument,
            Outlook outlook,
            Grade grade,
            int requestedDeltaBps,
            int actualDeltaBps,
            long prevIndex,
            long newIndex,
            boolean bandHalted,
            int specialDividendBps,
            long specialDividendCapMinor,
            int previewTicksLeft,
            String headline,
            String detail) {
        public static final StepOutcome NONE =
                new StepOutcome(OutcomeKind.NONE, 0L, "", null, null, 0, 0, 0L, 0L, false, 0, 0L, 0, "", "");
    }

    public record HistoryRecord(
            long id,
            long cycleId,
            String instrument,
            Outlook outlook,
            Grade grade,
            int deltaBps,
            int specialDividendBps,
            int specialDividendPlayers,
            long specialDividendMinor,
            String headline,
            String detail,
            long announcedAtMs) {}

    private MarketEarnings() {}

    /** Stable dividend key prefix {@code yyyy-MM-dd#E-<cycleId>-<inst>} isolated from daily dividends. */
    public static String specialDividendDayKey(String dayKey, long cycleId, String instrumentId) {
        String d = (dayKey == null || dayKey.isBlank()) ? "1970-01-01" : dayKey;
        return d + "#E-" + cycleId + "-" + (instrumentId == null ? "" : instrumentId);
    }

    public static boolean isEarningsDividendKey(String dividendDayKey) {
        return dividendDayKey != null && dividendDayKey.contains("#E-");
    }

    public static int initialWaitTicks(MarketRules rules) {
        int interval = Math.max(4, rules.earningsIntervalTicks());
        int lead = Math.max(1, Math.min(interval - 1, rules.earningsPreviewLeadTicks()));
        return Math.max(1, interval - lead);
    }

    public static String nextScheduledInstrument(State state) {
        List<MarketCatalog.Def> stocks = MarketCatalog.fictionDefs();
        if (stocks.isEmpty()) {
            return "FUGU";
        }
        int idx = Math.floorMod(state == null ? 0 : state.nextCompanyCursor, stocks.size());
        return stocks.get(idx).id();
    }

    /**
     * Picks a pre-earnings outlook using regime + recent day move + mild randomness.
     * Intentionally non-deterministic enough that consensus is an exciting signal, not a guaranteed arbitrage.
     */
    public static Outlook selectOutlook(MarketBook.Inst inst, MarketRegime regime, MarketRandom random) {
        int score = 0;
        if (regime == MarketRegime.BULL) {
            score += 18;
        } else if (regime == MarketRegime.BEAR) {
            score -= 18;
        }
        if (inst != null && inst.index > 0L && inst.dayOpen > 0L) {
            long dayMoveBps = ((inst.index - inst.dayOpen) * 10_000L) / inst.dayOpen;
            if (dayMoveBps >= 120L) {
                score += 15;
            } else if (dayMoveBps <= -120L) {
                score -= 15;
            }
        }
        int roll = random == null ? 0 : random.nextSigned(40);
        int total = score + roll;
        if (total >= 14) {
            return Outlook.BULLISH;
        }
        if (total <= -14) {
            return Outlook.CAUTIOUS;
        }
        return Outlook.STEADY;
    }

    /**
     * Returns exact integer percentage weights [BEAT_BIG, BEAT, INLINE, MISS] summing to 100.
     * Calibrated so preview sniping has strictly negative expected value after round-trip fees (100 bps)
     * across every (Outlook, MarketRegime) pair, while keeping high-drama earnings surprises.
     */
    static int[] gradeWeights(Outlook outlook, MarketRegime regime) {
        Outlook eff = outlook == null ? Outlook.STEADY : outlook;
        int pBig;
        int pBeat;
        int pInline;
        switch (eff) {
            case BULLISH -> {
                pBig = 14;
                pBeat = 34;
                pInline = 26;
            }
            case STEADY -> {
                pBig = 10;
                pBeat = 30;
                pInline = 34;
            }
            case CAUTIOUS -> {
                pBig = 12;
                pBeat = 22;
                pInline = 28;
            }
            default -> {
                pBig = 10;
                pBeat = 30;
                pInline = 34;
            }
        }
        if (regime == MarketRegime.BULL) {
            pBig = Math.min(20, pBig + 2);
            pBeat = Math.min(40, pBeat + 2);
            pInline = Math.max(15, pInline - 1);
        } else if (regime == MarketRegime.BEAR) {
            pBig = Math.max(4, pBig - 2);
            pBeat = Math.max(10, pBeat - 2);
        }
        int pMiss = Math.max(0, 100 - pBig - pBeat - pInline);
        return new int[] {pBig, pBeat, pInline, pMiss};
    }

    /** Theoretical expected price move (bps) before fees for a given preview outlook & regime. */
    public static double theoreticalExpectedDeltaBps(Outlook outlook, MarketRegime regime) {
        int[] w = gradeWeights(outlook, regime);
        Grade[] grades = {Grade.BEAT_BIG, Grade.BEAT, Grade.INLINE, Grade.MISS};
        double ev = 0.0;
        for (int i = 0; i < grades.length; i++) {
            double mid = (grades[i].minBps() + grades[i].maxBps()) / 2.0;
            ev += (w[i] / 100.0) * mid;
        }
        return ev;
    }

    /**
     * Rolls an earnings grade with realistic surprise & sell-the-news risk so preview trading
     * never yields positive expected value after round-trip trading fees.
     */
    public static Grade rollGrade(Outlook outlook, MarketRegime regime, MarketRandom random) {
        int[] w = gradeWeights(outlook, regime);
        int r = random == null ? 50 : Math.floorMod(random.nextSigned(10_000), 100);
        if (r < w[0]) {
            return Grade.BEAT_BIG;
        }
        if (r < w[0] + w[1]) {
            return Grade.BEAT;
        }
        if (r < w[0] + w[1] + w[2]) {
            return Grade.INLINE;
        }
        return Grade.MISS;
    }

    public static int rollDeltaBps(Grade grade, MarketRandom random) {
        Grade g = grade == null ? Grade.INLINE : grade;
        int span = g.maxBps() - g.minBps();
        if (span <= 0) {
            return g.minBps();
        }
        int offset = random == null ? span / 2 : Math.floorMod(random.nextSigned(10_000), span + 1);
        return g.minBps() + offset;
    }

    public static long effectiveSpecialDividendCap(Grade grade, MarketRules rules) {
        if (grade == null || grade.specialDividendBps() <= 0 || rules == null) {
            return 0L;
        }
        long configuredCap = rules.earningsBonusCapMinor();
        if (configuredCap <= 0L) {
            return 0L;
        }
        return grade == Grade.BEAT_BIG ? configuredCap : (configuredCap * 2L) / 3L;
    }

    public static String previewHeadline(String companyName, Outlook outlook) {
        Outlook o = outlook == null ? Outlook.STEADY : outlook;
        return companyName + "がまもなく決算発表（" + o.label() + "）";
    }

    public static String previewDetail(Outlook outlook, int ticksLeft) {
        Outlook o = outlook == null ? Outlook.STEADY : outlook;
        return o.note() + " / あと " + Math.max(1, ticksLeft) + " tick で決算確定（サプライズあり）";
    }

    public static String announceHeadline(String companyName, Grade grade, String pctLabel) {
        Grade g = grade == null ? Grade.INLINE : grade;
        return companyName + " 決算発表: " + g.label() + "（" + pctLabel + "）";
    }

    public static String announceDetail(Outlook outlook, Grade grade, long newUnitMinor) {
        Outlook o = outlook == null ? Outlook.STEADY : outlook;
        Grade g = grade == null ? Grade.INLINE : grade;
        String divPart =
                g.specialDividendBps() > 0
                        ? String.format(Locale.US, " / 特別配当 %.2f%%", g.specialDividendBps() / 100.0)
                        : "";
        return "事前 " + o.label() + " / 現在値 " + MarketMath.formatMinor(newUnitMinor) + divPart;
    }
}
