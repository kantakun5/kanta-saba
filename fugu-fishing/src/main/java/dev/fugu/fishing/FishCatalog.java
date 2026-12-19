package dev.fugu.fishing;

import dev.fugu.fishing.FishSpecies.SpawnRule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;
import org.bukkit.Material;

/**
 * Authoritative 67-species catalog and pure deterministic catch-rolling/pricing logic.
 */
public final class FishCatalog {
    public static final int TOTAL_SPECIES = 67;
    public static final int LUCK_LEVEL_CAP = 2048;
    public static final double LUCK_RARE_BOOST_MAX_PCT = 5.0;
    public static final double LUCK_MIN_SIZE_FLOOR_BOOST_MAX = 0.10;
    public static final double NABURA_RARE_BOOST_PCT = 10.0;

    private static final double RARE_PLUS_BASE_SUM =
            FishRarity.RARE.baseWeightPct()
                    + FishRarity.EPIC.baseWeightPct()
                    + FishRarity.LEGENDARY.baseWeightPct();

    public record RolledFish(
            FishSpecies species,
            double sizeCm,
            double weightKg,
            long sellCoins,
            boolean inNabura,
            BaitType baitUsed) {}

    public record RarityWeights(
            double commonPct,
            double uncommonPct,
            double rarePct,
            double epicPct,
            double legendaryPct) {
        public double forRarity(FishRarity rarity) {
            return switch (rarity) {
                case COMMON -> commonPct;
                case UNCOMMON -> uncommonPct;
                case RARE -> rarePct;
                case EPIC -> epicPct;
                case LEGENDARY -> legendaryPct;
            };
        }
    }

    private static final List<FishSpecies> ALL;
    private static final Map<String, FishSpecies> BY_ID;
    private static final Map<FishRarity, List<FishSpecies>> BY_RARITY;

