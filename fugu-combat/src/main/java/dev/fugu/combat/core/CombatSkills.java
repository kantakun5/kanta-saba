package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Master registry of all 48 skills across all 6 combat jobs. */
public final class CombatSkills {
    public static final String WARRIOR_CLEAVE = "warrior_cleave";
    public static final String WARRIOR_CHARGE = "warrior_charge";
    public static final String WARRIOR_GUARD = "warrior_guard";
    public static final String WARRIOR_SLAM = "warrior_slam";
    public static final String WARRIOR_WHIRLWIND = "warrior_whirlwind";
    public static final String WARRIOR_WARCRY = "warrior_warcry";
    public static final String WARRIOR_COUNTER = "warrior_counter";
    public static final String WARRIOR_ULT = "warrior_ult";

    public static final String MAGE_FIREBALL = "mage_fireball";
    public static final String MAGE_FROST_NOVA = "mage_frost_nova";
    public static final String MAGE_SANCTUARY = "mage_sanctuary";
    public static final String MAGE_CHAIN_LIGHTNING = "mage_chain_lightning";
    public static final String MAGE_BLINK = "mage_blink";
    public static final String MAGE_ARCANE_ORB = "mage_arcane_orb";
    public static final String MAGE_GRAVITY = "mage_gravity";
    public static final String MAGE_ULT = "mage_ult";

    public static final String ASSASSIN_SHADOW_STEP = "assassin_shadow_step";
    public static final String ASSASSIN_VENOM = "assassin_venom";
    public static final String ASSASSIN_FLURRY = "assassin_flurry";
    public static final String ASSASSIN_SMOKE = "assassin_smoke";
    public static final String ASSASSIN_SHURIKEN = "assassin_shuriken";
    public static final String ASSASSIN_DETONATE = "assassin_detonate";
    public static final String ASSASSIN_CULL = "assassin_cull";
    public static final String ASSASSIN_ULT = "assassin_ult";

    public static final String PRIEST_HEAL = "priest_heal";
    public static final String PRIEST_SMITE = "priest_smite";
    public static final String PRIEST_AEGIS = "priest_aegis";
    public static final String PRIEST_BLOOM = "priest_bloom";
    public static final String PRIEST_PURIFY = "priest_purify";
    public static final String PRIEST_BLESSING = "priest_blessing";
    public static final String PRIEST_LANCE = "priest_lance";
    public static final String PRIEST_ULT = "priest_ult";

    public static final String NECROMANCER_SUMMON = "necromancer_summon";
    public static final String NECROMANCER_CURSE = "necromancer_curse";
    public static final String NECROMANCER_DRAIN = "necromancer_drain";
    public static final String NECROMANCER_FROST_SCYTHE = "necromancer_frost_scythe";
    public static final String NECROMANCER_BONE_PRISON = "necromancer_bone_prison";
    public static final String NECROMANCER_CORPSE_BURST = "necromancer_corpse_burst";
    public static final String NECROMANCER_WRAITH_ARMOR = "necromancer_wraith_armor";
    public static final String NECROMANCER_ULT = "necromancer_ult";

    private static final List<SkillDefinition> ALL = buildAll();
    private static final Map<String, SkillDefinition> BY_ID = indexById();
    private static final Map<CombatJob, List<SkillDefinition>> BY_JOB = indexByJob();

    private CombatSkills() {}

    private static List<SkillDefinition> buildAll() {
        List<SkillDefinition> list = new ArrayList<>(48);
        list.addAll(HunterSkills.all());
        list.addAll(warriorSkills());
        list.addAll(mageSkills());
        list.addAll(assassinSkills());
        list.addAll(priestSkills());
        list.addAll(necromancerSkills());
        return List.copyOf(list);
    }

