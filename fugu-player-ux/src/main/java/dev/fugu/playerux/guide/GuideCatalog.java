package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Material;

/**
 * B-287「冒険ガイド」の純データカタログ（7章×3ステップ＋章ゴール）。設計メモ §3 の表を正本とし、
 * 表示名・ヒント・コマンド・アイコン・関連コマンド案内を単一箇所に保持する。
 * ステップIDは {@link AdventureGuideSteps} の固定定数と一致させること。
 */
public final class GuideCatalog {

    public static final int TOTAL_STEPS = 21;

    /** 1ステップの表示データ。{@code command} は表示用（クリック実行はしない）。 */
    public record Step(
            String id,
            String title,
            String hint,
            String command,
            Material icon,
            String advancementKey) {

        public String chapterId() {
            int slash = id.indexOf('/');
            return slash < 0 ? id : id.substring(0, slash);
        }

        /** Companion ワイヤ形式のアイコンID（例 {@code minecraft:compass}）。 */
        public String wireIcon() {
            return wireIconOf(icon);
        }
    }

    /** 1章の表示データ（3ステップ＋関連案内）。 */
    public record Chapter(
            String id,
            String title,
            String subtitle,
            Material icon,
            String relatedNote,
            List<String> relatedCommands,
            List<Step> steps) {

        public Chapter {
            relatedCommands = List.copyOf(relatedCommands);
            steps = List.copyOf(steps);
        }

        /** 章番号（ch1 → 1）。 */
        public int number() {
            try {
                return Integer.parseInt(id.substring(2));
            } catch (RuntimeException ex) {
                return 0;
            }
        }

        public String displayTitle() {
            return "第" + number() + "章 " + title;
        }

        /** 章ゴール実績の表示名。 */
        public String goalTitle() {
            return displayTitle() + " 完了";
        }

        public String goalAdvancementKey() {
            return AdventureGuideSteps.goalAdvancementKey(id);
        }

        public String wireIcon() {
            return wireIconOf(icon);
        }
    }

    private static final List<Chapter> CHAPTERS = buildChapters();
    private static final Map<String, Chapter> CHAPTER_BY_ID = indexChapters(CHAPTERS);
    private static final Map<String, Step> STEP_BY_ID = indexSteps(CHAPTERS);
    private static final List<Step> ALL_STEPS = flattenSteps(CHAPTERS);

    private GuideCatalog() {}

    public static List<Chapter> chapters() {
        return CHAPTERS;
    }

    /** 章順の全21ステップ。 */
    public static List<Step> allSteps() {
        return ALL_STEPS;
    }

