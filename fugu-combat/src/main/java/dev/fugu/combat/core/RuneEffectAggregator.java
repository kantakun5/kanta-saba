package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure Java aggregator that sums all equipped Global + active Job runes into combat,
 * life, and skill-combination modifiers including trade-off drawbacks.
 */
public final class RuneEffectAggregator {
    public record RuneModifiers(
            int damagePct,
            int basicAttackPct,
            int skillDamagePct,
            double critChancePct,
            double critDamagePct,
            int heavyDamagePct,
            int combo3Pct,
            int bossDamagePct,
            int undeadNightPct,
            int elementDamagePct,
            int reactionDamagePct,
            double reactionRadiusBonus,
            int soulCapBonus,
            int soulGainPct,
            int soulCostPct,
            int cooldownPct,
            int castSpeedPct,
            double skillRangeBonus,
            double aoeBonus,
            int maxHealthPct,
            int damageReductionPct,
            int moveSpeedPct,
            int dodgeCdPct,
            int dodgeInvulnBonusMs,
            int justDodgeCounterPct,
            int healingPct,
            double potionNaturalHealScale,
            int shieldStrengthPct,
            int ccResistPct,
            double lifestealPct,
            boolean knockbackResist,
            double reachBonus,
            int minionCapOverride,
            boolean corpseBurstKeepsMinions,
            int backstabBonusPct,
            int lifeMiningSpeedPct,
            int lifeOreBonusDropPct,
            int lifeToolExtraWearPct,
            int lifeToolSavePct,
            int lifeCropBonusPct,
            boolean lifeAutoReplant,
            int lifeFishBonusPct,
            boolean lifeWaterBreathing,
            boolean lifeNightVision,
            double lifeBlockReachBonus,
            int lifeMoveSpeedPct,
            double lifeStepHeightBonus,
            int lifeFallReductionPct,
            int lifeHungerSavePct,
            int lifeHungerPenaltyPct,
            boolean lifeJumpBoost,
            int lifeDamageTakenPenaltyPct,
            int lifeXpBonusPct,
            double soulRegenPerSec,
            int soulOnHitBonus,
            int ultDamagePct,
            int reactionIcdReductionMs,
            int reactionSoulRefundBonus,
            int lifeWoodBonusPct,
            int lifeDigSpeedPct,
            int lifeSwimSpeedPct,
            double lifeHarvestHeal,
            int lifeAttackPenaltyPct,
            double soulRegenScale,
            int soulGainPenaltyPct,
            int soulSkillCritPct,
            boolean bloodMagic,
            int fullSoulDamagePct,
            int lowSoulRegenBonusPct) {}

    private RuneEffectAggregator() {}

    public static RuneModifiers aggregate(CombatPlayer player) {
        if (player == null) {
            return aggregate(Set.of(), Set.of());
        }
        Set<String> jobRunes =
                player.job() == null ? Set.of() : player.equippedJobRunes(player.job());
        return aggregate(player.equippedGlobalRunes(), jobRunes);
    }