    private static List<SkillDefinition> warriorSkills() {
        return List.of(
                new SkillDefinition(
                        WARRIOR_CLEAVE,
                        "warrior",
                        "豪剣薙ぎ",
                        "火",
                        0,
                        6.0,
                        1.35,
                        false,
                        "前方の敵を豪快に薙ぎ払い、火属性の斬撃を浴びせる。"),
                new SkillDefinition(
                        WARRIOR_CHARGE,
                        "warrior",
                        "突撃突破",
                        "雷",
                        8,
                        9.0,
                        1.25,
                        false,
                        "前方へ突進し、経路上の敵を吹き飛ばして雷撃を与える。"),
                new SkillDefinition(
                        WARRIOR_GUARD,
                        "warrior",
                        "鉄壁の構え",
                        "光",
                        10,
                        14.0,
                        0.0,
                        false,
                        "吸収バリアを展開し、周囲の敵の注意を引き付ける。"),
                new SkillDefinition(
                        WARRIOR_SLAM,
                        "warrior",
                        "大地粉砕",
                        "火",
                        14,
                        12.0,
                        1.80,
                        false,
                        "武器を大地に叩きつけ、周囲の敵を打ち上げて粉砕する。"),
                new SkillDefinition(
                        WARRIOR_WHIRLWIND,
                        "warrior",
                        "旋風乱舞",
                        "雷",
                        18,
                        14.0,
                        0.70,
                        false,
                        "高速回転しながら周囲の敵に連続斬撃を叩き込む。"),
                new SkillDefinition(
                        WARRIOR_WARCRY,
                        "warrior",
                        "覇者の咆哮",
                        "光",
                        12,
                        16.0,
                        0.50,
                        false,
                        "咆哮で味方の攻撃力を高め、周囲の敵を怯ませる。"),
                new SkillDefinition(
                        WARRIOR_COUNTER,
                        "warrior",
                        "破岩のカウンター",
                        "火",
                        10,
                        11.0,
                        2.00,
                        false,
                        "構え中に攻撃を受けると強力な反撃の一撃を放つ。"),
                new SkillDefinition(
                        WARRIOR_ULT,
                        "warrior",
                        "天裂・覇王断",
                        "火",
                        50,
                        85.0,
                        3.60,
                        true,
                        "覇王の闘気を纏い、前方広範囲を一刀両断する必殺技。"));
    }

    private static List<SkillDefinition> mageSkills() {
        return List.of(
                new SkillDefinition(
                        MAGE_FIREBALL,
                        "mage",
                        "紅蓮火球",
                        "火",
                        0,
                        5.5,
                        1.45,
                        false,
                        "紅蓮の火球を放ち、着弾点で爆発ダメージを与える。"),
                new SkillDefinition(
                        MAGE_FROST_NOVA,
                        "mage",
                        "氷結ノヴァ",
                        "氷",
                        10,
                        11.0,
                        1.30,
                        false,
                        "周囲に氷結波を放ち、敵を凍らせて移動速度を下げる。"),
                new SkillDefinition(
                        MAGE_SANCTUARY,
                        "mage",
                        "聖域の結界",
                        "光",
                        14,
                        16.0,
                        0.0,
                        false,
                        "味方を継続回復する光の回復結界を足元に展開する。"),
                new SkillDefinition(
                        MAGE_CHAIN_LIGHTNING,
                        "mage",
                        "連鎖雷撃",
                        "雷",
                        12,
                        9.0,
                        1.25,
                        false,
                        "複数の敵へ次々と跳躍する雷撃を放つ。"),
                new SkillDefinition(
                        MAGE_BLINK,
                        "mage",
                        "空間転移",
                        "雷",
                        8,
                        10.0,
                        0.80,
                        false,
                        "視線方向へ瞬時に転移し、離脱地点に電撃を残す。"),
                new SkillDefinition(
                        MAGE_ARCANE_ORB,
                        "mage",
                        "魔力追尾弾",
                        "光",
                        10,
                        8.0,
                        0.65,
                        false,
                        "敵を自動追尾する複数の魔力弾を放つ。"),
                new SkillDefinition(
                        MAGE_GRAVITY,
                        "mage",
                        "重力崩壊",
                        "闇",
                        18,
                        15.0,
                        1.50,
                        false,
                        "重力場を生成して敵を引き寄せ、闇属性の圧壊ダメージを与える。"),
                new SkillDefinition(
                        MAGE_ULT,
                        "mage",
                        "星墜・メテオストーム",
                        "火・氷・雷",
                        50,
                        90.0,
                        1.65,
                        true,
                        "空から無数の隕石と属性嵐を降らせ、戦場を焼き尽くす。"));
    }

