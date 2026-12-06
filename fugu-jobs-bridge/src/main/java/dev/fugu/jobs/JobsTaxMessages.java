package dev.fugu.jobs;

import java.math.BigDecimal;
import java.time.Duration;

/** Player-facing tax copy from docs/design/TAX-COPY.md. */
public final class JobsTaxMessages {
    private JobsTaxMessages() {}

    public static String playersOnly() {
        return "このコマンドはプレイヤーだけ使えます";
    }

    public static String unavailable() {
        return "税の情報を読めませんでした。少し待ってからもう一度";
    }

    public static String header() {
        return "今日の税（Jobs）";
    }

    public static String noneYet() {
        return "今日の Jobs 収入はまだありません";
    }

    public static String gross(String coins) {
        return "Jobs 収入  " + coins + " ふぐコイン";
    }

    public static String tax(String coins) {
        return "今日の税  " + coins + " ふぐコイン";
    }

    public static String next(String remainingCoins, String ratePercent) {
        return "次の段階（税 " + ratePercent + "）まで あと " + remainingCoins + " ふぐコイン";
    }

    public static String top(String ratePercent) {
        return "税 " + ratePercent + " の段階です";
    }

    public static String reset(Duration remaining) {
        long hours = 0L;
        int minutes = 0;
        if (remaining != null && !remaining.isNegative()) {
            hours = remaining.toHours();
            minutes = remaining.toMinutesPart();
        }
        return "リセットまで " + hours + " 時間 " + minutes + " 分（東京 02:00）";
    }

    public static String notice(String thresholdCoins, String ratePercent) {
        return "今日の Jobs 収入が " + thresholdCoins + " ふぐコインを超えた。ここから税 " + ratePercent;
    }

    public static String coins(long minor, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale");
        }
        return BigDecimal.valueOf(minor, scale).stripTrailingZeros().toPlainString();
    }

    public static String grantQueued(String player, String coins) {
        return "職業収入 " + coins + " コインを " + player + " に通します";
    }

    public static String grantUsage() {
        return "使い方: /fugujobs grant <コイン>  または  /fugujobs grant <プレイヤー> <コイン>";
    }

    public static String grantBadAmount() {
        return "金額が不正です。例: /fugujobs grant 600";
    }

    public static String grantOffline(String name) {
        return "プレイヤーがオンラインではありません: " + name;
    }

    public static String treasuryLine(String balanceCoins, String goalCoins, String gauge) {
        return "国庫残高  " + balanceCoins + " / 目標 " + goalCoins + " ふぐコイン " + gauge;
    }

    public static String boostActiveLine(
            String bonusPct, String remainingCoins, long remainingMinutes) {
        return "国庫ブースト発動中  Jobs +"
                + bonusPct
                + "（残り予算 "
                + remainingCoins
                + " / 残り "
                + remainingMinutes
                + " 分）";
    }

    public static String serverTaxSummaryLine() {
        return "サーバー税率  /pay 0%・/trade 0%・看板店/フリマ 2%・株/FX 0.5%";
    }

    public static String treasuryHintLine() {
        return "国庫の詳細・還元履歴は /treasury で確認できます";
    }
}
