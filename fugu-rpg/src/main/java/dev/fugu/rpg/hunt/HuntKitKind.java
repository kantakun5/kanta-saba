package dev.fugu.rpg.hunt;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossWeaknessCatalog;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;

/** Selectable hunt bosses. Nikillum and Cho'Gath stay fully compatible alongside B-190 bosses. */
public enum HuntKitKind {
    NIKILLUM(
            "nikillum",
            "ニッキルム",
            "nikillum",
            5.0d,
            1.0d,
            Material.IRON_SWORD,
            "2〜6人（ソロ可）",
            "★★☆☆ 鋸刃",
            "nikillum 4技。横に歩く。職が正解",
            false,
            List.of("niki", "ニッキルム"),
            List.of(
                    "・のこぎり: 前方扇状の2連斬撃（横歩きで回避）",
                    "・回転はさみ: 周囲10m広範囲＋打ち上げ（円の外へ）",
                    "・ビーム〔70%〕: 直線照射（横歩き / 採掘で中断）",
                    "・ビームからのこ〔40%〕: 照射から追撃斬りの連携")),
    CHOGATH(
            "chogath",
            "チョガス",
            "chogath",
            2.2d,
            1.1d,
            Material.AMETHYST_SHARD,
            "2〜6人（ソロ可）",
            "★★★☆ 虚無",
            "chogath 4技。地割れ・棘。横に歩く。職スキルが正解",
            true,
            List.of("cho", "チョガス"),
            List.of(
                    "・地割れ: 足元指定の打ち上げ（円の外へ）",
                    "・棘: 前方扇状の連続棘（横に一歩）",
                    "・雄叫び〔70%〕: 前方扇状デバフ（横歩き / 醸造で解除）",
                    "・捕食〔40%〕: 至近距離の大噛みつき（距離を取る）")),
    IGNIS_REX(
            "ignis_rex",
            "紅蓮竜帝・イグニスレックス",
            "ignis_rex",
            1.85d,
            1.25d,
            Material.BLAZE_POWDER,
            "2〜6人（ソロ可）",
            "★★★☆ 紅蓮",
            "ignis_rex 4技。炎竜ブレス・メテオ・安全リング回避。職スキルが正解",
            true,
            List.of("ignis", "rex", "イグニス", "紅蓮竜帝"),
            List.of(
                    "・炎竜ブレス掃射: 前方広角の紅蓮ブレス（側面へ退避）",
                    "・紅蓮尾撃: 周囲360°の吹き飛ばし（距離を取る / 建築で耐える）",
                    "・メテオストンプ〔70%〕: 複数の隕石着弾円（着弾点から離脱）",
                    "・インフェルノノヴァ〔40%〕: 内外爆破・中距離の安全リングへ退避")),
    GLACIES_MECH(
            "glacies_mech",
            "氷結機神・グラキエス",
            "glacies_mech",
            1.80d,
            1.35d,
            Material.BLUE_ICE,
            "2〜6人（ソロ可）",
            "★★★★ 氷結",
            "glacies_mech 4技。氷槍三連射・氷牢・内側退避。職スキルが正解",
            true,
            List.of("glacies", "mech", "グラキエス", "氷結機神"),
            List.of(
                    "・氷槍三連射: 狙い撃つ直線3連射（横移動 / 採掘で中断）",
                    "・氷牢拘束: 足元凍結＋鈍足（円の外へ / 醸造で解除）",
                    "・ブリザードリング〔70%〕: 外周吹雪・ボス近傍の内側が安全地帯",
                    "・アブソリュートゼロ〔40%〕: 極寒大爆発（外周退避 / 支え・回復）")),
    ASHVALD(
            "ashvald",
            "灰燼の覇王・アシュヴァルド",
            "",
            2.0d,
            1.0d,
            Material.NETHERITE_SWORD,
            "2〜6人（ソロ可）",
            "★★★★★ 絶望",
            "ashvald 2形態。ディレイ大剣＆初見殺し4技。赤AoEと閃光を見極めろ",
            true,
            List.of("ashvald", "ash", "アシュヴァルド", "灰燼"),
            List.of(
                    "・灰燼の大振り / 地引き突進: 溜めディレイ二連薙ぎと14m突進斬り上げ",
                    "・偽装硬直 / 灰の落雷: 片膝の罠から360°逆襲＆同一座標の時間差二次爆発",
                    "・溶鉄覚醒〔55%〕: 大剣を突き立て無敵点火、第2形態へ移行",
                    "・天墜滅砕 / 処刑三連〔第2形態〕: 急降下→外周衝撃波＆超ディレイ三連＋溶鉄裂波"));

    private final String id;
    private final String displayName;
    private final String modelId;
    private final double bossScale;
    private final double hpMultiplier;
    private final Material icon;
    private final String recommendedPlayers;
    private final String difficulty;
    private final String hint;
    private final boolean defeatClip;
    private final List<String> aliases;
    private final List<String> moveLoreLines;

