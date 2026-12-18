package dev.fugu.companion.fabric.media;

/** Japanese chat lines for voice playback/fetch failures (B-261). Codes only, never URLs or tokens. */
public final class VoiceMessages {
    public static final String EXPIRED = "ボイスメッセージは期限切れです";
    public static final String UNKNOWN = "不明なボイスメッセージです";
    public static final String GENERIC_FAILURE = "ボイスメッセージを再生できません";
    public static final String DECODE_FAILURE = "ボイスメッセージの再生に失敗しました";
    public static final String MIC_UNAVAILABLE = "マイクを使用できません";
    public static final String RECORDING_EMPTY = "録音できませんでした";
    public static final String STOPPED = "ボイスメッセージを停止しました";

    private VoiceMessages() {}

    /** Maps a gateway/fetch code to a safe Japanese line. */
    public static String playbackFailure(String code) {
        if ("ASSET_EXPIRED".equals(code)) {
            return EXPIRED;
        }
        if ("UNKNOWN_ASSET".equals(code)) {
            return UNKNOWN;
        }
        if (code == null || code.isBlank() || !token(code) || bland(code)) {
            return GENERIC_FAILURE;
        }
        if ("TIMEOUT".equals(code)) {
            return "ボイスメッセージの読み込みがタイムアウトしました";
        }
        if ("OVERSIZED".equals(code)) {
            return "ボイスメッセージが大きすぎて再生できません";
        }
        return "ボイスメッセージを再生できません（" + code + "）";
    }

    /** Maps an upload rejection code to a safe Japanese line. */
    public static String sendFailure(String code) {
        if (code == null || code.isBlank() || !token(code) || bland(code)) {
            return "ボイスメッセージを送信できませんでした";
        }
        if ("VOICE_TOO_LONG".equals(code)) {
            return "ボイスメッセージが長すぎます（30秒まで）";
        }
        if ("VOICE_OVERSIZED".equals(code)) {
            return "ボイスメッセージが大きすぎて送信できません";
        }
        return "ボイスメッセージを送信できませんでした（" + code + "）";
    }

    private static boolean bland(String code) {
        return "FAIL".equals(code)
                || "EMPTY".equals(code)
                || "BAD_TYPE".equals(code)
                || "BAD_OGG".equals(code)
                || "OK".equals(code);
    }

    private static boolean token(String code) {
        if (code.length() > 40) {
            return false;
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c != '_' && !Character.isLetterOrDigit(c)) {
                return false;
            }
        }
        return true;
    }
}