    private static List<SkillDefinition> assassinSkills() {
        return List.of(
                new SkillDefinition(
                        ASSASSIN_SHADOW_STEP,
                        "assassin",
                        "影歩・背後襲撃",
                        "闇",
                        0,
                        7.0,
                        1.40,
                        false,
                        "敵の背後へ瞬時に回り込み、急所を斬りつける。"),
                new SkillDefinition(
                        ASSASSIN_VENOM,
                        "assassin",
                        "猛毒の刃",
                        "自然",
                        8,
                        8.0,
                        1.10,
                        false,
                        "毒を纏った斬撃で敵を猛毒状態にする。"),
                new SkillDefinition(
                        ASSASSIN_FLURRY,
                        "assassin",
                        "千刃乱舞",
                        "雷",
                        12,
                        10.0,
                        0.55,
                        false,
                        "目にも止まらぬ速さで連続斬撃を浴びせる。"),
                new SkillDefinition(
                        ASSASSIN_SMOKE,
                        "assassin",
                        "煙幕隠身",
                        "闇",
                        10,
                        15.0,
                        0.0,
                        false,
                        "煙幕を展開して姿を隠し、回避と移動速度を高める。"),
                new SkillDefinition(
                        ASSASSIN_SHURIKEN,
                        "assassin",
                        "影手裏剣",
                        "闇",
                        6,
                        6.0,
                        0.70,
                        false,
                        "扇状に複数の影手裏剣を投げつけて牽制する。"),
                new SkillDefinition(
                        ASSASSIN_DETONATE,
                        "assassin",
                        "毒刃起爆",
                        "自然",
                        14,
                        12.0,
                        1.60,
                        false,
                        "敵に付与された毒を一気に起爆して大ダメージを与える。"),
                new SkillDefinition(
                        ASSASSIN_CULL,
                        "assassin",
                        "処刑の一閃",
                        "闇",
                        15,
                        13.0,
                        1.90,
                        false,
                        "体力の減った敵に対して威力が跳ね上がる処刑斬り。"),
                new SkillDefinition(
                        ASSASSIN_ULT,
                        "assassin",
                        "無影・幻影斬",
                        "闇",
                        50,
                        85.0,
                        1.15,
                        true,
                        "無敵の幻影となり、範囲内の敵を次々と斬り刻む。"));
    }

    private static List<SkillDefinition> priestSkills() {
        return List.of(
                new SkillDefinition(
                        PRIEST_HEAL,
                        "priest",
                        "癒やしの光",
                        "光",
                        0,
                        6.5,
                        0.0,
                        false,
                        "自身と周囲の味方のHPを即座に回復し、ソウルを得る。"),
                new SkillDefinition(
                        PRIEST_SMITE,
                        "priest",
                        "天罰の閃光",
                        "光",
                        0,
                        5.5,
                        1.45,
                        false,
                        "聖なる閃光を放ち、アンデッドには追加ダメージを与える。"),
                new SkillDefinition(
                        PRIEST_AEGIS,
                        "priest",
                        "聖盾イージス",
                        "光",
                        12,
                        13.0,
                        0.0,
                        false,
                        "自身と味方に光の吸収バリアを付与して守る。"),
                new SkillDefinition(
                        PRIEST_BLOOM,
                        "priest",
                        "生命の祈り",
                        "自然",
                        12,
                        14.0,
                        0.80,
                        false,
                        "周囲の味方に持続回復を授け、敵には光の波で攻撃する。"),
                new SkillDefinition(
                        PRIEST_PURIFY,
                        "priest",
                        "浄化の波動",
                        "光",
                        10,
                        11.0,
                        1.35,
                        false,
                        "味方の弱体効果を解除し、周囲の敵を聖光で弾き飛ばす。"),
                new SkillDefinition(
                        PRIEST_BLESSING,
                        "priest",
                        "戦女神の祝福",
                        "光",
                        14,
                        16.0,
                        0.0,
                        false,
                        "味方全体の攻撃力と移動速度を高める祝福を与える。"),
                new SkillDefinition(
                        PRIEST_LANCE,
                        "priest",
                        "聖槍ジャッジメント",
                        "光",
                        14,
                        10.0,
                        1.85,
                        false,
                        "光の槍を前方に投擲し、貫通する聖なる一撃を与える。"),
                new SkillDefinition(
                        PRIEST_ULT,
                        "priest",
                        "天光・セラフィム降臨",
                        "光",
                        50,
                        90.0,
                        3.20,
                        true,
                        "熾天使の聖光を降臨させ、味方を大回復しつつ敵を殲滅する。"));
    }

