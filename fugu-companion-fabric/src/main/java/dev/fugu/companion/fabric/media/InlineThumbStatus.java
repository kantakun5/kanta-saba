package dev.fugu.companion.fabric.media;

/** Lines drawn in the reserved chat rows, and the server replies an automatic show would print. */
public final class InlineThumbStatus {
    public static final String LOADING = "読み込み中…";
    public static final String FAILED = "画像を表示できません";

    public enum Kind {
        NONE,
        PROGRESS,
        RATE,
        FAILURE
    }

    private InlineThumbStatus() {}

    /** Server chat from {@code /media show}. Other chat, including the image line itself, is {@link Kind#NONE}. */
    public static Kind classify(String text) {
        if (text == null) {
            return Kind.NONE;
        }
        String line = text.trim();
        if (line.equals("画像を取得しています…")
                || line.equals("画像を開いています…")
                || line.equals("表示を送りました。開かないときは Companion を更新してください")) {
            return Kind.PROGRESS;
        }
        if (line.equals("画像の表示が多すぎます")) {
            return Kind.RATE;
        }
        if (line.equals("不明な画像") || line.equals("画像 id が不正")) {
            return Kind.FAILURE;
        }
        if (line.startsWith("表示できません（") && line.endsWith("）") && line.length() <= 80) {
            return Kind.FAILURE;
        }
        return Kind.NONE;
    }
}
