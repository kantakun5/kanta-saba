package dev.fugu.companion.fabric.media;

/** Japanese lines for click-to-view. Exception text is never copied into them. */
public final class PreviewMessages {
    /** Connect 3s + read 20s, plus a little room to decode. */
    public static final long BUDGET_MS = 30_000L;
    public static final String LOADING = "読み込み中…";
    public static final String FAILED = "この画像は表示できません";
    public static final String TIMEOUT = "読み込みがタイムアウトしました";
    public static final String TOO_LARGE = "この画像は大きすぎて表示できません";
    public static final String IO = "画像を表示できません（IO）";

    private PreviewMessages() {}

    /** View opens with {@code setScreen}. An immediate extra frame leaves the surface acquired if render throws. */
    public static boolean opensInsideCurrentFrame() {
        return false;
    }

    /**
     * The game blurs once before {@code extractRenderState}. A second {@code extractBackground}
     * throws {@code IllegalStateException} ("Can only blur once per frame") and the viewer
     * then drops the image.
     */
    public static boolean extractsOwnBackground() {
        return false;
    }

    /**
     * Gpu upload belongs on the render thread, between frames.
     * {@code insideFrame} is true while a frame is already being drawn.
     */
    public static boolean shouldUpload(
            boolean pixelsReady, boolean uploaded, boolean failed, boolean insideFrame) {
        return pixelsReady && !uploaded && !failed && !insideFrame;
    }

    public static boolean timedOut(long startedAtMs, long nowMs, boolean settled) {
        if (settled || startedAtMs <= 0L) {
            return false;
        }
        return nowMs - startedAtMs >= BUDGET_MS;
    }

    public static String forCode(String code) {
        if ("TIMEOUT".equals(code)) {
            return TIMEOUT;
        }
        if ("TOO_LARGE".equals(code)) {
            return TOO_LARGE;
        }
        if ("IO".equals(code)) {
            return IO;
        }
        if (code == null || code.isBlank() || !token(code) || bland(code)) {
            return FAILED;
        }
        return "画像を表示できません（" + code + "）";
    }

    /** {@code TIMEOUT} or {@code IO}. The throwable message is not returned. */
    public static String ioCode(Throwable error) {
        return UploadMessages.isTimeout(error) ? "TIMEOUT" : "IO";
    }

    private static boolean bland(String code) {
        return "BAD_IMAGE".equals(code)
                || "EMPTY".equals(code)
                || "BAD_TYPE".equals(code)
                || "OK".equals(code)
                || "FAIL".equals(code);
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