    private static List<SkillDefinition> necromancerSkills() {
        return List.of(
                new SkillDefinition(
                        NECROMANCER_SUMMON,
                        "necromancer",
                        "死霊召喚",
                        "闇",
                        10,
                        12.0,
                        0.80,
                        false,
                        "戦場を援護する死霊の従者を召喚する。"),
                new SkillDefinition(
                        NECROMANCER_CURSE,
                        "necromancer",
                        "衰弱の呪印",
                        "闇",
                        0,
                        7.0,
                        1.15,
                        false,
                        "敵に呪印を刻み、被ダメージを増加させて弱体化する。"),
                new SkillDefinition(
                        NECROMANCER_DRAIN,
                        "necromancer",
                        "魂魄吸収",
                        "闇",
                        0,
                        6.0,
                        1.35,
                        false,
                        "敵の魂を吸い取り、自身のHPを回復する。"),
                new SkillDefinition(
                        NECROMANCER_FROST_SCYTHE,
                        "necromancer",
                        "氷獄の大鎌",
                        "氷",
                        10,
                        9.0,
                        1.65,
                        false,
                        "凍てつく死神の大鎌を振るい、敵を氷結させる。"),
                new SkillDefinition(
                        NECROMANCER_BONE_PRISON,
                        "necromancer",
                        "骨の檻",
                        "氷",
                        12,
                        13.0,
                        1.10,
                        false,
                        "敵の周囲に骨と氷の檻を出現させ、動きを封じる。"),
                new SkillDefinition(
                        NECROMANCER_CORPSE_BURST,
                        "necromancer",
                        "死霊起爆",
                        "闇",
                        16,
                        11.0,
                        2.10,
                        false,
                        "召喚中の死霊や呪印を起爆し、広範囲に闇の爆発を起こす。"),
                new SkillDefinition(
                        NECROMANCER_WRAITH_ARMOR,
                        "necromancer",
                        "冥府の霊衣",
                        "闇",
                        12,
                        15.0,
                        0.0,
                        false,
                        "冥府の霊衣を纏い、吸収バリアと被ダメ軽減を得る。"),
                new SkillDefinition(
                        NECROMANCER_ULT,
                        "necromancer",
                        "冥界・死霊王降臨",
                        "闇",
                        50,
                        90.0,
                        3.30,
                        true,
                        "死霊王の力を解放し、死霊の大軍と冥界の衝撃波で敵を滅ぼす。"));
    }

    private static Map<String, SkillDefinition> indexById() {
        Map<String, SkillDefinition> map = new LinkedHashMap<>();
        for (SkillDefinition definition : ALL) {
            map.put(definition.id(), definition);
        }
        return Map.copyOf(map);
    }

    private static Map<CombatJob, List<SkillDefinition>> indexByJob() {
        Map<CombatJob, List<SkillDefinition>> grouped = new EnumMap<>(CombatJob.class);
        for (CombatJob job : CombatJob.values()) {
            grouped.put(job, new ArrayList<>());
        }
        for (SkillDefinition definition : ALL) {
            CombatJob.fromId(definition.jobId())
                    .ifPresent(job -> grouped.get(job).add(definition));
        }
        Map<CombatJob, List<SkillDefinition>> immutable = new EnumMap<>(CombatJob.class);
        for (Map.Entry<CombatJob, List<SkillDefinition>> entry : grouped.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return immutable;
    }

    public static List<SkillDefinition> all() {
        return ALL;
    }

    public static Optional<SkillDefinition> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id));
    }

    public static List<SkillDefinition> forJob(CombatJob job) {
        if (job == null) {
            return List.of();
        }
        return BY_JOB.getOrDefault(job, List.of());
    }

    public static List<SkillDefinition> regularForJob(CombatJob job) {
        return forJob(job).stream().filter(definition -> !definition.ultimate()).toList();
    }

    public static Optional<SkillDefinition> ultForJob(CombatJob job) {
        return forJob(job).stream().filter(SkillDefinition::ultimate).findFirst();
    }

    public static List<SkillDefinition> starterForJob(CombatJob job) {
        List<SkillDefinition> regular = regularForJob(job);
        Optional<SkillDefinition> ult = ultForJob(job);
        if (regular.isEmpty() && ult.isEmpty()) {
            return List.of();
        }
        List<SkillDefinition> starter = new ArrayList<>(4);
        for (int i = 0; i < Math.min(3, regular.size()); i++) {
            starter.add(regular.get(i));
        }
        ult.ifPresent(starter::add);
        return List.copyOf(starter);
    }

    public static Optional<CombatJob> jobOf(String skillId) {
        return byId(skillId).flatMap(definition -> CombatJob.fromId(definition.jobId()));
    }
}
