package dev.fugu.companion.client.jukebox;

import java.util.Locale;

/**
 * Authoritative Japanese UI labels, badges, and consistent numeric formatters for the
 * Minecraft-native Jukebox UI v2 (resolving all B-165 Visual QA P2 localization & rounding issues).
 */
public final class JukeboxUiLabels {
    // Action button labels
    public static final String BTN_REFETCH_COVER = "ジャケ再取得";
    public static final String BTN_DELETE = "削除";
    public static final String BTN_SYNC_START = "同期聴取";
    public static final String BTN_SYNC_STOP = "同期解除";
    public static final String BTN_GRAB = "曲を取得";
    public static final String BTN_GRAB_PLAY = "取得して再生";
    public static final String BTN_BACK_TO_MENU = "← メニュー";

    // Tab titles
    public static final String TAB_LIBRARY = "ライブラリ";
    public static final String TAB_ALBUM = "アルバム";
    public static final String TAB_EQ = "イコライザ";
    public static final String TAB_SYNC_SETTINGS = "同期・設定";
    public static final String TAB_DISCOVER = "探す・連携";

    // Discover & Subscription labels (B-203)
    public static final String DISCOVER_MODE_SEARCH = "楽曲検索";
    public static final String DISCOVER_MODE_SUBS = "サブスク連携";
    public static final String BTN_SEARCH = "検索";
    public static final String BTN_QUICK_ADD = "＋追加";
    public static final String BTN_QUICK_PLAY = "▶再生";
    public static final String BTN_OPEN_PLAYLIST = "開く";
    public static final String BTN_IMPORT_ALL = "全曲取込";
    public static final String BTN_BACK_LIST = "← 一覧";
    public static final String BTN_BOOKMARK_ADD = "登録";
    public static final String BTN_SAVE_CONFIG = "保存";
    public static final String BTN_OAUTH_LOGIN = "ブラウザ連携";
    public static final String BTN_MUSICKIT_LOGIN = "MusicKit連携";
    public static final String BTN_CANCEL_AUTH = "中止";
    public static final String BTN_OAUTH_REFRESH = "更新";
    public static final String BTN_OAUTH_LOGOUT = "解除";
    public static final String BTN_OAUTH_CONFIG = "設定";

    // Library & Album button labels
    public static final String BTN_ADD_SINGLE = "単曲追加";
    public static final String BTN_ADD_PLAYLIST = "プレイリスト";
    public static final String BTN_CREATE = "作成";
    public static final String BTN_RENAME = "名前変更";
    public static final String BTN_ADD_TRACK = "曲追加";
    public static final String BTN_PREV_PAGE = "< 前";
    public static final String BTN_NEXT_PAGE = "次 >";

    // EQ mode & control labels
    public static final String EQ_MODE_OWN = "自分用";
    public static final String EQ_MODE_OTHERS = "他人用";
    public static final String EQ_MODE_BYPASS = "バイパス";
    public static final String EQ_PREAMP_LABEL = "PRE";
    public static final String BTN_RESET = "初期化";

    // Sync & Settings toggles
    public static final String LABEL_HEADBANG_ON = "ヘドバン: ON";
    public static final String LABEL_HEADBANG_OFF = "ヘドバン: OFF";
    public static final String LABEL_SYNC_ALLOW_ON = "同期許可: ON";
    public static final String LABEL_SYNC_ALLOW_OFF = "同期許可: OFF";
    public static final String LABEL_VANILLA_DISC = "バニラレコード";
    public static final String BTN_HUD_EDIT = "再生バー編集";

    private static final double DEFAULT_SPATIAL_MAX_RANGE_M = 48.0;

    private JukeboxUiLabels() {}

    /** Formats a biquad filter type enum/code into Japanese. */
    public static String formatFilterType(String type) {
        if (type == null || type.isBlank()) {
            return "不明";
        }
        return switch (type.trim().toUpperCase(Locale.ROOT)) {
            case "LOW_SHELF", "LOWSHELF" -> "ローシェルフ";
            case "PEAKING" -> "ピーキング";
            case "HIGH_SHELF", "HIGHSHELF" -> "ハイシェルフ";
            default -> type.trim();
        };
    }