    static {
        List<FishSpecies> list = new ArrayList<>(TOTAL_SPECIES);

        // Common (20)
        list.add(sp("funa", "フナ", FishRarity.COMMON, Material.COD, FishHabitat.RIVER, TimeWindow.ANY, WeatherReq.ANY, 15, 38, 0.90, 60, false, true, "川辺の定番魚"));
        list.add(sp("aji", "アジ", FishRarity.COMMON, Material.COD, FishHabitat.OCEAN, TimeWindow.ANY, WeatherReq.ANY, 18, 40, 0.85, 65, false, true, "群れで泳ぐ銀色の海魚"));
        list.add(sp("iwashi", "イワシ", FishRarity.COMMON, Material.COD, FishHabitat.OCEAN, TimeWindow.ANY, WeatherReq.ANY, 15, 32, 0.80, 60, false, "小回りの利く回遊魚"));
        list.add(sp("kawa_fugu", "川フグ", FishRarity.COMMON, Material.PUFFERFISH, FishHabitat.RIVER, TimeWindow.ANY, WeatherReq.ANY, 15, 35, 1.05, 80, false, "ぷっくり膨らむ淡水の珍客"));
        list.add(sp("kasago", "カサゴ", FishRarity.COMMON, Material.COD, FishHabitat.COLD_OCEAN, TimeWindow.ANY, WeatherReq.ANY, 20, 45, 1.05, 75, true, "冷たい岩礁に潜む根魚"));
        list.add(sp("dojou", "ドジョウ", FishRarity.COMMON, Material.COD, FishHabitat.SWAMP, TimeWindow.ANY, WeatherReq.ANY, 15, 34, 0.75, 70, false, "泥底を好むひげ魚"));
        list.add(sp("namazu", "ナマズ", FishRarity.COMMON, Material.COD, FishHabitat.SWAMP, TimeWindow.NIGHT, WeatherReq.ANY, 25, 55, 1.00, 95, false, true, "夜行性の大きなナマズ"));
        list.add(sp("piranha", "ピラニア", FishRarity.COMMON, Material.TROPICAL_FISH, FishHabitat.JUNGLE, TimeWindow.ANY, WeatherReq.ANY, 18, 42, 0.95, 90, false, true, "密林河川の鋭い牙魚"));
        list.add(sp("wakasagi", "ワカサギ", FishRarity.COMMON, Material.COD, FishHabitat.FROZEN, TimeWindow.ANY, WeatherReq.ANY, 15, 30, 0.70, 75, false, "氷の下で輝く小魚"));
        list.add(sp("mekura_uo", "洞窟メクラウオ", FishRarity.COMMON, Material.COD, FishHabitat.CAVE, TimeWindow.ANY, WeatherReq.ANY, 16, 38, 0.80, 95, false, "地底湖に棲む透明な魚"));
        list.add(sp("sango_haze", "サンゴハゼ", FishRarity.COMMON, Material.TROPICAL_FISH, FishHabitat.WARM_OCEAN, TimeWindow.DAY, WeatherReq.ANY, 15, 35, 0.85, 85, false, "サンゴ礁を彩る昼のハゼ"));
        list.add(sp("magma_medaka", "マグマメダカ", FishRarity.COMMON, Material.TROPICAL_FISH, FishHabitat.NETHER_LAVA, TimeWindow.ANY, WeatherReq.ANY, 18, 44, 1.15, 130, false, "溶岩海を泳ぐ耐熱の小魚"));
        list.add(sp("fish_bone", "魚の骨", FishRarity.COMMON, Material.COD, Set.of(FishHabitat.RIVER, FishHabitat.OCEAN, FishHabitat.WARM_OCEAN, FishHabitat.COLD_OCEAN, FishHabitat.SWAMP, FishHabitat.JUNGLE, FishHabitat.FROZEN, FishHabitat.CAVE), TimeWindow.ANY, WeatherReq.ANY, 12, 30, 0.65, 25, false, true, "誰かが食べ残した見事な骨"));
        list.add(sp("shouyu_sashi", "しょう油差し", FishRarity.COMMON, Material.COD, Set.of(FishHabitat.RIVER, FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 8, 16, 0.70, 40, false, true, "お弁当の定番がなぜか泳いでいる"));
        list.add(sp("kingyo", "キンギョ", FishRarity.COMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.DAY, WeatherReq.ANY, 12, 28, 0.80, 70, false, true, "縁日のように華やかな赤い小魚"));
        list.add(sp("guppy", "グッピー", FishRarity.COMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.JUNGLE, FishHabitat.WARM_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 8, 20, 0.75, 75, false, true, "鮮やかな尾びれが揺れる熱帯魚"));
        list.add(sp("mizukurage", "ミズクラゲ", FishRarity.COMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 15, 45, 0.65, 80, false, true, "波間をふわふわ漂う半透明のクラゲ"));
        list.add(sp("demekin", "デメキン", FishRarity.COMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.NIGHT, WeatherReq.ANY, 12, 28, 0.85, 85, false, true, "大きな瞳が愛らしい夜の金魚"));
        list.add(sp("ika", "イカ", FishRarity.COMMON, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 20, 55, 1.05, 110, false, true, "夜の海をゆったり漂う軟体魚"));
        list.add(sp("tanago", "タナゴ", FishRarity.COMMON, Material.COD, FishHabitat.RIVER, TimeWindow.DAY, WeatherReq.ANY, 6, 14, 0.75, 65, false, true, "淡い縞模様が愛らしい淡水の小魚"));

        // Uncommon (19)
        list.add(sp("king_salmon", "大サーモン", FishRarity.UNCOMMON, Material.SALMON, Set.of(FishHabitat.RIVER, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 40, 90, 1.00, 210, false, "力強く遡上する大鮭"));
        list.add(sp("madai", "マダイ", FishRarity.UNCOMMON, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.DAY, WeatherReq.ANY, 35, 82, 1.05, 230, false, true, "桜色の縁起物"));
        list.add(sp("unagi", "ウナギ", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.NIGHT, WeatherReq.ANY, 45, 90, 0.65, 250, false, true, "夜に動き出す細長い高級魚"));
        list.add(sp("hirame", "ヒラメ", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 35, 80, 0.90, 220, true, "海底に擬態する平たい魚"));
        list.add(sp("torafugu", "トラフグ", FishRarity.UNCOMMON, Material.PUFFERFISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 30, 70, 1.15, 280, false, "虎模様の高級フグ"));
        list.add(sp("black_bass", "ブラックバス", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.DAY, WeatherReq.ANY, 30, 72, 1.00, 190, false, true, "引きが強いゲームフィッシュ"));
        list.add(sp("arowana", "ジャングルアロワナ", FishRarity.UNCOMMON, Material.TROPICAL_FISH, FishHabitat.JUNGLE, TimeWindow.ANY, WeatherReq.ANY, 40, 88, 0.85, 260, false, "黄金の鱗を纏う熱帯魚"));
        list.add(sp("koori_uo", "コオリウオ", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.FROZEN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 32, 75, 0.85, 240, false, "氷点下の海を泳ぐ透き通る魚"));
        list.add(sp("cave_trout", "ケイブトラウト", FishRarity.UNCOMMON, Material.SALMON, FishHabitat.CAVE, TimeWindow.ANY, WeatherReq.ANY, 35, 80, 0.95, 270, false, "鍾乳洞の湧水に住む鱒"));
        list.add(sp("magma_kasago", "マグマカサゴ", FishRarity.UNCOMMON, Material.SALMON, FishHabitat.NETHER_LAVA, TimeWindow.ANY, WeatherReq.ANY, 38, 86, 1.20, 350, false, "紅蓮の鱗を持つ溶岩魚"));
        list.add(sp("suzuki", "スズキ", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.RIVER), TimeWindow.ANY, WeatherReq.ANY, 40, 85, 1.00, 210, false, true, "汽水域を回遊する銀鱗の出世魚"));
        list.add(sp("akagani", "アカガニ", FishRarity.UNCOMMON, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 20, 50, 1.10, 240, false, true, "立派なハサミを掲げる赤いカニ"));
        list.add(sp("nyuudou_kajika", "ニュウドウカジカ", FishRarity.UNCOMMON, Material.PUFFERFISH, Set.of(FishHabitat.COLD_OCEAN, FishHabitat.OCEAN), TimeWindow.ANY, WeatherReq.ANY, 30, 65, 1.05, 260, true, true, "深海から来た哀愁ただよう珍魚"));
        list.add(sp("ise_ebi", "イセエビ", FishRarity.UNCOMMON, Material.SALMON, Set.of(FishHabitat.WARM_OCEAN, FishHabitat.OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 25, 55, 1.15, 290, false, true, "夜の岩礁に潜む豪華な海老"));
        list.add(sp("nishikigoi", "ニシキゴイ", FishRarity.UNCOMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.DAY, WeatherReq.ANY, 40, 88, 1.00, 300, false, true, "紅白の模様が美しい泳ぐ宝石"));
        list.add(sp("kinsyake", "キンサケ", FishRarity.UNCOMMON, Material.SALMON, Set.of(FishHabitat.RIVER, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 40, 85, 1.00, 230, false, true, "銀色の体で川を遡上する鮭"));
        list.add(sp("tako", "タコ", FishRarity.UNCOMMON, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 30, 90, 1.05, 250, false, true, "8本の腕を器用に使う海の知恵者"));
        list.add(sp("kame", "カメ", FishRarity.UNCOMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.DAY, WeatherReq.ANY, 30, 80, 1.05, 260, false, true, "ゆっくりと大海を旅する甲羅の賢者"));
        list.add(sp("pinkkurage", "ピンククラゲ", FishRarity.UNCOMMON, Material.TROPICAL_FISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 12, 38, 0.65, 220, false, true, "桃色に淡く輝く幻想的なクラゲ"));

        // Rare (14)
        list.add(sp("kuromaguro", "クロマグロ", FishRarity.RARE, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 80, 150, 1.25, 720, true, true, "外洋を疾走する黒いダイヤ"));
        list.add(sp("itou", "幻のイトウ", FishRarity.RARE, Material.SALMON, Set.of(FishHabitat.RIVER, FishHabitat.FROZEN), TimeWindow.ANY, WeatherReq.ANY, 70, 145, 1.05, 680, false, true, "寒冷地の清流に潜む幻魚"));
        list.add(sp("chochin_anko", "チョウチンアンコウ", FishRarity.RARE, Material.PUFFERFISH, Set.of(FishHabitat.OCEAN, FishHabitat.CAVE), TimeWindow.NIGHT, WeatherReq.ANY, 55, 120, 1.10, 700, true, true, "深闇で発光器を揺らす怪魚"));
        list.add(sp("golden_koi", "黄金鯉", FishRarity.RARE, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP), TimeWindow.ANY, WeatherReq.RAIN, 50, 110, 1.00, 760, false, "雨の日にだけ現れる金色の鯉"));
        list.add(sp("angel_emperor", "エンゼルエンペラー", FishRarity.RARE, Material.TROPICAL_FISH, Set.of(FishHabitat.WARM_OCEAN, FishHabitat.JUNGLE), TimeWindow.DAY, WeatherReq.ANY, 50, 105, 0.85, 620, false, "陽光に輝く極彩色の皇帝魚"));
        list.add(sp("magma_maguro", "溶岩マグロ", FishRarity.RARE, Material.SALMON, FishHabitat.NETHER_LAVA, TimeWindow.ANY, WeatherReq.ANY, 75, 148, 1.35, 900, false, "マグマを裂いて泳ぐ大型魚"));
        list.add(sp("ender_ray", "エンダーエイ", FishRarity.RARE, Material.TROPICAL_FISH, FishHabitat.END_WATER, TimeWindow.ANY, WeatherReq.ANY, 65, 140, 0.95, 950, false, "虚空の波動を纏う紫のエイ"));
        list.add(sp("ecchi_gani", "エッチガニ", FishRarity.RARE, Material.SALMON, Set.of(FishHabitat.WARM_OCEAN, FishHabitat.OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 28, 62, 1.10, 680, false, true, "夜の海辺で怪しく光る話題のカニ"));
        list.add(sp("kajiki", "カジキ", FishRarity.RARE, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.DAY, WeatherReq.ANY, 110, 210, 1.20, 780, true, true, "鋭い吻で大海原を切り裂く高速魚"));
        list.add(sp("robofish", "ロボフィッシュ", FishRarity.RARE, Material.COD, Set.of(FishHabitat.CAVE, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 45, 105, 1.35, 820, false, true, "金属の鱗が駆動音を立てる機械魚"));
        list.add(sp("omaewo_kesu_houhou", "Q:お前を消す方法", FishRarity.RARE, Material.TROPICAL_FISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN, FishHabitat.FROZEN), TimeWindow.ANY, WeatherReq.ANY, 80, 160, 0.95, 880, false, true, "何について調べますか？"));
        list.add(sp("akaika", "アカイカ", FishRarity.RARE, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 45, 110, 1.35, 780, true, true, "深い海を赤く染めて泳ぐ大型のイカ"));
        list.add(sp("tatunootoshigo", "タツノオトシゴ", FishRarity.RARE, Material.TROPICAL_FISH, FishHabitat.WARM_OCEAN, TimeWindow.DAY, WeatherReq.ANY, 6, 20, 0.85, 640, false, true, "海草に擬態する愛らしい竜の末裔"));
        list.add(sp("ushigaeru", "ウシガエル", FishRarity.RARE, Material.COD, Set.of(FishHabitat.SWAMP, FishHabitat.RIVER), TimeWindow.NIGHT, WeatherReq.ANY, 15, 32, 1.15, 700, false, true, "夜の沼に響く低い鳴き声の主"));

        // Epic (11)
        list.add(sp("ryugu_no_tsukai", "リュウグウノツカイ", FishRarity.EPIC, Material.SALMON, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 140, 260, 0.65, 1900, true, "夜の深海から浮かぶ神秘の帯魚"));
        list.add(sp("megalodon_pup", "メガロドン幼体", FishRarity.EPIC, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 120, 240, 1.35, 2100, true, "古代の覇者の若き末裔"));
        list.add(sp("lava_utsubo_king", "溶岩ウツボ王", FishRarity.EPIC, Material.PUFFERFISH, FishHabitat.NETHER_LAVA, TimeWindow.ANY, WeatherReq.ANY, 110, 245, 1.20, 2600, false, "ネザー溶岩湖の主"));
        list.add(sp("chorus_coelacanth", "コーラスシーラカンス", FishRarity.EPIC, Material.SALMON, FishHabitat.END_WATER, TimeWindow.ANY, WeatherReq.ANY, 105, 230, 1.25, 2800, false, "エンドの水辺に生き残った生きた化石"));
        list.add(sp("hoojirozame", "ホオジロザメ", FishRarity.EPIC, Material.COD, Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 150, 290, 1.35, 2050, true, true, "外洋に君臨する白銀の捕食者"));
        list.add(sp("uo_wara", "うお(笑)", FishRarity.EPIC, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.SWAMP, FishHabitat.OCEAN), TimeWindow.ANY, WeatherReq.ANY, 35, 80, 0.90, 2100, false, true, "すべてを冷笑する謎の微笑み魚"));
        list.add(sp("mirabo_ankou", "ミラボーアンコウ", FishRarity.EPIC, Material.PUFFERFISH, Set.of(FishHabitat.OCEAN, FishHabitat.CAVE), TimeWindow.NIGHT, WeatherReq.ANY, 75, 165, 1.15, 2200, true, true, "怪光で獲物を誘う深淵の怪魚"));
        list.add(sp("gyaku_ningyo", "逆人魚", FishRarity.EPIC, Material.SALMON, Set.of(FishHabitat.WARM_OCEAN, FishHabitat.OCEAN), TimeWindow.NIGHT, WeatherReq.ANY, 110, 200, 1.00, 2350, false, true, "上半身が魚で下半身が人の珍伝説"));
        list.add(sp("kanta_fish", "カンタフィッシュ", FishRarity.EPIC, Material.TROPICAL_FISH, Set.of(FishHabitat.RIVER, FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.ANY, WeatherReq.ANY, 85, 180, 1.10, 2500, false, true, "どこか見覚えのある風格漂う大魚"));
        list.add(sp("manbo", "マンボウ", FishRarity.EPIC, Material.TROPICAL_FISH, Set.of(FishHabitat.OCEAN, FishHabitat.WARM_OCEAN), TimeWindow.DAY, WeatherReq.ANY, 120, 320, 1.35, 2100, true, true, "巨体でゆったり漂う海の太陽"));
        list.add(sp("kurione", "クリオネ", FishRarity.EPIC, Material.TROPICAL_FISH, Set.of(FishHabitat.COLD_OCEAN, FishHabitat.FROZEN), TimeWindow.ANY, WeatherReq.ANY, 2, 6, 0.80, 1900, true, true, "流氷の海を舞う天使のような珍魚"));

        // Legendary (3)
        list.add(sp("golden_fugu_king", "伝説の黄金フグ王", FishRarity.LEGENDARY, Material.PUFFERFISH, Set.of(FishHabitat.WARM_OCEAN, FishHabitat.OCEAN), TimeWindow.NIGHT, WeatherReq.RAIN, 180, 360, 1.30, 6500, false, "嵐の夜に降臨する黄金のフグ帝王"));
        list.add(
                new FishSpecies(
                        "starlight_whale",
                        "星海のクジラ",
                        FishRarity.LEGENDARY,
                        Material.TROPICAL_FISH,
                        List.of(
                                new SpawnRule(Set.of(FishHabitat.END_WATER), TimeWindow.ANY, WeatherReq.ANY),
                                new SpawnRule(
                                        Set.of(FishHabitat.OCEAN, FishHabitat.COLD_OCEAN),
                                        TimeWindow.NIGHT,
                                        WeatherReq.RAIN)),
                        240,
                        450,
                        1.40,
                        8500,
                        true,
                        false,
                        "星屑の光を背負う伝説の巨鯨"));
        list.add(
                new FishSpecies(
                        "gold_kanta_fish",
                        "黄金カンタフィッシュ",
                        FishRarity.LEGENDARY,
                        Material.PUFFERFISH,
                        List.of(
                                new SpawnRule(Set.of(FishHabitat.END_WATER), TimeWindow.ANY, WeatherReq.ANY),
                                new SpawnRule(
                                        Set.of(FishHabitat.OCEAN, FishHabitat.RIVER),
                                        TimeWindow.NIGHT,
                                        WeatherReq.RAIN)),
                        180,
                        380,
                        1.35,
                        7777,
                        false,
                        true,
                        "黄金に輝く究極のカンタフィッシュ"));

        ALL = Collections.unmodifiableList(list);
        Map<String, FishSpecies> byId = new LinkedHashMap<>();
        EnumMap<FishRarity, List<FishSpecies>> byRarity = new EnumMap<>(FishRarity.class);
        for (FishRarity r : FishRarity.values()) {
            byRarity.put(r, new ArrayList<>());
        }
        for (FishSpecies species : ALL) {
            if (byId.put(species.id(), species) != null) {
                throw new IllegalStateException("Duplicate fish id: " + species.id());
            }
            byRarity.get(species.rarity()).add(species);
        }
        BY_ID = Collections.unmodifiableMap(byId);
        EnumMap<FishRarity, List<FishSpecies>> frozen = new EnumMap<>(FishRarity.class);
        for (Map.Entry<FishRarity, List<FishSpecies>> entry : byRarity.entrySet()) {
            frozen.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }
        BY_RARITY = Collections.unmodifiableMap(frozen);
    }

    private FishCatalog() {}

    private static FishSpecies sp(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            FishHabitat habitat,
            TimeWindow timeWindow,
            WeatherReq weatherReq,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            String flavorNote) {
        return sp(
                id,
                jaName,
                rarity,
                material,
                habitat,
                timeWindow,
                weatherReq,
                minCm,
                maxCm,
                densityFactor,
                basePriceCoins,
                deepSea,
                false,
                flavorNote);
    }

    private static FishSpecies sp(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            FishHabitat habitat,
            TimeWindow timeWindow,
            WeatherReq weatherReq,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            boolean customTexture,
            String flavorNote) {
        return sp(
                id,
                jaName,
                rarity,
                material,
                EnumSet.of(habitat),
                timeWindow,
                weatherReq,
                minCm,
                maxCm,
                densityFactor,
                basePriceCoins,
                deepSea,
                customTexture,
                flavorNote);
    }

    private static FishSpecies sp(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            Set<FishHabitat> habitats,
            TimeWindow timeWindow,
            WeatherReq weatherReq,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            String flavorNote) {
        return sp(
                id,
                jaName,
                rarity,
                material,
                habitats,
                timeWindow,
                weatherReq,
                minCm,
                maxCm,
                densityFactor,
                basePriceCoins,
                deepSea,
                false,
                flavorNote);
    }

    private static FishSpecies sp(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            Set<FishHabitat> habitats,
            TimeWindow timeWindow,
            WeatherReq weatherReq,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            boolean customTexture,
            String flavorNote) {
        return new FishSpecies(
                id,
                jaName,
                rarity,
                material,
                List.of(new SpawnRule(habitats, timeWindow, weatherReq)),
                minCm,
                maxCm,
                densityFactor,
                basePriceCoins,
                deepSea,
                customTexture,
                flavorNote);
    }

    public static List<FishSpecies> all() {
        return ALL;
    }

    public static Optional<FishSpecies> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.trim().toLowerCase(Locale.ROOT)));
    }

