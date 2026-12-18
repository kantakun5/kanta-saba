package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.DamageMath;
import dev.fugu.combat.core.ElementSystem;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import dev.fugu.combat.core.TrainingDummyMetrics;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** End-to-end integration tests for Combat Reborn Phase 2 wiring and specifications. */
final class Phase2IntegrationTest {
    private static Player stubPlayer(UUID id, AtomicBoolean online, AtomicBoolean dead) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> online.get();
                                    case "isDead" -> dead.get();
                                    case "sendActionBar", "sendMessage" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> null;
                                });
    }

    @Test
    void protocolCodecSupportsOpenMacroAndPreservesBackwardCompatibility() {
        for (String action :
                List.of(
                        "MODE:TOGGLE",
                        "MODE:COMBAT",
                        "MODE:LIFE",
                        "DODGE",
                        "HEAVY",
                        "MACRO",
                        "OPEN:HUB",
                        "OPEN:LOADOUT",
                        "OPEN:FORGE",
                        "OPEN:PASSIVES",
                        "OPEN:CLASS",
                        "OPEN:MACRO",
                        "MIGRATE_PAPER",
                        "AUTO_EQUIP",
                        // B-238: legacy GIVE_DUMMY replaced by the strict v2 purchase action.
                        "BUY_DUMMY:v2:11111111-2222-3333-4444-555555555555:order-op-12345678:50000:7:3")) {
            assertTrue(CombatProtocolCodec.isValidAction(action), "expected valid: " + action);
            byte[] frame = CombatProtocolCodec.encodeInputC2S(action);
            assertEquals(action, CombatProtocolCodec.decodeInputC2S(frame));
        }
        assertFalse(CombatProtocolCodec.isValidAction("OPEN:UNKNOWN"));

        CombatProtocolCodec.StateSnapshot snapshot =
                new CombatProtocolCodec.StateSnapshot(
                        1,
                        "hunter",
                        "ハンター",
                        "CROSSBOW",
                        "COMBAT",
                        80,
                        120,
                        2,
                        1500L,
                        2200L,
                        10,
                        6,
                        0L,
                        1760L,
                        0L,
                        List.of(),
                        2,
                        0,
                        new CombatProtocolCodec.StatsSnapshot(
                                10, 12, 11.0, 75.0, 20, 15, 8, 8, 25, 18, 3.0, 8, 10, 15),
                        CombatProtocolCodec.DummySnapshot.inactive(),
                        "");
        String json = CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(snapshot));
        assertTrue(json.contains("\"comboMaxMs\":2200"));
        assertTrue(json.contains("\"passivePoints\":6"));
        assertTrue(json.contains("\"elementDamagePct\":18"));
    }

    @Test
    void allTwentyNineTreeNodesCostsExclusivesAndKeystonesMatchSpecification(@TempDir Path dir) {
        Map<String, Integer> expectedCosts = new LinkedHashMap<>();
        // Mastery (11)
        expectedCosts.put("ATK01", 1);
        expectedCosts.put("ATK02", 1);
        expectedCosts.put("ATK03", 2);
        expectedCosts.put("ATK04", 2);
        expectedCosts.put("ATK05", 2);
        expectedCosts.put("ATK06", 3);
        expectedCosts.put("ATK07", 3);
        expectedCosts.put("ATK08", 2);
        expectedCosts.put("ATK09", 2);
        expectedCosts.put("ATK10", 3);
        expectedCosts.put("ATK11", 3);
        // Hunt (6)
        expectedCosts.put("hunter_quick", 1);
        expectedCosts.put("hunter_ranged", 1);
        expectedCosts.put("hunter_crit", 2);
        expectedCosts.put("hunter_sniper", 2);
        expectedCosts.put("hunter_barrage", 2);
        expectedCosts.put("hunter_ks_deadeye", 3);
        // Wild (6)
        expectedCosts.put("hunter_combo", 1);
        expectedCosts.put("hunter_soul_flow", 1);
        expectedCosts.put("hunter_heavy_master", 2);
        expectedCosts.put("hunter_berserk", 2);
        expectedCosts.put("hunter_vanguard", 2);
        expectedCosts.put("hunter_ks_apex", 3);
        // Track (6)
        expectedCosts.put("hunter_mark", 1);
        expectedCosts.put("hunter_agility", 1);
        expectedCosts.put("hunter_trapper", 2);
        expectedCosts.put("hunter_shadow_step", 2);
        expectedCosts.put("hunter_predator", 2);
        expectedCosts.put("hunter_ks_phantom", 3);

        assertEquals(29, CombatPassiveTree.all().size());
        for (Map.Entry<String, Integer> entry : expectedCosts.entrySet()) {
            CombatPassiveTree.Node node = CombatPassiveTree.byId(entry.getKey()).orElse(null);
            assertNotNull(node, "missing node: " + entry.getKey());
            assertEquals(entry.getValue(), node.costSp(), "cost mismatch: " + entry.getKey());
        }

        // Test all 3 exclusive pairs & OR keystones via CombatTreeService
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatTreeService tree = new CombatTreeService(store, null, null);
        UUID id = UUID.randomUUID();
        tree.grantCombatXp(id, 200_000L);

        // Hunt branch -> sniper blocks barrage -> unlocks deadeye
        assertTrue(tree.unlock(id, "hunter_quick").ok());
        assertTrue(tree.unlock(id, "hunter_ranged").ok());
        assertTrue(tree.unlock(id, "hunter_crit").ok());
        assertTrue(tree.unlock(id, "hunter_sniper").ok());
        assertFalse(tree.unlock(id, "hunter_barrage").ok());
        assertTrue(tree.unlock(id, "hunter_ks_deadeye").ok());

        // Wild branch -> vanguard blocks berserk -> unlocks apex
        assertTrue(tree.unlock(id, "hunter_combo").ok());
        assertTrue(tree.unlock(id, "hunter_soul_flow").ok());
        assertTrue(tree.unlock(id, "hunter_heavy_master").ok());
        assertTrue(tree.unlock(id, "hunter_vanguard").ok());
        assertFalse(tree.unlock(id, "hunter_berserk").ok());
        assertTrue(tree.unlock(id, "hunter_ks_apex").ok());

        // Track branch -> shadow_step blocks predator -> unlocks phantom
        assertTrue(tree.unlock(id, "hunter_mark").ok());
        assertTrue(tree.unlock(id, "hunter_agility").ok());
        assertTrue(tree.unlock(id, "hunter_trapper").ok());
        assertTrue(tree.unlock(id, "hunter_shadow_step").ok());
        assertFalse(tree.unlock(id, "hunter_predator").ok());
        assertTrue(tree.unlock(id, "hunter_ks_phantom").ok());

        // Verify combo window extension for hunter_combo
        try {
            assertEquals(
                    long.class,
                    CombatDamageListener.class
                            .getMethod("comboWindowMs", Player.class)
                            .getReturnType());
        } catch (NoSuchMethodException ex) {
            throw new AssertionError(ex);
        }
        assertEquals(
                2200L,
                DamageMath.comboWindowMs(
                        CombatDamageListener.COMBO_WINDOW_MS,
                        store.getOrCreate(id).hasPassive(PassiveService.COMBO)));
        assertEquals(
                1800L,
                DamageMath.comboWindowMs(CombatDamageListener.COMBO_WINDOW_MS, false));

        // Out-of-combat respec refunds all spent SP
        int total = tree.totalSp(id);
        assertTrue(tree.respec(id, false).ok());
        assertEquals(total, tree.availableSp(id));
        assertEquals(
                1800L,
                DamageMath.comboWindowMs(
                        CombatDamageListener.COMBO_WINDOW_MS,
                        store.getOrCreate(id).hasPassive(PassiveService.COMBO)));
    }

    @Test
    void forgeExpansionBulkRerollPromoteUltAndEightEvolutionsWorkTogether(@TempDir Path dir) {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id, new AtomicBoolean(true), new AtomicBoolean(false));
        CombatPlayer data = store.getOrCreate(id);

        StoredSkill net =
                data.addSkill(new SkillItem(HunterSkills.NET, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill spareCommon =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill lockedRare =
                data.addSkill(new SkillItem(HunterSkills.BLAST, 1, Rarity.RARE, 1, Map.of(StatKey.DAMAGE, 3)));
        data.setSkillLocked(lockedRare.uid(), true);
        data.setLoadoutBinding(0, HunterSkills.NET, net.uid());

        // Bulk dismantle common removes only spareCommon
        var bulk = forge.bulkDismantle(player, Rarity.COMMON);
        assertTrue(bulk.ok());
        assertEquals(1, bulk.count());
        assertNull(data.findSkill(spareCommon.uid()));
        assertNotNull(data.findSkill(net.uid()));
        assertNotNull(data.findSkill(lockedRare.uid()));

        // Upgrade net to Lv5 + evolve to 縛雷網 + promote to RARE + reroll stat
        data.proofs(100);
        for (int lv = 1; lv < 5; lv++) {
            assertTrue(forge.upgradeByUid(player, net.uid()).ok());
        }
        assertTrue(forge.evolveByUid(player, net.uid()).ok());
        assertTrue(data.findSkill(net.uid()).item().evolved());
        assertEquals("縛雷網", forge.displayName(data.findSkill(net.uid()).item()));

        assertTrue(forge.promoteRarityByUid(player, net.uid(), new Random(11L)).ok());
        SkillItem promoted = data.findSkill(net.uid()).item();
        assertEquals(Rarity.RARE, promoted.rarity());
        assertEquals(1, promoted.stats().size());
        StatKey beforeKey = promoted.stats().keySet().iterator().next();
        assertTrue(forge.rerollStatByUid(player, net.uid(), 0, new Random(12L)).ok());
        StatKey afterKey = data.findSkill(net.uid()).item().stats().keySet().iterator().next();
        assertNotEquals(beforeKey, afterKey);

        // Craft Epic Ult
        assertTrue(forge.craftEpicUlt(player, new Random(99L)).ok());
        assertTrue(
                data.storage().stream()
                        .anyMatch(
                                s ->
                                        s.item().skillId().equals(HunterSkills.ULT)
                                                && s.item().rarity() == Rarity.EPIC));

        // All 8 evolutions present
        assertEquals(8, HunterEvolutions.all().size());
    }

    @Test
    void elementSystemReactionsAndMacroIntegrationWorkCleanly(@TempDir Path dir) {
        // Elemental mappings & reactions
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.NET, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.NET, true));
        assertEquals(ElementType.FIRE, ElementType.forSkill(HunterSkills.BLAST, true));
        assertEquals(
                ElementSystem.ReactionType.CATALYZE,
                ElementSystem.resolveReaction(
                        ElementType.forSkill(HunterSkills.TRAP, false),
                        ElementType.forSkill(HunterSkills.NET, true)));
        assertEquals(
                ElementSystem.ReactionType.OVERLOAD,
                ElementSystem.resolveReaction(
                        ElementType.forSkill(HunterSkills.BLAST, true),
                        ElementType.forSkill(HunterSkills.RAPID, false)));

        ElementalReactionService reactions = new ElementalReactionService();
        reactions.cleanup();
        reactions.clear();

        TrainingDummyMetrics metrics = new TrainingDummyMetrics();
        metrics.recordHit(40.0, 1_000L);
        metrics.recordReaction(1_000L);
        assertEquals(1, metrics.reactions());

        // Macro context backed by PlayerCombatStore
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        UUID id = UUID.randomUUID();
        AtomicBoolean online = new AtomicBoolean(true);
        AtomicBoolean dead = new AtomicBoolean(false);
        AtomicBoolean combatMode = new AtomicBoolean(true);
        List<Integer> castedSlots = new ArrayList<>();
        List<Runnable> tasks = new ArrayList<>();

        ComboMacroService macro =
                new ComboMacroService(
                        (delay, period, task) -> {
                            tasks.add(task);
                            return () -> {};
                        },
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return store.getOrCreate(playerId).effectiveMacro();
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {
                                CombatPlayer d = store.getOrCreate(playerId);
                                d.macro(sequence);
                                store.save(d);
                            }

                            @Override
                            public boolean isCombatMode(Player player) {
                                return combatMode.get();
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                castedSlots.add(slot);
                                return true;
                            }
                        });

        Player p = stubPlayer(id, online, dead);
        assertEquals(List.of(2, 0, 1), macro.sequence(id));
        macro.setSequence(id, List.of(4, 2, 0));
        assertEquals(List.of(4, 2, 0), store.getOrCreate(id).macro());
        assertTrue(macro.trigger(p));
        assertTrue(macro.isRunning(id));
        for (int i = 0; i < 3; i++) {
            tasks.get(tasks.size() - 1).run();
        }
        assertEquals(List.of(4, 2, 0), castedSlots);
        assertFalse(macro.isRunning(id));

        // CooldownService.reduceAll
        CooldownService cds = new CooldownService(null);
        cds.mark(id, HunterSkills.RAPID, 10_000L, cap -> 0);
        cds.mark(id, HunterSkills.BLAST, 10_000L, cap -> 0);
        cds.reduceAll(id, 500L);
        assertTrue(cds.remainingMillis(id, HunterSkills.RAPID) <= 9_500L);
        assertTrue(cds.remainingMillis(id, HunterSkills.BLAST) <= 9_500L);
    }
}
