package dev.fugu.discord.hub;

/** Player-facing strings for the hub. Short Japanese, no exclamation marks. */
public final class HubTexts {
    /** Shown when a Discord emoji has no readable short name. */
    public static final String EMOJI_FALLBACK = ":絵文字:";

    public static final String SUMMARY_HEADER = "不在中の会話";
    public static final String SUMMARY_EMPTY = "まとめる会話がありません";
    public static final String SUMMARY_OFF = "会話のまとめはオフです";
    public static final String SUMMARY_FAIL = "まとめを作れませんでした";
    public static final String SUMMARY_WORKING = "まとめを作っています";
    public static final String PLAYERS_ONLY = "プレイヤーだけ使えます";

    private HubTexts() {}

    public static String summaryRateLimit(int minutes) {
        return "まとめは" + minutes + "分に1回です";
    }

    public static String summaryThresholdSet(int minutes) {
        return "不在のしきい値を" + minutes + "分にしました";
    }

    public static String summaryMinMessagesSet(int count) {
        return "まとめに必要な発言数を" + count + "にしました";
    }

    public static String summaryStatus(
            boolean enabled, boolean keyPresent, int lines, int thresholdMinutes, int minMessages) {
        return "まとめ="
                + (enabled ? "オン" : "オフ")
                + " キー="
                + (keyPresent ? "あり" : "なし")
                + " 行数="
                + lines
                + " 不在分="
                + thresholdMinutes
                + " 最低発言="
                + minMessages;
    }
}