    public static List<FishSpecies> byRarity(FishRarity rarity) {
        Objects.requireNonNull(rarity, "rarity");
        return BY_RARITY.get(rarity);
    }

    public static int clampLuckLevel(int luckLevel) {
        return clampLuckLevel(luckLevel, LUCK_LEVEL_CAP);
    }

    public static int clampLuckLevel(int luckLevel, int luckLevelCap) {
        int cap = Math.max(0, luckLevelCap);
        return Math.max(0, Math.min(cap, luckLevel));
    }

    public static double luckRareBoostPct(int luckLevel) {
        return luckRareBoostPct(luckLevel, LUCK_LEVEL_CAP);
    }

    public static double luckRareBoostPct(int luckLevel, int luckLevelCap) {
        int cap = Math.max(0, luckLevelCap);
        int clamped = clampLuckLevel(luckLevel, cap);
        if (cap <= 0 || clamped <= 0) {
            return 0.0;
        }
        return LUCK_RARE_BOOST_MAX_PCT * Math.sqrt(clamped / (double) cap);
    }

    public static double luckMinSizeFloorBoost(int luckLevel) {
        return luckMinSizeFloorBoost(luckLevel, LUCK_LEVEL_CAP);
    }

    public static double luckMinSizeFloorBoost(int luckLevel, int luckLevelCap) {
        int cap = Math.max(0, luckLevelCap);
        int clamped = clampLuckLevel(luckLevel, cap);
        if (cap <= 0 || clamped <= 0) {
            return 0.0;
        }
        return LUCK_MIN_SIZE_FLOOR_BOOST_MAX * Math.sqrt(clamped / (double) cap);
    }

