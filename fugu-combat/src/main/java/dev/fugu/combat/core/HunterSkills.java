package dev.fugu.combat.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** P1 Hunter kit. */
public final class HunterSkills {
    public static final String RAPID = "hunter_rapid";
    public static final String TRAP = "hunter_trap";
    public static final String MARK = "hunter_mark";
    public static final String BACKSTEP = "hunter_backstep";
    public static final String RAIN = "hunter_rain";
    public static final String NET = "hunter_net";
    public static final String BLAST = "hunter_blast";
    public static final String ULT = "hunter_ult";

    private static final List<SkillDefinition> ALL =
            List.of(
                    new SkillDefinition(
                            RAPID,
                            "hunter",
                            "連射",
                            "雷",
                            0,
                            6.0,
                            0.60,
                            false,
                            "クロスボウで3連射する。"),
                    new SkillDefinition(
                            TRAP,
                            "hunter",
                            "罠",
                            "自然",
                            10,
                            14.0,
                            1.0,
                            false,
                            "地面に罠を置き、踏んだ敵を拘束して出血させる。"),
                    new SkillDefinition(
                            MARK,
                            "hunter",
                            "狩人の印",
                            "闇",
                            10,
                            12.0,
                            0.0,
                            false,
                            "敵に印を付け、与ダメを15%上げる。"),
                    new SkillDefinition(
                            BACKSTEP,
                            "hunter",
                            "バックステップ",
                            "雷",
                            0,
                            8.0,
                            0.0,
                            false,
                            "後方へ下がり、次の攻撃を強化する。"),
                    new SkillDefinition(
                            RAIN,
                            "hunter",
                            "ボルトの雨",
                            "自然",
                            20,
                            20.0,
                            5.0,
                            false,
                            "範囲にボルトを降らせ、継続ダメージを与える。"),
                    new SkillDefinition(
                            NET,
                            "hunter",
                            "投網",
                            "自然",
                            8,
                            12.0,
                            0.4,
                            false,
                            "前方に網を投げ、敵を拘束して鈍足にする。"),
                    new SkillDefinition(
                            BLAST,
                            "hunter",
                            "炸裂矢",
                            "雷",
                            12,
                            10.0,
                            1.6,
                            false,
                            "着弾点で爆発し、周囲の敵も巻き込む。"),
                    new SkillDefinition(
                            ULT,
                            "hunter",
                            "百獣の斉射",
                            "雷・自然",
                            50,
                            90.0,
                            0.80,
                            true,
                            "前方一直線に10本のボルトを放つ。"));

    private static final Map<String, SkillDefinition> BY_ID = index();

    private HunterSkills() {}

    private static Map<String, SkillDefinition> index() {
        Map<String, SkillDefinition> map = new LinkedHashMap<>();
        for (SkillDefinition definition : ALL) {
            map.put(definition.id(), definition);
        }
        return Map.copyOf(map);
    }

    public static List<SkillDefinition> all() {
        return ALL;
    }

    public static List<SkillDefinition> regular() {
        return ALL.stream().filter(definition -> !definition.ultimate()).toList();
    }

    public static Optional<SkillDefinition> byId(String id) {
        return Optional.ofNullable(BY_ID.get(id));
    }

    public static SkillDefinition ult() {
        return BY_ID.get(ULT);
    }

    public static List<SkillDefinition> starter() {
        return List.of(BY_ID.get(RAPID), BY_ID.get(TRAP), BY_ID.get(MARK), BY_ID.get(ULT));
    }
}