    public static RuneModifiers aggregate(Set<String> globalRunes, Set<String> jobRunes) {
        Set<String> all = new LinkedHashSet<>();
        if (globalRunes != null) {
            all.addAll(globalRunes);
        }
        if (jobRunes != null) {
            all.addAll(jobRunes);
        }

        int damagePct = 0;
        int basicAttackPct = 0;
        int skillDamagePct = 0;
        double critChancePct = 0.0;
        double critDamagePct = 0.0;
        int heavyDamagePct = 0;
        int combo3Pct = 0;
        int bossDamagePct = 0;
        int undeadNightPct = 0;
        int elementDamagePct = 0;
        int reactionDamagePct = 0;
        double reactionRadiusBonus = 0.0;
        int soulCapBonus = 0;
        int soulGainPct = 0;
        int soulCostPct = 0;
        int cooldownPct = 0;
        int castSpeedPct = 0;
        double skillRangeBonus = 0.0;
        double aoeBonus = 0.0;
        int maxHealthPct = 0;
        int damageReductionPct = 0;
        int moveSpeedPct = 0;
        int dodgeCdPct = 0;
        int dodgeInvulnBonusMs = 0;
        int justDodgeCounterPct = 0;
        int healingPct = 0;
        double potionNaturalHealScale = 1.0;
        int shieldStrengthPct = 0;
        int ccResistPct = 0;
        double lifestealPct = 0.0;
        boolean knockbackResist = false;
        double reachBonus = 0.0;
        int minionCapOverride = 4;
        boolean corpseBurstKeepsMinions = false;
        int backstabBonusPct = 0;

        int lifeMiningSpeedPct = 0;
        int lifeOreBonusDropPct = 0;
        int lifeToolExtraWearPct = 0;
        int lifeToolSavePct = 0;
        int lifeCropBonusPct = 0;
        boolean lifeAutoReplant = false;
        int lifeFishBonusPct = 0;
        boolean lifeWaterBreathing = false;
        boolean lifeNightVision = false;
        double lifeBlockReachBonus = 0.0;
        int lifeMoveSpeedPct = 0;
        double lifeStepHeightBonus = 0.0;
        int lifeFallReductionPct = 0;
        int lifeHungerSavePct = 0;
        int lifeHungerPenaltyPct = 0;
        boolean lifeJumpBoost = false;
        int lifeDamageTakenPenaltyPct = 0;
        int lifeXpBonusPct = 0;

        double soulRegenPerSec = 0.0;
        int soulOnHitBonus = 0;
        int ultDamagePct = 0;
        int reactionIcdReductionMs = 0;
        int reactionSoulRefundBonus = 0;
        int lifeWoodBonusPct = 0;
        int lifeDigSpeedPct = 0;
        int lifeSwimSpeedPct = 0;
        double lifeHarvestHeal = 0.0;
        int lifeAttackPenaltyPct = 0;
        double soulRegenScale = 1.0;
        int soulGainPenaltyPct = 0;
        int soulSkillCritPct = 0;
        boolean bloodMagic = false;
        int fullSoulDamagePct = 0;
        int lowSoulRegenBonusPct = 0;

        for (String id : all) {
            switch (id) {
                // Global Combat - 武勇・斬撃
                case "g_c_atk1" -> damagePct += 8;
                case "g_c_atk2" -> damagePct += 10;
                case "g_c_reach1" -> reachBonus += 0.35;
                case "g_c_crit1" -> {
                    critChancePct += 6.0;
                    critDamagePct += 12.0;
                }
                case "g_c_slash1" -> basicAttackPct += 10;
                case "g_c_fierce1" -> heavyDamagePct += 12;
                case "g_c_boss" -> bossDamagePct += 15;
                case "g_c_undead" -> undeadNightPct += 14;
                case "g_c_combo" -> {
                    combo3Pct += 18;
                    basicAttackPct += 8;
                }
                case "g_c_heavy" -> {
                    heavyDamagePct += 22;
                    critDamagePct += 12.0;
                }
                case "g_c_leech1" -> {
                    lifestealPct += 2.5;
                    damagePct += 6;
                }
                case "g_c_warlord" -> {
                    damagePct += 12;
                    reachBonus += 0.30;
                }
                case "ks_glass_cannon" -> {
                    damagePct += 35;
                    critDamagePct += 40.0;
                    maxHealthPct -= 25;
                }
                case "ks_blood_pact" -> {
                    lifestealPct += 8.0;
                    potionNaturalHealScale *= 0.50;
                }

                // Global Combat - 精密・会心
                case "g_c_prec1" -> critChancePct += 4.0;
                case "g_c_prec2" -> critDamagePct += 14.0;
                case "g_c_range_p1" -> skillRangeBonus += 1.2;
                case "g_c_crit_p2" -> {
                    critChancePct += 5.0;
                    basicAttackPct += 5;
                }
                case "g_c_ult_p1" -> ultDamagePct += 12;
                case "g_c_weakspot1" -> {
                    critDamagePct += 16.0;
                    bossDamagePct += 6;
                }
                case "g_c_hawk_eye" -> {
                    skillRangeBonus += 2.2;
                    critChancePct += 6.0;
                }
                case "g_c_lethal_edge" -> {
                    critChancePct += 7.0;
                    critDamagePct += 20.0;
                }
                case "g_c_ult_focus" -> {
                    ultDamagePct += 18;
                    skillDamagePct += 8;
                }
                case "g_c_deadeye_aim" -> {
                    critDamagePct += 26.0;
                    skillRangeBonus += 1.5;
                }
                case "g_c_grand_finale" -> {
                    ultDamagePct += 20;
                    critChancePct += 6.0;
                }
                case "g_c_apex_aim" -> {
                    critChancePct += 6.0;
                    critDamagePct += 22.0;
                    ultDamagePct += 10;
                }
                case "ks_pinpoint_sniper" -> {
                    critDamagePct += 55.0;
                    skillRangeBonus += 5.0;
                    aoeBonus -= 1.5;
                    reactionRadiusBonus -= 1.5;
                }
                case "ks_ult_devotion" -> {
                    ultDamagePct += 45;
                    basicAttackPct -= 18;
                }

                // Global Combat - 元素・反応
                case "g_c_elem1" -> elementDamagePct += 8;
                case "g_c_react1" -> reactionDamagePct += 18;
                case "g_c_cd1" -> cooldownPct += 6;
                case "g_c_elem2" -> elementDamagePct += 10;
                case "g_c_icd1" -> reactionIcdReductionMs += 50;
                case "g_c_refund1" -> {
                    reactionSoulRefundBonus += 2;
                    reactionDamagePct += 10;
                }
                case "g_c_cast1" -> {
                    castSpeedPct += 16;
                    cooldownPct += 5;
                }
                case "g_c_aoe1" -> {
                    skillRangeBonus += 1.5;
                    aoeBonus += 0.6;
                }
                case "g_c_skill1" -> {
                    skillDamagePct += 14;
                    elementDamagePct += 8;
                }
                case "g_c_react_rad" -> {
                    reactionRadiusBonus += 1.0;
                    reactionDamagePct += 20;
                }
                case "g_c_chain_react" -> {
                    reactionIcdReductionMs += 80;
                    reactionSoulRefundBonus += 3;
                }
                case "g_c_arcana_core" -> {
                    elementDamagePct += 14;
                    reactionDamagePct += 22;
                }
                case "ks_elem_overload" -> {
                    reactionDamagePct += 55;
                    reactionRadiusBonus += 2.0;
                    aoeBonus += 2.0;
                    basicAttackPct -= 20;
                }
                case "ks_elemental_cascade" -> {
                    reactionIcdReductionMs += 180;
                    reactionSoulRefundBonus += 6;
                    basicAttackPct -= 15;
                }

                // Global Combat - ソウル・魔力
                case "g_c_soul_regen1" -> soulRegenPerSec += 1.0;
                case "g_c_soul_cap1" -> soulCapBonus += 20;
                case "g_c_soul_gain1" -> soulGainPct += 15;
                case "g_c_soul_save1" -> soulCostPct -= 8;
                case "g_c_soul_hit" -> soulOnHitBonus += 3;
                case "g_c_soul_cap2" -> soulCapBonus += 30;
                case "g_c_soul_regen2" -> {
                    soulRegenPerSec += 1.5;
                    soulGainPct += 15;
                }
                case "g_c_soul_save2" -> soulCostPct -= 8;
                case "g_c_soul_full" -> fullSoulDamagePct += 15;
                case "g_c_soul_low" -> lowSoulRegenBonusPct += 50;
                case "ks_soul_tyrant" -> {
                    skillDamagePct += 42;
                    soulSkillCritPct += 18;
                    soulRegenScale *= 0.20;
                    soulGainPenaltyPct += 35;
                }
                case "ks_soul_overburn" -> {
                    soulCapBonus += 50;
                    skillDamagePct += 32;
                    aoeBonus += 1.2;
                    soulCostPct += 35;
                }
                case "ks_infinite_well" -> {
                    soulRegenPerSec += 5.0;
                    soulCostPct -= 30;
                    cooldownPct += 12;
                    maxHealthPct -= 20;
                    skillDamagePct -= 12;
                }
                case "ks_blood_magic" -> {
                    bloodMagic = true;
                    lifestealPct += 5.0;
                    soulRegenScale = 0.0;
                }

                // Global Combat - 鉄壁・回復
                case "g_c_hp1" -> maxHealthPct += 10;
                case "g_c_dr1" -> damageReductionPct += 6;
                case "g_c_hp2" -> maxHealthPct += 12;
                case "g_c_ward1" -> shieldStrengthPct += 14;
                case "g_c_regen_hp1" -> healingPct += 12;
                case "g_c_resolve1" -> {
                    ccResistPct += 18;
                    damageReductionPct += 4;
                }
                case "g_c_heal1" -> healingPct += 18;
                case "g_c_cc1" -> {
                    ccResistPct += 25;
                    damageReductionPct += 5;
                }
                case "g_c_shield" -> {
                    shieldStrengthPct += 22;
                    maxHealthPct += 8;
                }
                case "g_c_bastion" -> {
                    damageReductionPct += 10;
                    maxHealthPct += 12;
                }
                case "g_c_sanctuary_heart" -> {
                    healingPct += 20;
                    shieldStrengthPct += 18;
                }
                case "g_c_aegis_core" -> {
                    maxHealthPct += 14;
                    damageReductionPct += 8;
                    ccResistPct += 20;
                }
                case "ks_juggernaut" -> {
                    maxHealthPct += 30;
                    damageReductionPct += 22;
                    knockbackResist = true;
                    moveSpeedPct -= 12;
                    dodgeCdPct += 35;
                }
                case "ks_bastion_healer" -> {
                    healingPct += 45;
                    shieldStrengthPct += 45;
                    damagePct -= 20;
                }

                // Global Combat - 瞬迅・回避
                case "g_c_spd1" -> moveSpeedPct += 8;
                case "g_c_dodge1" -> {
                    dodgeCdPct -= 10;
                    dodgeInvulnBonusMs += 40;
                }
                case "g_c_agil2" -> {
                    moveSpeedPct += 8;
                    soulOnHitBonus += 1;
                }
                case "g_c_reflex1" -> {
                    dodgeInvulnBonusMs += 60;
                    cooldownPct += 4;
                }
                case "g_c_tempo1" -> {
                    cooldownPct += 6;
                    castSpeedPct += 6;
                }
                case "g_c_counter_prep" -> justDodgeCounterPct += 20;
                case "g_c_jcounter" -> {
                    dodgeInvulnBonusMs += 80;
                    justDodgeCounterPct += 30;
                }
                case "g_c_swift_blade" -> {
                    moveSpeedPct += 10;
                    combo3Pct += 14;
                }
                case "g_c_flash_step" -> {
                    dodgeCdPct -= 14;
                    castSpeedPct += 12;
                }
                case "g_c_wind_dance" -> {
                    cooldownPct += 8;
                    moveSpeedPct += 8;
                }
                case "g_c_mirror_step" -> {
                    dodgeInvulnBonusMs += 90;
                    justDodgeCounterPct += 35;
                }
                case "g_c_gale_master" -> {
                    dodgeCdPct -= 12;
                    moveSpeedPct += 10;
                    cooldownPct += 6;
                }
                case "ks_phantom_tempo" -> {
                    cooldownPct += 15;
                    dodgeCdPct -= 25;
                    moveSpeedPct += 10;
                    damageReductionPct -= 15;
                }
                case "ks_parry_master" -> {
                    dodgeInvulnBonusMs += 140;
                    justDodgeCounterPct += 70;
                    dodgeCdPct += 30;
                }

                // Global Life - 採掘・坑道
                case "g_l_mine1" -> lifeMiningSpeedPct += 10;
                case "g_l_mine2" -> lifeMiningSpeedPct += 14;
                case "g_l_ore1" -> lifeOreBonusDropPct += 12;
                case "g_l_mine_dur0" -> lifeToolSavePct += 10;
                case "g_l_ore2" -> lifeOreBonusDropPct += 14;
                case "g_l_tunnel1" -> {
                    lifeMiningSpeedPct += 12;
                    lifeHungerSavePct += 8;
                }
                case "g_l_torch" -> {
                    lifeNightVision = true;
                    lifeMiningSpeedPct += 8;
                }
                case "g_l_dur1" -> lifeToolSavePct += 18;
                case "g_l_mine_xp" -> {
                    lifeXpBonusPct += 20;
                    lifeOreBonusDropPct += 8;
                }
                case "g_l_bedrock" -> {
                    lifeMiningSpeedPct += 16;
                    lifeOreBonusDropPct += 12;
                }
                case "ks_deep_vein" -> {
                    lifeOreBonusDropPct += 35;
                    lifeMiningSpeedPct += 35;
                    lifeToolExtraWearPct += 30;
                }
                case "ks_stone_eater" -> {
                    lifeMiningSpeedPct += 30;
                    lifeHungerSavePct += 30;
                    lifeMoveSpeedPct -= 6;
                }

                // Global Life - 伐採・開拓
                case "g_l_wood1" -> lifeWoodBonusPct += 12;
                case "g_l_dig1" -> lifeDigSpeedPct += 12;
                case "g_l_wood2" -> lifeWoodBonusPct += 15;
                case "g_l_dig2" -> lifeDigSpeedPct += 14;
                case "g_l_axe_save" -> lifeToolSavePct += 12;
                case "g_l_pioneer_food" -> lifeHungerSavePct += 12;
                case "g_l_timber_pro" -> {
                    lifeWoodBonusPct += 20;
                    lifeMiningSpeedPct += 10;
                }
                case "g_l_spade_pro" -> {
                    lifeDigSpeedPct += 20;
                    lifeToolSavePct += 10;
                }
                case "g_l_forest_xp" -> {
                    lifeXpBonusPct += 22;
                    lifeWoodBonusPct += 10;
                }
                case "g_l_frontier" -> {
                    lifeDigSpeedPct += 18;
                    lifeHungerSavePct += 12;
                    lifeMoveSpeedPct += 6;
                }
                case "ks_timber_king" -> {
                    lifeWoodBonusPct += 50;
                    lifeMiningSpeedPct += 30;
                    lifeToolExtraWearPct += 25;
                }
                case "ks_terra_shaper" -> {
                    lifeDigSpeedPct += 35;
                    lifeHungerSavePct += 30;
                    lifeMoveSpeedPct -= 5;
                }

                // Global Life - 農業・収穫
                case "g_l_crop1" -> lifeCropBonusPct += 12;
                case "g_l_food1" -> lifeHungerSavePct += 12;
                case "g_l_crop_heal1" -> lifeHarvestHeal += 0.8;
                case "g_l_crop3" -> lifeCropBonusPct += 14;
                case "g_l_soil_care" -> {
                    lifeHungerSavePct += 10;
                    lifeXpBonusPct += 8;
                }
                case "g_l_seed_luck" -> {
                    lifeCropBonusPct += 14;
                    lifeHarvestHeal += 0.5;
                }
                case "g_l_crop2" -> {
                    lifeCropBonusPct += 18;
                    lifeHungerSavePct += 8;
                }
                case "g_l_farm_xp" -> lifeXpBonusPct += 22;
                case "g_l_green_blessing" -> {
                    lifeHarvestHeal += 1.2;
                    lifeCropBonusPct += 15;
                }
                case "g_l_bountiful" -> {
                    lifeCropBonusPct += 22;
                    lifeXpBonusPct += 15;
                }
                case "ks_harvest_lord" -> {
                    lifeCropBonusPct += 50;
                    lifeAutoReplant = true;
                    lifeMoveSpeedPct -= 6;
                }
                case "ks_nature_grace" -> {
                    lifeHarvestHeal += 2.0;
                    lifeXpBonusPct += 40;
                    lifeAttackPenaltyPct += 20;
                }

                // Global Life - 釣り・海洋
                case "g_l_fish1" -> lifeFishBonusPct += 15;
                case "g_l_swim1" -> lifeSwimSpeedPct += 12;
                case "g_l_fish2" -> lifeFishBonusPct += 16;
                case "g_l_swim2" -> {
                    lifeSwimSpeedPct += 14;
                    lifeMiningSpeedPct += 6;
                }
                case "g_l_tide1" -> {
                    lifeFishBonusPct += 12;
                    lifeHungerSavePct += 8;
                }
                case "g_l_coral_eye" -> lifeToolSavePct += 12;
                case "g_l_aqua" -> {
                    lifeFishBonusPct += 15;
                    lifeToolSavePct += 10;
                }
                case "g_l_ocean_xp" -> {
                    lifeXpBonusPct += 22;
                    lifeFishBonusPct += 12;
                }
                case "g_l_gill" -> {
                    lifeSwimSpeedPct += 18;
                    lifeNightVision = true;
                }
                case "g_l_leviathan_rod" -> {
                    lifeFishBonusPct += 24;
                    lifeToolSavePct += 14;
                }
                case "ks_sea_blessing" -> {
                    lifeFishBonusPct += 60;
                    lifeWaterBreathing = true;
                    lifeHungerPenaltyPct += 25;
                }
                case "ks_abyss_diver" -> {
                    lifeWaterBreathing = true;
                    lifeNightVision = true;
                    lifeSwimSpeedPct += 35;
                    lifeMiningSpeedPct += 30;
                    lifeMoveSpeedPct -= 6;
                }

                // Global Life - 建築・高所
                case "g_l_reach1" -> lifeBlockReachBonus += 0.6;
                case "g_l_fall1" -> lifeFallReductionPct += 20;
                case "g_l_reach2" -> lifeBlockReachBonus += 0.9;
                case "g_l_build_spd1" -> {
                    lifeMoveSpeedPct += 6;
                    lifeBlockReachBonus += 0.4;
                }
                case "g_l_scaffold1" -> {
                    lifeStepHeightBonus += 0.4;
                    lifeFallReductionPct += 10;
                }
                case "g_l_craft_xp" -> lifeXpBonusPct += 14;
                case "g_l_reach3" -> lifeBlockReachBonus += 1.2;
                case "g_l_feather_build" -> {
                    lifeFallReductionPct += 25;
                    lifeJumpBoost = true;
                }
                case "g_l_mason_xp" -> {
                    lifeXpBonusPct += 20;
                    lifeToolSavePct += 12;
                }
                case "g_l_spire_hand" -> {
                    lifeBlockReachBonus += 1.2;
                    lifeStepHeightBonus += 0.5;
                }
                case "ks_sky_architect" -> {
                    lifeBlockReachBonus += 2.2;
                    lifeFallReductionPct += 60;
                    lifeDamageTakenPenaltyPct += 20;
                }
                case "ks_scaffold_master" -> {
                    lifeBlockReachBonus += 1.8;
                    lifeStepHeightBonus += 1.0;
                    lifeFallReductionPct += 50;
                    lifeHungerPenaltyPct += 22;
                }

                // Global Life - 探索・旅運
                case "g_l_spd1" -> lifeMoveSpeedPct += 8;
                case "g_l_step" -> {
                    lifeStepHeightBonus += 0.4;
                    lifeFallReductionPct += 15;
                }
                case "g_l_trail1" -> lifeMoveSpeedPct += 8;
                case "g_l_luck1" -> {
                    lifeXpBonusPct += 14;
                    lifeOreBonusDropPct += 6;
                }
                case "g_l_stride2" -> {
                    lifeHungerSavePct += 12;
                    lifeMoveSpeedPct += 5;
                }
                case "g_l_lantern" -> {
                    lifeNightVision = true;
                    lifeFallReductionPct += 12;
                }
                case "g_l_explore_xp" -> {
                    lifeXpBonusPct += 20;
                    lifeMoveSpeedPct += 6;
                }
                case "g_l_scout_sense" -> {
                    lifeOreBonusDropPct += 12;
                    lifeCropBonusPct += 12;
                    lifeFishBonusPct += 12;
                }
                case "g_l_marathon" -> {
                    lifeMoveSpeedPct += 12;
                    lifeHungerSavePct += 14;
                }
                case "g_l_pathfinder" -> {
                    lifeXpBonusPct += 22;
                    lifeStepHeightBonus += 0.5;
                }
                case "ks_wind_traveler" -> {
                    lifeMoveSpeedPct += 22;
                    lifeJumpBoost = true;
                    lifeHungerPenaltyPct += 25;
                }
                case "ks_relic_seeker" -> {
                    lifeXpBonusPct += 35;
                    lifeOreBonusDropPct += 35;
                    lifeWoodBonusPct += 35;
                    lifeCropBonusPct += 35;
                    lifeFishBonusPct += 35;
                    lifeDamageTakenPenaltyPct += 15;
                }

                // Hunter
                case "hunter_r_bow1" -> {
                    skillDamagePct += 10;
                    castSpeedPct += 8;
                }
                case "hunter_r_crit1" -> {
                    critChancePct += 6.0;
                    critDamagePct += 12.0;
                }
                case "hunter_r_bow2" -> {
                    castSpeedPct += 10;
                    basicAttackPct += 6;
                }
                case "hunter_r_aim1" -> skillRangeBonus += 1.8;
                case "hunter_r_arrow1" -> critDamagePct += 15.0;
                case "hunter_r_focus1" -> {
                    cooldownPct += 6;
                    soulOnHitBonus += 1;
                }
                case "hunter_r_sniper" -> {
                    skillRangeBonus += 3.0;
                    critDamagePct += 18.0;
                }
                case "hunter_r_barrage" -> {
                    cooldownPct += 10;
                    soulGainPct += 15;
                }
                case "hunter_r_volley" -> {
                    ultDamagePct += 16;
                    castSpeedPct += 10;
                }
                case "hunter_r_deadly_bolt" -> {
                    critChancePct += 8.0;
                    skillDamagePct += 12;
                }
                case "hunter_ks_lone_sniper" -> skillRangeBonus += 3.0;
                case "hunter_ks_storm_barrage" -> {
                    cooldownPct += 12;
                    castSpeedPct += 20;
                    soulCostPct += 20;
                }
                case "hunter_r_toxin1" -> elementDamagePct += 10;
                case "hunter_r_snare1" -> reactionDamagePct += 14;
                case "hunter_r_barbed" -> reactionDamagePct += 15;
                case "hunter_r_hunt_mark" -> {
                    critChancePct += 5.0;
                    soulCostPct -= 8;
                }
                case "hunter_r_poison" -> {
                    elementDamagePct += 14;
                    reactionDamagePct += 20;
                }
                case "hunter_r_execute" -> {
                    critChancePct += 10.0;
                    soulGainPct += 10;
                }
                case "hunter_r_acid_net" -> {
                    reactionRadiusBonus += 1.0;
                    aoeBonus += 0.8;
                }
                case "hunter_r_viper_master" -> {
                    reactionIcdReductionMs += 100;
                    reactionSoulRefundBonus += 3;
                }
                case "hunter_ks_trap_chain" -> {
                    aoeBonus += 1.5;
                    reactionRadiusBonus += 1.5;
                    basicAttackPct -= 15;
                }
                case "hunter_ks_mark_reaper" -> reactionDamagePct += 20;
                case "hunter_r_soul1" -> {
                    soulCapBonus += 20;
                    elementDamagePct += 8;
                }
                case "hunter_r_blast1" -> skillDamagePct += 10;
                case "hunter_r_rain1" -> aoeBonus += 0.6;
                case "hunter_r_regen1" -> soulRegenPerSec += 1.2;
                case "hunter_r_fuse" -> {
                    elementDamagePct += 12;
                    aoeBonus += 0.6;
                }
                case "hunter_r_quiver1" -> soulOnHitBonus += 2;
                case "hunter_r_beast" -> {
                    skillDamagePct += 14;
                    heavyDamagePct += 15;
                }
                case "hunter_r_cluster" -> {
                    aoeBonus += 1.2;
                    reactionDamagePct += 16;
                }
                case "hunter_r_spirit_bow" -> {
                    soulRegenPerSec += 1.8;
                    soulCostPct -= 10;
                }
                case "hunter_r_thunder_rain" -> {
                    ultDamagePct += 18;
                    cooldownPct += 8;
                }
                case "hunter_ks_blast_artisan" -> {
                    aoeBonus += 2.0;
                    basicAttackPct -= 18;
                }
                case "hunter_ks_soul_quiver" -> {
                    soulOnHitBonus += 3;
                    soulRegenPerSec += 3.0;
                    soulCostPct -= 15;
                    critDamagePct -= 20.0;
                }
                case "hunter_r_agil1" -> {
                    moveSpeedPct += 8;
                    dodgeCdPct -= 12;
                }
                case "hunter_r_step1" -> dodgeInvulnBonusMs += 50;
                case "hunter_r_wild1" -> damagePct += 8;
                case "hunter_r_wind1" -> moveSpeedPct += 8;
                case "hunter_r_counter1" -> justDodgeCounterPct += 25;
                case "hunter_r_leap1" -> {
                    dodgeCdPct -= 10;
                    castSpeedPct += 8;
                }
                case "hunter_r_evade" -> {
                    justDodgeCounterPct += 30;
                    moveSpeedPct += 6;
                }
                case "hunter_r_predator_eye" -> {
                    critChancePct += 7.0;
                    bossDamagePct += 12;
                }
                case "hunter_r_gale_step" -> {
                    dodgeInvulnBonusMs += 80;
                    cooldownPct += 8;
                }
                case "hunter_r_apex_hunt" -> {
                    moveSpeedPct += 10;
                    skillDamagePct += 12;
                }
                case "hunter_ks_beast_roar" -> {
                    dodgeCdPct -= 20;
                    damageReductionPct -= 15;
                }
                case "hunter_ks_shadow_stalker" -> {
                    justDodgeCounterPct += 50;
                    moveSpeedPct += 14;
                    dodgeInvulnBonusMs += 100;
                    maxHealthPct -= 18;
                }
                case "hunter_c_apex" -> {
                    skillDamagePct += 18;
                    critChancePct += 8.0;
                    moveSpeedPct += 8;
                }

                // Warrior
                case "warrior_r_atk1" -> damagePct += 10;
                case "warrior_r_heavy1" -> {
                    heavyDamagePct += 16;
                    combo3Pct += 12;
                }
                case "warrior_r_burn1" -> elementDamagePct += 10;
                case "warrior_r_rage1" -> {
                    basicAttackPct += 8;
                    lifestealPct += 2.0;
                }
                case "warrior_r_slam_p1" -> aoeBonus += 0.7;
                case "warrior_r_crit_w1" -> {
                    critChancePct += 5.0;
                    critDamagePct += 14.0;
                }
                case "warrior_r_flame" -> elementDamagePct += 16;
                case "warrior_r_frenzy" -> {
                    critDamagePct += 22.0;
                    lifestealPct += 3.0;
                }
                case "warrior_r_blazing_arc" -> {
                    skillDamagePct += 14;
                    reactionDamagePct += 16;
                }
                case "warrior_r_inferno_heart" -> {
                    damagePct += 14;
                    lifestealPct += 3.0;
                }
                case "warrior_ks_blood_berserk" -> {
                    lifestealPct += 6.0;
                    damageReductionPct -= 18;
                    shieldStrengthPct -= 25;
                }
                case "warrior_ks_flame_breaker" -> aoeBonus += 1.5;
                case "warrior_r_hp1" -> maxHealthPct += 12;
                case "warrior_r_dr1" -> {
                    damageReductionPct += 8;
                    ccResistPct += 15;
                }
                case "warrior_r_guard1" -> shieldStrengthPct += 14;
                case "warrior_r_shout1" -> cooldownPct += 6;
                case "warrior_r_iron_skin" -> {
                    maxHealthPct += 10;
                    damageReductionPct += 5;
                }
                case "warrior_r_command1" -> {
                    aoeBonus += 0.8;
                    healingPct += 10;
                }
                case "warrior_r_fort" -> {
                    shieldStrengthPct += 25;
                    healingPct += 12;
                }
                case "warrior_r_warcry" -> {
                    cooldownPct += 10;
                    aoeBonus += 1.0;
                }
                case "warrior_r_stalwart" -> {
                    ccResistPct += 25;
                    maxHealthPct += 14;
                }
                case "warrior_r_bulwark" -> {
                    damageReductionPct += 10;
                    shieldStrengthPct += 20;
                }
                case "warrior_ks_iron_fortress" -> {
                    maxHealthPct += 30;
                    damageReductionPct += 24;
                    shieldStrengthPct += 35;
                    moveSpeedPct -= 15;
                    dodgeCdPct += 30;
                }
                case "warrior_ks_war_banner" -> {
                    cooldownPct += 10;
                    aoeBonus += 2.0;
                    basicAttackPct -= 15;
                }
                case "warrior_r_spd1" -> {
                    moveSpeedPct += 8;
                    cooldownPct += 6;
                }
                case "warrior_r_elem1" -> {
                    elementDamagePct += 10;
                    soulGainPct += 12;
                }
                case "warrior_r_rush1" -> {
                    moveSpeedPct += 8;
                    castSpeedPct += 6;
                }
                case "warrior_r_spark1" -> {
                    soulOnHitBonus += 1;
                    elementDamagePct += 8;
                }
                case "warrior_r_gale1" -> cooldownPct += 8;
                case "warrior_r_surge1" -> soulRegenPerSec += 1.2;
                case "warrior_r_bolt_dash" -> {
                    soulOnHitBonus += 2;
                    moveSpeedPct += 8;
                }
                case "warrior_r_tempest" -> {
                    skillDamagePct += 14;
                    cooldownPct += 8;
                }
                case "warrior_r_sky_rend" -> {
                    elementDamagePct += 14;
                    moveSpeedPct += 10;
                    soulGainPct += 14;
                }
                case "warrior_ks_storm_blade" -> {
                    moveSpeedPct += 12;
                    soulCostPct += 20;
                }
                case "warrior_ks_thunder_charger" -> soulOnHitBonus += 3;
                case "warrior_r_parry1" -> {
                    dodgeInvulnBonusMs += 40;
                    justDodgeCounterPct += 15;
                }
                case "warrior_r_might1" -> ultDamagePct += 12;
                case "warrior_r_counter1" -> justDodgeCounterPct += 20;
                case "warrior_r_heavy2" -> heavyDamagePct += 14;
                case "warrior_r_riposte" -> {
                    shieldStrengthPct += 15;
                    justDodgeCounterPct += 20;
                }
                case "warrior_r_titan_grip" -> {
                    reachBonus += 0.4;
                    damagePct += 8;
                }
                case "warrior_r_ult" -> {
                    skillDamagePct += 15;
                    soulCapBonus += 25;
                }
                case "warrior_r_counter_pro" -> {
                    shieldStrengthPct += 20;
                    damageReductionPct += 8;
                }
                case "warrior_r_overlord" -> {
                    ultDamagePct += 22;
                    critDamagePct += 16.0;
                }
                case "warrior_r_crown" -> {
                    damagePct += 14;
                    bossDamagePct += 15;
                }
                case "warrior_ks_counter_titan" -> {
                    shieldStrengthPct += 30;
                    moveSpeedPct -= 12;
                }
                case "warrior_ks_supreme_cleaver" -> {
                    heavyDamagePct += 45;
                    ultDamagePct += 30;
                    soulCostPct += 25;
                }
                case "warrior_c_apex" -> {
                    damagePct += 15;
                    maxHealthPct += 12;
                    lifestealPct += 3.0;
                }

                // Mage
                case "mage_r_elem1" -> elementDamagePct += 12;
                case "mage_r_react1" -> reactionDamagePct += 18;
                case "mage_r_orb1" -> skillDamagePct += 8;
                case "mage_r_flare1" -> reactionDamagePct += 14;
                case "mage_r_star1" -> {
                    castSpeedPct += 10;
                    skillRangeBonus += 1.0;
                }
                case "mage_r_focus1" -> {
                    elementDamagePct += 10;
                    soulCostPct -= 6;
                }
                case "mage_r_reactor" -> aoeBonus += 1.0;
                case "mage_r_astral" -> {
                    skillDamagePct += 16;
                    castSpeedPct += 14;
                }
                case "mage_r_comet" -> {
                    ultDamagePct += 20;
                    critChancePct += 6.0;
                }
                case "mage_r_celestial" -> {
                    elementDamagePct += 14;
                    reactionDamagePct += 20;
                }
                case "mage_ks_elem_reactor" -> {
                    reactionDamagePct += 55;
                    basicAttackPct -= 25;
                    soulCostPct += 15;
                }
                case "mage_ks_astral_destroyer" -> {
                    soulCapBonus += 35;
                    maxHealthPct -= 20;
                }
                case "mage_r_heal1" -> {
                    healingPct += 14;
                    maxHealthPct += 8;
                }
                case "mage_r_soul1" -> {
                    soulCapBonus += 25;
                    soulGainPct += 12;
                }
                case "mage_r_ward1" -> shieldStrengthPct += 14;
                case "mage_r_chill1" -> {
                    cooldownPct += 6;
                    elementDamagePct += 8;
                }
                case "mage_r_bloom1" -> {
                    healingPct += 14;
                    soulRegenPerSec += 1.0;
                }
                case "mage_r_spark2" -> reactionDamagePct += 16;
                case "mage_r_sanc" -> {
                    healingPct += 25;
                    shieldStrengthPct += 18;
                }
                case "mage_r_frost" -> {
                    cooldownPct += 10;
                    ccResistPct += 20;
                }
                case "mage_r_lightning_arc" -> aoeBonus += 1.2;
                case "mage_r_aurora" -> {
                    healingPct += 18;
                    reactionDamagePct += 18;
                    maxHealthPct += 10;
                }
                case "mage_ks_grand_sanctuary" -> {
                    healingPct += 40;
                    aoeBonus += 2.0;
                    shieldStrengthPct += 25;
                    skillDamagePct -= 18;
                }
                case "mage_ks_frost_thunder" -> reactionDamagePct += 25;
                case "mage_r_cd1" -> cooldownPct += 8;
                case "mage_r_range1" -> {
                    skillRangeBonus += 1.5;
                    moveSpeedPct += 6;
                }
                case "mage_r_mana_flow" -> soulRegenPerSec += 1.2;
                case "mage_r_haste1" -> castSpeedPct += 12;
                case "mage_r_warp1" -> {
                    dodgeCdPct -= 12;
                    moveSpeedPct += 6;
                }
                case "mage_r_echo1" -> {
                    soulCostPct -= 10;
                    soulOnHitBonus += 1;
                }
                case "mage_r_blink" -> {
                    castSpeedPct += 12;
                    cooldownPct += 8;
                }
                case "mage_r_void" -> {
                    elementDamagePct += 16;
                    dodgeCdPct -= 12;
                }
                case "mage_r_mana_well" -> {
                    soulRegenPerSec += 1.8;
                    soulCapBonus += 25;
                }
                case "mage_r_chrono" -> {
                    cooldownPct += 10;
                    castSpeedPct += 14;
                    skillRangeBonus += 1.5;
                }
                case "mage_ks_void_walker" -> {
                    aoeBonus += 2.0;
                    dodgeCdPct -= 20;
                    damageReductionPct -= 16;
                }
                case "mage_ks_arcane_font" -> {
                    soulRegenPerSec += 4.0;
                    castSpeedPct += 25;
                    maxHealthPct -= 22;
                }
                case "mage_r_fire1" -> elementDamagePct += 10;
                case "mage_r_grav1" -> aoeBonus += 0.7;
                case "mage_r_blast1" -> reactionRadiusBonus += 0.8;
                case "mage_r_sing1" -> skillDamagePct += 10;
                case "mage_r_pyre1" -> critDamagePct += 16.0;
                case "mage_r_crush1" -> {
                    reactionIcdReductionMs += 70;
                    reactionSoulRefundBonus += 2;
                }
                case "mage_r_inferno" -> {
                    skillDamagePct += 16;
                    elementDamagePct += 12;
                }
                case "mage_r_collapse" -> {
                    aoeBonus += 1.4;
                    reactionDamagePct += 18;
                }
                case "mage_r_apocalypse" -> {
                    ultDamagePct += 22;
                    castSpeedPct += 10;
                }
                case "mage_r_cataclysm" -> {
                    elementDamagePct += 16;
                    aoeBonus += 1.2;
                    reactionDamagePct += 20;
                }
                case "mage_ks_crimson_inferno" -> aoeBonus += 1.8;
                case "mage_ks_singularity" -> {
                    reactionIcdReductionMs += 180;
                    basicAttackPct -= 20;
                }
                case "mage_c_apex" -> {
                    elementDamagePct += 16;
                    skillDamagePct += 14;
                    cooldownPct += 8;
                }

                // Assassin
                case "assassin_r_tox1" -> elementDamagePct += 12;
                case "assassin_r_crit1" -> {
                    critChancePct += 7.0;
                    critDamagePct += 14.0;
                }
                case "assassin_r_bleed1" -> reactionDamagePct += 14;
                case "assassin_r_fin1" -> critDamagePct += 16.0;
                case "assassin_r_toxin2" -> {
                    reactionIcdReductionMs += 60;
                    reactionDamagePct += 12;
                }
                case "assassin_r_vital1" -> {
                    critChancePct += 6.0;
                    basicAttackPct += 8;
                }
                case "assassin_r_venom" -> reactionDamagePct += 20;
                case "assassin_r_cull" -> critDamagePct += 18.0;
                case "assassin_r_plague_edge" -> {
                    aoeBonus += 1.0;
                    reactionSoulRefundBonus += 3;
                }
                case "assassin_r_reaper_mark" -> {
                    critChancePct += 8.0;
                    critDamagePct += 22.0;
                    reactionDamagePct += 18;
                }
                case "assassin_ks_venom_alchemist" -> {
                    reactionDamagePct += 40;
                    basicAttackPct -= 20;
                    critDamagePct -= 20.0;
                }
                case "assassin_ks_one_shot_shadow" -> critDamagePct += 35.0;
                case "assassin_r_spd1" -> {
                    moveSpeedPct += 9;
                    combo3Pct += 12;
                }
                case "assassin_r_dodge1" -> {
                    dodgeCdPct -= 12;
                    dodgeInvulnBonusMs += 50;
                }
                case "assassin_r_combo1" -> {
                    combo3Pct += 14;
                    castSpeedPct += 8;
                }
                case "assassin_r_smoke1" -> {
                    dodgeCdPct -= 10;
                    moveSpeedPct += 6;
                }
                case "assassin_r_volt1" -> {
                    elementDamagePct += 12;
                    soulOnHitBonus += 1;
                }
                case "assassin_r_veil1" -> {
                    dodgeInvulnBonusMs += 60;
                    soulCostPct -= 8;
                }
                case "assassin_r_flurry" -> cooldownPct += 10;
                case "assassin_r_mist" -> {
                    dodgeInvulnBonusMs += 80;
                    soulGainPct += 15;
                }
                case "assassin_r_lightning_cut" -> {
                    moveSpeedPct += 10;
                    cooldownPct += 8;
                }
                case "assassin_r_phantom_step" -> {
                    dodgeCdPct -= 14;
                    justDodgeCounterPct += 30;
                }
                case "assassin_ks_thousand_thunder" -> {
                    cooldownPct += 14;
                    heavyDamagePct -= 15;
                }
                case "assassin_ks_mist_phantom" -> {
                    dodgeCdPct -= 28;
                    moveSpeedPct += 12;
                    maxHealthPct -= 22;
                }
                case "assassin_r_star1" -> skillRangeBonus += 1.5;
                case "assassin_r_fan1" -> skillDamagePct += 10;
                case "assassin_r_kunai1" -> {
                    castSpeedPct += 10;
                    cooldownPct += 5;
                }
                case "assassin_r_ult_s1" -> ultDamagePct += 14;
                case "assassin_r_ricochet" -> {
                    aoeBonus += 1.0;
                    critChancePct += 5.0;
                }
                case "assassin_r_mirage1" -> {
                    dodgeInvulnBonusMs += 50;
                    soulOnHitBonus += 2;
                }
                case "assassin_r_shuriken_pro" -> {
                    skillDamagePct += 16;
                    skillRangeBonus += 2.0;
                }
                case "assassin_r_gale_blade" -> {
                    cooldownPct += 10;
                    moveSpeedPct += 8;
                }
                case "assassin_r_ult_edge" -> {
                    ultDamagePct += 20;
                    soulCapBonus += 25;
                }
                case "assassin_r_eclipse" -> {
                    critDamagePct += 22.0;
                    skillDamagePct += 14;
                }
                case "assassin_ks_shuriken_storm" -> aoeBonus += 1.5;
                case "assassin_ks_phantom_blade" -> {
                    ultDamagePct += 25;
                    dodgeInvulnBonusMs += 100;
                    soulCostPct += 20;
                }
                case "assassin_r_dark1" -> elementDamagePct += 12;
                case "assassin_r_back1" -> backstabBonusPct += 16;
                case "assassin_r_stalk1" -> backstabBonusPct += 14;
                case "assassin_r_drain1" -> lifestealPct += 2.5;
                case "assassin_r_soul_b1" -> {
                    soulOnHitBonus += 2;
                    soulGainPct += 10;
                }
                case "assassin_r_night1" -> {
                    undeadNightPct += 14;
                    critChancePct += 5.0;
                }
                case "assassin_r_shadow" -> soulCostPct -= 12;
                case "assassin_r_ambush" -> {
                    backstabBonusPct += 20;
                    lifestealPct += 4.0;
                }
                case "assassin_r_abyss_soul" -> {
                    soulRegenPerSec += 1.6;
                    critChancePct += 6.0;
                }
                case "assassin_r_executioner" -> {
                    backstabBonusPct += 22;
                    bossDamagePct += 15;
                }
                case "assassin_ks_abyss_backstab" -> {
                    backstabBonusPct += 35;
                    basicAttackPct -= 15;
                }
                case "assassin_ks_soul_reaver" -> {
                    soulOnHitBonus += 3;
                    backstabBonusPct += 30;
                    critChancePct += 10.0;
                    damageReductionPct -= 15;
                }
                case "assassin_c_apex" -> {
                    critChancePct += 8.0;
                    critDamagePct += 22.0;
                    moveSpeedPct += 10;
                }

                // Priest
                case "priest_r_smite1" -> elementDamagePct += 12;
                case "priest_r_cd1" -> {
                    cooldownPct += 8;
                    castSpeedPct += 10;
                }
                case "priest_r_radiance" -> skillDamagePct += 10;
                case "priest_r_holy_crit" -> {
                    critChancePct += 5.0;
                    critDamagePct += 12.0;
                }
                case "priest_r_undead1" -> undeadNightPct += 16;
                case "priest_r_reach_p1" -> skillRangeBonus += 1.5;
                case "priest_r_judge" -> critChancePct += 6.0;
                case "priest_r_conduit" -> {
                    soulCapBonus += 25;
                    skillRangeBonus += 1.5;
                }
                case "priest_r_wrath" -> {
                    elementDamagePct += 15;
                    reactionDamagePct += 16;
                }
                case "priest_r_zealot" -> {
                    skillDamagePct += 16;
                    critDamagePct += 18.0;
                }
                case "priest_ks_inquisitor" -> {
                    critChancePct += 10.0;
                    healingPct -= 35;
                }
                case "priest_ks_divine_conduit" -> {
                    aoeBonus += 2.5;
                    castSpeedPct += 20;
                    soulCostPct += 20;
                }
                case "priest_r_heal1" -> healingPct += 14;
                case "priest_r_bloom1" -> {
                    soulGainPct += 14;
                    healingPct += 8;
                }
                case "priest_r_grace1" -> healingPct += 12;
                case "priest_r_vital1" -> maxHealthPct += 10;
                case "priest_r_pure1" -> {
                    ccResistPct += 18;
                    healingPct += 10;
                }
                case "priest_r_spring1" -> soulRegenPerSec += 1.2;
                case "priest_r_mercy" -> {
                    healingPct += 22;
                    shieldStrengthPct += 15;
                }
                case "priest_r_life" -> {
                    maxHealthPct += 10;
                    healingPct += 15;
                    ccResistPct += 15;
                }
                case "priest_r_sanctum" -> {
                    aoeBonus += 1.4;
                    cooldownPct += 8;
                }
                case "priest_r_saint_heart" -> {
                    healingPct += 22;
                    shieldStrengthPct += 18;
                    ccResistPct += 15;
                }
                case "priest_ks_absolute_mercy" -> {
                    healingPct += 45;
                    shieldStrengthPct += 30;
                    damagePct -= 25;
                }
                case "priest_ks_life_saint" -> {
                    healingPct += 30;
                    ccResistPct += 30;
                    moveSpeedPct -= 10;
                }
                case "priest_r_hymn1" -> soulRegenPerSec += 1.2;
                case "priest_r_wave1" -> {
                    aoeBonus += 0.8;
                    castSpeedPct += 8;
                }
                case "priest_r_choir1" -> ultDamagePct += 14;
                case "priest_r_holy_flame" -> elementDamagePct += 12;
                case "priest_r_mana_p1" -> {
                    soulCostPct -= 12;
                    soulCapBonus += 15;
                }
                case "priest_r_flare_p1" -> reactionDamagePct += 18;
                case "priest_r_seraph1" -> {
                    ultDamagePct += 20;
                    healingPct += 14;
                }
                case "priest_r_purify_pro" -> {
                    skillDamagePct += 16;
                    cooldownPct += 10;
                }
                case "priest_r_divine_song" -> {
                    soulRegenPerSec += 1.8;
                    castSpeedPct += 14;
                }
                case "priest_r_ascension" -> {
                    ultDamagePct += 18;
                    soulGainPct += 15;
                }
                case "priest_ks_seraph_choir" -> {
                    soulRegenPerSec += 4.0;
                    ultDamagePct += 40;
                    basicAttackPct -= 20;
                }
                case "priest_ks_purifying_flame" -> shieldStrengthPct -= 25;
                case "priest_r_hp1" -> {
                    maxHealthPct += 10;
                    damageReductionPct += 6;
                }
                case "priest_r_aegis1" -> {
                    shieldStrengthPct += 15;
                    ccResistPct += 15;
                }
                case "priest_r_bastion1" -> shieldStrengthPct += 14;
                case "priest_r_guard_p1" -> damageReductionPct += 6;
                case "priest_r_lance1" -> skillDamagePct += 10;
                case "priest_r_vanguard1" -> {
                    maxHealthPct += 12;
                    healingPct += 10;
                }
                case "priest_r_shield" -> {
                    shieldStrengthPct += 20;
                    damageReductionPct += 8;
                }
                case "priest_r_knight" -> maxHealthPct += 14;
                case "priest_r_templar" -> {
                    ccResistPct += 22;
                    knockbackResist = true;
                }
                case "priest_r_fortress_p" -> {
                    maxHealthPct += 16;
                    shieldStrengthPct += 22;
                    damageReductionPct += 6;
                }
                case "priest_ks_aegis_knight" -> {
                    shieldStrengthPct += 40;
                    damageReductionPct += 18;
                    moveSpeedPct -= 12;
                    dodgeCdPct += 25;
                }
                case "priest_ks_dawn_warden" -> {
                    maxHealthPct += 25;
                    healingPct += 20;
                    shieldStrengthPct += 25;
                    skillDamagePct -= 20;
                }
                case "priest_c_apex" -> {
                    healingPct += 18;
                    cooldownPct += 10;
                    soulCapBonus += 25;
                }

                // Necromancer
                case "necro_r_minion1" -> skillDamagePct += 10;
                case "necro_r_soul1" -> {
                    soulCapBonus += 25;
                    soulGainPct += 15;
                }
                case "necro_r_march1" -> {
                    cooldownPct += 6;
                    skillDamagePct += 8;
                }
                case "necro_r_siphon1" -> healingPct += 12;
                case "necro_r_horde1" -> skillDamagePct += 12;
                case "necro_r_feast1" -> {
                    soulOnHitBonus += 2;
                    lifestealPct += 2.5;
                }
                case "necro_r_legion" -> cooldownPct += 12;
                case "necro_r_devour" -> healingPct += 22;
                case "necro_r_soul_pact" -> {
                    soulCapBonus += 30;
                    soulCostPct -= 10;
                }
                case "necro_r_lich_king" -> {
                    ultDamagePct += 20;
                    soulGainPct += 15;
                }
                case "necromancer_ks_legion_lord" -> {
                    corpseBurstKeepsMinions = true;
                    basicAttackPct -= 20;
                }
                case "necromancer_ks_soul_devourer" -> {
                    lifestealPct += 6.0;
                    soulCapBonus += 40;
                    potionNaturalHealScale *= 0.60;
                }
                case "necro_r_frost1" -> elementDamagePct += 12;
                case "necro_r_curse1" -> reactionDamagePct += 15;
                case "necro_r_rime1" -> critDamagePct += 14.0;
                case "necro_r_blight1" -> reactionDamagePct += 16;
                case "necro_r_chill_edge" -> {
                    skillDamagePct += 10;
                    skillRangeBonus += 1.0;
                }
                case "necro_r_miasma" -> {
                    reactionRadiusBonus += 0.8;
                    reactionIcdReductionMs += 60;
                }
                case "necro_r_scythe" -> critDamagePct += 15.0;
                case "necro_r_plague" -> {
                    reactionDamagePct += 25;
                    aoeBonus += 1.2;
                }
                case "necro_r_glacial_curse" -> {
                    elementDamagePct += 14;
                    cooldownPct += 8;
                }
                case "necro_r_winter_reaper" -> {
                    elementDamagePct += 16;
                    reactionDamagePct += 20;
                    critChancePct += 6.0;
                }
                case "necromancer_ks_frost_reaper" -> elementDamagePct += 25;
                case "necromancer_ks_plague_warlock" -> {
                    reactionDamagePct += 45;
                    maxHealthPct -= 18;
                }
                case "necro_r_bone1" -> aoeBonus += 0.7;
                case "necro_r_well1" -> soulRegenPerSec += 1.2;
                case "necro_r_cage1" -> skillDamagePct += 10;
                case "necro_r_harvest1" -> soulOnHitBonus += 2;
                case "necro_r_ritual1" -> {
                    castSpeedPct += 12;
                    cooldownPct += 6;
                }
                case "necro_r_reap_s1" -> {
                    reactionSoulRefundBonus += 3;
                    soulGainPct += 10;
                }
                case "necro_r_bone_lord" -> {
                    aoeBonus += 1.2;
                    cooldownPct += 10;
                }
                case "necro_r_nether_flow" -> {
                    soulRegenPerSec += 1.8;
                    soulCostPct -= 10;
                }
                case "necro_r_ult_nether" -> {
                    ultDamagePct += 20;
                    elementDamagePct += 10;
                }
                case "necro_r_underworld" -> {
                    skillDamagePct += 14;
                    soulCapBonus += 25;
                }
                case "necromancer_ks_bone_sovereign" -> {
                    aoeBonus += 1.5;
                    basicAttackPct -= 20;
                }
                case "necromancer_ks_soul_harvester" -> {
                    soulRegenPerSec += 4.0;
                    soulOnHitBonus += 3;
                    maxHealthPct -= 20;
                }
                case "necro_r_burst1" -> {
                    skillDamagePct += 10;
                    aoeBonus += 0.5;
                }
                case "necro_r_armor1" -> {
                    maxHealthPct += 10;
                    damageReductionPct += 6;
                }
                case "necro_r_blast_n1" -> reactionDamagePct += 15;
                case "necro_r_shroud1" -> shieldStrengthPct += 14;
                case "necro_r_chain_b1" -> {
                    aoeBonus += 1.0;
                    castSpeedPct += 8;
                }
                case "necro_r_immortal1" -> {
                    maxHealthPct += 12;
                    ccResistPct += 18;
                }
                case "necro_r_detonate" -> cooldownPct += 10;
                case "necro_r_wraith" -> {
                    shieldStrengthPct += 22;
                    castSpeedPct += 12;
                }
                case "necro_r_blood_shroud" -> {
                    lifestealPct += 4.0;
                    damageReductionPct += 8;
                }
                case "necro_r_abyss_core" -> {
                    aoeBonus += 1.2;
                    shieldStrengthPct += 20;
                    skillDamagePct += 12;
                }
                case "necromancer_ks_abyss_detonator" -> {
                    aoeBonus += 2.0;
                    soulCostPct += 22;
                }
                case "necromancer_ks_wraith_immortal" -> {
                    maxHealthPct += 28;
                    shieldStrengthPct += 40;
                    lifestealPct += 5.0;
                    moveSpeedPct -= 12;
                }
                case "necromancer_c_apex" -> {
                    elementDamagePct += 14;
                    reactionDamagePct += 20;
                    soulCapBonus += 30;
                }
                default -> {}
            }
        }

        if (all.contains("necromancer_ks_frost_reaper")) {
            minionCapOverride = 1;
        } else if (all.contains("necromancer_ks_legion_lord")) {
            minionCapOverride = 6;
        }

        potionNaturalHealScale = Math.max(0.10, potionNaturalHealScale);

        return new RuneModifiers(
                damagePct,
                basicAttackPct,
                skillDamagePct,
                critChancePct,
                critDamagePct,
                heavyDamagePct,
                combo3Pct,
                bossDamagePct,
                undeadNightPct,
                elementDamagePct,
                reactionDamagePct,
                reactionRadiusBonus,
                soulCapBonus,
                soulGainPct,
                soulCostPct,
                cooldownPct,
                castSpeedPct,
                skillRangeBonus,
                aoeBonus,
                maxHealthPct,
                damageReductionPct,
                moveSpeedPct,
                dodgeCdPct,
                dodgeInvulnBonusMs,
                justDodgeCounterPct,
                healingPct,
                potionNaturalHealScale,
                shieldStrengthPct,
                ccResistPct,
                lifestealPct,
                knockbackResist,
                reachBonus,
                minionCapOverride,
                corpseBurstKeepsMinions,
                backstabBonusPct,
                lifeMiningSpeedPct,
                lifeOreBonusDropPct,
                lifeToolExtraWearPct,
                lifeToolSavePct,
                lifeCropBonusPct,
                lifeAutoReplant,
                lifeFishBonusPct,
                lifeWaterBreathing,
                lifeNightVision,
                lifeBlockReachBonus,
                lifeMoveSpeedPct,
                lifeStepHeightBonus,
                lifeFallReductionPct,
                lifeHungerSavePct,
                lifeHungerPenaltyPct,
                lifeJumpBoost,
                lifeDamageTakenPenaltyPct,
                lifeXpBonusPct,
                soulRegenPerSec,
                soulOnHitBonus,
                ultDamagePct,
                reactionIcdReductionMs,
                reactionSoulRefundBonus,
                lifeWoodBonusPct,
                lifeDigSpeedPct,
                lifeSwimSpeedPct,
                lifeHarvestHeal,
                lifeAttackPenaltyPct,
                soulRegenScale,
                soulGainPenaltyPct,
                soulSkillCritPct,
                bloodMagic,
                fullSoulDamagePct,
                lowSoulRegenBonusPct);
    }

