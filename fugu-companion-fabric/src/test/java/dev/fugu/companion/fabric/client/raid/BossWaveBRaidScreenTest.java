package dev.fugu.companion.fabric.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B3 レイド画面テスト。
 *
 * <p>{@code FuguRaidScreen} は静的フィールドで {@code Items} を初期化するため
 * Minecraft 未ブートストラップの単体テストではクラスをロードできない。ラベル導出の
 * 実体は {@link TierInfo#bossWeaknessLabel()}（直接検証）とし、画面側はソース契約で
 * 弱点表示の配線を固定する。</p>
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
    void raidScreenWiresWeaknessIntoCardDetailAndTooltip() throws Exception {
        String code =
                Files.readString(
                        Path.of(
                                "src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java"),
                        StandardCharsets.UTF_8);
        // TierInfo の弱点ラベルを委譲し、弱点なしでは空文字（従来表示）になること
        assertTrue(code.contains("tier.bossWeaknessLabel()"));
        assertTrue(code.contains("\"  |  弱点: \""));
        // カードのボス行・詳細行・ツールチップへ追記されること
        assertTrue(code.contains("bossWeaknessSuffix(tier)"));
        assertTrue(code.contains("bossWeaknessSuffix(sel)"));
        assertTrue(code.contains("\"ボス弱点: \""));
        // 既存レイアウト枠内で trim されること
        assertTrue(code.contains("trimText(bossLine, w)"));
        assertTrue(code.contains("trimText(line1, w)"));
    }
}
