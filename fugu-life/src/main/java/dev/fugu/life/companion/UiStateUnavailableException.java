package dev.fugu.life.companion;

/**
 * Thrown by {@code encodeStatePages} when the player has no daily quest set
 * for today and verification-fixture seeding is disabled. The UI state is
 * never fabricated in this case: callers must surface
 * 「UI 状態未提供（依頼カタログ未設定）」 instead of a STATE_PAGE.
 * {@code handleC2S(SyncStateRequest)} maps this condition to
 * {@code ACTION_RESULT(REJECTED, "UI_STATE_NOT_AVAILABLE", latestVersion)}.
 */
public final class UiStateUnavailableException extends IllegalStateException {

    public static final String REASON_CODE = "UI_STATE_NOT_AVAILABLE";

    private final long latestVersion;

    public UiStateUnavailableException(String playerUuid, String dayKey, long latestVersion) {
        super(REASON_CODE + ": UI 状態未提供（依頼カタログ未設定） player=" + playerUuid
                + " dayKey=" + dayKey);
        this.latestVersion = latestVersion;
    }

    public String reasonCode() {
        return REASON_CODE;
    }

    public long latestVersion() {
        return latestVersion;
    }
}
