package dev.fugu.discord.hub.summary;

/** Numbers the summary gate reads. Overrides replace the config until restart. */
public final class SummaryLimits {
    private final boolean configEnabled;
    private final int offlineMinutesConfig;
    private final int minMessagesConfig;
    private final int delaySeconds;
    private final long rateMs;
    private final long cacheMs;
    private final int maxInputChars;
    private volatile Integer offlineMinutesOverride;
    private volatile Integer minMessagesOverride;

    public SummaryLimits(
            boolean configEnabled,
            int offlineMinutesConfig,
            int minMessagesConfig,
            int delaySeconds,
            int rateMinutes,
            int cacheMinutes,
            int maxInputChars) {
        this.configEnabled = configEnabled;
        this.offlineMinutesConfig = Math.max(0, offlineMinutesConfig);
        this.minMessagesConfig = Math.max(0, minMessagesConfig);
        this.delaySeconds = Math.max(0, delaySeconds);
        this.rateMs = Math.max(0, rateMinutes) * 60_000L;
        this.cacheMs = Math.max(0, cacheMinutes) * 60_000L;
        this.maxInputChars = Math.max(200, maxInputChars);
    }

    public boolean configEnabled() {
        return configEnabled;
    }

    public int delaySeconds() {
        return delaySeconds;
    }

    public long rateMs() {
        return rateMs;
    }

    public long cacheMs() {
        return cacheMs;
    }

    public int maxInputChars() {
        return maxInputChars;
    }

    public int offlineMinutes() {
        Integer override = offlineMinutesOverride;
        return override == null ? offlineMinutesConfig : override;
    }

    public long offlineMs() {
        return offlineMinutes() * 60_000L;
    }

    public int minMessages() {
        Integer override = minMessagesOverride;
        return override == null ? minMessagesConfig : override;
    }

    public void setOfflineMinutes(int minutes) {
        offlineMinutesOverride = Math.max(0, minutes);
    }

    public void setMinMessages(int count) {
        minMessagesOverride = Math.max(0, count);
    }
}