    HuntKitKind(
            String id,
            String displayName,
            String modelId,
            double bossScale,
            double hpMultiplier,
            Material icon,
            String recommendedPlayers,
            String difficulty,
            String hint,
            boolean defeatClip,
            List<String> aliases,
            List<String> moveLoreLines) {
        this.id = id;
        this.displayName = displayName;
        this.modelId = modelId;
        this.bossScale = bossScale;
        this.hpMultiplier = hpMultiplier;
        this.icon = icon;
        this.recommendedPlayers = recommendedPlayers;
        this.difficulty = difficulty;
        this.hint = hint;
        this.defeatClip = defeatClip;
        this.aliases = List.copyOf(aliases);
        this.moveLoreLines = List.copyOf(moveLoreLines);
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String modelId() {
        return modelId;
    }

    public double bossScale() {
        return bossScale;
    }

    public double hpMultiplier() {
        return hpMultiplier;
    }

    public Material icon() {
        return icon;
    }

    public String recommendedPlayers() {
        return recommendedPlayers;
    }

    public String difficulty() {
        return difficulty;
    }

    /** Theme color for the difficulty badge in the /hunt lobby GUI. */
    public TextColor difficultyColor() {
        return switch (this) {
            case IGNIS_REX -> TextColor.color(0xFF5555);
            case GLACIES_MECH -> NamedTextColor.AQUA;
            case CHOGATH -> NamedTextColor.LIGHT_PURPLE;
            case NIKILLUM -> NamedTextColor.YELLOW;
            case ASHVALD -> TextColor.color(0xD9381E);
        };
    }

    /**
     * Initial add count at encounter start. B-190 / B-209 bosses open solo without initial vanilla zombies;
     * legacy kits preserve the configured count.
     */
    public int initialAdds(int configuredInitialAdds) {
        return switch (this) {
            case IGNIS_REX, GLACIES_MECH, ASHVALD -> 0;
            case NIKILLUM, CHOGATH -> Math.max(0, configuredInitialAdds);
        };
    }

    /** Per-kit scale from config, falling back to the built-in value. */
    public double bossScale(FileConfiguration config) {
        if (config == null) {
            return bossScale;
        }
        String configKey = switch (this) {
            case NIKILLUM -> "hunt.boss-scale";
            case CHOGATH -> "hunt.chogath-scale";
            case IGNIS_REX -> "hunt.ignis-scale";
            case GLACIES_MECH -> "hunt.glacies-scale";
            case ASHVALD -> "hunt.ashvald-scale";
        };
        double configured = config.getDouble(configKey, bossScale);
        return Double.isFinite(configured) && configured > 0.0d ? configured : bossScale;
    }

    /** True when the boss is rendered client-side at 144fps by Fugu Companion instead of BetterModel. */
    public boolean usesCustomCompanionRenderer() {
        return this == ASHVALD;
    }

    /** True when the boss uses {@link HuntVirtualHealthPool} instead of vanilla entity HP directly. */
    public boolean usesVirtualHealthPool() {
        return this == ASHVALD;
    }

    /** Non-zero fixed base HP override for bosses that do not inherit {@code hunt.boss-health}. */
    public double baseHealthOverride() {
        return this == ASHVALD ? HuntRules.DEFAULT_ASHVALD_HEALTH : 0.0d;
    }

    public String hint() {
        return hint;
    }

    public List<String> aliases() {
        return aliases;
    }

    public List<String> moveLoreLines() {
        return moveLoreLines;
    }

    /** B-275 弱点属性（{@link BossWeaknessCatalog}）。5 体すべて定義済み。 */
    public BossElement weaknessElement() {
        return BossWeaknessCatalog.elementForBossId(id).orElse(null);
    }

    /** 弱点の日本語表示名（雷/光/氷/炎/自然）。 */
    public String weaknessDisplayJa() {
        BossElement weakness = weaknessElement();
        return weakness == null ? "" : weakness.displayJa();
    }

    /**
     * GUI / ロビー lore 用の弱点行。Ashvald は可視化専用（§2.4）のため蓄積×2 の説明を付けない。
     */
    public String weaknessLoreLine() {
        if (this == ASHVALD) {
            return "・弱点: " + weaknessDisplayJa() + "（弱点表示のみ・既存体勢は不変）";
        }
        return "・弱点: " + weaknessDisplayJa() + "（弱点命中で体勢蓄積×2）";
    }

    public boolean hasDefeatClip() {
        return defeatClip;
    }

    public long defeatTicks() {
        return 70L;
    }

    public static HuntKitKind fromConfig(FileConfiguration config) {
        if (config == null) {
            return NIKILLUM;
        }
        return parse(config.getString("hunt.kit", "nikillum")).orElse(NIKILLUM);
    }

    public static Optional<HuntKitKind> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        String key = trimmed.toLowerCase(Locale.ROOT);
        for (HuntKitKind kind : values()) {
            if (kind.id.equals(key)
                    || kind.name().toLowerCase(Locale.ROOT).equals(key)
                    || kind.displayName.equals(trimmed)) {
                return Optional.of(kind);
            }
            for (String alias : kind.aliases) {
                if (alias.equalsIgnoreCase(key) || alias.equals(trimmed)) {
                    return Optional.of(kind);
                }
            }
        }
        return Optional.empty();
    }
}
