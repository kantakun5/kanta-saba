package dev.fugu.companion.fabric.media;

import java.util.List;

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

    /**
     * True when a chat line is a server-side rejection of our own
     * {@code /media voice} publish (cooldown, ownership, mime, expiry, ...).
     * Success lines ("送信しました" / "MC に配信しました") and the broadcast
     * {@code [ボイス]} line itself never match. Used by the send-confirmation
     * watch in {@code ChatVoiceUi} to keep the preview for re-sending.
     */
    public static boolean isSendRejection(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return text.contains("ボイス送信の間隔が短すぎます")
                || text.contains("ボイスメッセージは無効です")
                || text.contains("ボイスを確認できません")
                || text.contains("ボイスメッセージは期限切れです")
                || text.contains("不明なボイスメッセージ")
                || text.contains("ボイスメッセージではありません")
                || text.contains("所有者ではありません")
                || text.contains("ボイスメッセージが長すぎます")
                || text.contains("ボイスメッセージが大きすぎます")
                || text.contains("他のプレイヤーが登録済みです")
                || text.contains("assetId が不正");
    }

    // --- Send-confirmation scan (pure; newest-first chat history) ---

    /**
     * One chat-history entry snapshot for the confirmation scan. History is
     * newest-first: vanilla {@code ChatComponent} prepends new messages
     * ({@code addFirst}), so index 0 is the newest line and older lines sit
     * at larger indices (trimmed from the tail at 100 entries).
     */
    public record ConfirmEntry(String text, String runCommand) {}

    /** Confirmation outcome for one scan: own line found, a rejection line, or neither. */
    public record ConfirmResult(boolean confirmed, String rejectionText) {
        public static final ConfirmResult NONE = new ConfirmResult(false, null);
    }

    /**
     * How many newest entries may belong to the in-flight send. The anchor is
     * the pre-send head message (identity); entries before it
     * ({@code [0, anchorIndex)}) arrived after sending, entries at/after it
     * pre-date the send and must never confirm or reject this send. When the
     * anchor is absent (empty history at send time, or anchor trimmed/cleared)
     * every current entry is a candidate — the assetId-exact own-line check
     * still guards confirmation.
     */
    public static int confirmScanCount(int currentSize, int anchorIndex) {
        if (currentSize <= 0) {
            return 0;
        }
        if (anchorIndex < 0) {
            return currentSize;
        }
        return Math.min(anchorIndex, currentSize);
    }

    /** Our own broadcast line: {@code [ボイス]} text whose click command plays exactly this asset. */
    public static boolean isOwnConfirmLine(String text, String runCommand, String assetId) {
        if (text == null || assetId == null || !text.contains("[ボイス]")) {
            return false;
        }
        if (runCommand == null || !runCommand.startsWith("media voice show ")) {
            return false;
        }
        String id = runCommand.substring("media voice show ".length()).trim().split("\\s+")[0];
        return assetId.equals(id);
    }

    /**
     * Two-pass scan of the newest {@code scanCount} entries (newest-first):
     * pass 1 searches the whole range for our own confirm line
     * ({@link #isOwnConfirmLine}); only when none is found does pass 2 search
     * the same range for the newest rejection line ({@link #isSendRejection}).
     * An own line therefore wins even when a rejection line is newer; entries
     * at or beyond {@code scanCount} (pre-send, behind the anchor) are never
     * seen by either pass.
     *
     * <p>Dot addendum note 1 (2026-12-20): the assetId-exact own line only
     * identifies a candidate. Production must not treat this result as a
     * definitive SENT (the production gate stays UNKNOWN); this pure function
     * survives for B-261 regression, diagnostics and the fake oracle.
     */
    public static ConfirmResult scanConfirm(List<ConfirmEntry> newestFirst, int scanCount, String assetId) {
        if (newestFirst == null || newestFirst.isEmpty() || scanCount <= 0 || assetId == null) {
            return ConfirmResult.NONE;
        }
        int limit = Math.min(scanCount, newestFirst.size());
        for (int i = 0; i < limit; i++) {
            ConfirmEntry entry = newestFirst.get(i);
            if (entry == null || entry.text() == null || entry.text().isBlank()) {
                continue;
            }
            if (isOwnConfirmLine(entry.text(), entry.runCommand(), assetId)) {
                return new ConfirmResult(true, null);
            }
        }
        for (int i = 0; i < limit; i++) {
            ConfirmEntry entry = newestFirst.get(i);
            if (entry == null || entry.text() == null || entry.text().isBlank()) {
                continue;
            }
            if (isSendRejection(entry.text())) {
                return new ConfirmResult(false, entry.text());
            }
        }
        return ConfirmResult.NONE;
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
