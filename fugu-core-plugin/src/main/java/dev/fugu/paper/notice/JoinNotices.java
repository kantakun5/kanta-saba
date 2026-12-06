package dev.fugu.paper.notice;

import java.util.Locale;
import java.util.Set;

/**
 * Player-facing join texts and the Companion detection used for the one-time vanilla hint (B-134).
 * Plain Java so the wording and the gate can be unit tested headless.
 */
public final class JoinNotices {
    /** Shown once per session to a player that is not running the Companion mod. */
    public static final String VANILLA_HINT =
            "バニラでも通常プレイ・ショップ・ガチャ・レイドは遊べます。"
                    + "Companion MOD を入れると音楽・画像・HUD・職スキルキーが使えます"
                    + "（導入: https://www.knt5.com/fugu#install）";

    /** All MAINTENANCE player-facing messages go through this single sentence. */
    public static final String MAINTENANCE =
            "現在サーバーはメンテナンス中です。しばらく待ってから再度お試しください。";

    private static final Set<String> COMPANION_CHANNELS =
            Set.of("fugu:state_s2c", "fugu:notice_s2c", "fugu:hello_c2s");

    private JoinNotices() {}

    /** {@code 未受取の郵便が N 件あります。} or {@code null} when there is nothing to say. */
    public static String mailboxNotice(int pending) {
        if (pending <= 0) {
            return null;
        }
        return "未受取の郵便が " + pending + " 件あります。/fugu claim で受け取れます。";
    }

    /** True when the client listens on any Fugu Companion channel. */
    public static boolean hasCompanionChannels(Iterable<String> listening) {
        if (listening == null) {
            return false;
        }
        for (String channel : listening) {
            if (channel == null) {
                continue;
            }
            if (COMPANION_CHANNELS.contains(channel.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
