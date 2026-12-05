package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Master registry of evolutions for all 48 skills across all 6 combat jobs. */
public final class CombatEvolutions {
    public record Evolution(String skillId, String name, String description) {}

    private static final List<Evolution> ALL = buildAll();
    private static final Map<String, Evolution> BY_ID = index();

    private CombatEvolutions() {}

    private static List<Evolution> buildAll() {
        List<Evolution> list = new ArrayList<>(48);
        for (HunterEvolutions.Evolution hunter : HunterEvolutions.all()) {
            list.add(new Evolution(hunter.skillId(), hunter.name(), hunter.description()));
        }
        list.addAll(warriorEvolutions());
        list.addAll(mageEvolutions());
        list.addAll(assassinEvolutions());
        list.addAll(priestEvolutions());
        list.addAll(necromancerEvolutions());
        return List.copyOf(list);
    }

    private static List<Evolution> warriorEvolutions() {
        return List.of(
                new Evolution(
                        CombatSkills.WARRIOR_CLEAVE,
                        "紅蓮大薙ぎ",
                        "斬撃範囲が広がり、灼熱の炎上ダメージを与える。"),
                new Evolution(
                        CombatSkills.WARRIOR_CHARGE,
                        "迅雷破城",
                        "突進距離と速度が伸び、終点で雷撃衝撃波を放つ。"),
                new Evolution(
                        CombatSkills.WARRIOR_GUARD,
                        "金剛不壊",
                        "吸収量と持続が強化され、被弾時に周囲へ反射衝撃を与える。"),
                new Evolution(
                        CombatSkills.WARRIOR_SLAM,
                        "マグマ裂震",
                        "地面に溶岩の亀裂を残し、継続炎上ダメージを与える。"),
                new Evolution(
                        CombatSkills.WARRIOR_WHIRLWIND,
                        "嵐刃暴風",
                        "回転数と範囲が増し、周囲の敵を引き寄せながら斬り刻む。"),
                new Evolution(
                        CombatSkills.WARRIOR_WARCRY,
                        "戦神の鼓舞",
                        "味方への攻撃バフが強化され、自身のHPも小回復する。"),
                new Evolution(
                        CombatSkills.WARRIOR_COUNTER,
                        "業火一閃",
                        "反撃時の範囲と威力が跳ね上がり、周囲の敵を焼き払う。"),
                new Evolution(
                        CombatSkills.WARRIOR_ULT,
                        "終焉・紅蓮覇王斬",
                        "超広範囲に二連の覇王斬撃と紅蓮爆発を叩き込む。"));
    }

    private static List<Evolution> mageEvolutions() {
        return List.of(
                new Evolution(
                        CombatSkills.MAGE_FIREBALL,
                        "爆炎流星球",
                        "着弾後に小火球が分裂し、広範囲を炎上させる。"),
                new Evolution(
                        CombatSkills.MAGE_FROST_NOVA,
                        "絶対零度界",
                        "凍結時間と範囲が拡大し、敵の攻撃力も低下させる。"),
                new Evolution(
                        CombatSkills.MAGE_SANCTUARY,
                        "星穹の大聖域",
                        "結界範囲と回復量が大きく上昇し、味方に再生と防御を授ける。"),
                new Evolution(
                        CombatSkills.MAGE_CHAIN_LIGHTNING,
                        "天雷六連鎖",
                        "最大6体へ雷撃が連鎖し、最後の敵に大落雷を落とす。"),
                new Evolution(
                        CombatSkills.MAGE_BLINK,
                        "次元跳躍",
                        "移動距離が伸び、転移先の周囲にも雷撃を放つ。"),
                new Evolution(
                        CombatSkills.MAGE_ARCANE_ORB,
                        "星屑五連弾",
                        "追尾弾が5発に増え、命中時に防御低下を付与する。"),
                new Evolution(
                        CombatSkills.MAGE_GRAVITY,
                        "深淵ブラックホール",
                        "吸引力が強化され、終焉時に闇属性の大爆発を起こす。"),
                new Evolution(
                        CombatSkills.MAGE_ULT,
                        "創世・星辰大崩壊",
                        "炎・氷・雷の流星群が連続降下し、属性反応を連鎖誘発する。"));
    }