    public static RarityWeights computeRarityWeights(
            FishHabitat habitat, int luckLevel, BaitType bait, boolean inNabura) {
        return computeRarityWeights(habitat, luckLevel, LUCK_LEVEL_CAP, bait, inNabura);
    }

    public static RarityWeights computeRarityWeights(
            FishHabitat habitat, int luckLevel, int luckLevelCap, BaitType bait, boolean inNabura) {
        Objects.requireNonNull(habitat, "habitat");
        double rarePlusShift = luckRareBoostPct(luckLevel, luckLevelCap);
        if (inNabura) {
            rarePlusShift += NABURA_RARE_BOOST_PCT;
        }
        double legendaryDirectShift = 0.0;
        if (bait != null) {
            switch (bait) {
                case WORM -> rarePlusShift += 3.0;
                case GLOW_LURE -> rarePlusShift += 4.0;
                case MAGMA_BAIT -> {
                    if (habitat == FishHabitat.NETHER_LAVA) {
                        rarePlusShift += 8.0;
                    }
                }
                case GOLDEN_CHUM -> legendaryDirectShift += 1.0;
            }
        }

        double maxShift = FishRarity.COMMON.baseWeightPct();
        double totalShift = rarePlusShift + legendaryDirectShift;
        if (totalShift > maxShift && totalShift > 0.0) {
            double scale = maxShift / totalShift;
            rarePlusShift *= scale;
            legendaryDirectShift *= scale;
            totalShift = maxShift;
        }

        double commonPct = Math.max(0.0, FishRarity.COMMON.baseWeightPct() - totalShift);
        double uncommonPct = FishRarity.UNCOMMON.baseWeightPct();
        double rarePct =
                FishRarity.RARE.baseWeightPct()
                        + rarePlusShift * (FishRarity.RARE.baseWeightPct() / RARE_PLUS_BASE_SUM);
        double epicPct =
                FishRarity.EPIC.baseWeightPct()
                        + rarePlusShift * (FishRarity.EPIC.baseWeightPct() / RARE_PLUS_BASE_SUM);
        double legendaryPct =
                FishRarity.LEGENDARY.baseWeightPct()
                        + rarePlusShift * (FishRarity.LEGENDARY.baseWeightPct() / RARE_PLUS_BASE_SUM)
                        + legendaryDirectShift;

        return new RarityWeights(commonPct, uncommonPct, rarePct, epicPct, legendaryPct);
    }

