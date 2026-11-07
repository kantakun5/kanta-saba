package dev.fugu.combat;

import dev.fugu.combat.core.HunterSkills;
import java.util.List;

/** Lore text for rarity-gated skill unique effects. */
public final class UniqueEffects {
    private UniqueEffects() {}

    public static String text(String skillId, int tier) {
        if (skillId == null || tier <= 0) {
            return "";
        }
        return switch (skillId) {
            case HunterSkills.RAPID -> switch (tier) {
                case 1 -> "固有I: 3発目 +20%";
                case 2 -> "固有II: 3発目にマーク付与";
                default -> "固有III: 3発目 +40%＋マーク";
            };
            case HunterSkills.TRAP -> switch (tier) {
                case 1 -> "固有I: 罠を2個置ける";
                case 2 -> "固有II: 拘束時間 +1s";
                default -> "固有III: 罠が爆発する";
            };
            case HunterSkills.MARK -> switch (tier) {
                case 1 -> "固有I: マーク与ダメ +5%";
                case 2 -> "固有II: マークが周囲に伝播";
                default -> "固有III: マーク敵の被ダメ +10%";
            };
            case HunterSkills.BACKSTEP -> switch (tier) {
                case 1 -> "固有I: 次の攻撃 +10%";
                case 2 -> "固有II: CD -2s";
                default -> "固有III: 強化2回";
            };
            case HunterSkills.RAIN -> switch (tier) {
                case 1 -> "固有I: 半径 +1m";
                case 2 -> "固有II: 持続 +2s";
                default -> "固有III: 鈍足II";
            };
            case HunterSkills.NET -> switch (tier) {
                case 1 -> "固有I: 範囲 +1m";
                case 2 -> "固有II: 拘束 +1s";
                default -> "固有III: 2連投";
            };
            case HunterSkills.BLAST -> switch (tier) {
                case 1 -> "固有I: 爆発半径 +1m";
                case 2 -> "固有II: 燃焼3秒";
                default -> "固有III: 二爆";
            };
            case HunterSkills.ULT -> switch (tier) {
                case 1 -> "固有I: なし";
                case 2 -> "固有II: 射程 +5m";
                default -> "固有III: 撃破でCD -10s";
            };
            default -> "";
        };
    }

    public static List<String> lines(String skillId, int tier) {
        String text = text(skillId, tier);
        return text.isBlank() ? List.of() : List.of(text);
    }
}
