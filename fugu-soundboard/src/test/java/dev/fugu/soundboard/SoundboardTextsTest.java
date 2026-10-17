package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class SoundboardTextsTest {
    private static final List<String> KEYS = List.of(
            "item.goat_horn.sound.0",
            "item.goat_horn.sound.1",
            "item.goat_horn.sound.2",
            "item.goat_horn.sound.3",
            "item.goat_horn.sound.4",
            "item.goat_horn.sound.5",
            "item.goat_horn.sound.6",
            "item.goat_horn.sound.7",
            "entity.villager.ambient",
            "entity.villager.yes",
            "entity.villager.no",
            "entity.cat.ambient",
            "entity.chicken.ambient",
            "entity.pig.ambient",
            "entity.frog.ambient",
            "entity.allay.ambient_without_item",
            "entity.goat.screaming.ambient",
            "entity.creeper.primed",
            "entity.ghast.scream",
            "block.bell.use",
            "entity.player.levelup",
            "ui.toast.challenge_complete",
            "entity.firework_rocket.blast",
            "entity.player.burp");

    @Test
    void defaultSoundsMatchTheCopyTable() {
        assertEquals(24, KEYS.size());
        assertEquals("沈思", SoundboardTexts.displayName(KEYS.get(0)));
        assertEquals("歌声", SoundboardTexts.displayName(KEYS.get(1)));
        assertEquals("探求", SoundboardTexts.displayName(KEYS.get(2)));
        assertEquals("感覚", SoundboardTexts.displayName(KEYS.get(3)));
        assertEquals("称賛", SoundboardTexts.displayName(KEYS.get(4)));
        assertEquals("号令", SoundboardTexts.displayName(KEYS.get(5)));
        assertEquals("憧憬", SoundboardTexts.displayName(KEYS.get(6)));
        assertEquals("夢想", SoundboardTexts.displayName(KEYS.get(7)));
        assertEquals("村人のうなり", SoundboardTexts.displayName("entity.villager.ambient"));
        assertEquals("村人のはい", SoundboardTexts.displayName("entity.villager.yes"));
        assertEquals("村人のいいえ", SoundboardTexts.displayName("entity.villager.no"));
        assertEquals("ネコ", SoundboardTexts.displayName("entity.cat.ambient"));
        assertEquals("ニワトリ", SoundboardTexts.displayName("entity.chicken.ambient"));
        assertEquals("ブタ", SoundboardTexts.displayName("entity.pig.ambient"));
        assertEquals("カエル", SoundboardTexts.displayName("entity.frog.ambient"));
        assertEquals("アレイ", SoundboardTexts.displayName("entity.allay.ambient_without_item"));
        assertEquals("叫ぶヤギ", SoundboardTexts.displayName("entity.goat.screaming.ambient"));
        assertEquals("クリーパーの点火", SoundboardTexts.displayName("entity.creeper.primed"));
        assertEquals("ガストの叫び", SoundboardTexts.displayName("entity.ghast.scream"));
        assertEquals("鐘", SoundboardTexts.displayName("block.bell.use"));
        assertEquals("レベルアップ", SoundboardTexts.displayName("entity.player.levelup"));
        assertEquals("チャレンジ達成", SoundboardTexts.displayName("ui.toast.challenge_complete"));
        assertEquals("花火", SoundboardTexts.displayName("entity.firework_rocket.blast"));
        assertEquals("げっぷ", SoundboardTexts.displayName("entity.player.burp"));

        assertEquals("ヤギの角笛の音 1/8", SoundboardTexts.description(KEYS.get(0)));
        assertEquals("爆発する前のシューッという音", SoundboardTexts.description("entity.creeper.primed"));
        assertEquals("げっぷ（ネタ枠）", SoundboardTexts.description("entity.player.burp"));

        for (String key : KEYS) {
            String name = SoundboardTexts.displayName(key);
            String description = SoundboardTexts.description(key);
            assertFalse(name.isEmpty());
            assertTrue(name.codePointCount(0, name.length()) <= 10, name);
            assertTrue(description.codePointCount(0, description.length()) <= 20, description);
            assertEquals("♪ " + name, SoundboardTexts.hornLore(name));
        }
    }

    @Test
    void commandLinesMatchTheCopyTable() {
        assertEquals("角笛サウンドボード", SoundboardTexts.guiTitle());
        assertEquals("左クリックで割り当て", SoundboardTexts.clickAssign());
        assertEquals("右クリックで試し聞き（自分だけ）", SoundboardTexts.clickPreview());
        assertEquals("試し聞きはいつも聞こえます", SoundboardTexts.previewAlways());
        assertEquals("▶ この角笛に割り当て中", SoundboardTexts.assignedMarker());
        assertEquals("自分の音", SoundboardTexts.ownVolumeName());
        assertEquals("みんなの音", SoundboardTexts.othersVolumeName());
        assertTrue(SoundboardTexts.ownVolumeName().codePointCount(0, SoundboardTexts.ownVolumeName().length()) <= 10);
        assertTrue(SoundboardTexts.othersVolumeName().codePointCount(0, SoundboardTexts.othersVolumeName().length()) <= 10);
        assertEquals("いま 40（0〜100）", SoundboardTexts.volumeNow(40));
        assertEquals("左クリックで 10 上げる", SoundboardTexts.volumeUp());
        assertEquals("右クリックで 10 下げる", SoundboardTexts.volumeDown());
        assertEquals("ヤギの角笛を手に持ってから使ってください", SoundboardTexts.needHorn());
        assertEquals("角笛に 沈思 を割り当てました", SoundboardTexts.assigned("沈思"));
        assertEquals("自分の音を 40 にしました", SoundboardTexts.volumeSetSelf(40));
        assertEquals("自分の音を 0 にしました。自分の角笛は聞こえません", SoundboardTexts.volumeMutedSelf());
        assertEquals("みんなの音を 50 にしました", SoundboardTexts.volumeSetOthers(50));
        assertEquals("みんなの音を 0 にしました。ほかの人の角笛は聞こえません", SoundboardTexts.volumeMutedOthers());
        assertEquals("音量は 0〜100 の半角数字で", SoundboardTexts.volumeInvalid());
        assertEquals("使い方: /soundboard volume self <0〜100>", SoundboardTexts.volumeUsageSelf());
        assertEquals("使い方: /soundboard volume others <0〜100>", SoundboardTexts.volumeUsageOthers());
        assertEquals("自分の音: 100、みんなの音: 80（0〜100）", SoundboardTexts.volumeShow(100, 80));
        assertEquals("サウンドボード", SoundboardTexts.helpTitle());
        assertEquals("/soundboard  ヤギの角笛を手に持って使うと、音を選んで割り当てられます", SoundboardTexts.helpAssign());
        assertEquals("/soundboard volume  自分の音とみんなの音を表示します", SoundboardTexts.helpVolumeShow());
        assertEquals(
                "/soundboard volume self <0〜100>  自分の音を変えます（0 で自分の角笛は聞こえない）",
                SoundboardTexts.helpVolumeSelf());
        assertEquals(
                "/soundboard volume others <0〜100>  みんなの音を変えます（0 でほかの人の角笛は聞こえない）",
                SoundboardTexts.helpVolumeOthers());
        assertEquals(
                "/soundboard volume <0〜100>  みんなの音を変えます（0 で聞こえない）",
                SoundboardTexts.helpVolumeSet());
        assertEquals("custom.sound", SoundboardTexts.displayName("custom.sound"));
        assertEquals("", SoundboardTexts.description("custom.sound"));
    }

    @Test
    void scarySoundsStayInTheConfiguredList() throws Exception {
        assertEquals("クリーパーの点火", SoundboardTexts.displayName("entity.creeper.primed"));
        assertEquals("ガストの叫び", SoundboardTexts.displayName("entity.ghast.scream"));
        String yaml;
        try (InputStream in = SoundboardTextsTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in);
            yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String key : KEYS) {
            assertTrue(yaml.contains("- " + key), key);
        }
    }
}
