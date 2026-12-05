package dev.fugu.combat;

import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import java.util.List;

/** Lore text for rarity-gated skill unique effects. */
public final class UniqueEffects {
    private UniqueEffects() {}

    public static String describe(String skillId, int tier) {
        return text(skillId, tier);
    }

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
            case CombatSkills.WARRIOR_CLEAVE -> switch (tier) {
                case 1 -> "固有I: 斬撃幅 +1m";
                case 2 -> "固有II: 命中敵を燃焼2秒";
                default -> "固有III: 威力 +20%＋燃焼3秒";
            };
            case CombatSkills.WARRIOR_CHARGE -> switch (tier) {
                case 1 -> "固有I: 突進距離 +2m";
                case 2 -> "固有II: 命中時CD -2s";
                default -> "固有III: 終点で雷撃範囲拡大";
            };
            case CombatSkills.WARRIOR_GUARD -> switch (tier) {
                case 1 -> "固有I: バリア量 +20%";
                case 2 -> "固有II: 持続時間 +2s";
                default -> "固有III: 被弾時に周囲へ反撃";
            };
            case CombatSkills.WARRIOR_SLAM -> switch (tier) {
                case 1 -> "固有I: 衝撃範囲 +1m";
                case 2 -> "固有II: 打ち上げ＋鈍足2秒";
                default -> "固有III: 威力 +25%＋炎上付与";
            };
            case CombatSkills.WARRIOR_WHIRLWIND -> switch (tier) {
                case 1 -> "固有I: 回転数 +1回";
                case 2 -> "固有II: 斬撃範囲 +1m";
                default -> "固有III: 周囲の敵を中央へ吸引";
            };
            case CombatSkills.WARRIOR_WARCRY -> switch (tier) {
                case 1 -> "固有I: バフ効果時間 +2s";
                case 2 -> "固有II: 味方攻撃力さらに +5%";
                default -> "固有III: 自身のHPを小回復";
            };
            case CombatSkills.WARRIOR_COUNTER -> switch (tier) {
                case 1 -> "固有I: 受付時間 +0.5s";
                case 2 -> "固有II: 反撃威力 +20%";
                default -> "固有III: 反撃成功でCD -3s";
            };
            case CombatSkills.WARRIOR_ULT -> switch (tier) {
                case 1 -> "固有I: 斬撃射程 +2m";
                case 2 -> "固有II: 威力 +15%＋炎上";
                default -> "固有III: 撃破でCD -10s";
            };
            case CombatSkills.MAGE_FIREBALL -> switch (tier) {
                case 1 -> "固有I: 爆発半径 +1m";
                case 2 -> "固有II: 燃焼時間 +2s";
                default -> "固有III: 着弾時に小火球が分裂";
            };
            case CombatSkills.MAGE_FROST_NOVA -> switch (tier) {
                case 1 -> "固有I: 氷結範囲 +1.5m";
                case 2 -> "固有II: 凍結時間 +1.5s";
                default -> "固有III: 凍った敵の攻撃力低下";
            };
            case CombatSkills.MAGE_SANCTUARY -> switch (tier) {
                case 1 -> "固有I: 結界半径 +1m";
                case 2 -> "固有II: 持続時間 +2s";
                default -> "固有III: 範囲内の味方に防御付与";
            };
            case CombatSkills.MAGE_CHAIN_LIGHTNING -> switch (tier) {
                case 1 -> "固有I: 連鎖数 +1体";
                case 2 -> "固有II: 連鎖距離 +2m";
                default -> "固有III: 終点の敵に追加落雷";
            };
            case CombatSkills.MAGE_BLINK -> switch (tier) {
                case 1 -> "固有I: 転移距離 +3m";
                case 2 -> "固有II: CD -2s";
                default -> "固有III: 転移先にも電撃発生";
            };
            case CombatSkills.MAGE_ARCANE_ORB -> switch (tier) {
                case 1 -> "固有I: 弾数 +1発";
                case 2 -> "固有II: 誘導射程 +3m";
                default -> "固有III: 命中敵の被ダメ +10%";
            };
            case CombatSkills.MAGE_GRAVITY -> switch (tier) {
                case 1 -> "固有I: 吸引範囲 +1.5m";
                case 2 -> "固有II: 持続時間 +1.5s";
                default -> "固有III: 終了時に闇爆発発生";
            };
            case CombatSkills.MAGE_ULT -> switch (tier) {
                case 1 -> "固有I: 隕石数 +2発";
                case 2 -> "固有II: 嵐範囲 +2m";
                default -> "固有III: 撃破でCD -10s";
            };
            case CombatSkills.ASSASSIN_SHADOW_STEP -> switch (tier) {
                case 1 -> "固有I: 接近射程 +2m";
                case 2 -> "固有II: 背後攻撃 +15%";
                default -> "固有III: 攻撃後に短時間透明";
            };
            case CombatSkills.ASSASSIN_VENOM -> switch (tier) {
                case 1 -> "固有I: 毒持続 +2s";
                case 2 -> "固有II: 毒段階 +1";
                default -> "固有III: 毒が周囲の敵へ拡散";
            };
            case CombatSkills.ASSASSIN_FLURRY -> switch (tier) {
                case 1 -> "固有I: 連撃数 +1回";
                case 2 -> "固有II: 会心率 +10%";
                default -> "固有III: 連撃数 +2回＋速度上昇";
            };
            case CombatSkills.ASSASSIN_SMOKE -> switch (tier) {
                case 1 -> "固有I: 隠身時間 +1.5s";
                case 2 -> "固有II: CD -2s";
                default -> "固有III: 次の攻撃 +25%";
            };
            case CombatSkills.ASSASSIN_SHURIKEN -> switch (tier) {
                case 1 -> "固有I: 手裏剣 +1本";
                case 2 -> "固有II: 弾速・射程上昇";
                default -> "固有III: 敵を貫通して命中";
            };
            case CombatSkills.ASSASSIN_DETONATE -> switch (tier) {
                case 1 -> "固有I: 起爆範囲 +1m";
                case 2 -> "固有II: 起爆倍率 +20%";
                default -> "固有III: 周囲へ毒を再付与";
            };
            case CombatSkills.ASSASSIN_CULL -> switch (tier) {
                case 1 -> "固有I: 処刑閾値 +10%";
                case 2 -> "固有II: 低HP時威力 +25%";
                default -> "固有III: 撃破でCD半減";
            };
            case CombatSkills.ASSASSIN_ULT -> switch (tier) {
                case 1 -> "固有I: 斬撃回数 +2回";
                case 2 -> "固有II: 斬撃範囲 +2m";
                default -> "固有III: 撃破でCD -10s";
            };
            case CombatSkills.PRIEST_HEAL -> switch (tier) {
                case 1 -> "固有I: 回復量 +15%";
                case 2 -> "固有II: 回復範囲 +2m";
                default -> "固有III: 余剰回復をバリア化";
            };
            case CombatSkills.PRIEST_SMITE -> switch (tier) {
                case 1 -> "固有I: 威力 +15%";
                case 2 -> "固有II: アンデッド特効強化";
                default -> "固有III: 命中敵の周囲にも聖光";
            };
            case CombatSkills.PRIEST_AEGIS -> switch (tier) {
                case 1 -> "固有I: バリア量 +20%";
                case 2 -> "固有II: 持続時間 +2s";
                default -> "固有III: 味方に耐性Iを付与";
            };
            case CombatSkills.PRIEST_BLOOM -> switch (tier) {
                case 1 -> "固有I: 範囲 +1.5m";
                case 2 -> "固有II: 持続回復回数 +2回";
                default -> "固有III: 光波の威力 +25%";
            };
            case CombatSkills.PRIEST_PURIFY -> switch (tier) {
                case 1 -> "固有I: 浄化範囲 +2m";
                case 2 -> "固有II: CD -2s";
                default -> "固有III: 浄化時に味方HP小回復";
            };
            case CombatSkills.PRIEST_BLESSING -> switch (tier) {
                case 1 -> "固有I: 祝福時間 +2s";
                case 2 -> "固有II: 攻撃バフさらに +5%";
                default -> "固有III: 味方のソウル獲得量増加";
            };
            case CombatSkills.PRIEST_LANCE -> switch (tier) {
                case 1 -> "固有I: 射程 +3m";
                case 2 -> "固有II: 貫通威力減衰なし";
                default -> "固有III: 終点で聖光爆発";
            };
            case CombatSkills.PRIEST_ULT -> switch (tier) {
                case 1 -> "固有I: 聖域半径 +2m";
                case 2 -> "固有II: 味方回復量 +25%";
                default -> "固有III: 撃破でCD -10s";
            };
            case CombatSkills.NECROMANCER_SUMMON -> switch (tier) {
                case 1 -> "固有I: 従者HP +25%";
                case 2 -> "固有II: 従者攻撃力 +20%";
                default -> "固有III: 召喚持続 +5s";
            };
            case CombatSkills.NECROMANCER_CURSE -> switch (tier) {
                case 1 -> "固有I: 呪印持続 +2s";
                case 2 -> "固有II: 被ダメ増加 +5%";
                default -> "固有III: 呪印が周囲へ伝播";
            };
            case CombatSkills.NECROMANCER_DRAIN -> switch (tier) {
                case 1 -> "固有I: 吸収範囲 +1.5m";
                case 2 -> "固有II: 回復割合 +10%";
                default -> "固有III: 余剰吸収をバリア化";
            };
            case CombatSkills.NECROMANCER_FROST_SCYTHE -> switch (tier) {
                case 1 -> "固有I: 斬撃範囲 +1m";
                case 2 -> "固有II: 氷結時間 +1.5s";
                default -> "固有III: 氷結敵への威力 +25%";
            };
            case CombatSkills.NECROMANCER_BONE_PRISON -> switch (tier) {
                case 1 -> "固有I: 檻半径 +1m";
                case 2 -> "固有II: 拘束時間 +1.5s";
                default -> "固有III: 檻内部に継続闇ダメ";
            };
            case CombatSkills.NECROMANCER_CORPSE_BURST -> switch (tier) {
                case 1 -> "固有I: 爆風半径 +1.5m";
                case 2 -> "固有II: 起爆威力 +20%";
                default -> "固有III: 爆風敵に呪印を付与";
            };
            case CombatSkills.NECROMANCER_WRAITH_ARMOR -> switch (tier) {
                case 1 -> "固有I: バリア量 +20%";
                case 2 -> "固有II: 持続時間 +2s";
                default -> "固有III: 近接攻撃者へ氷闇反撃";
            };
            case CombatSkills.NECROMANCER_ULT -> switch (tier) {
                case 1 -> "固有I: 衝撃波範囲 +2m";
                case 2 -> "固有II: 精鋭従者を1体追加";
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
