package dev.fugu.soundboard;

import java.util.Map;

/** Player-facing strings. Wording is {@code docs/design/SOUNDBOARD-COPY.md}. */
public final class SoundboardTexts {
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("item.goat_horn.sound.0", "沈思"),
            Map.entry("item.goat_horn.sound.1", "歌声"),
            Map.entry("item.goat_horn.sound.2", "探求"),
            Map.entry("item.goat_horn.sound.3", "感覚"),
            Map.entry("item.goat_horn.sound.4", "称賛"),
            Map.entry("item.goat_horn.sound.5", "号令"),
            Map.entry("item.goat_horn.sound.6", "憧憬"),
            Map.entry("item.goat_horn.sound.7", "夢想"),
            Map.entry("entity.villager.ambient", "村人のうなり"),
            Map.entry("entity.villager.yes", "村人のはい"),
            Map.entry("entity.villager.no", "村人のいいえ"),
            Map.entry("entity.cat.ambient", "ネコ"),
            Map.entry("entity.chicken.ambient", "ニワトリ"),
            Map.entry("entity.pig.ambient", "ブタ"),
            Map.entry("entity.frog.ambient", "カエル"),
            Map.entry("entity.allay.ambient_without_item", "アレイ"),
            Map.entry("entity.goat.screaming.ambient", "叫ぶヤギ"),
            Map.entry("entity.creeper.primed", "クリーパーの点火"),
            Map.entry("entity.ghast.scream", "ガストの叫び"),
            Map.entry("block.bell.use", "鐘"),
            Map.entry("entity.player.levelup", "レベルアップ"),
            Map.entry("ui.toast.challenge_complete", "チャレンジ達成"),
            Map.entry("entity.firework_rocket.blast", "花火"),
            Map.entry("entity.player.burp", "げっぷ"));

    private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
            Map.entry("item.goat_horn.sound.0", "ヤギの角笛の音 1/8"),
            Map.entry("item.goat_horn.sound.1", "ヤギの角笛の音 2/8"),
            Map.entry("item.goat_horn.sound.2", "ヤギの角笛の音 3/8"),
            Map.entry("item.goat_horn.sound.3", "ヤギの角笛の音 4/8"),
            Map.entry("item.goat_horn.sound.4", "ヤギの角笛の音 5/8"),
            Map.entry("item.goat_horn.sound.5", "ヤギの角笛の音 6/8"),
            Map.entry("item.goat_horn.sound.6", "ヤギの角笛の音 7/8"),
            Map.entry("item.goat_horn.sound.7", "ヤギの角笛の音 8/8"),
            Map.entry("entity.villager.ambient", "村人のつぶやき"),
            Map.entry("entity.villager.yes", "村人の「はい」"),
            Map.entry("entity.villager.no", "村人の「いいえ」"),
            Map.entry("entity.cat.ambient", "ネコの鳴き声"),
            Map.entry("entity.chicken.ambient", "ニワトリの鳴き声"),
            Map.entry("entity.pig.ambient", "ブタの鳴き声"),
            Map.entry("entity.frog.ambient", "カエルの鳴き声"),
            Map.entry("entity.allay.ambient_without_item", "アレイのおしゃべり"),
            Map.entry("entity.goat.screaming.ambient", "ヤギの叫び声"),
            Map.entry("entity.creeper.primed", "爆発する前のシューッという音"),
            Map.entry("entity.ghast.scream", "ガストの叫び声"),
            Map.entry("block.bell.use", "鐘を鳴らす音"),
            Map.entry("entity.player.levelup", "経験値レベルが上がる音"),
            Map.entry("ui.toast.challenge_complete", "実績の通知音"),
            Map.entry("entity.firework_rocket.blast", "花火が開く音"),
            Map.entry("entity.player.burp", "げっぷ（ネタ枠）"));

    private SoundboardTexts() {}

    public static String guiTitle() {
        return "角笛サウンドボード";
    }

    public static String commandDescription() {
        return "角笛に音を割り当て、聞く音量を変える";
    }

    public static String displayName(String soundKey) {
        String canonical = HornAssignmentCodec.canonicalSoundKey(soundKey);
        if (canonical == null) {
            return "";
        }
        return NAMES.getOrDefault(canonical, canonical);
    }

    public static String description(String soundKey) {
        String canonical = HornAssignmentCodec.canonicalSoundKey(soundKey);
        if (canonical == null) {
            return "";
        }
        return DESCRIPTIONS.getOrDefault(canonical, "");
    }

    public static String clickAssign() {
        return "左クリックで割り当て";
    }

    public static String clickPreview() {
        return "右クリックで試し聞き（自分だけ）";
    }

    public static String assignedMarker() {
        return "▶ この角笛に割り当て中";
    }

    public static String hornLore(String displayName) {
        return "♪ " + displayName;
    }

    public static String needHorn() {
        return "ヤギの角笛を手に持ってから使ってください";
    }

    public static String assigned(String displayName) {
        return "角笛に " + displayName + " を割り当てました";
    }

    public static String volumeSet(int volume) {
        return "音量を " + volume + " にしました";
    }

    public static String volumeMuted() {
        return "音量を 0 にしました。ほかの人の角笛は聞こえません";
    }

    public static String volumeInvalid() {
        return "音量は 0〜100 の半角数字で";
    }

    public static String volumeUsage() {
        return "使い方: /soundboard volume <0〜100>";
    }

    public static String volumeShow(int volume) {
        return "いまの音量: " + volume + "（0〜100）";
    }

    public static String helpTitle() {
        return "サウンドボード";
    }

    public static String helpAssign() {
        return "/soundboard  ヤギの角笛を手に持って使うと、音を選んで割り当てられます";
    }

    public static String helpVolumeShow() {
        return "/soundboard volume  いまの音量を表示します";
    }

    public static String helpVolumeSet() {
        return "/soundboard volume <0〜100>  ほかの人の角笛の音量を自分用に変えます（0 で聞こえない）";
    }

    public static String playersOnly() {
        return "プレイヤーだけが使えます";
    }
}
