package dev.fugu.fishing.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable shared catalog of all 67 fish species.
 *
 * <p>Content (id / Japanese name / rarity / habitat tags) mirrors the authoritative
 * {@code dev.fugu.fishing.FishCatalog} in {@code fugu-fishing}; the sync is enforced
 * by {@code FishCoreCatalogSyncTest} in {@code fugu-fishing}. Habitat tags carry every
 * applicable coarse classification derived from the spawn conditions (e.g.
 * {@code starlight_whale} = {@code {OVERWORLD, END}}).
 */
public final class FishCoreCatalog {
    public static final int TOTAL_SPECIES = 67;

    private static final List<FishCoreSpecies> ALL;
    private static final Map<String, FishCoreSpecies> BY_ID;
    private static final Map<FishCoreRarity, List<FishCoreSpecies>> BY_RARITY;

    static {
        List<FishCoreSpecies> list = new ArrayList<>(TOTAL_SPECIES);

        // Common (20)
        list.add(sp("funa", "フナ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("aji", "アジ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("iwashi", "イワシ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("kawa_fugu", "川フグ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("kasago", "カサゴ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("dojou", "ドジョウ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("namazu", "ナマズ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("piranha", "ピラニア", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("wakasagi", "ワカサギ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("mekura_uo", "洞窟メクラウオ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("sango_haze", "サンゴハゼ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("magma_medaka", "マグマメダカ", FishCoreRarity.COMMON, FishCoreHabitat.NETHER_LAVA));
        list.add(sp("fish_bone", "魚の骨", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("shouyu_sashi", "しょう油差し", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("kingyo", "キンギョ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("guppy", "グッピー", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("mizukurage", "ミズクラゲ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("demekin", "デメキン", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("ika", "イカ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("tanago", "タナゴ", FishCoreRarity.COMMON, FishCoreHabitat.OVERWORLD));

        // Uncommon (19)
        list.add(sp("king_salmon", "大サーモン", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("madai", "マダイ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("unagi", "ウナギ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("hirame", "ヒラメ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("torafugu", "トラフグ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("black_bass", "ブラックバス", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("arowana", "ジャングルアロワナ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("koori_uo", "コオリウオ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("cave_trout", "ケイブトラウト", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("magma_kasago", "マグマカサゴ", FishCoreRarity.UNCOMMON, FishCoreHabitat.NETHER_LAVA));
        list.add(sp("suzuki", "スズキ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("akagani", "アカガニ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("nyuudou_kajika", "ニュウドウカジカ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("ise_ebi", "イセエビ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("nishikigoi", "ニシキゴイ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("kinsyake", "キンサケ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("tako", "タコ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("kame", "カメ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));
        list.add(sp("pinkkurage", "ピンククラゲ", FishCoreRarity.UNCOMMON, FishCoreHabitat.OVERWORLD));

        // Rare (14)
        list.add(sp("kuromaguro", "クロマグロ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("itou", "幻のイトウ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("chochin_anko", "チョウチンアンコウ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("golden_koi", "黄金鯉", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("angel_emperor", "エンゼルエンペラー", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("magma_maguro", "溶岩マグロ", FishCoreRarity.RARE, FishCoreHabitat.NETHER_LAVA));
        list.add(sp("ender_ray", "エンダーエイ", FishCoreRarity.RARE, FishCoreHabitat.END));
        list.add(sp("ecchi_gani", "エッチガニ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("kajiki", "カジキ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("robofish", "ロボフィッシュ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("omaewo_kesu_houhou", "Q:お前を消す方法", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("akaika", "アカイカ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("tatunootoshigo", "タツノオトシゴ", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));
        list.add(sp("ushigaeru", "ウシガエル", FishCoreRarity.RARE, FishCoreHabitat.OVERWORLD));

        // Epic (11)
        list.add(sp("ryugu_no_tsukai", "リュウグウノツカイ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("megalodon_pup", "メガロドン幼体", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("lava_utsubo_king", "溶岩ウツボ王", FishCoreRarity.EPIC, FishCoreHabitat.NETHER_LAVA));
        list.add(sp("chorus_coelacanth", "コーラスシーラカンス", FishCoreRarity.EPIC, FishCoreHabitat.END));
        list.add(sp("hoojirozame", "ホオジロザメ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("uo_wara", "うお(笑)", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("mirabo_ankou", "ミラボーアンコウ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("gyaku_ningyo", "逆人魚", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("kanta_fish", "カンタフィッシュ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("manbo", "マンボウ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));
        list.add(sp("kurione", "クリオネ", FishCoreRarity.EPIC, FishCoreHabitat.OVERWORLD));

        // Legendary (3)
        list.add(sp("golden_fugu_king", "伝説の黄金フグ王", FishCoreRarity.LEGENDARY, FishCoreHabitat.OVERWORLD));
        list.add(sp("starlight_whale", "星海のクジラ", FishCoreRarity.LEGENDARY,
                FishCoreHabitat.OVERWORLD, FishCoreHabitat.END));
        list.add(sp("gold_kanta_fish", "黄金カンタフィッシュ", FishCoreRarity.LEGENDARY,
                FishCoreHabitat.OVERWORLD, FishCoreHabitat.END));

        ALL = Collections.unmodifiableList(list);
        Map<String, FishCoreSpecies> byId = new LinkedHashMap<>();
        EnumMap<FishCoreRarity, List<FishCoreSpecies>> byRarity = new EnumMap<>(FishCoreRarity.class);
        for (FishCoreRarity r : FishCoreRarity.values()) {
            byRarity.put(r, new ArrayList<>());
        }
        for (FishCoreSpecies species : ALL) {
            if (byId.put(species.id(), species) != null) {
                throw new IllegalStateException("Duplicate fish id: " + species.id());
            }
            byRarity.get(species.rarity()).add(species);
        }
        BY_ID = Collections.unmodifiableMap(byId);
        EnumMap<FishCoreRarity, List<FishCoreSpecies>> frozen = new EnumMap<>(FishCoreRarity.class);
        for (Map.Entry<FishCoreRarity, List<FishCoreSpecies>> entry : byRarity.entrySet()) {
            frozen.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }
        BY_RARITY = Collections.unmodifiableMap(frozen);
    }

    private FishCoreCatalog() {}

    private static FishCoreSpecies sp(
            String id, String jaName, FishCoreRarity rarity, FishCoreHabitat... habitats) {
        return new FishCoreSpecies(id, jaName, rarity, Set.of(habitats));
    }

    public static List<FishCoreSpecies> all() {
        return ALL;
    }

    public static Optional<FishCoreSpecies> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.trim().toLowerCase(Locale.ROOT)));
    }

    public static List<FishCoreSpecies> byRarity(FishCoreRarity rarity) {
        Objects.requireNonNull(rarity, "rarity");
        return BY_RARITY.get(rarity);
    }

    public static int totalSpecies() {
        return ALL.size();
    }
}
