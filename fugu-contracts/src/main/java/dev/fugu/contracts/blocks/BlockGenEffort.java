package dev.fugu.contracts.blocks;

/**
 * BlockGen effort profile (B-267; B-268e redistributes medium/high/xhigh budgets).
 * Each level fixes the AI budget (retry-inclusive),
 * the inference timeout, the overall worker deadline and the request deadline,
 * and maps to a {@code gemini-helium-<effort>} model id. All values in milliseconds.
 */
public enum BlockGenEffort {
    LOW("low", 60_000L, 70_000L, 90_000L, 100_000L),
    MEDIUM("medium", 90_000L, 100_000L, 120_000L, 130_000L),
    HIGH("high", 300_000L, 310_000L, 330_000L, 340_000L),
    XHIGH("xhigh", 360_000L, 370_000L, 390_000L, 400_000L);

    private final String wireName;
    private final long aiBudgetMs;
    private final long inferenceTimeoutMs;
    private final long totalDeadlineMs;
    private final long requestDeadlineMs;

    BlockGenEffort(
            String wireName,
            long aiBudgetMs,
            long inferenceTimeoutMs,
            long totalDeadlineMs,
            long requestDeadlineMs) {
        this.wireName = wireName;
        this.aiBudgetMs = aiBudgetMs;
        this.inferenceTimeoutMs = inferenceTimeoutMs;
        this.totalDeadlineMs = totalDeadlineMs;
        this.requestDeadlineMs = requestDeadlineMs;
    }

    public String wireName() {
        return wireName;
    }

    public long aiBudgetMs() {
        return aiBudgetMs;
    }

    public long inferenceTimeoutMs() {
        return inferenceTimeoutMs;
    }

    public long totalDeadlineMs() {
        return totalDeadlineMs;
    }

    public long requestDeadlineMs() {
        return requestDeadlineMs;
    }

    public String modelId() {
        return "gemini-helium-" + wireName;
    }

    /**
     * Accepts only the exact lowercase wire names ({@code low}, {@code medium},
     * {@code high}, {@code xhigh}). Null, uppercase and unknown names are rejected
     * with a fixed message that never echoes the input.
     */
    public static BlockGenEffort fromWireName(String wireName) {
        for (BlockGenEffort effort : values()) {
            if (effort.wireName.equals(wireName)) {
                return effort;
            }
        }
        throw new IllegalArgumentException("unknown BlockGenEffort wire name");
    }

    /**
     * Returns the effort whose {@link #modelId()} exactly matches {@code model},
     * or {@code null} for null and any non-matching (including custom/non-helium) model.
     */
    public static BlockGenEffort inferFromModel(String model) {
        if (model == null) {
            return null;
        }
        for (BlockGenEffort effort : values()) {
            if (effort.modelId().equals(model)) {
                return effort;
            }
        }
        return null;
    }
}