    /** Formats an ingest pipeline state into Japanese without English prefix leakage. */
    public static String formatIngestState(String state) {
        if (state == null || state.isBlank()) {
            return "";
        }
        return switch (state.trim().toUpperCase(Locale.ROOT)) {
            case "QUEUED" -> "待機中";
            case "DOWNLOADING" -> "取得中";
            case "ANALYZING" -> "解析中";
            case "COVER_SEARCH" -> "ジャケ検索";
            case "DONE" -> "取込完了";
            case "ERROR" -> "エラー";
            default -> state.trim();
        };
    }

    /** Snaps gain in dB to exact 0.5 dB steps and normalizes -0.0 to +0.0. */
    public static double snapGainDb(double db) {
        if (!Double.isFinite(db)) {
            return 0.0;
        }
        long halfSteps = Math.round(db * 2.0);
        return halfSteps == 0L ? 0.0 : halfSteps * 0.5;
    }

    /**
     * Formats dB gain with consistent 0.5 dB precision ({@code +5.5dB}, {@code -2.0dB}, {@code 0.0dB})
     * so slider captions and selected-band detail readouts always agree.
     */
    public static String formatGainDb(double db) {
        if (!Double.isFinite(db)) {
            return "0.0dB";
        }
        long halfSteps = Math.round(db * 2.0);
        if (halfSteps == 0L) {
            return "0.0dB";
        }
        double snapped = halfSteps * 0.5;
        return halfSteps > 0L
                ? String.format(Locale.ROOT, "+%.1fdB", snapped)
                : String.format(Locale.ROOT, "%.1fdB", snapped);
    }

    /** Formats 0-based page index, clamped totalPages (&gt;=1), and track count in Japanese. */
    public static String formatPageLabel(int pageZeroBased, int totalPages, int trackCount) {
        int safeTotal = Math.max(1, totalPages);
        int safePage = Math.max(0, Math.min(safeTotal - 1, pageZeroBased));
        int safeCount = Math.max(0, trackCount);
        return "ページ " + (safePage + 1) + " / " + safeTotal + "（" + safeCount + " 曲）";
    }

    /** Formats playback source badge for HUD and dock readouts. */
    public static String formatSourceBadge(
            boolean isOwn,
            boolean isBackpack,
            boolean isSyncListen,
            String spatialMode,
            String hostOrOwnerName,
            boolean isVanillaDisc) {
        if (isVanillaDisc) {
            return LABEL_VANILLA_DISC;
        }
        String safeName = (hostOrOwnerName == null || hostOrOwnerName.isBlank()) ? "不明" : hostOrOwnerName.trim();
        if (isSyncListen) {
            String mode = "2D".equalsIgnoreCase(spatialMode == null ? "" : spatialMode.trim()) ? "2D" : "3D";
            return "同期(" + mode + "): " + safeName;
        }
        if (isOwn) {
            return isBackpack ? "背負い" : "自分";
        }
        return "他: " + safeName;
    }

    /** Formats target distance and spatial mode badge (3D <= maxRange, 2D > maxRange, or 2D 別世界). */
    public static String formatTargetDistanceBadge(
            boolean sameWorld, double distanceMeters, double maxRangeMeters) {
        if (!sameWorld) {
            return "2D 別世界";
        }
        double safeRange = (Double.isFinite(maxRangeMeters) && maxRangeMeters > 0.0)
                ? maxRangeMeters
                : DEFAULT_SPATIAL_MAX_RANGE_M;
        double safeDist = Double.isFinite(distanceMeters) ? Math.max(0.0, distanceMeters) : 0.0;
        if (safeDist <= safeRange) {
            return String.format(Locale.ROOT, "3D %.1fm", safeDist);
        }
        return String.format(Locale.ROOT, "2D %dm", Math.round(safeDist));
    }

    /** Formats milliseconds as {@code m:ss} or {@code h:mm:ss}. */
    public static String formatDurationMs(long ms) {
        long totalSeconds = Math.max(0L, ms / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }
}
