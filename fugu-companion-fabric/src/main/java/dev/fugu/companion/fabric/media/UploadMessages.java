package dev.fugu.companion.fabric.media;

import java.net.SocketTimeoutException;
import java.util.Locale;

/** Chat lines for a file pick or upload that did not finish. */
public final class UploadMessages {
    public static final long PICK_TIMEOUT_MS = 120_000L;
    public static final String CHOOSE = "画像を選んでください";
    public static final String STILL_PICKING = "ファイル選択が開いたままです";
    public static final String UPLOADING = "upload 中…";
    public static final String PICK_TIMEOUT = "ファイル選択がタイムアウトしました";
    public static final String UPLOAD_TIMEOUT = "アップロードがタイムアウトしました";

    private UploadMessages() {}

    public static String repeat(boolean picking) {
        return picking ? STILL_PICKING : UPLOADING;
    }

    public static String ioFailure(Throwable error) {
        if (isTimeout(error)) {
            return UPLOAD_TIMEOUT;
        }
        String kind = "error";
        if (error != null) {
            String simple = error.getClass().getSimpleName();
            if (simple != null && !simple.isBlank()) {
                kind = simple;
            }
        }
        return "アップロードに失敗しました（" + kind + "）";
    }

    public static String rejected(String code) {
        String safe = code == null || code.isBlank() ? "FAIL" : code;
        return "アップロードに失敗しました（" + safe + "）";
    }

    static boolean isTimeout(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SocketTimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("timed out")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