    public static FishRarity rollRarity(RarityWeights weights, RandomGenerator rng) {
        double total =
                weights.commonPct()
                        + weights.uncommonPct()
                        + weights.rarePct()
                        + weights.epicPct()
                        + weights.legendaryPct();
        double roll = rng.nextDouble() * total;
        double acc = weights.commonPct();
        if (roll < acc) {
            return FishRarity.COMMON;
        }
        acc += weights.uncommonPct();
        if (roll < acc) {
            return FishRarity.UNCOMMON;
        }
        acc += weights.rarePct();
        if (roll < acc) {
            return FishRarity.RARE;
        }
        acc += weights.epicPct();
        if (roll < acc) {
            return FishRarity.EPIC;
        }
        return FishRarity.LEGENDARY;
    }

    public static RolledFish rollCatch(
            FishHabitat habitat,
            long worldTime,
            boolean storm,
            boolean thunder,
            int luckLevel,
            BaitType bait,
            boolean inNabura,
            RandomGenerator rng) {
        return rollCatch(habitat, worldTime, storm, thunder, luckLevel, LUCK_LEVEL_CAP, bait, inNabura, rng);
    }

    public static RolledFish rollCatch(
            FishHabitat habitat,
            long worldTime,
            boolean storm,
            boolean thunder,
            int luckLevel,
            int luckLevelCap,
            BaitType bait,
            boolean inNabura,
            RandomGenerator rng) {
        Objects.requireNonNull(habitat, "habitat");
        Objects.requireNonNull(rng, "rng");

        RarityWeights weights = computeRarityWeights(habitat, luckLevel, luckLevelCap, bait, inNabura);
        FishRarity rolledRarity = rollRarity(weights, rng);
        List<FishSpecies> candidates =
                resolveCandidates(habitat, rolledRarity, worldTime, storm, thunder);

        FishSpecies chosen = pickWeightedSpecies(candidates, bait, rng);
        double sizeCm = rollSizeCm(chosen, luckLevel, luckLevelCap, bait, rng);
        double weightKg = calculateWeightKg(chosen, sizeCm);
        long sellCoins = calculateSellCoins(chosen, sizeCm, false);
        return new RolledFish(chosen, sizeCm, weightKg, sellCoins, inNabura, bait);
    }

