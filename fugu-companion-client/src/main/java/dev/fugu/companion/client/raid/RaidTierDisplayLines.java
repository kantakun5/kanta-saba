package dev.fugu.companion.client.raid;

import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;

/**
 * レイド画面（Companion）の Tier カード行・詳細行の弱点表示を、実フォント幅（画面側が注入）
 * または保守的見積もりで組み立てる純 Java ヘルパ（B-275 パトロール P1-2）。
 *
 * <p>弱点元素（{@code 弱点:<元素>}）が画面側の {@code trimText} で末尾から切られないよう、
 * 行が収まらない場合は変異表記→ボス名圧縮の順に落とし、最終手段として弱点を先頭に寄せる。
 * ワイヤ形式・サーバー行は変更しない（表示専用）。</p>
 */
public final class RaidTierDisplayLines {

    /** 文字列幅（px）の計測器。画面側は実フォント幅、テストは保守的見積もりを注入する。 */
    @FunctionalInterface
    public interface WidthMeter {
        int width(String text);
    }

    private RaidTierDisplayLines() {}

    /**
     * 保守的幅見積もり（全角 8px / 半角 6px / 空白 4px）。実フォント幅より大きめに出るため、
     * これで収まれば実画面でも収まる側に倒れる。
     */
    public static int estimateWidthPx(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == ' ') {
                width += 4;
            } else if (cp < 128 || cp < 0x2000) {
                width += 6;
            } else {
                width += 8;
            }
        }
        return width;
    }

    /** 弱点の短縮表記（弱点なしは空文字）。例: {@code 弱点:光} / {@code 弱点:LIGHTNING}。 */
    public static String weaknessShort(TierInfo tier) {
        if (tier == null) {
            return "";
        }
        String label = tier.bossWeaknessLabel();
        if (label == null || label.isBlank()) {
            return "";
        }
        return "弱点:" + label.trim();
    }

    /**
     * Tier カードのボス行。弱点なしは従来どおり圧縮ボス名のみ。
     * 収まらない場合は弱点を残してボス名を落とす（全文は詳細・ツールチップで確認可能）。
     */
    public static String cardBossLine(TierInfo tier, String compactBossName, WidthMeter meter, int maxWidthPx) {
        String compact = compactBossName == null ? "" : compactBossName;
        String weakness = weaknessShort(tier);
        if (weakness.isEmpty()) {
            return compact;
        }
        String combined = compact.isEmpty() ? weakness : compact + " " + weakness;
        if (meter == null || maxWidthPx <= 0 || meter.width(combined) <= maxWidthPx) {
            return combined;
        }
        return weakness;
    }

    /**
     * 詳細行（Tier名 | ボス: … | 弱点:… [| 変異有効]）。
     * 収まらない場合は ①変異表記を落とす ②圧縮ボス名を使う ③弱点を先頭に寄せる、の順で短縮し、
     * どの段階でも弱点元素が残る。弱点なしの場合は従来行（変異表記込み）を優先して返す。
     */
    public static String detailLine1(
            TierInfo tier,
            String fullBossName,
            String compactBossName,
            WidthMeter meter,
            int maxWidthPx) {
        String displayName = tier == null || tier.displayName() == null ? "" : tier.displayName();
        String fullBoss = fullBossName == null ? "" : fullBossName;
        String compactBoss = compactBossName == null ? "" : compactBossName;
        String weakness = weaknessShort(tier);
        String suffix = weakness.isEmpty() ? "" : "  |  " + weakness;
        String mutator = tier != null && tier.hasMutator() ? "  [変異有効]" : "";

        String full = displayName + "  |  ボス: " + fullBoss + suffix + mutator;
        if (meter == null || maxWidthPx <= 0 || meter.width(full) <= maxWidthPx) {
            return full;
        }
        if (weakness.isEmpty()) {
            // 弱点なしは従来どおり（画面側 trimText に委ねる）
            return full;
        }
        String withoutMutator = displayName + "  |  ボス: " + fullBoss + suffix;
        if (meter.width(withoutMutator) <= maxWidthPx) {
            return withoutMutator;
        }
        String compactLine = displayName + "  |  ボス: " + compactBoss + suffix;
        if (meter.width(compactLine) <= maxWidthPx) {
            return compactLine;
        }
        // 最終手段: 弱点を先頭に寄せて末尾 trim でも元素が残る形にする
        return weakness + "  |  " + displayName;
    }
}
