package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class HuntKomaLootPlannerTest {
    @Test
    void slotCountAndSoloDraftRules() {
        assertEquals(0, HuntKomaLootPlanner.slotCount(0));
        assertEquals(3, HuntKomaLootPlanner.slotCount(1));
        assertEquals(2, HuntKomaLootPlanner.slotCount(2));
        assertEquals(5, HuntKomaLootPlanner.slotCount(5));
        assertEquals(9, HuntKomaLootPlanner.slotCount(9));
        assertEquals(10, HuntKomaLootPlanner.slotCount(10));
        assertEquals(12, HuntKomaLootPlanner.slotCount(12));
        assertEquals(15, HuntKomaLootPlanner.slotCount(15));

        HuntKomaLootPlanner.LootPlan solo =
                HuntKomaLootPlanner.plan("enc1", "nikillum", "ニッキルム", 1, new Random(42));
        assertTrue(solo.soloDraft());
        assertEquals(0, solo.grandBonusPercent());
        assertEquals(3, solo.entries().size());

        HuntKomaLootPlanner.LootPlan multi10 =
                HuntKomaLootPlanner.plan("enc10", "nikillum", "ニッキルム", 10, new Random(99));
        assertFalse(multi10.soloDraft());
        assertEquals(35, multi10.grandBonusPercent());
        assertEquals(10, multi10.entries().size());

        HuntKomaLootPlanner.LootPlan multi12 =
                HuntKomaLootPlanner.plan("enc2", "chogath", "チョガス", 12, new Random(42));
        assertFalse(multi12.soloDraft());
        assertEquals(35, multi12.grandBonusPercent());
        assertEquals(12, multi12.entries().size());
    }

    @Test
    void grandBonusScalesByPartySize() {
        assertEquals(25, HuntKomaLootPlanner.grandChancePercent(1));
        assertEquals(35, HuntKomaLootPlanner.grandChancePercent(2));
        assertEquals(45, HuntKomaLootPlanner.grandChancePercent(3));
        assertEquals(60, HuntKomaLootPlanner.grandChancePercent(4));
        assertEquals(60, HuntKomaLootPlanner.grandChancePercent(8));
    }

    @Test
    void guaranteesAtLeastOneMediumAndCapsGrandAtTwo() {
        // Always returns 99 -> tier roll always hits SMALL before guarantee promotion.
        RandomGenerator alwaysSmall =
                new RandomGenerator() {
                    @Override
                    public long nextLong() {
                        return 0L;
                    }

                    @Override
                    public int nextInt(int bound) {
                        return bound == 100 ? 99 : 0;
                    }
                };
        HuntKomaLootPlanner.LootPlan promoted =
                HuntKomaLootPlanner.plan("enc-s", "nikillum", "ニッキルム", 3, alwaysSmall);
        assertTrue(
                promoted.entries().stream()
                        .anyMatch(
                                e ->
                                        e.tier() == HuntKomaLootPlanner.PlannedTier.MEDIUM
                                                || e.tier() == HuntKomaLootPlanner.PlannedTier.GRAND));

        // Always returns 0 -> tier roll always hits GRAND; cap must stop at 2.
        RandomGenerator alwaysGrand =
                new RandomGenerator() {
                    @Override
                    public long nextLong() {
                        return 0L;
                    }

                    @Override
                    public int nextInt(int bound) {
                        return 0;
                    }
                };
        HuntKomaLootPlanner.LootPlan capped =
                HuntKomaLootPlanner.plan("enc-g", "chogath", "チョガス", 6, alwaysGrand);
        long grandCount =
                capped.entries().stream()
                        .filter(e -> e.tier() == HuntKomaLootPlanner.PlannedTier.GRAND)
                        .count();
        assertEquals(2L, grandCount);
    }

    @Test
    void participantPlanAssignsMvpWeightsLabelsAndProofs() {
        UUID dmg = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID sup = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000003");

        List<HuntKomaLootPlanner.ParticipantPlan> plans =
                HuntKomaLootPlanner.planParticipants(
                        List.of(dmg, sup, other),
                        Map.of(dmg, "Alice", sup, "Bob", other, "Carol"),
                        Optional.of(dmg),
                        Optional.of(sup),
                        1.25d,
                        2);
        assertEquals(3, plans.size());
        assertEquals(1.25d, plans.get(0).weight());
        assertEquals("与ダメMVP", plans.get(0).mvpLabel());
        assertEquals(2, plans.get(0).damageMvpProofs());
        assertEquals(0, plans.get(0).supportMvpProofs());

        assertEquals(1.25d, plans.get(1).weight());
        assertEquals("支援MVP", plans.get(1).mvpLabel());
        assertEquals(0, plans.get(1).damageMvpProofs());
        assertEquals(2, plans.get(1).supportMvpProofs());

        assertEquals(1.0d, plans.get(2).weight());
        assertEquals("", plans.get(2).mvpLabel());
        assertEquals(0, plans.get(2).totalMvpProofs());

        // Double MVP: label is W-MVP, weight stays 1.25x, each MVP title awards +2 proofs.
        List<HuntKomaLootPlanner.ParticipantPlan> doubleMvp =
                HuntKomaLootPlanner.planParticipants(
                        List.of(dmg),
                        Map.of(dmg, "Alice"),
                        Optional.of(dmg),
                        Optional.of(dmg),
                        1.25d,
                        2);
        assertEquals("W-MVP", doubleMvp.get(0).mvpLabel());
        assertEquals(1.25d, doubleMvp.get(0).weight());
        assertEquals(2, doubleMvp.get(0).damageMvpProofs());
        assertEquals(2, doubleMvp.get(0).supportMvpProofs());
        assertEquals(4, doubleMvp.get(0).totalMvpProofs());
    }

    @Test
    void tierRewardRollCoversAllExpectedVariants() {
        Random rng = new Random(7);
        int gearCount = 0;
        int legTicketCount = 0;
        int ultTicketCount = 0;
        int epicCount = 0;
        int rareCount = 0;
        int proofBundleCount = 0;
        int skillCount = 0;
        int uncommonCount = 0;
        int potionCount = 0;
        int matCount = 0;

        for (int i = 0; i < 400; i++) {
            HuntKomaLootPlanner.PlannedEntry g =
                    HuntKomaLootPlanner.rollEntry("g" + i, HuntKomaLootPlanner.PlannedTier.GRAND, "nikillum", "ニッキルム", rng);
            switch (g.kind()) {
                case CRAZY_GEAR_HUNT_BOSS -> gearCount++;
                case GACHA_TICKET -> {
                    if ("LEGENDARY".equals(g.gachaTicketRarity())) legTicketCount++;
                    if ("ULTIMATE".equals(g.gachaTicketRarity())) ultTicketCount++;
                }
                default -> {}
            }
            HuntKomaLootPlanner.PlannedEntry m =
                    HuntKomaLootPlanner.rollEntry("m" + i, HuntKomaLootPlanner.PlannedTier.MEDIUM, "nikillum", "ニッキルム", rng);
            switch (m.kind()) {
                case GACHA_TICKET -> {
                    if ("EPIC".equals(m.gachaTicketRarity())) epicCount++;
                    if ("RARE".equals(m.gachaTicketRarity())) rareCount++;
                }
                case PROOFS_BUNDLE -> {
                    assertEquals(5, m.proofs());
                    proofBundleCount++;
                }
                case COMBAT_SKILL -> {
                    assertEquals(2, m.combatSkillRollTier());
                    assertTrue(m.combatSkillFromBoss());
                    skillCount++;
                }
                default -> {}
            }
            HuntKomaLootPlanner.PlannedEntry s =
                    HuntKomaLootPlanner.rollEntry("s" + i, HuntKomaLootPlanner.PlannedTier.SMALL, "nikillum", "ニッキルム", rng);
            switch (s.kind()) {
                case GACHA_TICKET -> {
                    assertEquals("UNCOMMON", s.gachaTicketRarity());
                    assertEquals(2, s.gachaTicketCount());
                    uncommonCount++;
                }
                case EXTREME_POTION -> {
                    assertEquals(2, s.itemCount());
                    potionCount++;
                }
                case RARE_MATERIAL_NETHERITE_SCRAP -> {
                    assertEquals(2, s.itemCount());
                    matCount++;
                }
                case RARE_MATERIAL_ECHO_SHARD -> {
                    assertEquals(3, s.itemCount());
                    matCount++;
                }
                default -> {}
            }
        }

        assertTrue(gearCount > 0 && legTicketCount > 0 && ultTicketCount > 0);
        assertTrue(epicCount > 0 && rareCount > 0 && proofBundleCount > 0 && skillCount > 0);
        assertTrue(uncommonCount > 0 && potionCount > 0 && matCount > 0);
    }
}
