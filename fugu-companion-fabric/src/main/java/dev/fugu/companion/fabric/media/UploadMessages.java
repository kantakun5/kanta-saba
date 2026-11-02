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
    public static final String COMPRESSING = "画像を圧縮しています…";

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

    public static String compressed(int originalBytes, int outputBytes, String note) {
        String suffix = note != null && note.contains("ALPHA_LOST") ? "（透過は白背景）" : "";
        return "圧縮しました "
                + ImageFolderList.formatSize(originalBytes)
                + " → "
                + ImageFolderList.formatSize(outputBytes)
                + suffix;
    }

    public static String compressionFailure(String code) {
        String safe = code == null || code.isBlank() ? "FAIL" : code;
        return switch (safe) {
            case "GIF_OVERSIZED" -> "GIFは2MBまでです";
            case "WEBP_OVERSIZED" -> "WebPは2MBまでです";
            case "INPUT_TOO_LARGE" -> "画像が大きすぎます（圧縮上限 25MB）";
            case "STILL_TOO_LARGE" -> "圧縮しても2MB未満にできませんでした";
            case "TOO_MANY_PIXELS" -> "画像の解像度が大きすぎます";
            case "BAD_IMAGE", "BAD_MAGIC", "BAD_TYPE" -> "png / jpg / gif / webp だけ送れます";
            case "EMPTY" -> "画像が空です";
            default -> "画像を圧縮できませんでした（" + safe + "）";
        };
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