    public static List<String> buildActiveSummaryLines(
            CombatJob job, Set<String> equippedGlobal, Set<String> equippedJob) {
        List<RuneTreeRegistry.RuneNode> activeNodes = collectActiveNonCoreNodes(job, equippedGlobal, equippedJob);
        if (activeNodes.isEmpty()) {
            return List.of("ルーン効果 [未装備]", "※ /runes で解放＆装備");
        }

        List<String> lines = new ArrayList<>();
        lines.add("ルーン効果 [装備 " + activeNodes.size() + "]");

        List<RuneTreeRegistry.RuneNode> keystones = new ArrayList<>();
        for (RuneTreeRegistry.RuneNode node : activeNodes) {
            if (node.tier() == RuneTreeRegistry.NodeTier.KEYSTONE) {
                keystones.add(node);
            }
        }
        if (!keystones.isEmpty()) {
            int shown = Math.min(6, keystones.size());
            for (int i = 0; i < shown; i += 2) {
                StringBuilder sb = new StringBuilder("★ ").append(keystones.get(i).name());
                if (i + 1 < shown) {
                    sb.append(" / ").append(keystones.get(i + 1).name());
                }
                if (i + 2 >= shown && keystones.size() > 6) {
                    sb.append(" 他").append(keystones.size() - 6);
                }
                lines.add(sb.toString());
            }
        }

        RuneModifiers m = aggregate(equippedGlobal, equippedJob);
        List<String> buffs = buildBuffSegments(m);
        appendGroupedLines(lines, "+ ", buffs, 3);

        List<String> drawbacks = buildDrawbackSegments(m, keystones);
        appendGroupedLines(lines, "- ", drawbacks, 3);

        return List.copyOf(lines);
    }

