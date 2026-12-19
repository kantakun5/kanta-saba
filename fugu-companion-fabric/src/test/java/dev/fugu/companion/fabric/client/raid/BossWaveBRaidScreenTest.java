package dev.fugu.companion.fabric.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B3 レイド画面テスト（パトロール P1-2/P3-2 追随）。
 *
 * <p>{@code FuguRaidScreen} は静的フィールドで {@code Items} を初期化するため
 * Minecraft 未ブートストラップの単体テストではクラスをロードできない。行組み立ての
 * 実体は純 Java ヘルパ {@code RaidTierDisplayLines}（companion-client 側で幅検証）とし、
 * 画面側はソース契約で配線を固定する。</p>
 */
class BossWaveBRaidScreenTest {

    private static TierInfo tier(String weakness, String display) {
        return new TierInfo(
                "TIER_1", "T1", 3, 600, 500L, 120, 0L, false, "Boss", 4000L, 12000L, 245,
                weakness, display);
    }

    @Test
    void weaknessLabelPrefersDisplayThenCodeThenEmpty() {
        assertEquals("光", tier("LIGHT", "光").bossWeaknessLabel());
        assertEquals("LIGHT", tier("LIGHT", "").bossWeaknessLabel());
        assertEquals("", tier("", "").bossWeaknessLabel());
    }

    @Test
    void raidScreenWiresWidthAwareWeaknessLinesAndExplainedTooltip() throws Exception {
        String code =
                Files.readString(
                        Path.of(
                                "src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java"),
                        StandardCharsets.UTF_8);
        // Weakness label delegation on TierInfo
        assertTrue(code.contains("tier.bossWeaknessLabel()"));
        // Card/detail lines are built width-aware (element survives trimText)
        assertTrue(code.contains("RaidTierDisplayLines.cardBossLine("));
        assertTrue(code.contains("RaidTierDisplayLines.detailLine1("));
        assertTrue(code.contains("font::width"));
        // Tooltip shows the explained full form (P3-2)
        assertTrue(code.contains("\"ボス弱点: \" + weaknessLabel + \"（弱点命中で体勢蓄積2倍）\""));
        // Screens still trim to the existing layout boxes
        assertTrue(code.contains("trimText(bossLine, w)"));
        assertTrue(code.contains("trimText(line1, w)"));
    }
}