    static List<FishSpecies> resolveCandidates(
            FishHabitat habitat,
            FishRarity rolledRarity,
            long worldTime,
            boolean storm,
            boolean thunder) {
        if (habitat == FishHabitat.NETHER_LAVA) {
            return resolveNetherCandidates(rolledRarity);
        }
        if (habitat == FishHabitat.END_WATER) {
            return resolveEndCandidates(rolledRarity, worldTime, storm, thunder);
        }
        return resolveOverworldCandidates(habitat, rolledRarity, worldTime, storm, thunder);
    }

    private static List<FishSpecies> resolveNetherCandidates(FishRarity rolledRarity) {
        FishRarity[] order = rarityStepDown(rolledRarity);
        for (FishRarity r : order) {
            List<FishSpecies> list = new ArrayList<>();
            for (FishSpecies s : BY_RARITY.get(r)) {
                if (s.matchesHabitat(FishHabitat.NETHER_LAVA)) {
                    list.add(s);
                }
            }
            if (!list.isEmpty()) {
                return list;
            }
        }
        throw new IllegalStateException("No NETHER_LAVA species configured");
    }

    private static List<FishSpecies> resolveEndCandidates(
            FishRarity rolledRarity, long worldTime, boolean storm, boolean thunder) {
        if (rolledRarity.isRareOrAbove()) {
            List<FishSpecies> endStrict = new ArrayList<>();
            for (FishSpecies s : BY_RARITY.get(rolledRarity)) {
                if (s.matches(FishHabitat.END_WATER, worldTime, storm, thunder)) {
                    endStrict.add(s);
                }
            }
            if (!endStrict.isEmpty()) {
                return endStrict;
            }
        }
        // Cleanly fall back to CAVE / NIGHT / OCEAN species for COMMON / UNCOMMON
        List<FishSpecies> fallback = new ArrayList<>();
        for (FishSpecies s : BY_RARITY.get(rolledRarity)) {
            if (s.matchesHabitat(FishHabitat.NETHER_LAVA)) {
                continue;
            }
            if (s.matchesHabitat(FishHabitat.CAVE)
                    || s.matchesHabitat(FishHabitat.OCEAN)
                    || s.primaryTimeWindow() == TimeWindow.NIGHT) {
                fallback.add(s);
            }
        }
        if (!fallback.isEmpty()) {
            return fallback;
        }
        return BY_RARITY.get(FishRarity.COMMON);
    }

