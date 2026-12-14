package dev.fugu.companion.client.lounge;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable client snapshot decoded from {@code fugu:lounge_life_s2c} ({@code FLL1} v1).
 */
public record LifeGameSnapshot(
        boolean open,
        String installId,
        String title,
        String feltTheme,
        boolean owner,
        String course,
        int rateTier,
        long capMinor,
        boolean effectiveFree,
        String phase,
        long matchGeneration,
        long stateVersion,
        long turnSeq,
        int currentSeatIndex,
        int viewerSeatIndex,
        boolean viewerInConfirmedMatch,
        int revealedRoll,
        int spinElapsedTicks,
        int spinTotalTicks,
        long spinSeed,
        int turnSecondsRemaining,
        boolean fastBotMode,
        boolean canStart,
        boolean canSpin,
        boolean canPredictHighLow,
        long nextPredictTurnSeq,
        long playerBalanceMinor,
        String statusBanner,
        int statusBannerSeq,
        String lastEventKind,
        String lastEventSummary,
        long lastEventCashDelta,
        int boardRevision,
        boolean nodesIncluded,
        List<NodeView> nodes,
        List<SeatView> seats,
        List<OptionView> options,
        List<String> logs,
        List<String> movedPathNodeIds) {

    public static final LifeGameSnapshot EMPTY =
            new LifeGameSnapshot(
                    false,
                    "",
                    "",
                    "green",
                    false,
                    "SHORT_36",
                    0,
                    0L,
                    true,
                    "LOBBY",
                    0L,
                    0L,
                    0L,
                    -1,
                    -1,
                    false,
                    0,
                    0,
                    0,
                    0L,
                    0,
                    false,
                    false,
                    false,
                    false,
                    0L,
                    0L,
                    "",
                    0,
                    "",
                    "",
                    0L,
                    1,
                    false,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of());

    public LifeGameSnapshot {
        installId = nonNull(installId);
        title = nonNull(title);
        feltTheme = nonNull(feltTheme);
        course = nonNull(course);
        rateTier = clamp(rateTier, 0, 4);
        capMinor = Math.max(0L, capMinor);
        phase = nonNull(phase);
        currentSeatIndex = clamp(currentSeatIndex, -1, 5);
        viewerSeatIndex = clamp(viewerSeatIndex, -1, 5);
        revealedRoll = clamp(revealedRoll, 0, 10);
        spinElapsedTicks = Math.max(0, spinElapsedTicks);
        spinTotalTicks = Math.max(0, spinTotalTicks);
        turnSecondsRemaining = Math.max(0, turnSecondsRemaining);
        statusBanner = nonNull(statusBanner);
        lastEventKind = nonNull(lastEventKind);
        lastEventSummary = nonNull(lastEventSummary);
        boardRevision = Math.max(0, boardRevision);
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        seats = seats == null ? List.of() : List.copyOf(seats);
        options = options == null ? List.of() : List.copyOf(options);
        logs = copyNonNullStrings(logs);
        movedPathNodeIds = copyNonNullStrings(movedPathNodeIds);
    }

    public static LifeGameSnapshot empty() {
        return EMPTY;
    }

    /**
     * Returns a copy of this snapshot with {@code nodes} replaced by {@code cachedNodes},
     * preserving all other fields including {@link #nodesIncluded()}.
     */
    public LifeGameSnapshot withNodes(List<NodeView> cachedNodes) {
        return new LifeGameSnapshot(
                open,
                installId,
                title,
                feltTheme,
                owner,
                course,
                rateTier,
                capMinor,
                effectiveFree,
                phase,
                matchGeneration,
                stateVersion,
                turnSeq,
                currentSeatIndex,
                viewerSeatIndex,
                viewerInConfirmedMatch,
                revealedRoll,
                spinElapsedTicks,
                spinTotalTicks,
                spinSeed,
                turnSecondsRemaining,
                fastBotMode,
                canStart,
                canSpin,
                canPredictHighLow,
                nextPredictTurnSeq,
                playerBalanceMinor,
                statusBanner,
                statusBannerSeq,
                lastEventKind,
                lastEventSummary,
                lastEventCashDelta,
                boardRevision,
                nodesIncluded,
                cachedNodes == null ? List.of() : List.copyOf(cachedNodes),
                seats,
                options,
                logs,
                movedPathNodeIds);
    }

    public record NodeView(
            String id,
            float u,
            float v,
            String kind,
            String label,
            String tooltip,
            List<String> nextIds) {
        public NodeView {
            id = nonNull(id);
            u = clamp01(u);
            v = clamp01(v);
            kind = nonNull(kind);
            label = nonNull(label);
            tooltip = nonNull(tooltip);
            nextIds = copyNonNullStrings(nextIds);
        }
    }

    public record SeatView(
            int seatIndex,
            boolean occupied,
            boolean human,
            boolean bot,
            String personality,
            String name,
            String colorKey,
            boolean ready,
            boolean connected,
            boolean forfeited,
            boolean finished,
            int finishRank,
            String nodeId,
            long cash,
            int promissoryNotes,
            String jobId,
            String jobLabel,
            String jobRank,
            boolean hasPartner,
            int childrenCount,
            List<String> petNames,
            int pinCount,
            long assetsValue,
            long netWorth,
            long estimatedCoinDeltaMinor,
            long settledCoinDeltaMinor,
            boolean hasPrediction,
            boolean predictionHigh) {
        public SeatView {
            seatIndex = clamp(seatIndex, 0, 5);
            personality = nonNull(personality);
            name = nonNull(name);
            colorKey = nonNull(colorKey);
            finishRank = clamp(finishRank, 0, 6);
            nodeId = nonNull(nodeId);
            promissoryNotes = Math.max(0, promissoryNotes);
            jobId = nonNull(jobId);
            jobLabel = nonNull(jobLabel);
            jobRank = nonNull(jobRank);
            childrenCount = clamp(childrenCount, 0, 2);
            petNames = copyNonNullStrings(petNames);
            pinCount = clamp(pinCount, 1, 6);
        }
    }

    public record OptionView(
            int index,
            String id,
            String title,
            String subtitle,
            long costOrReward,
            boolean enabled) {
        public OptionView {
            index = Math.max(0, index);
            id = nonNull(id);
            title = nonNull(title);
            subtitle = nonNull(subtitle);
        }
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static List<String> copyNonNullStrings(List<String> src) {
        if (src == null || src.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(src.size());
        for (String item : src) {
            out.add(item == null ? "" : item);
        }
        return List.copyOf(out);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        float clamped = Math.max(0f, Math.min(1f, value));
        return clamped == 0f ? 0f : clamped;
    }
}
