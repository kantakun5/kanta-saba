package dev.fugu.companion.fabric.client.quickaction;

/**
 * Pure mapping of quick-action {@code RESULT} codes (B-239 §3-6) to short
 * player-facing feedback. Codes mirror the wire contract:
 * 0 EXECUTED, 1 UNAVAILABLE, 2 TOO_FAR, 3 BLOCKED, 4 COMBAT, 5 RESTRICTED, 6 EXPIRED.
 */
public final class QuickActionFeedback {

    public static final int RESULT_EXECUTED = 0;
    public static final int RESULT_UNAVAILABLE = 1;
    public static final int RESULT_TOO_FAR = 2;
    public static final int RESULT_BLOCKED = 3;
    public static final int RESULT_COMBAT = 4;
    public static final int RESULT_RESTRICTED = 5;
    public static final int RESULT_EXPIRED = 6;

    /** Capability bits (B-239 §3-2): 0 chinchiro, 1 cointoss, 2 trade, 3 pay, 4 party invite. */
    public static final int CAP_CHINCHIRO = 1 << 0;
    public static final int CAP_COINTOSS = 1 << 1;
    public static final int CAP_TRADE = 1 << 2;
    public static final int CAP_PAY = 1 << 3;
    public static final int CAP_PARTY_INVITE = 1 << 4;

    public static final int ACTION_CHINCHIRO = 0;
    public static final int ACTION_COINTOSS = 1;
    public static final int ACTION_TRADE = 2;
    public static final int ACTION_PAY = 3;
    public static final int ACTION_PARTY_INVITE = 4;

    private QuickActionFeedback() {}

    public static boolean isSuccess(int resultCode) {
        return resultCode == RESULT_EXECUTED;
    }

    public static boolean hasCapability(int capabilities, int capabilityBit) {
        return (capabilities & capabilityBit) != 0;
    }

    public static String messageFor(int resultCode) {
        return switch (resultCode) {
            case RESULT_EXECUTED -> "申し込みを送信しました";
            case RESULT_UNAVAILABLE -> "相手が見つかりませんでした";
            case RESULT_TOO_FAR -> "相手が遠すぎます";
            case RESULT_COMBAT -> "戦闘モード中は利用できません";
            case RESULT_RESTRICTED -> "この場所では利用できません";
            case RESULT_EXPIRED -> "セッションが期限切れです";
            default -> "実行できませんでした";
        };
    }
}