    private static List<FishSpecies> resolveOverworldCandidates(
            FishHabitat habitat,
            FishRarity rolledRarity,
            long worldTime,
            boolean storm,
            boolean thunder) {
        // 1. Strict match stepping down rarity if the habitat lacks a match at the rolled tier
        for (FishRarity r : rarityStepDown(rolledRarity)) {
            List<FishSpecies> strict = new ArrayList<>();
            for (FishSpecies s : BY_RARITY.get(r)) {
                if (s.matches(habitat, worldTime, storm, thunder)) {
                    strict.add(s);
                }
            }
            if (!strict.isEmpty()) {
                return strict;
            }
        }

        // 2. Habitat match relaxing time/weather (e.g., WARM_OCEAN at night where COMMON sango_haze is DAY)
        for (FishRarity r : rarityStepDown(rolledRarity)) {
            List<FishSpecies> byHab = new ArrayList<>();
            for (FishSpecies s : BY_RARITY.get(r)) {
                if (s.matchesHabitat(habitat)) {
                    byHab.add(s);
                }
            }
            if (!byHab.isEmpty()) {
                return byHab;
            }
        }

        // 3. Final safe fallback to OCEAN/RIVER COMMON
        List<FishSpecies> safe = new ArrayList<>();
        for (FishSpecies s : BY_RARITY.get(FishRarity.COMMON)) {
            if (s.matchesHabitat(FishHabitat.OCEAN) || s.matchesHabitat(FishHabitat.RIVER)) {
                safe.add(s);
            }
        }
        return safe;
    }