    public static Optional<Chapter> chapterById(String chapterId) {
        if (chapterId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(CHAPTER_BY_ID.get(chapterId));
    }

    public static Optional<Step> stepById(String stepId) {
        if (stepId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(STEP_BY_ID.get(stepId));
    }

    public static boolean isKnownStep(String stepId) {
        return stepId != null && STEP_BY_ID.containsKey(stepId);
    }

    public static Optional<Chapter> chapterOfStep(String stepId) {
        if (stepId == null) {
            return Optional.empty();
        }
        int slash = stepId.indexOf('/');
        return slash < 0 ? Optional.empty() : chapterById(stepId.substring(0, slash));
    }

    /** 達成済み集合から次の未達成ステップ（章順・ステップ順で最初のもの）。 */
    public static Optional<Step> nextStep(Set<String> doneSteps) {
        Set<String> done = doneSteps == null ? Set.of() : doneSteps;
        for (Step step : ALL_STEPS) {
            if (!done.contains(step.id())) {
                return Optional.of(step);
            }
        }
        return Optional.empty();
    }

    public static int doneCount(Set<String> doneSteps) {
        if (doneSteps == null || doneSteps.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (Step step : ALL_STEPS) {
            if (doneSteps.contains(step.id())) {
                count++;
            }
        }
        return count;
    }

    public static int doneCountInChapter(Set<String> doneSteps, Chapter chapter) {
        if (doneSteps == null || chapter == null) {
            return 0;
        }
        int count = 0;
        for (Step step : chapter.steps()) {
            if (doneSteps.contains(step.id())) {
                count++;
            }
        }
        return count;
    }

    public static boolean isGoalDone(Set<String> doneSteps, Chapter chapter) {
        if (chapter == null) {
            return false;
        }
        return doneCountInChapter(doneSteps, chapter) >= chapter.steps().size();
    }

    /** Material → ワイヤ用 {@code minecraft:<lower>} 表記。 */
    public static String wireIconOf(Material icon) {
        if (icon == null) {
            return "minecraft:paper";
        }
        return "minecraft:" + icon.name().toLowerCase(Locale.ROOT);
    }

    private static Step step(String id, String title, String hint, String command, Material icon) {
        return new Step(
                id,
                title,
                hint,
                command,
                icon,
                AdventureGuideSteps.stepAdvancementKey(id));
    }

    private static List<Chapter> buildChapters() {
        List<Chapter> chapters = new ArrayList<>(7);
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH1,
                        "はじめの一歩",
                        "基本操作・メニュー",
                        Material.COMPASS,
                        "まず /menu と /kasegi を開いて、拠点の導線に慣れましょう。",
                        List.of("/menu", "/kasegi", "/combat mode toggle", "/class", "/onboarding"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH1_MENU,
                                        "ふぐメニューを開く",
                                        "Hキー または /menu",
                                        "/menu",
                                        Material.COMPASS),
                                step(
                                        AdventureGuideSteps.CH1_KASEGI,
                                        "総合ガイドを開く",
                                        "/kasegi",
                                        "/kasegi",
                                        Material.BOOK),
                                step(
                                        AdventureGuideSteps.CH1_COMBAT_MODE,
                                        "戦闘モードを切り替える",
                                        "Gキー または /combat mode toggle",
                                        "/combat mode toggle",
                                        Material.IRON_SWORD))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH2,
                        "暮らしと稼ぎ",
                        "報酬・デイリー・実績",
                        Material.EMERALD,
                        "ログイン報酬とデイリー、実績報酬の受け取り口を確認しましょう。",
                        List.of("/loginreward", "/daily", "/achievements", "/bag", "/deathkeep", "/fugu claim"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH2_LOGIN,
                                        "ログイン報酬を確認する",
                                        "/loginreward",
                                        "/loginreward",
                                        Material.CHEST),
                                step(
                                        AdventureGuideSteps.CH2_DAILY,
                                        "デイリーお題を確認する",
                                        "/daily",
                                        "/daily",
                                        Material.CLOCK),
                                step(
                                        AdventureGuideSteps.CH2_ACHIEVEMENTS,
                                        "実績報酬を確認する",
                                        "/achievements（新ガイド実績の報酬もここで確認）",
                                        "/achievements",
                                        Material.PAPER))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH3,
                        "生活職",
                        "料理・釣り・仕事",
                        Material.WHEAT,
                        "素材を集めて料理・釣り・生活職で稼ぐ導線です。",
                        List.of("/cook", "/fish", "/life", "/alchemy"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH3_COOK,
                                        "料理を1品作る",
                                        "/cook（例: ふぐ刺し。魚＋だし昆布・まな板）",
                                        "/cook",
                                        Material.COOKED_COD),
                                step(
                                        AdventureGuideSteps.CH3_FISH,
                                        "魚を1匹釣り上げる",
                                        "/fish／釣り竿で水辺へ",
                                        "/fish",
                                        Material.FISHING_ROD),
                                step(
                                        AdventureGuideSteps.CH3_LIFE,
                                        "生活職の仕事を1回完了する",
                                        "/life（採掘・伐採・農林・畜産など）",
                                        "/life",
                                        Material.IRON_PICKAXE))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH4,
                        "戦闘と冒険",
                        "戦闘・ハント・レイド",
                        Material.DIAMOND_SWORD,
                        "職業とスキルを試して、協力ハントやレイドへ出発しましょう。",
                        List.of("/class", "/fuguskill", "/hunt", "/raid", "/party", "/jobskill", "/passives"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH4_COMBAT_SKILL,
                                        "戦闘スキルを1回発動する",
                                        "/class で職業選択 → /fuguskill 1 など",
                                        "/fuguskill 1",
                                        Material.BLAZE_POWDER),
                                step(
                                        AdventureGuideSteps.CH4_HUNT_HIT,
                                        "協力ハントのボスにダメージを与える",
                                        "/hunt join → /hunt start（1人から開始可）",
                                        "/hunt",
                                        Material.TRIDENT),
                                step(
                                        AdventureGuideSteps.CH4_RAID_ENTER,
                                        "レイドに入場する",
                                        "/raid start（Tier1 900コイン・ソロ可）",
                                        "/raid start",
                                        Material.TOTEM_OF_UNDYING))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH5,
                        "お金と取引",
                        "お店・オークション・株",
                        Material.GOLD_INGOT,
                        "お店・オークション・株でコインを増やす導線です。",
                        List.of(
                                "/shop",
                                "/auction",
                                "/kabu",
                                "/trade",
                                "/fugushop",
                                "/fuguholdings",
                                "/minionsell",
                                "/tax",
                                "/treasury"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH5_SHOP,
                                        "お店で売買を成立させる",
                                        "初期スポーン街で商人解放 → /shop",
                                        "/shop",
                                        Material.EMERALD),
                                step(
                                        AdventureGuideSteps.CH5_AUCTION,
                                        "オークションに出品する",
                                        "/auction（1コイン〜・同時5件まで）",
                                        "/auction",
                                        Material.BELL),
                                step(
                                        AdventureGuideSteps.CH5_MARKET,
                                        "株を1回売買する",
                                        "/kabu（1コイン〜・手数料0.5%）",
                                        "/kabu",
                                        Material.GOLD_NUGGET))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH6,
                        "遊びと社交",
                        "ガチャ・ラウンジ・音楽",
                        Material.FIREWORK_ROCKET,
                        "ガチャとラウンジ、音楽で遊んで社交しましょう。",
                        List.of(
                                "/gacha",
                                "/cointoss solo",
                                "/jb ui",
                                "/lounge",
                                "/chinchiro",
                                "/soundboard",
                                "/chatsound",
                                "/matome",
                                "/media voice"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH6_GACHA,
                                        "ガチャを1回引く",
                                        "/gacha（1回100コイン or チケット）",
                                        "/gacha",
                                        Material.TRAPPED_CHEST),
                                step(
                                        AdventureGuideSteps.CH6_LOUNGE,
                                        "コイントスを1回プレイする",
                                        "/cointoss solo（無料・1人で可）",
                                        "/cointoss solo",
                                        Material.GOLD_BLOCK),
                                step(
                                        AdventureGuideSteps.CH6_JUKEBOX,
                                        "ジュークボックス画面を開く",
                                        "/jb ui",
                                        "/jb ui",
                                        Material.JUKEBOX))));
        chapters.add(
                new Chapter(
                        AdventureGuideSteps.CH7,
                        "拡張・やり込み",
                        "討伐・鍛冶・ペット",
                        Material.NETHER_STAR,
                        "討伐・鍛冶・ペットでやり込み要素を回しましょう。",
                        List.of("/hunt", "/forge open", "/pet", "/runes", "/jobskill", "/passives", "/coords", "/map"),
                        List.of(
                                step(
                                        AdventureGuideSteps.CH7_HUNT_DEFEAT,
                                        "協力ハントのボスを討伐する",
                                        "/hunt（みんなで協力）",
                                        "/hunt",
                                        Material.DRAGON_HEAD),
                                step(
                                        AdventureGuideSteps.CH7_FORGE,
                                        "エンチャント鍛造を1回成功させる",
                                        "金床を Shift+右クリック／/forge open（ベース＋エンチャント素材＋コイン/XP）",
                                        "/forge open",
                                        Material.ANVIL),
                                step(
                                        AdventureGuideSteps.CH7_PET,
                                        "ペットをなでる／おやつをあげる",
                                        "/pet（契約はアレイ/ウーパールーパー/熱帯魚に Shift+右クリック）",
                                        "/pet",
                                        Material.BONE))));
        return List.copyOf(chapters);
    }

    private static Map<String, Chapter> indexChapters(List<Chapter> chapters) {
        Map<String, Chapter> map = new LinkedHashMap<>();
        for (Chapter chapter : chapters) {
            map.put(chapter.id(), chapter);
        }
        return Map.copyOf(map);
    }

    private static Map<String, Step> indexSteps(List<Chapter> chapters) {
        Map<String, Step> map = new LinkedHashMap<>();
        for (Chapter chapter : chapters) {
            for (Step step : chapter.steps()) {
                map.put(step.id(), step);
            }
        }
        return Map.copyOf(map);
    }

    private static List<Step> flattenSteps(List<Chapter> chapters) {
        List<Step> out = new ArrayList<>(TOTAL_STEPS);
        for (Chapter chapter : chapters) {
            out.addAll(chapter.steps());
        }
        return List.copyOf(out);
    }
}
