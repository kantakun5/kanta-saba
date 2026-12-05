package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatTreeProtocolCodec;
import dev.fugu.combat.core.CombatXpCurve;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.RuneEffectAggregator;
import dev.fugu.combat.core.RuneTreeRegistry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RuneTreeSystemTest {
    @Test
    void registryHas458UniqueValidNodesAcrossEight360RadialTreesWithMinDist50() {
        List<RuneTreeRegistry.RuneNode> all = RuneTreeRegistry.all();
        assertEquals(458, all.size());

        List<RuneTreeRegistry.RuneNode> combat = RuneTreeRegistry.combatNodes();
        List<RuneTreeRegistry.RuneNode> life = RuneTreeRegistry.lifeNodes();
        assertEquals(85, combat.size());
        assertEquals(73, life.size());
        assertEquals(158, RuneTreeRegistry.globalNodes().size());
        assertEquals(85, RuneTreeRegistry.nodesForTree(RuneTreeRegistry.GLOBAL_TREE_ID).size());
        assertEquals(RuneTreeRegistry.COMBAT_CORE_ID, RuneTreeRegistry.coreIdForTree("combat"));
        assertEquals(RuneTreeRegistry.COMBAT_CORE_ID, RuneTreeRegistry.coreIdForTree("global"));
        assertEquals(RuneTreeRegistry.LIFE_CORE_ID, RuneTreeRegistry.coreIdForTree("life"));

        assertEquals(1, combat.stream().filter(n -> n.pool() == RuneTreeRegistry.Pool.CORE).count());
        assertEquals(84, combat.stream().filter(n -> n.pool() == RuneTreeRegistry.Pool.COMBAT).count());
        assertEquals(14, combat.stream().filter(n -> n.tier() == RuneTreeRegistry.NodeTier.KEYSTONE).count());

        assertEquals(1, life.stream().filter(n -> n.pool() == RuneTreeRegistry.Pool.CORE).count());
        assertEquals(72, life.stream().filter(n -> n.pool() == RuneTreeRegistry.Pool.LIFE).count());
        assertEquals(12, life.stream().filter(n -> n.tier() == RuneTreeRegistry.NodeTier.KEYSTONE).count());

        for (CombatJob job : CombatJob.values()) {
            List<RuneTreeRegistry.RuneNode> jobNodes = RuneTreeRegistry.jobNodes(job);
            assertEquals(50, jobNodes.size(), "job tree size: " + job.id());
            assertEquals(1, jobNodes.stream().filter(n -> n.tier() == RuneTreeRegistry.NodeTier.CORE).count());
            assertEquals(8, jobNodes.stream().filter(n -> n.tier() == RuneTreeRegistry.NodeTier.KEYSTONE).count());
            assertEquals(RuneTreeRegistry.jobCoreId(job), RuneTreeRegistry.coreIdForTree(job.id()));
            for (RuneTreeRegistry.RuneNode node : jobNodes) {
                assertTrue(node.x() >= -820 && node.x() <= 820, "job x out of bounds: " + node.id());
                assertTrue(node.y() >= -700 && node.y() <= 700, "job y out of bounds: " + node.id());
            }
        }

        long totalKeystones = all.stream().filter(n -> n.tier() == RuneTreeRegistry.NodeTier.KEYSTONE).count();
        assertEquals(74, totalKeystones);

        Set<String> ids = new HashSet<>();
        for (RuneTreeRegistry.RuneNode node : all) {
            assertTrue(ids.add(node.id()), "duplicate id: " + node.id());
            assertFalse(node.name().isBlank(), "blank name: " + node.id());
            assertFalse(node.benefit().isBlank(), "blank benefit: " + node.id());
            if (node.tier() == RuneTreeRegistry.NodeTier.CORE) {
                assertEquals(0, node.costSp());
                assertEquals(0, node.x());
                assertEquals(0, node.y());
            } else {
                assertTrue(node.costSp() > 0);
                assertFalse(node.requiresAny().isEmpty(), "missing req on " + node.id());
                for (String req : node.requiresAny()) {
                    RuneTreeRegistry.RuneNode reqNode = RuneTreeRegistry.byId(req).orElse(null);
                    assertNotNull(reqNode, "unknown req: " + req);
                    assertEquals(node.treeId(), reqNode.treeId(), "cross-tree req on " + node.id());
                }
            }
            if (node.tier() == RuneTreeRegistry.NodeTier.KEYSTONE) {
                assertFalse(node.drawback().isBlank(), "keystone missing drawback: " + node.id());
                assertFalse(node.synergy().isBlank(), "keystone missing synergy: " + node.id());
                assertEquals(3, node.costSp());
            }
            if (node.treeId().equals(RuneTreeRegistry.COMBAT_TREE_ID)
                    || node.treeId().equals(RuneTreeRegistry.LIFE_TREE_ID)) {
                assertTrue(node.x() >= -1050 && node.x() <= 1050, "radial x out of bounds: " + node.id());
                assertTrue(node.y() >= -1050 && node.y() <= 1050, "radial y out of bounds: " + node.id());
            }
        }

        // Verify all 74 Trade-Off Keystones exist (14 combat incl. 4 Soul keystones + 12 life + 48 job)
        for (String ksId :
                List.of(
                        "ks_glass_cannon", "ks_blood_pact", "ks_pinpoint_sniper", "ks_ult_devotion",
                        "ks_elem_overload", "ks_elemental_cascade",
                        "ks_soul_tyrant", "ks_soul_overburn", "ks_infinite_well", "ks_blood_magic",
                        "ks_juggernaut", "ks_bastion_healer", "ks_phantom_tempo", "ks_parry_master",
                        "ks_deep_vein", "ks_stone_eater", "ks_timber_king", "ks_terra_shaper",
                        "ks_harvest_lord", "ks_nature_grace", "ks_sea_blessing", "ks_abyss_diver",
                        "ks_sky_architect", "ks_scaffold_master", "ks_wind_traveler", "ks_relic_seeker",
                        "hunter_ks_trap_chain", "hunter_ks_lone_sniper", "hunter_ks_storm_barrage",
                        "hunter_ks_mark_reaper", "hunter_ks_beast_roar", "hunter_ks_blast_artisan",
                        "hunter_ks_soul_quiver", "hunter_ks_shadow_stalker",
                        "warrior_ks_blood_berserk", "warrior_ks_iron_fortress", "warrior_ks_flame_breaker",
                        "warrior_ks_storm_blade", "warrior_ks_war_banner", "warrior_ks_thunder_charger",
                        "warrior_ks_counter_titan", "warrior_ks_supreme_cleaver",
                        "mage_ks_elem_reactor", "mage_ks_grand_sanctuary", "mage_ks_astral_destroyer",
                        "mage_ks_void_walker", "mage_ks_frost_thunder", "mage_ks_arcane_font",
                        "mage_ks_crimson_inferno", "mage_ks_singularity",
                        "assassin_ks_venom_alchemist", "assassin_ks_one_shot_shadow", "assassin_ks_thousand_thunder",
                        "assassin_ks_mist_phantom", "assassin_ks_abyss_backstab", "assassin_ks_shuriken_storm",
                        "assassin_ks_phantom_blade", "assassin_ks_soul_reaver",
                        "priest_ks_inquisitor", "priest_ks_absolute_mercy", "priest_ks_life_saint",
                        "priest_ks_aegis_knight", "priest_ks_divine_conduit", "priest_ks_dawn_warden",
                        "priest_ks_seraph_choir", "priest_ks_purifying_flame",
                        "necromancer_ks_legion_lord", "necromancer_ks_frost_reaper", "necromancer_ks_plague_warlock",
                        "necromancer_ks_soul_devourer", "necromancer_ks_abyss_detonator", "necromancer_ks_wraith_immortal",
                        "necromancer_ks_bone_sovereign", "necromancer_ks_soul_harvester")) {
            assertTrue(RuneTreeRegistry.byId(ksId).isPresent(), "missing keystone: " + ksId);
        }

        // Verify 360-degree distribution (nodes in all 4 quadrants) on combat & life trees
        for (String radialTree : List.of(RuneTreeRegistry.COMBAT_TREE_ID, RuneTreeRegistry.LIFE_TREE_ID)) {
            List<RuneTreeRegistry.RuneNode> rNodes = RuneTreeRegistry.nodesForTree(radialTree);
            assertTrue(rNodes.stream().anyMatch(n -> n.x() > 0 && n.y() < 0), radialTree + " missing Q1");
            assertTrue(rNodes.stream().anyMatch(n -> n.x() < 0 && n.y() < 0), radialTree + " missing Q2");
            assertTrue(rNodes.stream().anyMatch(n -> n.x() < 0 && n.y() > 0), radialTree + " missing Q3");
            assertTrue(rNodes.stream().anyMatch(n -> n.x() > 0 && n.y() > 0), radialTree + " missing Q4");
        }

        // Verify DAG reachability, cross-links (>=2 requiresAny), and minimum Euclidean distance >= 50 across all 8 trees.
        List<String> treeIds = new ArrayList<>();
        treeIds.add(RuneTreeRegistry.COMBAT_TREE_ID);
        treeIds.add(RuneTreeRegistry.LIFE_TREE_ID);
        for (CombatJob job : CombatJob.values()) {
            treeIds.add(job.id());
        }
        double globalMinDist = Double.MAX_VALUE;
        for (String treeId : treeIds) {
            List<RuneTreeRegistry.RuneNode> nodes = RuneTreeRegistry.nodesForTree(treeId);
            assertFalse(nodes.isEmpty());
            boolean hasCrossLink = false;
            double treeMinDist = Double.MAX_VALUE;
            for (int i = 0; i < nodes.size(); i++) {
                RuneTreeRegistry.RuneNode a = nodes.get(i);
                if (a.requiresAny().size() >= 2) {
                    hasCrossLink = true;
                }
                for (int j = i + 1; j < nodes.size(); j++) {
                    RuneTreeRegistry.RuneNode b = nodes.get(j);
                    double dist = Math.hypot(a.x() - b.x(), a.y() - b.y());
                    if (dist < treeMinDist) {
                        treeMinDist = dist;
                    }
                    if (dist < globalMinDist) {
                        globalMinDist = dist;
                    }
                    assertTrue(
                            dist >= 50.0,
                            String.format(
                                    "Overlap in tree %s between %s(%d,%d) and %s(%d,%d): dist=%.2f",
                                    treeId, a.id(), a.x(), a.y(), b.id(), b.x(), b.y(), dist));
                }
            }
            assertTrue(hasCrossLink, "missing cross-links (requiresAny.size() >= 2) in tree: " + treeId);
            System.out.printf("Tree %s: nodes=%d, minDist=%.2f%n", treeId, nodes.size(), treeMinDist);

            String coreId = RuneTreeRegistry.coreIdForTree(treeId);
            Set<String> visited = new HashSet<>();
            Queue<String> queue = new ArrayDeque<>();
            visited.add(coreId);
            queue.add(coreId);
            while (!queue.isEmpty()) {
                String cur = queue.poll();
                for (RuneTreeRegistry.RuneNode candidate : nodes) {
                    if (!visited.contains(candidate.id()) && candidate.requiresAny().contains(cur)) {
                        visited.add(candidate.id());
                        queue.add(candidate.id());
                    }
                }
            }
            assertEquals(nodes.size(), visited.size(), "unreachable nodes in tree: " + treeId);
        }
        assertTrue(globalMinDist >= 50.0);
    }

    @Test
    void unlockRulesAndSpentSpTrackPoolsIndependently() {
        Set<String> unlocked = new LinkedHashSet<>();
        unlocked.add(RuneTreeRegistry.COMBAT_CORE_ID);
        unlocked.add(RuneTreeRegistry.LIFE_CORE_ID);

        var missing = RuneTreeRegistry.canUnlock(unlocked, "g_c_atk2", 10);
        assertFalse(missing.ok());
        assertEquals("MISSING_PREREQUISITE", missing.status());

        var lowSp = RuneTreeRegistry.canUnlock(unlocked, "g_c_atk1", 0);
        assertFalse(lowSp.ok());
        assertEquals("INSUFFICIENT_SP", lowSp.status());

        assertTrue(RuneTreeRegistry.canUnlock(unlocked, "g_c_atk1", 5).ok());
        assertTrue(RuneTreeRegistry.canUnlock(unlocked, "g_l_mine1", 5).ok());
        unlocked.add("g_c_atk1");
        unlocked.add("g_l_mine1");
        assertEquals(1, RuneTreeRegistry.spentSp(unlocked, RuneTreeRegistry.Pool.COMBAT, null));
        assertEquals(1, RuneTreeRegistry.spentSp(unlocked, RuneTreeRegistry.Pool.LIFE, null));
        assertEquals(0, RuneTreeRegistry.spentSp(unlocked, RuneTreeRegistry.Pool.JOB, CombatJob.HUNTER));
    }

    @Test
    void aggregatorComputesSoulEconomy4KeystonesAll458NodesAndSummaryLines() {
        RuneEffectAggregator.RuneModifiers tyrant =
                RuneEffectAggregator.aggregate(Set.of("ks_soul_tyrant"), Set.of());
        assertEquals(42, tyrant.skillDamagePct());
        assertEquals(0, tyrant.ultDamagePct());
        assertEquals(18, tyrant.soulSkillCritPct());
        assertEquals(0.20, tyrant.soulRegenScale(), 1e-9);
        assertEquals(35, tyrant.soulGainPenaltyPct());

        RuneEffectAggregator.RuneModifiers overburn =
                RuneEffectAggregator.aggregate(Set.of("ks_soul_overburn"), Set.of());
        assertEquals(50, overburn.soulCapBonus());
        assertEquals(32, overburn.skillDamagePct());
        assertEquals(1.2, overburn.aoeBonus(), 1e-9);
        assertEquals(35, overburn.soulCostPct());

        RuneEffectAggregator.RuneModifiers well =
                RuneEffectAggregator.aggregate(Set.of("ks_infinite_well", "g_c_soul_hit", "g_c_soul_full", "g_c_soul_low"), Set.of());
        assertEquals(5.0, well.soulRegenPerSec(), 1e-9);
        assertEquals(-30, well.soulCostPct());
        assertEquals(12, well.cooldownPct());
        assertEquals(-20, well.maxHealthPct());
        assertEquals(-12, well.skillDamagePct());
        assertEquals(3, well.soulOnHitBonus());
        assertEquals(15, well.fullSoulDamagePct());
        assertEquals(50, well.lowSoulRegenBonusPct());

        RuneEffectAggregator.RuneModifiers bloodMagic =
                RuneEffectAggregator.aggregate(Set.of("ks_blood_magic"), Set.of());
        assertTrue(bloodMagic.bloodMagic());
        assertEquals(5.0, bloodMagic.lifestealPct(), 1e-9);
        assertEquals(0.0, bloodMagic.soulRegenScale(), 1e-9);

        RuneEffectAggregator.RuneModifiers glass = RuneEffectAggregator.aggregate(Set.of("ks_glass_cannon", "ks_blood_pact"), Set.of());
        assertEquals(35, glass.damagePct());
        assertEquals(40.0, glass.critDamagePct(), 1e-9);
        assertEquals(-25, glass.maxHealthPct());
        assertEquals(8.0, glass.lifestealPct(), 1e-9);
        assertEquals(0.50, glass.potionNaturalHealScale(), 1e-9);

        RuneEffectAggregator.RuneModifiers jugg = RuneEffectAggregator.aggregate(Set.of("ks_juggernaut"), Set.of());
        assertEquals(30, jugg.maxHealthPct());
        assertEquals(22, jugg.damageReductionPct());
        assertTrue(jugg.knockbackResist());
        assertEquals(-12, jugg.moveSpeedPct());
        assertEquals(35, jugg.dodgeCdPct());

        RuneEffectAggregator.RuneModifiers deepVein = RuneEffectAggregator.aggregate(Set.of("ks_deep_vein", "ks_harvest_lord", "ks_sea_blessing", "ks_sky_architect", "ks_wind_traveler"), Set.of());
        assertEquals(35, deepVein.lifeOreBonusDropPct());
        assertEquals(30, deepVein.lifeToolExtraWearPct());
        assertEquals(50, deepVein.lifeCropBonusPct());
        assertTrue(deepVein.lifeAutoReplant());
        assertEquals(60, deepVein.lifeFishBonusPct());
        assertTrue(deepVein.lifeWaterBreathing());
        assertEquals(2.2, deepVein.lifeBlockReachBonus(), 1e-9);
        assertEquals(60, deepVein.lifeFallReductionPct());
        assertEquals(16, deepVein.lifeMoveSpeedPct());
        assertTrue(deepVein.lifeJumpBoost());
        assertEquals(50, deepVein.lifeHungerPenaltyPct());

        RuneEffectAggregator.RuneModifiers legion = RuneEffectAggregator.aggregate(Set.of(), Set.of("necromancer_ks_legion_lord"));
        assertEquals(6, legion.minionCapOverride());
        assertTrue(legion.corpseBurstKeepsMinions());
        assertEquals(-20, legion.basicAttackPct());

        RuneEffectAggregator.RuneModifiers reaper = RuneEffectAggregator.aggregate(Set.of(), Set.of("necromancer_ks_frost_reaper"));
        assertEquals(1, reaper.minionCapOverride());
        assertEquals(25, reaper.elementDamagePct());

        assertEquals(1.38, RuneEffectAggregator.skillMultiplier(Set.of("hunter_ks_lone_sniper"), HunterSkills.RAPID, 12.0, false, 1.0), 1e-9);
        assertEquals(0.82, RuneEffectAggregator.skillMultiplier(Set.of("hunter_ks_lone_sniper"), HunterSkills.RAPID, 3.0, false, 1.0), 1e-9);
        assertEquals(1.42, RuneEffectAggregator.skillMultiplier(Set.of("hunter_ks_blast_artisan"), HunterSkills.BLAST, 8.0, false, 1.0), 1e-9);
        assertEquals(1.40, RuneEffectAggregator.skillMultiplier(Set.of("warrior_ks_blood_berserk"), CombatSkills.WARRIOR_CLEAVE, 2.0, false, 0.5), 1e-9);
        assertEquals(1.55, RuneEffectAggregator.skillMultiplier(Set.of("warrior_ks_counter_titan"), CombatSkills.WARRIOR_COUNTER, 2.0, false, 1.0), 1e-9);
        assertEquals(1.42, RuneEffectAggregator.skillMultiplier(Set.of("mage_ks_crimson_inferno"), CombatSkills.MAGE_FIREBALL, 8.0, false, 1.0), 1e-9);
        assertEquals(1.50, RuneEffectAggregator.skillMultiplier(Set.of("mage_ks_singularity"), CombatSkills.MAGE_GRAVITY, 8.0, false, 1.0), 1e-9);
        assertEquals(1.55, RuneEffectAggregator.skillMultiplier(Set.of("assassin_ks_shuriken_storm"), CombatSkills.ASSASSIN_SHURIKEN, 6.0, false, 1.0), 1e-9);
        assertEquals(1.45, RuneEffectAggregator.skillMultiplier(Set.of("priest_ks_inquisitor"), CombatSkills.PRIEST_LANCE, 6.0, false, 1.0), 1e-9);
        assertEquals(1.48, RuneEffectAggregator.skillMultiplier(Set.of("priest_ks_purifying_flame"), CombatSkills.PRIEST_PURIFY, 4.0, false, 1.0), 1e-9);
        assertEquals(1.40, RuneEffectAggregator.skillMultiplier(Set.of("necromancer_ks_bone_sovereign"), CombatSkills.NECROMANCER_BONE_PRISON, 6.0, false, 1.0), 1e-9);
        assertEquals(1.38, RuneEffectAggregator.skillMultiplier(Set.of("necromancer_ks_soul_harvester"), CombatSkills.NECROMANCER_ULT, 6.0, false, 1.0), 1e-9);

        assertEquals(1500, RuneEffectAggregator.extraSkillCdMillis(Set.of("warrior_ks_flame_breaker"), CombatSkills.WARRIOR_SLAM));
        assertEquals(-2500, RuneEffectAggregator.extraSkillCdMillis(Set.of("mage_ks_void_walker"), CombatSkills.MAGE_BLINK));
        assertEquals(-2000, RuneEffectAggregator.extraSkillCdMillis(Set.of("warrior_ks_thunder_charger"), CombatSkills.WARRIOR_CHARGE));
        assertEquals(-1800, RuneEffectAggregator.extraSkillCdMillis(Set.of("assassin_ks_shuriken_storm"), CombatSkills.ASSASSIN_SHURIKEN));
        assertEquals(-2000, RuneEffectAggregator.extraSkillCdMillis(Set.of("priest_ks_purifying_flame"), CombatSkills.PRIEST_SMITE));
        assertEquals(-2000, RuneEffectAggregator.extraSkillCdMillis(Set.of("necromancer_ks_bone_sovereign"), CombatSkills.NECROMANCER_SUMMON));

        // Every single non-core node out of 458 must produce a real modifier or skill/CD effect.
        RuneEffectAggregator.RuneModifiers baseline = RuneEffectAggregator.aggregate(Set.of(), Set.of());
        for (RuneTreeRegistry.RuneNode node : RuneTreeRegistry.all()) {
            if (node.tier() == RuneTreeRegistry.NodeTier.CORE) {
                continue;
            }
            RuneEffectAggregator.RuneModifiers single = RuneEffectAggregator.aggregate(Set.of(node.id()), Set.of(node.id()));
            boolean hasSkillEffect = false;
            for (var skill : CombatSkills.all()) {
                if (Math.abs(RuneEffectAggregator.skillMultiplier(Set.of(node.id()), skill.id(), 12.0, true, 0.5) - 1.0) > 1e-6
                        || RuneEffectAggregator.extraSkillCdMillis(Set.of(node.id()), skill.id()) != 0) {
                    hasSkillEffect = true;
                    break;
                }
            }
            assertTrue(!single.equals(baseline) || hasSkillEffect, "unwired node: " + node.id());
            assertNotEquals(0, node.costSp());
        }

        // Verify summary lines for empty and active builds
        List<String> emptySummary =
                RuneEffectAggregator.buildActiveSummaryLines(
                        CombatJob.HUNTER, Set.of(RuneTreeRegistry.COMBAT_CORE_ID), Set.of("hunter_core"));
        assertEquals(List.of("ルーン効果 [未装備]", "※ /runes で解放＆装備"), emptySummary);

        List<String> activeSummary =
                RuneEffectAggregator.buildActiveSummaryLines(
                        CombatJob.HUNTER,
                        Set.of(RuneTreeRegistry.COMBAT_CORE_ID, "ks_soul_tyrant", "ks_glass_cannon"),
                        Set.of("hunter_core", "hunter_r_bow1"));
        assertEquals("ルーン効果 [装備 3]", activeSummary.get(0));
        assertTrue(activeSummary.stream().anyMatch(l -> l.startsWith("★ ") && l.contains("魂枯れの暴君")));
        assertTrue(activeSummary.stream().anyMatch(l -> l.startsWith("+ ") && l.contains("与ダメ +35%")));
        assertTrue(activeSummary.stream().anyMatch(l -> l.startsWith("- ") && l.contains("最大HP -25%")));
        assertTrue(activeSummary.stream().anyMatch(l -> l.startsWith("- ") && l.contains("魂自然回復 -80%")));
    }

    @Test
    void treeProtocolCodecRoundTripsCombat85Life73AndFull458WithEquippedAndSummary() {
        List<CombatTreeProtocolCodec.TreeNodeDto> combatDtos = new ArrayList<>(85);
        for (RuneTreeRegistry.RuneNode node : RuneTreeRegistry.combatNodes()) {
            combatDtos.add(toDto(node, node.id().equals("ks_soul_tyrant"), true));
        }
        List<String> summaryLines =
                RuneEffectAggregator.buildActiveSummaryLines(
                        CombatJob.HUNTER, Set.of("ks_soul_tyrant"), Set.of());
        CombatTreeProtocolCodec.TreeSnapshot combatSnapshot =
                new CombatTreeProtocolCodec.TreeSnapshot(
                        1,
                        true,
                        "combat",
                        "hunter",
                        "ハンター",
                        false,
                        6,
                        16,
                        2400L,
                        6,
                        12,
                        1500L,
                        5,
                        10,
                        900L,
                        "通知テスト",
                        summaryLines,
                        combatDtos);
        byte[] combatEncoded = CombatTreeProtocolCodec.encodeSnapshotS2C(combatSnapshot);
        ByteBuffer cBuf = ByteBuffer.wrap(combatEncoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(CombatTreeProtocolCodec.MAGIC_S2C, cBuf.getInt());
        assertEquals(1, Short.toUnsignedInt(cBuf.getShort()));
        int combatLen = cBuf.getInt();
        System.out.printf("Combat 85-node S2C JSON bytes=%d, packetBytes=%d%n", combatLen, combatEncoded.length);
        assertTrue(combatLen <= CombatTreeProtocolCodec.MAX_S2C_JSON_BYTES);
        CombatTreeProtocolCodec.TreeSnapshot combatDecoded = CombatTreeProtocolCodec.decodeSnapshotS2C(combatEncoded);
        assertEquals(85, combatDecoded.nodes().size());
        assertEquals(summaryLines, combatDecoded.summaryLines());
        assertTrue(
                combatDecoded.nodes().stream()
                        .filter(d -> d.id().equals("ks_soul_tyrant"))
                        .findFirst()
                        .orElseThrow()
                        .equipped());

        List<CombatTreeProtocolCodec.TreeNodeDto> lifeDtos = new ArrayList<>(73);
        for (RuneTreeRegistry.RuneNode node : RuneTreeRegistry.lifeNodes()) {
            lifeDtos.add(toDto(node, false, false));
        }
        CombatTreeProtocolCodec.TreeSnapshot lifeSnapshot =
                new CombatTreeProtocolCodec.TreeSnapshot(
                        1,
                        true,
                        "life",
                        "hunter",
                        "ハンター",
                        false,
                        6,
                        16,
                        2400L,
                        6,
                        12,
                        1500L,
                        5,
                        10,
                        900L,
                        "通知テスト",
                        List.of("ルーン効果 [未装備]"),
                        lifeDtos);
        byte[] lifeEncoded = CombatTreeProtocolCodec.encodeSnapshotS2C(lifeSnapshot);
        ByteBuffer lBuf = ByteBuffer.wrap(lifeEncoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(CombatTreeProtocolCodec.MAGIC_S2C, lBuf.getInt());
        assertEquals(1, Short.toUnsignedInt(lBuf.getShort()));
        int lifeLen = lBuf.getInt();
        System.out.printf("Life 73-node S2C JSON bytes=%d, packetBytes=%d%n", lifeLen, lifeEncoded.length);
        assertTrue(lifeLen <= CombatTreeProtocolCodec.MAX_S2C_JSON_BYTES);
        CombatTreeProtocolCodec.TreeSnapshot lifeDecoded = CombatTreeProtocolCodec.decodeSnapshotS2C(lifeEncoded);
        assertEquals(73, lifeDecoded.nodes().size());

        // Full 458-node round-trip verification
        List<CombatTreeProtocolCodec.TreeNodeDto> allDtos = new ArrayList<>(458);
        for (RuneTreeRegistry.RuneNode node : RuneTreeRegistry.all()) {
            allDtos.add(toDto(node, node.tier() == RuneTreeRegistry.NodeTier.CORE, node.tier() == RuneTreeRegistry.NodeTier.CORE));
        }
        CombatTreeProtocolCodec.TreeSnapshot fullSnapshot =
                new CombatTreeProtocolCodec.TreeSnapshot(
                        1,
                        true,
                        "combat",
                        "hunter",
                        "ハンター",
                        false,
                        6,
                        16,
                        2400L,
                        6,
                        12,
                        1500L,
                        5,
                        10,
                        900L,
                        "通知テスト",
                        summaryLines,
                        allDtos);
        byte[] encoded = CombatTreeProtocolCodec.encodeSnapshotS2C(fullSnapshot);
        CombatTreeProtocolCodec.TreeSnapshot decoded = CombatTreeProtocolCodec.decodeSnapshotS2C(encoded);
        assertEquals(1, decoded.v());
        assertTrue(decoded.open());
        assertEquals("combat", decoded.view());
        assertEquals("hunter", decoded.activeJob());
        assertEquals(16, decoded.combatSpTotal());
        assertEquals(1500L, decoded.lifeXp());
        assertEquals(10, decoded.jobSpTotal());
        assertEquals(summaryLines, decoded.summaryLines());
        assertEquals(458, decoded.nodes().size());
        assertEquals("テスト\"理由\"\\OK", decoded.nodes().get(0).reason());

        for (String action :
                List.of(
                        "OPEN:combat",
                        "OPEN:life",
                        "OPEN:global",
                        "OPEN:job",
                        "VIEW:combat",
                        "VIEW:life",
                        "VIEW:hunter",
                        "UNLOCK:g_c_atk1",
                        "TOGGLE:ks_soul_tyrant",
                        "RESPEC:combat",
                        "RESPEC:life",
                        "RESPEC:job:necromancer",
                        "CLOSE")) {
            assertTrue(CombatTreeProtocolCodec.isValidAction(action), "expected valid: " + action);
            byte[] c2s = CombatTreeProtocolCodec.encodeActionC2S(action);
            assertEquals(action, CombatTreeProtocolCodec.decodeActionC2S(c2s));
        }
        assertFalse(CombatTreeProtocolCodec.isValidAction("UNLOCK:bad id!"));
        assertFalse(CombatTreeProtocolCodec.isValidAction("TOGGLE:bad id!"));
        assertFalse(CombatTreeProtocolCodec.isValidAction("RESPEC:invalid"));
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.encodeActionC2S("TOGGLE:bad!"));

        CombatTreeProtocolCodec.C2sRateLimiter limiter = new CombatTreeProtocolCodec.C2sRateLimiter(); 
        UUID pid = UUID.randomUUID();
        assertTrue(limiter.allow(pid, 1000L));
        assertFalse(limiter.allow(pid, 1010L));
        assertTrue(limiter.allow(pid, 1050L));
    }

    private static CombatTreeProtocolCodec.TreeNodeDto toDto(
            RuneTreeRegistry.RuneNode node, boolean unlocked, boolean equipped) {
        return new CombatTreeProtocolCodec.TreeNodeDto(
                node.id(),
                node.treeId(),
                node.pool().name(),
                node.branch(),
                node.branchColor(),
                node.tier().name(),
                node.name(),
                node.benefit(),
                node.drawback(),
                node.synergy(),
                node.costSp(),
                node.x(),
                node.y(),
                node.requiresAny(),
                node.exclusiveGroup(),
                unlocked || node.tier() == RuneTreeRegistry.NodeTier.CORE,
                equipped || node.tier() == RuneTreeRegistry.NodeTier.CORE,
                false,
                "テスト\"理由\"\\OK");
    }

    @Test
    void unlockVsEquipSeparationAndStorePersistenceAndLegacyMigration(@TempDir Path dir) throws Exception {
        assertEquals(6, CombatXpCurve.combatPoolTotalSp(0L));
        assertEquals(80, CombatXpCurve.combatPoolTotalSp(10_000_000L));
        assertEquals(6, CombatXpCurve.lifePoolTotalSp(0L));
        assertEquals(80, CombatXpCurve.lifePoolTotalSp(10_000_000L));
        assertEquals(5, CombatXpCurve.jobPoolTotalSp(0L));
        assertEquals(60, CombatXpCurve.jobPoolTotalSp(10_000_000L));

        UUID id = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer player = store.getOrCreate(id);
        player.job(CombatJob.MAGE);
        assertTrue(player.hasGlobalRune(RuneTreeRegistry.COMBAT_CORE_ID));
        assertTrue(player.hasGlobalRune(RuneTreeRegistry.LIFE_CORE_ID));
        assertTrue(player.isGlobalRuneEquipped(RuneTreeRegistry.COMBAT_CORE_ID));
        assertTrue(player.isGlobalRuneEquipped(RuneTreeRegistry.LIFE_CORE_ID));
        assertTrue(player.hasJobRune(CombatJob.MAGE, "mage_core"));
        assertTrue(player.isJobRuneEquipped(CombatJob.MAGE, "mage_core"));

        // Cannot unequip cores or equip unowned runes
        assertFalse(player.setGlobalRuneEquipped(RuneTreeRegistry.COMBAT_CORE_ID, false));
        assertFalse(player.setGlobalRuneEquipped("ks_glass_cannon", true));

        player.addLifeXp(1200L);
        player.addJobXp(CombatJob.MAGE, 900L);
        assertTrue(player.unlockGlobalRune("ks_glass_cannon"));
        assertTrue(player.unlockGlobalRune("g_l_mine1"));
        assertTrue(player.unlockJobRune(CombatJob.MAGE, "mage_r_elem1"));

        // Unlock auto-equips
        assertTrue(player.isGlobalRuneEquipped("ks_glass_cannon"));
        assertTrue(player.isGlobalRuneEquipped("g_l_mine1"));
        assertTrue(player.isJobRuneEquipped(CombatJob.MAGE, "mage_r_elem1"));
        RuneEffectAggregator.RuneModifiers activeMods = RuneEffectAggregator.aggregate(player);
        assertEquals(35, activeMods.damagePct());
        assertEquals(-25, activeMods.maxHealthPct());
        assertEquals(10, activeMods.lifeMiningSpeedPct());
        assertEquals(12, activeMods.elementDamagePct());

        // Toggle OFF removes buff & drawback while keeping unlocked & SP spent
        assertFalse(player.toggleGlobalRuneEquipped("ks_glass_cannon"));
        assertFalse(player.isGlobalRuneEquipped("ks_glass_cannon"));
        assertTrue(player.hasGlobalRune("ks_glass_cannon"));
        assertEquals(3, RuneTreeRegistry.spentSp(player.globalRunes(), RuneTreeRegistry.Pool.COMBAT, null));
        assertFalse(player.toggleJobRuneEquipped(CombatJob.MAGE, "mage_r_elem1"));
        assertFalse(player.isJobRuneEquipped(CombatJob.MAGE, "mage_r_elem1"));
        assertTrue(player.hasJobRune(CombatJob.MAGE, "mage_r_elem1"));

        RuneEffectAggregator.RuneModifiers toggledOffMods = RuneEffectAggregator.aggregate(player);
        assertEquals(0, toggledOffMods.damagePct());
        assertEquals(0, toggledOffMods.maxHealthPct());
        assertEquals(0, toggledOffMods.elementDamagePct());
        assertEquals(10, toggledOffMods.lifeMiningSpeedPct());

        // Save & reload preserves unlocked vs equipped separation
        store.save(player);
        store.flush();

        PlayerCombatStore reloaded = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(id);
        assertNotNull(loaded);
        assertEquals(1200L, loaded.lifeXp());
        assertEquals(900L, loaded.jobXp(CombatJob.MAGE));
        assertTrue(loaded.hasGlobalRune("ks_glass_cannon"));
        assertFalse(loaded.isGlobalRuneEquipped("ks_glass_cannon"));
        assertTrue(loaded.hasGlobalRune("g_l_mine1"));
        assertTrue(loaded.isGlobalRuneEquipped("g_l_mine1"));
        assertTrue(loaded.hasJobRune(CombatJob.MAGE, "mage_r_elem1"));
        assertFalse(loaded.isJobRuneEquipped(CombatJob.MAGE, "mage_r_elem1"));

        // Toggle back ON restores both buff & drawback
        assertTrue(loaded.toggleGlobalRuneEquipped("ks_glass_cannon"));
        assertTrue(loaded.isGlobalRuneEquipped("ks_glass_cannon"));
        assertEquals(35, RuneEffectAggregator.aggregate(loaded).damagePct());
        assertEquals(-25, RuneEffectAggregator.aggregate(loaded).maxHealthPct());

        // Pool resets clear both unlocked and equipped while preserving cores
        loaded.resetGlobalRunes(RuneTreeRegistry.Pool.COMBAT);
        assertFalse(loaded.hasGlobalRune("ks_glass_cannon"));
        assertFalse(loaded.isGlobalRuneEquipped("ks_glass_cannon"));
        assertTrue(loaded.hasGlobalRune("g_l_mine1"));
        assertTrue(loaded.hasGlobalRune(RuneTreeRegistry.COMBAT_CORE_ID));
        assertTrue(loaded.isGlobalRuneEquipped(RuneTreeRegistry.COMBAT_CORE_ID));

        loaded.resetGlobalRunes(RuneTreeRegistry.Pool.LIFE);
        assertFalse(loaded.hasGlobalRune("g_l_mine1"));
        assertFalse(loaded.isGlobalRuneEquipped("g_l_mine1"));
        assertTrue(loaded.hasGlobalRune(RuneTreeRegistry.LIFE_CORE_ID));
        assertTrue(loaded.isGlobalRuneEquipped(RuneTreeRegistry.LIFE_CORE_ID));

        loaded.resetJobRunes(CombatJob.MAGE);
        assertFalse(loaded.hasJobRune(CombatJob.MAGE, "mage_r_elem1"));
        assertFalse(loaded.isJobRuneEquipped(CombatJob.MAGE, "mage_r_elem1"));
        assertTrue(loaded.hasJobRune(CombatJob.MAGE, "mage_core"));
        assertTrue(loaded.isJobRuneEquipped(CombatJob.MAGE, "mage_core"));

        // Legacy players.yml with core_origin and without equipped-* auto-equips all unlocked runes
        UUID legacyId = UUID.randomUUID();
        UUID legacyGlobalId = UUID.randomUUID();
        Files.writeString(
                dir.resolve("players.yml"),
                String.join(
                        "\n",
                        "players:",
                        "  " + legacyId + ":",
                        "    job: hunter",
                        "    passives:",
                        "      - ATK01",
                        "      - ATK03",
                        "      - ATK08",
                        "      - ATK09",
                        "      - ATK10",
                        "  " + legacyGlobalId + ":",
                        "    job: warrior",
                        "    global-runes:",
                        "      - core_origin",
                        "      - g_c_atk1",
                        "    job-runes:",
                        "      warrior:",
                        "        - warrior_core",
                        "        - warrior_r_atk1"));
        reloaded.load();
        CombatPlayer legacy = reloaded.get(legacyId);
        assertNotNull(legacy);
        assertTrue(legacy.hasPassive("ATK01"));
        assertTrue(legacy.hasGlobalRune(RuneTreeRegistry.COMBAT_CORE_ID));
        assertTrue(legacy.hasGlobalRune(RuneTreeRegistry.LIFE_CORE_ID));
        assertTrue(legacy.isGlobalRuneEquipped("g_c_atk1"));
        assertTrue(legacy.isGlobalRuneEquipped("g_c_reach1"));
        assertTrue(legacy.isGlobalRuneEquipped("g_c_crit1"));
        assertTrue(legacy.isGlobalRuneEquipped("g_c_boss"));
        assertTrue(legacy.isGlobalRuneEquipped("g_c_undead"));

        CombatPlayer legacyGlobal = reloaded.get(legacyGlobalId);
        assertNotNull(legacyGlobal);
        assertFalse(legacyGlobal.hasGlobalRune(RuneTreeRegistry.CORE_ORIGIN_ID));
        assertTrue(legacyGlobal.hasGlobalRune(RuneTreeRegistry.COMBAT_CORE_ID));
        assertTrue(legacyGlobal.hasGlobalRune(RuneTreeRegistry.LIFE_CORE_ID));
        assertTrue(legacyGlobal.isGlobalRuneEquipped("g_c_atk1"));
        assertTrue(legacyGlobal.isJobRuneEquipped(CombatJob.WARRIOR, "warrior_r_atk1"));
        assertEquals(18, RuneEffectAggregator.aggregate(legacyGlobal).damagePct());
    }

    @Test
    void combatTreeServiceThreePoolSpUnlockToggleEquipAndRespec(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        RpgTreeBridge bridge = new RpgTreeBridge(uuid -> 12_000L, uuid -> Set.of());
        CombatTreeService service = new CombatTreeService(store, null, bridge);
        service.syncAndMigrate(id);

        CombatPlayer data = store.get(id);
        assertNotNull(data);
        assertEquals(12_000L, data.lifeXp());
        assertEquals(6, service.combatPoolTotalSp(id));
        assertEquals(13, service.lifePoolTotalSp(id));
        assertEquals(5, service.jobPoolTotalSp(id, CombatJob.NECROMANCER));

        // Unlock Combat + Life + Job runes across independent pools
        assertTrue(service.unlockRune(id, "g_c_atk1").ok());
        assertTrue(service.unlockRune(id, "g_l_mine1").ok());
        assertTrue(service.unlockRune(id, "necro_r_minion1").ok());
        assertEquals(5, service.combatPoolAvailableSp(id));
        assertEquals(12, service.lifePoolAvailableSp(id));
        assertEquals(4, service.jobPoolAvailableSp(id, CombatJob.NECROMANCER));
        assertEquals(10, service.activeModifiers(id).lifeMiningSpeedPct());

        data.job(CombatJob.NECROMANCER);
        assertEquals(8, service.activeModifiers(id).damagePct());
        assertEquals(10, service.activeModifiers(id).skillDamagePct());

        // Toggle equip OFF while keeping SP spent; reject during combat
        assertFalse(service.toggleRuneEquip(id, "g_c_atk1", true).ok());
        assertTrue(service.toggleRuneEquip(id, "g_c_atk1", false).ok());
        assertEquals(0, service.activeModifiers(id).damagePct());
        assertEquals(5, service.combatPoolAvailableSp(id));
        assertFalse(service.toggleRuneEquip(id, RuneTreeRegistry.COMBAT_CORE_ID, false).ok());

        // Toggle equip back ON
        assertTrue(service.toggleRuneEquip(id, "g_c_atk1", false).ok());
        assertEquals(8, service.activeModifiers(id).damagePct());

        // Independent pool respec
        assertFalse(service.respecRunePool(id, RuneTreeRegistry.Pool.COMBAT, null, true).ok());
        assertTrue(service.respecRunePool(id, RuneTreeRegistry.Pool.COMBAT, null, false).ok());
        assertEquals(6, service.combatPoolAvailableSp(id));
        assertEquals(12, service.lifePoolAvailableSp(id));
        assertEquals(4, service.jobPoolAvailableSp(id, CombatJob.NECROMANCER));
        assertEquals(0, service.activeModifiers(id).damagePct());
        assertEquals(10, service.activeModifiers(id).lifeMiningSpeedPct());
        assertEquals(10, service.activeModifiers(id).skillDamagePct());
    }

    @Test
    void patrolAFixesVerifyExclusiveSwapSummaryLegacyChainAndPlacedBlockPacking(@TempDir Path dir) {
        // P1-1: ks_soul_tyrant no longer double-counts ultDamagePct
        RuneEffectAggregator.RuneModifiers tyrant =
                RuneEffectAggregator.aggregate(Set.of("ks_soul_tyrant"), Set.of());
        assertEquals(42, tyrant.skillDamagePct());
        assertEquals(0, tyrant.ultDamagePct());

        // exclusiveGroup allows unlocking both when prerequisites & SP are met, and auto-swaps equipped conflicts
        Set<String> combatUnlocked = new LinkedHashSet<>(Set.of(RuneTreeRegistry.COMBAT_CORE_ID, "g_c_soul_regen1", "g_c_soul_cap1", "g_c_soul_gain1", "g_c_soul_save1", "g_c_soul_hit", "g_c_soul_cap2", "g_c_soul_regen2", "g_c_soul_save2", "g_c_soul_full", "g_c_soul_low"));
        var soulFirst = RuneTreeRegistry.canUnlock(combatUnlocked, "ks_soul_tyrant", 20);
        assertTrue(soulFirst.ok());
        combatUnlocked.add("ks_soul_tyrant");
        var soulSecond = RuneTreeRegistry.canUnlock(combatUnlocked, "ks_blood_magic", 20);
        assertTrue(soulSecond.ok());

        Set<String> necroUnlocked = new LinkedHashSet<>(Set.of("necromancer_core", "necro_r_legion", "necro_r_scythe"));
        var necroFirst = RuneTreeRegistry.canUnlock(necroUnlocked, "necromancer_ks_legion_lord", 20);
        assertTrue(necroFirst.ok());
        necroUnlocked.add("necromancer_ks_legion_lord");
        var necroSecond = RuneTreeRegistry.canUnlock(necroUnlocked, "necromancer_ks_frost_reaper", 20);
        assertTrue(necroSecond.ok());

        CombatPlayer swapPlayer = new CombatPlayer(UUID.randomUUID());
        assertTrue(swapPlayer.unlockGlobalRune("ks_soul_tyrant"));
        assertTrue(swapPlayer.isGlobalRuneEquipped("ks_soul_tyrant"));
        assertTrue(swapPlayer.unlockGlobalRune("ks_blood_magic"));
        assertFalse(swapPlayer.isGlobalRuneEquipped("ks_soul_tyrant"));
        assertTrue(swapPlayer.isGlobalRuneEquipped("ks_blood_magic"));
        assertFalse(swapPlayer.equippedGlobalRunes().containsAll(Set.of("ks_soul_tyrant", "ks_blood_magic")));
        assertTrue(swapPlayer.toggleGlobalRuneEquipped("ks_soul_tyrant"));
        assertTrue(swapPlayer.isGlobalRuneEquipped("ks_soul_tyrant"));
        assertFalse(swapPlayer.isGlobalRuneEquipped("ks_blood_magic"));
        assertFalse(swapPlayer.equippedGlobalRunes().containsAll(Set.of("ks_soul_tyrant", "ks_blood_magic")));

        assertTrue(swapPlayer.unlockJobRune(CombatJob.NECROMANCER, "necromancer_ks_legion_lord"));
        assertTrue(swapPlayer.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_legion_lord"));
        assertTrue(swapPlayer.unlockJobRune(CombatJob.NECROMANCER, "necromancer_ks_frost_reaper"));
        assertFalse(swapPlayer.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_legion_lord"));
        assertTrue(swapPlayer.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_frost_reaper"));
        assertFalse(swapPlayer.equippedJobRunes(CombatJob.NECROMANCER).containsAll(Set.of("necromancer_ks_legion_lord", "necromancer_ks_frost_reaper")));
        assertTrue(swapPlayer.toggleJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_legion_lord"));
        assertTrue(swapPlayer.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_legion_lord"));
        assertFalse(swapPlayer.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_frost_reaper"));
        assertFalse(swapPlayer.equippedJobRunes(CombatJob.NECROMANCER).containsAll(Set.of("necromancer_ks_legion_lord", "necromancer_ks_frost_reaper")));

        // P2-1 & P2-7: assassin_ks_shuriken_storm drawback in summaryLines, bloodMagic label, warrior guard penalty
        List<String> assassinSummary =
                RuneEffectAggregator.buildActiveSummaryLines(
                        CombatJob.ASSASSIN,
                        Set.of(RuneTreeRegistry.COMBAT_CORE_ID, "ks_blood_magic"),
                        Set.of("assassin_core", "assassin_ks_shuriken_storm"));
        assertTrue(assassinSummary.stream().anyMatch(l -> l.startsWith("- ") && l.contains("処刑の一閃ダメ-20%")));
        assertTrue(assassinSummary.stream().anyMatch(l -> l.startsWith("+ ") && l.contains("魂技吸血 +5%")));
        assertEquals(
                0.80,
                RuneEffectAggregator.skillMultiplier(
                        Set.of("warrior_ks_thunder_charger"), CombatSkills.WARRIOR_GUARD, 2.0, false, 1.0),
                1e-9);

        // P1-4: legacy ATK01..11 migration via syncAndMigrate produces zero orphaned nodes & spentSp <= totalSp
        UUID legId = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        RpgTreeBridge bridge =
                new RpgTreeBridge(
                        ignored -> 50_000L,
                        ignored -> Set.of("ATK01", "ATK02", "ATK03", "ATK08", "ATK09", "ATK10", "ATK11"));
        CombatTreeService treeService = new CombatTreeService(store, null, bridge);
        treeService.syncAndMigrate(legId);
        CombatPlayer migrated = store.get(legId);
        assertNotNull(migrated);
        assertTrue(migrated.hasNonCoreCombatRune());
        assertFalse(CombatTreeService.migrateLegacyAtkRunes(migrated));
        for (String runeId : migrated.globalRunes()) {
            RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(runeId).orElseThrow();
            if (node.tier() != RuneTreeRegistry.NodeTier.CORE) {
                assertTrue(
                        node.requiresAny().stream().anyMatch(req -> migrated.globalRunes().contains(req)),
                        "orphaned migrated node: " + runeId);
            }
        }
        assertTrue(treeService.combatPoolSpentSp(legId) <= treeService.combatPoolTotalSp(legId));

        // P0-2: chunk-local placed-block coordinate packing, 2048 cap eviction, and piston-shift helpers
        long pNeg = LifeRuneListener.packLocalPos(-17, -64, 31);
        assertEquals(15, LifeRuneListener.unpackLocalX(pNeg));
        assertEquals(15, LifeRuneListener.unpackLocalZ(pNeg));
        assertEquals(-64, LifeRuneListener.unpackY(pNeg));

        long pHigh = LifeRuneListener.packLocalPos(5, 319, -2);
        assertEquals(5, LifeRuneListener.unpackLocalX(pHigh));
        assertEquals(14, LifeRuneListener.unpackLocalZ(pHigh));
        assertEquals(319, LifeRuneListener.unpackY(pHigh));

        long[] arr = new long[0];
        for (int i = 0; i < LifeRuneListener.MAX_PLACED_PER_CHUNK + 5; i++) {
            arr = LifeRuneListener.appendPlacedKey(
                    arr,
                    LifeRuneListener.packLocalPos(i & 15, (i >> 4) - 64, (i >> 2) & 15),
                    LifeRuneListener.MAX_PLACED_PER_CHUNK);
        }
        assertEquals(LifeRuneListener.MAX_PLACED_PER_CHUNK, arr.length);
        long evictedFirst = LifeRuneListener.packLocalPos(0, -64, 0);
        assertFalse(LifeRuneListener.containsPlacedKey(arr, evictedFirst));

        // Piston shift simulation without clobbering adjacent moved blocks
        long posA = LifeRuneListener.packLocalPos(3, 64, 4);
        long posB = LifeRuneListener.packLocalPos(4, 64, 4);
        long posC = LifeRuneListener.packLocalPos(5, 64, 4);
        long[] moved = new long[] {posA, posB};
        moved = LifeRuneListener.removePlacedKey(moved, posA);
        moved = LifeRuneListener.removePlacedKey(moved, posB);
        moved = LifeRuneListener.appendPlacedKey(moved, posB, LifeRuneListener.MAX_PLACED_PER_CHUNK);
        moved = LifeRuneListener.appendPlacedKey(moved, posC, LifeRuneListener.MAX_PLACED_PER_CHUNK);
        assertFalse(LifeRuneListener.containsPlacedKey(moved, posA));
        assertTrue(LifeRuneListener.containsPlacedKey(moved, posB));
        assertTrue(LifeRuneListener.containsPlacedKey(moved, posC));
    }
}
