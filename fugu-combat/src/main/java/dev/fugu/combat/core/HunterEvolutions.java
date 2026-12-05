package dev.fugu.combat.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Evolutions for all eight Hunter skills. */
public final class HunterEvolutions {
    public record Evolution(String skillId, String name, String description) {}

    private static final List<Evolution> ALL =
            List.of(
                    new Evolution(
                            HunterSkills.RAPID,
                            "連弩",
                            "5連射し、5発目を強化する。"),
                    new Evolution(
                            HunterSkills.TRAP,
                            "捕縛罠",
                            "拘束時間と出血が伸びる。"),
                    new Evolution(
                            HunterSkills.MARK,
                            "狩猟印",
                            "周囲の敵にも印を付ける。"),
                    new Evolution(
                            HunterSkills.BACKSTEP,
                            "残影",
                            "次の2回のスキルを強化する。"),
                    new Evolution(
                            HunterSkills.RAIN,
                            "雷嵐",
                            "広範囲を雷で制圧する。"),
                    new Evolution(
                            HunterSkills.NET,
                            "縛雷網",
                            "広範囲を縛り、感電ダメージを追加する。"),
                    new Evolution(
                            HunterSkills.BLAST,
                            "連環爆矢",
                            "二連爆と炎上連鎖で周囲を焼き払う。"),
                    new Evolution(
                            HunterSkills.ULT,
                            "百獣の王",
                            "3波の斉射を放つ。"));

    private static final Map<String, Evolution> BY_ID = index();

    private HunterEvolutions() {}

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