    private static List<Evolution> assassinEvolutions() {
        return List.of(
                new Evolution(
                        CombatSkills.ASSASSIN_SHADOW_STEP,
                        "幽影連閃",
                        "背後奇襲後に追加の闇斬撃を放ち、短時間の透明を得る。"),
                new Evolution(
                        CombatSkills.ASSASSIN_VENOM,
                        "劇毒紫煙",
                        "毒の持続と威力が強化され、周囲にも毒霧を拡散する。"),
                new Evolution(
                        CombatSkills.ASSASSIN_FLURRY,
                        "雷光七連刃",
                        "7連撃の高速雷斬となり、会心率と移動速度が上昇する。"),
                new Evolution(
                        CombatSkills.ASSASSIN_SMOKE,
                        "霧隠の極意",
                        "隠身中の回避と次撃ダメージが大幅に上昇する。"),
                new Evolution(
                        CombatSkills.ASSASSIN_SHURIKEN,
                        "五連雷手裏剣",
                        "5本の影手裏剣が雷を帯び、貫通して敵を切り裂く。"),
                new Evolution(
                        CombatSkills.ASSASSIN_DETONATE,
                        "厄災連鎖爆破",
                        "起爆した毒が周囲の敵へ連鎖伝播し、追加爆破を起こす。"),
                new Evolution(
                        CombatSkills.ASSASSIN_CULL,
                        "断罪の死神",
                        "低HP敵への処刑倍率がさらに跳ね上がり、撃破時にクール短縮する。"),
                new Evolution(
                        CombatSkills.ASSASSIN_ULT,
                        "絶影・百花繚乱斬",
                        "無敵時間が延び、広範囲を高速往復して連続必殺斬りを浴びせる。"));
    }

    private static List<Evolution> priestEvolutions() {
        return List.of(
                new Evolution(
                        CombatSkills.PRIEST_HEAL,
                        "大聖癒",
                        "回復範囲と回復量が大幅上昇し、余剰回復が吸収バリアに変わる。"),
                new Evolution(
                        CombatSkills.PRIEST_SMITE,
                        "裁きの天柱",
                        "天から光の柱が降り注ぎ、アンデッド特効と範囲ダメージが増す。"),
                new Evolution(
                        CombatSkills.PRIEST_AEGIS,
                        "不滅の聖壁",
                        "味方全員への吸収バリア量が増え、耐性効果を付与する。"),
                new Evolution(
                        CombatSkills.PRIEST_BLOOM,
                        "世界樹の祝福",
                        "持続回復の回数が増え、範囲内の敵にも自然の聖光を与える。"),
                new Evolution(
                        CombatSkills.PRIEST_PURIFY,
                        "聖域の大浄化",
                        "浄化時に味方のHPを回復し、周囲の敵を大きく弾き飛ばす。"),
                new Evolution(
                        CombatSkills.PRIEST_BLESSING,
                        "天啓の賛歌",
                        "味方の攻撃力・移動速度・ソウル獲得効率を高める。"),
                new Evolution(
                        CombatSkills.PRIEST_LANCE,
                        "天穿の双聖槍",
                        "2本の聖槍を連続投擲し、命中した敵に光属性の追撃を与える。"),
                new Evolution(
                        CombatSkills.PRIEST_ULT,
                        "神域・ミカエル聖審判",
                        "熾天使の聖域が広がり、味方を完全回復しつつ絶大な聖光を落とす。"));
    }

    private static List<Evolution> necromancerEvolutions() {
        return List.of(
                new Evolution(
                        CombatSkills.NECROMANCER_SUMMON,
                        "冥府騎士団",
                        "召喚数と従者の耐久・攻撃力が強化された精鋭死霊を呼ぶ。"),
                new Evolution(
                        CombatSkills.NECROMANCER_CURSE,
                        "深淵の疫病",
                        "呪印が周囲の敵へ感染し、被ダメージ増加がさらに高まる。"),
                new Evolution(
                        CombatSkills.NECROMANCER_DRAIN,
                        "大冥界吸収",
                        "範囲内の複数の敵から同時に魂魄を吸収し、大量回復する。"),
                new Evolution(
                        CombatSkills.NECROMANCER_FROST_SCYTHE,
                        "絶凍刈り取り",
                        "大鎌の氷結範囲が拡大し、凍った敵への追撃ダメージが増す。"),
                new Evolution(
                        CombatSkills.NECROMANCER_BONE_PRISON,
                        "氷骨の監獄",
                        "檻の拘束時間と氷結ダメージが増し、逃げ場を奪う。"),
                new Evolution(
                        CombatSkills.NECROMANCER_CORPSE_BURST,
                        "連鎖冥爆",
                        "起爆範囲が広がり、爆風を受けた敵に衰弱の呪印を刻む。"),
                new Evolution(
                        CombatSkills.NECROMANCER_WRAITH_ARMOR,
                        "不死王の外套",
                        "吸収バリアが強化され、近接攻撃者に氷闇の反撃を与える。"),
                new Evolution(
                        CombatSkills.NECROMANCER_ULT,
                        "終焉・アビスロード",
                        "死霊王の大軍と絶大な冥界波動で戦場を蹂躙する。"));
    }

    private static Map<String, Evolution> index() {
        Map<String, Evolution> map = new LinkedHashMap<>();
        for (Evolution evolution : ALL) {
            map.put(evolution.skillId(), evolution);
        }
        return Map.copyOf(map);
    }

    public static List<Evolution> all() {
        return ALL;
    }

    public static boolean has(String skillId) {
        return skillId != null && BY_ID.containsKey(skillId);
    }

    public static String name(String skillId) {
        Evolution evolution = BY_ID.get(skillId);
        return evolution == null ? null : evolution.name();
    }

    public static String description(String skillId) {
        Evolution evolution = BY_ID.get(skillId);
        return evolution == null ? null : evolution.description();
    }
}
