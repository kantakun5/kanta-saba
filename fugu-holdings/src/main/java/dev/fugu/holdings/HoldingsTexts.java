package dev.fugu.holdings;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class HoldingsTexts {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private HoldingsTexts() {}

    public static String scanDone(int players, int chunks) {
        return "数えました。プレイヤー " + players + "、チャンク " + chunks;
    }

    public static String status(long lastSweepMillis, int queueSize, ZoneId zone) {
        if (lastSweepMillis <= 0L) {
            return "走査はまだありません。待ち " + queueSize;
        }
        String clock = CLOCK.format(Instant.ofEpochMilli(lastSweepMillis).atZone(zone));
        return "最終走査 " + clock + "、待ち " + queueSize;
    }

    public static String usage() {
        return "使い方: /fuguholdings scan または status";
    }

    public static String noPermission() {
        return "権限がありません";
    }

    public static String noService() {
        return "保有量サービスが無いのでスキップしました";
    }

    public static String noTargets() {
        return "対象品目が無いのでスキップしました";
    }
}