    private static FishRarity[] rarityStepDown(FishRarity start) {
        return switch (start) {
            case LEGENDARY ->
                    new FishRarity[] {
                        FishRarity.LEGENDARY,
                        FishRarity.EPIC,
                        FishRarity.RARE,
                        FishRarity.UNCOMMON,
                        FishRarity.COMMON
                    };
            case EPIC ->
                    new FishRarity[] {
                        FishRarity.EPIC, FishRarity.RARE, FishRarity.UNCOMMON, FishRarity.COMMON
                    };
            case RARE -> new FishRarity[] {FishRarity.RARE, FishRarity.UNCOMMON, FishRarity.COMMON};
            case UNCOMMON -> new FishRarity[] {FishRarity.UNCOMMON, FishRarity.COMMON};
            case COMMON -> new FishRarity[] {FishRarity.COMMON};
        };
    }

    private static FishSpecies pickWeightedSpecies(
            List<FishSpecies> candidates, BaitType bait, RandomGenerator rng) {
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        double totalWeight = 0.0;
        double[] weights = new double[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            FishSpecies s = candidates.get(i);
            double w = (bait == BaitType.GLOW_LURE && s.isNightCaveOrDeep()) ? 2.0 : 1.0;
            weights[i] = w;
            totalWeight += w;
        }
        double roll = rng.nextDouble() * totalWeight;
        double acc = 0.0;
        for (int i = 0; i < candidates.size(); i++) {
            acc += weights[i];
            if (roll < acc) {
                return candidates.get(i);
            }
        }
        return candidates.get(candidates.size() - 1);
    }

    public static double rollSizeCm(
            FishSpecies species, int luckLevel, BaitType bait, RandomGenerator rng) {
        return rollSizeCm(species, luckLevel, LUCK_LEVEL_CAP, bait, rng);
    }

    public static double rollSizeCm(
            FishSpecies species, int luckLevel, int luckLevelCap, BaitType bait, RandomGenerator rng) {
        double floorBoost = luckMinSizeFloorBoost(luckLevel, luckLevelCap);
        double effectiveMin = species.minCm() + (species.maxCm() - species.minCm()) * floorBoost;
        effectiveMin = Math.min(species.maxCm(), effectiveMin);

        // Symmetric triangular distribution around midpoint
        double t = (rng.nextDouble() + rng.nextDouble()) * 0.5;
        double raw = effectiveMin + t * (species.maxCm() - effectiveMin);
        if (bait == BaitType.GOLDEN_CHUM) {
            raw *= 1.20;
        }
        double clamped = Math.max(species.minCm(), Math.min(species.absoluteMaxCm(), raw));
        return round1(clamped);
    }

    public static double applyMinigameSizeBonus(FishSpecies species, double baseSizeCm, double bonusFraction) {
        double boosted = baseSizeCm * (1.0 + Math.max(0.0, bonusFraction));
        return round1(Math.min(species.absoluteMaxCm(), boosted));
    }

    public static double calculateWeightKg(FishSpecies species, double sizeCm) {
        double raw = 0.000018 * sizeCm * sizeCm * sizeCm * species.densityFactor();
        double rounded = Math.round(raw * 100.0) / 100.0;
        return Math.max(0.01, rounded);
    }

    public static long calculateSellCoins(FishSpecies species, double sizeCm, boolean minigameBonus) {
        double mid = species.midCm();
        double ratio = mid <= 0.0 ? 1.0 : sizeCm / mid;
        double clampedRatio = Math.max(0.70, Math.min(1.80, ratio));
        double mult = minigameBonus ? 1.30 : 1.00;
        return Math.max(1L, Math.round(species.basePriceCoins() * clampedRatio * mult));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