    private static List<RuneTreeRegistry.RuneNode> collectActiveNonCoreNodes(
            CombatJob job, Set<String> equippedGlobal, Set<String> equippedJob) {
        Set<String> seen = new LinkedHashSet<>();
        List<RuneTreeRegistry.RuneNode> out = new ArrayList<>();
        addNonCoreNodes(equippedGlobal, null, seen, out);
        addNonCoreNodes(equippedJob, job, seen, out);
        return out;
    }

    private static void addNonCoreNodes(
            Set<String> ids,
            CombatJob expectedJob,
            Set<String> seen,
            List<RuneTreeRegistry.RuneNode> out) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        for (String id : ids) {
            if (id == null || id.isBlank() || !seen.add(id)) {
                continue;
            }
            RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(id).orElse(null);
            if (node == null || node.tier() == RuneTreeRegistry.NodeTier.CORE) {
                continue;
            }
            if (expectedJob != null && node.job() != null && node.job() != expectedJob) {
                continue;
            }
            out.add(node);
        }
    }

    private static List<String> buildBuffSegments(RuneModifiers m) {
        List<String> seg = new ArrayList<>();
        if (m.damagePct() > 0) seg.add("与ダメ +" + m.damagePct() + "%");
        if (m.basicAttackPct() > 0) seg.add("通常 +" + m.basicAttackPct() + "%");
        if (m.skillDamagePct() > 0) seg.add("スキル +" + m.skillDamagePct() + "%");
        if (m.ultDamagePct() > 0) seg.add("必殺 +" + m.ultDamagePct() + "%");
        if (m.heavyDamagePct() > 0) seg.add("重撃 +" + m.heavyDamagePct() + "%");
        if (m.combo3Pct() > 0) seg.add("3段目 +" + m.combo3Pct() + "%");
        if (m.critChancePct() > 0) seg.add("会心率 +" + fmtNum(m.critChancePct()) + "%");
        if (m.critDamagePct() > 0) seg.add("会心ダメ +" + fmtNum(m.critDamagePct()) + "%");
        if (m.bossDamagePct() > 0) seg.add("対ボス +" + m.bossDamagePct() + "%");
        if (m.undeadNightPct() > 0) seg.add("夜間/不死 +" + m.undeadNightPct() + "%");
        if (m.backstabBonusPct() > 0) seg.add("背後 +" + m.backstabBonusPct() + "%");
        if (m.reachBonus() > 0) seg.add("リーチ +" + fmtNum(m.reachBonus()) + "m");

        if (m.elementDamagePct() > 0) seg.add("属性 +" + m.elementDamagePct() + "%");
        if (m.reactionDamagePct() > 0) seg.add("反応 +" + m.reactionDamagePct() + "%");
        if (m.reactionRadiusBonus() > 0) seg.add("反応範囲 +" + fmtNum(m.reactionRadiusBonus()) + "m");
        if (m.reactionIcdReductionMs() > 0) seg.add("反応ICD -" + m.reactionIcdReductionMs() + "ms");
        if (m.reactionSoulRefundBonus() > 0) seg.add("反応魂 +" + m.reactionSoulRefundBonus());
        if (m.cooldownPct() > 0) seg.add("CD短縮 +" + m.cooldownPct() + "%");
        if (m.castSpeedPct() > 0) seg.add("詠唱 +" + m.castSpeedPct() + "%");
        if (m.skillRangeBonus() > 0) seg.add("射程 +" + fmtNum(m.skillRangeBonus()) + "m");
        if (m.aoeBonus() > 0) seg.add("範囲 +" + fmtNum(m.aoeBonus()) + "m");

        if (m.soulCapBonus() > 0) seg.add("魂上限 +" + m.soulCapBonus());
        if (m.soulRegenPerSec() > 0) seg.add("魂自然回復 +" + fmtNum(m.soulRegenPerSec()) + "/s");
        if (m.soulGainPct() > 0) seg.add("魂獲得 +" + m.soulGainPct() + "%");
        if (m.soulCostPct() < 0) seg.add("魂消費 " + m.soulCostPct() + "%");
        if (m.soulOnHitBonus() > 0) seg.add("命中魂 +" + m.soulOnHitBonus());
        if (m.soulSkillCritPct() > 0) seg.add("魂技会心 +" + m.soulSkillCritPct() + "%");
        if (m.fullSoulDamagePct() > 0) seg.add("満魂与ダメ +" + m.fullSoulDamagePct() + "%");
        if (m.lowSoulRegenBonusPct() > 0) seg.add("渇魂回復 +" + m.lowSoulRegenBonusPct() + "%");
        if (m.bloodMagic()) {
            seg.add("血魂転換");
            seg.add("魂技吸血 +5%");
        }

        if (m.maxHealthPct() > 0) seg.add("最大HP +" + m.maxHealthPct() + "%");
        if (m.damageReductionPct() > 0) seg.add("被ダメ -" + m.damageReductionPct() + "%");
        if (m.healingPct() > 0) seg.add("回復 +" + m.healingPct() + "%");
        if (m.shieldStrengthPct() > 0) seg.add("盾 +" + m.shieldStrengthPct() + "%");
        double generalLifesteal = m.bloodMagic() ? Math.max(0.0, m.lifestealPct() - 5.0) : m.lifestealPct();
        if (generalLifesteal > 0) seg.add("吸血 +" + fmtNum(generalLifesteal) + "%");
        if (m.ccResistPct() > 0) seg.add("CC耐性 +" + m.ccResistPct() + "%");
        if (m.knockbackResist()) seg.add("KB耐性");
        if (m.moveSpeedPct() > 0) seg.add("移動 +" + m.moveSpeedPct() + "%");
        if (m.dodgeCdPct() < 0) seg.add("回避CD " + m.dodgeCdPct() + "%");
        if (m.dodgeInvulnBonusMs() > 0) seg.add("回避無敵 +" + m.dodgeInvulnBonusMs() + "ms");
        if (m.justDodgeCounterPct() > 0) seg.add("回避反撃 +" + m.justDodgeCounterPct() + "%");

        if (m.minionCapOverride() > 4) seg.add("召喚上限 " + m.minionCapOverride() + "体");
        if (m.corpseBurstKeepsMinions()) seg.add("爆砕温存");

        if (m.lifeMiningSpeedPct() > 0) seg.add("採掘 +" + m.lifeMiningSpeedPct() + "%");
        if (m.lifeOreBonusDropPct() > 0) seg.add("鉱石 +" + m.lifeOreBonusDropPct() + "%");
        if (m.lifeWoodBonusPct() > 0) seg.add("原木 +" + m.lifeWoodBonusPct() + "%");
        if (m.lifeDigSpeedPct() > 0) seg.add("掘削 +" + m.lifeDigSpeedPct() + "%");
        if (m.lifeCropBonusPct() > 0) seg.add("作物 +" + m.lifeCropBonusPct() + "%");
        if (m.lifeAutoReplant()) seg.add("自動再植");
        if (m.lifeHarvestHeal() > 0) seg.add("収穫回復 +" + fmtNum(m.lifeHarvestHeal()));
        if (m.lifeFishBonusPct() > 0) seg.add("釣り +" + m.lifeFishBonusPct() + "%");
        if (m.lifeSwimSpeedPct() > 0) seg.add("泳速 +" + m.lifeSwimSpeedPct() + "%");
        if (m.lifeWaterBreathing()) seg.add("水中呼吸");
        if (m.lifeNightVision()) seg.add("暗視");
        if (m.lifeBlockReachBonus() > 0) seg.add("ブロックリーチ +" + fmtNum(m.lifeBlockReachBonus()) + "m");
        if (m.lifeFallReductionPct() > 0) seg.add("落下 -" + m.lifeFallReductionPct() + "%");
        if (m.lifeStepHeightBonus() > 0) seg.add("段差 +" + fmtNum(m.lifeStepHeightBonus()));
        if (m.lifeMoveSpeedPct() > 0) seg.add("生活移動 +" + m.lifeMoveSpeedPct() + "%");
        if (m.lifeHungerSavePct() > 0) seg.add("満腹節約 +" + m.lifeHungerSavePct() + "%");
        if (m.lifeToolSavePct() > 0) seg.add("耐久節約 +" + m.lifeToolSavePct() + "%");
        if (m.lifeJumpBoost()) seg.add("跳躍強化");
        if (m.lifeXpBonusPct() > 0) seg.add("生活XP +" + m.lifeXpBonusPct() + "%");
        return seg;
    }

    private static List<String> buildDrawbackSegments(
            RuneModifiers m, List<RuneTreeRegistry.RuneNode> keystones) {
        List<String> seg = new ArrayList<>();
        if (m.damagePct() < 0) seg.add("与ダメ " + m.damagePct() + "%");
        if (m.basicAttackPct() < 0) seg.add("通常攻撃 " + m.basicAttackPct() + "%");
        if (m.skillDamagePct() < 0) seg.add("スキル与ダメ " + m.skillDamagePct() + "%");
        if (m.heavyDamagePct() < 0) seg.add("重撃ダメ " + m.heavyDamagePct() + "%");
        if (m.critDamagePct() < 0) seg.add("会心ダメ " + fmtNum(m.critDamagePct()) + "%");
        if (m.aoeBonus() < 0) seg.add("範囲 " + fmtNum(m.aoeBonus()) + "m");
        if (m.reactionRadiusBonus() < 0 && Math.abs(m.reactionRadiusBonus() - m.aoeBonus()) > 1e-6) {
            seg.add("反応範囲 " + fmtNum(m.reactionRadiusBonus()) + "m");
        }
        if (m.maxHealthPct() < 0) seg.add("最大HP " + m.maxHealthPct() + "%");
        if (m.damageReductionPct() < 0) seg.add("被ダメ +" + (-m.damageReductionPct()) + "%");
        if (m.moveSpeedPct() < 0) seg.add("移動速度 " + m.moveSpeedPct() + "%");
        if (m.dodgeCdPct() > 0) seg.add("回避CD +" + m.dodgeCdPct() + "%");
        if (m.healingPct() < 0) seg.add("回復効果 " + m.healingPct() + "%");
        if (m.potionNaturalHealScale() < 0.999) {
            seg.add("自然・回復 -" + Math.round((1.0 - m.potionNaturalHealScale()) * 100.0) + "%");
        }
        if (m.shieldStrengthPct() < 0) seg.add("シールド強度 " + m.shieldStrengthPct() + "%");
        if (m.soulRegenScale() < 0.999) {
            seg.add("魂自然回復 -" + Math.round((1.0 - m.soulRegenScale()) * 100.0) + "%");
        }
        if (m.soulGainPenaltyPct() > 0) seg.add("魂獲得 -" + m.soulGainPenaltyPct() + "%");
        if (m.soulCostPct() > 0) seg.add("魂消費 +" + m.soulCostPct() + "%");
        if (m.minionCapOverride() < 4) seg.add("召喚上限 " + m.minionCapOverride() + "体");
        if (m.lifeToolExtraWearPct() > 0) seg.add("ツール消耗 +" + m.lifeToolExtraWearPct() + "%");
        if (m.lifeMoveSpeedPct() < 0) seg.add("生活移動 " + m.lifeMoveSpeedPct() + "%");
        if (m.lifeHungerPenaltyPct() > 0) seg.add("生活満腹消費 +" + m.lifeHungerPenaltyPct() + "%");
        if (m.lifeDamageTakenPenaltyPct() > 0) seg.add("生活被ダメ +" + m.lifeDamageTakenPenaltyPct() + "%");
        if (m.lifeAttackPenaltyPct() > 0) seg.add("生活攻撃力 -" + m.lifeAttackPenaltyPct() + "%");

        for (RuneTreeRegistry.RuneNode ks : keystones) {
            switch (ks.id()) {
                case "hunter_ks_lone_sniper",
                        "hunter_ks_mark_reaper",
                        "warrior_ks_flame_breaker",
                        "warrior_ks_thunder_charger",
                        "mage_ks_frost_thunder",
                        "mage_ks_crimson_inferno",
                        "assassin_ks_one_shot_shadow",
                        "assassin_ks_shuriken_storm" -> {
                    if (!ks.drawback().isBlank()) {
                        seg.add(ks.drawback());
                    }
                }
                default -> {}
            }
        }
        return seg;
    }

    private static void appendGroupedLines(
            List<String> out, String prefix, List<String> segments, int perLine) {
        for (int i = 0; i < segments.size(); i += perLine) {
            int end = Math.min(segments.size(), i + perLine);
            out.add(prefix + String.join(" / ", segments.subList(i, end)));
        }
    }

    private static String fmtNum(double val) {
        long rounded = Math.round(val);
        if (Math.abs(val - rounded) < 1e-6) {
            return Long.toString(rounded);
        }
        return String.format(Locale.ROOT, "%.1f", val);
    }

    public static double skillMultiplier(
            Set<String> activeJobRunes,
            String skillId,
            double targetDistance,
            boolean targetHasDebuff,
            double casterHpRatio) {
        if (activeJobRunes == null || activeJobRunes.isEmpty() || skillId == null || skillId.isBlank()) {
            return 1.0;
        }
        double mult = 1.0;

        // Hunter
        if (activeJobRunes.contains("hunter_r_trap1")
                && (skillId.equals(HunterSkills.TRAP) || skillId.equals(HunterSkills.NET))) {
            mult *= 1.14;
        }
        if (activeJobRunes.contains("hunter_r_mark1") && targetHasDebuff) {
            mult *= 1.12;
        }
        if (activeJobRunes.contains("hunter_ks_lone_sniper")) {
            if (targetDistance >= 8.0) {
                mult *= 1.38;
            } else if (targetDistance > 0.0 && targetDistance <= 4.0) {
                mult *= 0.82;
            }
        }
        if (activeJobRunes.contains("hunter_ks_trap_chain")
                && (skillId.equals(HunterSkills.TRAP)
                        || skillId.equals(HunterSkills.NET)
                        || skillId.equals(HunterSkills.RAIN))) {
            mult *= 1.42;
        }
        if (activeJobRunes.contains("hunter_ks_mark_reaper")) {
            mult *= targetHasDebuff ? 1.35 : 0.88;
        }
        if (activeJobRunes.contains("hunter_ks_beast_roar")
                && (skillId.equals(HunterSkills.BACKSTEP)
                        || skillId.equals(HunterSkills.BLAST)
                        || skillId.equals(HunterSkills.ULT))) {
            mult *= 1.40;
        }
        if (activeJobRunes.contains("hunter_ks_blast_artisan")) {
            if (skillId.equals(HunterSkills.BLAST) || skillId.equals(HunterSkills.ULT)) {
                mult *= 1.42;
            } else if (skillId.equals(HunterSkills.RAPID)) {
                mult *= 0.82;
            }
        }

        // Warrior
        if (activeJobRunes.contains("warrior_r_flame")
                && (skillId.equals(CombatSkills.WARRIOR_CLEAVE)
                        || skillId.equals(CombatSkills.WARRIOR_SLAM))) {
            mult *= 1.15;
        }
        if (activeJobRunes.contains("warrior_r_whirl")
                && (skillId.equals(CombatSkills.WARRIOR_WHIRLWIND)
                        || skillId.equals(CombatSkills.WARRIOR_CHARGE))) {
            mult *= 1.20;
        }
        if (activeJobRunes.contains("warrior_ks_blood_berserk") && casterHpRatio <= 0.60) {
            mult *= 1.40;
        }
        if (activeJobRunes.contains("warrior_ks_flame_breaker")
                && (skillId.equals(CombatSkills.WARRIOR_CLEAVE)
                        || skillId.equals(CombatSkills.WARRIOR_SLAM)
                        || skillId.equals(CombatSkills.WARRIOR_COUNTER))) {
            mult *= 1.38;
        }
        if (activeJobRunes.contains("warrior_ks_storm_blade")
                && (skillId.equals(CombatSkills.WARRIOR_WHIRLWIND)
                        || skillId.equals(CombatSkills.WARRIOR_CHARGE)
                        || skillId.equals(CombatSkills.WARRIOR_ULT))) {
            mult *= 1.35;
        }
        if (activeJobRunes.contains("warrior_ks_war_banner")
                && (skillId.equals(CombatSkills.WARRIOR_WARCRY)
                        || skillId.equals(CombatSkills.WARRIOR_CHARGE)
                        || skillId.equals(CombatSkills.WARRIOR_ULT))) {
            mult *= 1.22;
        }
        if (activeJobRunes.contains("warrior_ks_thunder_charger")
                && (skillId.equals(CombatSkills.WARRIOR_COUNTER)
                        || skillId.equals(CombatSkills.WARRIOR_GUARD))) {
            mult *= 0.80;
        }
        if (activeJobRunes.contains("warrior_ks_counter_titan")
                && skillId.equals(CombatSkills.WARRIOR_COUNTER)) {
            mult *= 1.55;
        }
        if (activeJobRunes.contains("warrior_ks_supreme_cleaver")
                && (skillId.equals(CombatSkills.WARRIOR_ULT)
                        || skillId.equals(CombatSkills.WARRIOR_CLEAVE))) {
            mult *= 1.45;
        }

        // Mage
        if (activeJobRunes.contains("mage_r_reactor")
                && (skillId.equals(CombatSkills.MAGE_FIREBALL)
                        || skillId.equals(CombatSkills.MAGE_CHAIN_LIGHTNING))) {
            mult *= 1.20;
        }
        if (activeJobRunes.contains("mage_ks_elem_reactor")
                && (skillId.equals(CombatSkills.MAGE_FIREBALL)
                        || skillId.equals(CombatSkills.MAGE_CHAIN_LIGHTNING)
                        || skillId.equals(CombatSkills.MAGE_GRAVITY))) {
            mult *= 1.28;
        }
        if (activeJobRunes.contains("mage_ks_astral_destroyer")
                && (skillId.equals(CombatSkills.MAGE_ARCANE_ORB)
                        || skillId.equals(CombatSkills.MAGE_ULT))) {
            mult *= 1.42;
        }
        if (activeJobRunes.contains("mage_ks_frost_thunder")) {
            if (skillId.equals(CombatSkills.MAGE_FROST_NOVA)
                    || skillId.equals(CombatSkills.MAGE_CHAIN_LIGHTNING)) {
                mult *= 1.36;
            } else if (skillId.equals(CombatSkills.MAGE_FIREBALL)
                    || skillId.equals(CombatSkills.MAGE_GRAVITY)) {
                mult *= 0.82;
            }
        }
        if (activeJobRunes.contains("mage_ks_arcane_font")
                && skillId.equals(CombatSkills.MAGE_ARCANE_ORB)) {
            mult *= 1.35;
        }
        if (activeJobRunes.contains("mage_ks_crimson_inferno")
                && (skillId.equals(CombatSkills.MAGE_FIREBALL)
                        || skillId.equals(CombatSkills.MAGE_ULT))) {
            mult *= 1.42;
        }
        if (activeJobRunes.contains("mage_ks_singularity")) {
            if (skillId.equals(CombatSkills.MAGE_GRAVITY)) {
                mult *= 1.50;
            } else if (skillId.equals(CombatSkills.MAGE_ARCANE_ORB)) {
                mult *= 0.80;
            }
        }

        // Assassin
        if (activeJobRunes.contains("assassin_r_venom")
                && (skillId.equals(CombatSkills.ASSASSIN_VENOM)
                        || skillId.equals(CombatSkills.ASSASSIN_DETONATE))) {
            mult *= 1.24;
        }
        if (activeJobRunes.contains("assassin_r_cull")
                && (skillId.equals(CombatSkills.ASSASSIN_CULL)
                        || skillId.equals(CombatSkills.ASSASSIN_SHADOW_STEP))) {
            mult *= 1.22;
        }
        if (activeJobRunes.contains("assassin_r_flurry")
                && (skillId.equals(CombatSkills.ASSASSIN_FLURRY)
                        || skillId.equals(CombatSkills.ASSASSIN_SHURIKEN))) {
            mult *= 1.20;
        }
        if (activeJobRunes.contains("assassin_r_shadow")
                && skillId.equals(CombatSkills.ASSASSIN_SHADOW_STEP)) {
            mult *= 1.22;
        }
        if (activeJobRunes.contains("assassin_ks_venom_alchemist")
                && (skillId.equals(CombatSkills.ASSASSIN_VENOM)
                        || skillId.equals(CombatSkills.ASSASSIN_DETONATE))) {
            mult *= 1.45;
        }
        if (activeJobRunes.contains("assassin_ks_one_shot_shadow")
                && (skillId.equals(CombatSkills.ASSASSIN_CULL)
                        || skillId.equals(CombatSkills.ASSASSIN_ULT))) {
            mult *= 1.40;
        }
        if (activeJobRunes.contains("assassin_ks_thousand_thunder")
                && (skillId.equals(CombatSkills.ASSASSIN_FLURRY)
                        || skillId.equals(CombatSkills.ASSASSIN_SHURIKEN))) {
            mult *= 1.38;
        }
        if (activeJobRunes.contains("assassin_ks_abyss_backstab")
                && (skillId.equals(CombatSkills.ASSASSIN_SHADOW_STEP)
                        || skillId.equals(CombatSkills.ASSASSIN_CULL))) {
            mult *= 1.45;
        }
        if (activeJobRunes.contains("assassin_ks_shuriken_storm")) {
            if (skillId.equals(CombatSkills.ASSASSIN_SHURIKEN)) {
                mult *= 1.55;
            } else if (skillId.equals(CombatSkills.ASSASSIN_CULL)) {
                mult *= 0.80;
            }
        }
        if (activeJobRunes.contains("assassin_ks_phantom_blade")
                && skillId.equals(CombatSkills.ASSASSIN_ULT)) {
            mult *= 1.45;
        }

        // Priest
        if (activeJobRunes.contains("priest_r_judge")
                && (skillId.equals(CombatSkills.PRIEST_SMITE)
                        || skillId.equals(CombatSkills.PRIEST_LANCE))) {
            mult *= 1.22;
        }
        if (activeJobRunes.contains("priest_r_knight")
                && skillId.equals(CombatSkills.PRIEST_LANCE)) {
            mult *= 1.15;
        }
        if (activeJobRunes.contains("priest_ks_inquisitor")
                && (skillId.equals(CombatSkills.PRIEST_SMITE)
                        || skillId.equals(CombatSkills.PRIEST_LANCE)
                        || skillId.equals(CombatSkills.PRIEST_ULT))) {
            mult *= 1.45;
        }
        if (activeJobRunes.contains("priest_ks_aegis_knight")
                && skillId.equals(CombatSkills.PRIEST_LANCE)) {
            mult *= 1.25;
        }
        if (activeJobRunes.contains("priest_ks_purifying_flame")
                && (skillId.equals(CombatSkills.PRIEST_PURIFY)
                        || skillId.equals(CombatSkills.PRIEST_SMITE))) {
            mult *= 1.48;
        }

        // Necromancer
        if (activeJobRunes.contains("necro_r_legion")
                && (skillId.equals(CombatSkills.NECROMANCER_SUMMON)
                        || skillId.equals(CombatSkills.NECROMANCER_ULT))) {
            mult *= 1.20;
        }
        if (activeJobRunes.contains("necro_r_devour")
                && skillId.equals(CombatSkills.NECROMANCER_DRAIN)) {
            mult *= 1.16;
        }
        if (activeJobRunes.contains("necro_r_scythe")
                && (skillId.equals(CombatSkills.NECROMANCER_FROST_SCYTHE)
                        || skillId.equals(CombatSkills.NECROMANCER_BONE_PRISON))) {
            mult *= 1.24;
        }
        if (activeJobRunes.contains("necro_r_detonate")
                && skillId.equals(CombatSkills.NECROMANCER_CORPSE_BURST)) {
            mult *= 1.24;
        }
        if (activeJobRunes.contains("necromancer_ks_legion_lord")
                && (skillId.equals(CombatSkills.NECROMANCER_DRAIN)
                        || skillId.equals(CombatSkills.NECROMANCER_FROST_SCYTHE)
                        || skillId.equals(CombatSkills.NECROMANCER_CURSE))) {
            mult *= 0.80;
        }
        if (activeJobRunes.contains("necromancer_ks_frost_reaper")
                && (skillId.equals(CombatSkills.NECROMANCER_FROST_SCYTHE)
                        || skillId.equals(CombatSkills.NECROMANCER_BONE_PRISON))) {
            mult *= 1.50;
        }
        if (activeJobRunes.contains("necromancer_ks_plague_warlock")
                && (skillId.equals(CombatSkills.NECROMANCER_CURSE)
                        || skillId.equals(CombatSkills.NECROMANCER_BONE_PRISON))) {
            mult *= 1.35;
        }
        if (activeJobRunes.contains("necromancer_ks_soul_devourer")
                && (skillId.equals(CombatSkills.NECROMANCER_DRAIN)
                        || skillId.equals(CombatSkills.NECROMANCER_ULT))) {
            mult *= 1.35;
        }
        if (activeJobRunes.contains("necromancer_ks_abyss_detonator")
                && (skillId.equals(CombatSkills.NECROMANCER_CORPSE_BURST)
                        || skillId.equals(CombatSkills.NECROMANCER_ULT))) {
            mult *= 1.45;
        }
        if (activeJobRunes.contains("necromancer_ks_bone_sovereign")
                && (skillId.equals(CombatSkills.NECROMANCER_BONE_PRISON)
                        || skillId.equals(CombatSkills.NECROMANCER_SUMMON))) {
            mult *= 1.40;
        }
        if (activeJobRunes.contains("necromancer_ks_soul_harvester")
                && skillId.equals(CombatSkills.NECROMANCER_ULT)) {
            mult *= 1.38;
        }

        return mult;
    }

    public static int extraSkillCdMillis(Set<String> activeJobRunes, String skillId) {
        if (activeJobRunes == null || activeJobRunes.isEmpty() || skillId == null || skillId.isBlank()) {
            return 0;
        }
        int delta = 0;
        if (activeJobRunes.contains("hunter_ks_storm_barrage")
                && (skillId.equals(HunterSkills.RAPID)
                        || skillId.equals(HunterSkills.RAIN)
                        || skillId.equals(HunterSkills.ULT))) {
            delta -= 1500;
        }
        if (activeJobRunes.contains("hunter_ks_beast_roar")
                && skillId.equals(HunterSkills.BACKSTEP)) {
            delta -= 1500;
        }
        if (activeJobRunes.contains("warrior_ks_flame_breaker")
                && (skillId.equals(CombatSkills.WARRIOR_CLEAVE)
                        || skillId.equals(CombatSkills.WARRIOR_SLAM)
                        || skillId.equals(CombatSkills.WARRIOR_COUNTER))) {
            delta += 1500;
        }
        if (activeJobRunes.contains("warrior_ks_war_banner")
                && (skillId.equals(CombatSkills.WARRIOR_WARCRY)
                        || skillId.equals(CombatSkills.WARRIOR_CHARGE))) {
            delta -= 2000;
        }
        if (activeJobRunes.contains("warrior_ks_thunder_charger")
                && (skillId.equals(CombatSkills.WARRIOR_CHARGE)
                        || skillId.equals(CombatSkills.WARRIOR_WHIRLWIND))) {
            delta -= 2000;
        }
        if (activeJobRunes.contains("mage_ks_frost_thunder")
                && (skillId.equals(CombatSkills.MAGE_FROST_NOVA)
                        || skillId.equals(CombatSkills.MAGE_CHAIN_LIGHTNING))) {
            delta -= 1500;
        }
        if (activeJobRunes.contains("mage_ks_void_walker")
                && (skillId.equals(CombatSkills.MAGE_BLINK)
                        || skillId.equals(CombatSkills.MAGE_GRAVITY))) {
            delta -= 2500;
        }
        if (activeJobRunes.contains("mage_ks_crimson_inferno")
                && (skillId.equals(CombatSkills.MAGE_FROST_NOVA)
                        || skillId.equals(CombatSkills.MAGE_SANCTUARY))) {
            delta += 2000;
        }
        if (activeJobRunes.contains("mage_ks_singularity")
                && skillId.equals(CombatSkills.MAGE_GRAVITY)) {
            delta -= 2000;
        }
        if (activeJobRunes.contains("assassin_ks_one_shot_shadow")
                && skillId.startsWith("assassin_")
                && !skillId.equals(CombatSkills.ASSASSIN_ULT)) {
            delta += 1500;
        }
        if (activeJobRunes.contains("assassin_ks_mist_phantom")
                && (skillId.equals(CombatSkills.ASSASSIN_SMOKE)
                        || skillId.equals(CombatSkills.ASSASSIN_ULT))) {
            delta -= 2500;
        }
        if (activeJobRunes.contains("assassin_ks_shuriken_storm")
                && skillId.equals(CombatSkills.ASSASSIN_SHURIKEN)) {
            delta -= 1800;
        }
        if (activeJobRunes.contains("priest_ks_divine_conduit")
                && (skillId.equals(CombatSkills.PRIEST_BLESSING)
                        || skillId.equals(CombatSkills.PRIEST_PURIFY))) {
            delta -= 2500;
        }
        if (activeJobRunes.contains("priest_ks_life_saint")
                && (skillId.equals(CombatSkills.PRIEST_BLOOM)
                        || skillId.equals(CombatSkills.PRIEST_HEAL))) {
            delta -= 2000;
        }
        if (activeJobRunes.contains("priest_ks_purifying_flame")
                && (skillId.equals(CombatSkills.PRIEST_PURIFY)
                        || skillId.equals(CombatSkills.PRIEST_SMITE))) {
            delta -= 2000;
        }
        if (activeJobRunes.contains("necromancer_ks_bone_sovereign")
                && (skillId.equals(CombatSkills.NECROMANCER_BONE_PRISON)
                        || skillId.equals(CombatSkills.NECROMANCER_SUMMON))) {
            delta -= 2000;
        }
        return delta;
    }
}
