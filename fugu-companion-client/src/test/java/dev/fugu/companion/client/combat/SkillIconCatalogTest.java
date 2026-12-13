package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.SkillIconCatalog.IconCell;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class SkillIconCatalogTest {
    private static final List<String> ALL_48_REAL_SKILL_IDS =
            List.of(
                    // Warrior (8)
                    "warrior_cleave",
                    "warrior_charge",
                    "warrior_guard",
                    "warrior_slam",
                    "warrior_whirlwind",
                    "warrior_warcry",
                    "warrior_counter",
                    "warrior_ult",
                    // Assassin (8)
                    "assassin_shadow_step",
                    "assassin_venom",
                    "assassin_flurry",
                    "assassin_smoke",
                    "assassin_shuriken",
                    "assassin_detonate",
                    "assassin_cull",
                    "assassin_ult",
                    // Hunter (8)
                    "hunter_rapid",
                    "hunter_trap",
                    "hunter_mark",
                    "hunter_backstep",
                    "hunter_rain",
                    "hunter_net",
                    "hunter_blast",
                    "hunter_ult",
                    // Mage (8)
                    "mage_fireball",
                    "mage_frost_nova",
                    "mage_sanctuary",
                    "mage_chain_lightning",
                    "mage_blink",
                    "mage_arcane_orb",
                    "mage_gravity",
                    "mage_ult",
                    // Priest (8)
                    "priest_heal",
                    "priest_smite",
                    "priest_aegis",
                    "priest_bloom",
                    "priest_purify",
                    "priest_blessing",
                    "priest_lance",
                    "priest_ult",
                    // Necromancer (8)
                    "necromancer_summon",
                    "necromancer_curse",
                    "necromancer_drain",
                    "necromancer_frost_scythe",
                    "necromancer_bone_prison",
                    "necromancer_corpse_burst",
                    "necromancer_wraith_armor",
                    "necromancer_ult");

    @Test
    void all48RealSkillsResolveToUniqueInBoundsAtlasCells() {
        assertEquals(48, ALL_48_REAL_SKILL_IDS.size());
        assertEquals(Set.copyOf(ALL_48_REAL_SKILL_IDS), SkillIconCatalog.allSkillIds());

        Set<Integer> seenIndices = new HashSet<>();
        for (String skillId : ALL_48_REAL_SKILL_IDS) {
            IconCell cell = SkillIconCatalog.iconForSkill(skillId, "", "");
            assertValidCell(cell);
            assertTrue(cell.index() >= 0 && cell.index() < 96, "Skill index out of rows 0..5: " + skillId);
            assertTrue(seenIndices.add(cell.index()), "Duplicate icon index for skill: " + skillId);
        }
        assertEquals(48, seenIndices.size());
    }

    @Test
    void all6JobsUtilityAndElementIconsAreValidAndDistinct() {
        List<String> jobs = List.of("warrior", "assassin", "hunter", "mage", "priest", "necromancer");
        Set<Integer> used = new HashSet<>();
        for (String job : jobs) {
            IconCell cell = SkillIconCatalog.iconForJob(job);
            assertValidCell(cell);
            assertTrue(used.add(cell.index()), "Duplicate job crest index: " + job);
        }

        IconCell dodge = SkillIconCatalog.iconForDodge();
        IconCell heavy = SkillIconCatalog.iconForHeavy();
        IconCell ultCrown = SkillIconCatalog.iconForUltCrown();
        IconCell boss = SkillIconCatalog.iconForBoss();
        IconCell reticle = SkillIconCatalog.iconForTargetReticle();

        for (IconCell special : List.of(dodge, heavy, ultCrown, boss, reticle)) {
            assertValidCell(special);
            assertTrue(used.add(special.index()), "Duplicate utility icon index: " + special.index());
        }

        for (String elem : List.of("fire", "ice", "lightning", "holy", "poison", "shadow", "wind")) {
            IconCell elemCell = SkillIconCatalog.iconForElement(elem);
            assertValidCell(elemCell);
            assertTrue(used.add(elemCell.index()), "Duplicate element icon index: " + elem);
        }
    }

    @Test
    void all9DebuffsResolveToExactSlotsLabelsAndColors() {
        List<String> codes =
                List.of("BURN", "FROST", "SHOCK", "POISON", "MARK", "CURSE", "SLOW", "STUN", "WEAK");
        assertEquals(Set.copyOf(codes), SkillIconCatalog.allDebuffCodes());

        Set<Integer> indices = new HashSet<>();
        for (int i = 0; i < codes.size(); i++) {
            String code = codes.get(i);
            IconCell cell = SkillIconCatalog.iconForDebuff(code.toLowerCase());
            assertValidCell(cell);
            assertEquals(96 + i, cell.index(), "Unexpected debuff slot for " + code);
            assertTrue(indices.add(cell.index()));

            String label = SkillIconCatalog.debuffLabelJa(code);
            assertFalse(label.isBlank());
            int color = SkillIconCatalog.debuffColorRgb(code);
            assertTrue(color > 0 && color <= 0xFFFFFF);
        }
    }

    @Test
    void unknownSkillFallsBackCleanlyByJobThenElement() {
        IconCell jobFallback = SkillIconCatalog.iconForSkill("unknown_skill", "mage", "氷");
        assertEquals(SkillIconCatalog.ICON_MAGE_CREST, jobFallback.index());

        IconCell elemFallback = SkillIconCatalog.iconForSkill("unknown_skill", "", "LIGHTNING");
        assertEquals(SkillIconCatalog.ICON_ELEM_LIGHTNING, elemFallback.index());

        IconCell totalFallback = SkillIconCatalog.iconForSkill(null, null, null);
        assertValidCell(totalFallback);
    }

    private static void assertValidCell(IconCell cell) {
        assertTrue(cell.index() >= 0 && cell.index() < SkillIconCatalog.TOTAL_SLOTS);
        assertEquals((cell.index() % SkillIconCatalog.ATLAS_COLS) * SkillIconCatalog.TILE_SIZE, cell.uPx());
        assertEquals((cell.index() / SkillIconCatalog.ATLAS_COLS) * SkillIconCatalog.TILE_SIZE, cell.vPx());
        assertTrue(cell.uPx() >= 0 && cell.uPx() + SkillIconCatalog.TILE_SIZE <= SkillIconCatalog.ATLAS_W);
        assertTrue(cell.vPx() >= 0 && cell.vPx() + SkillIconCatalog.TILE_SIZE <= SkillIconCatalog.ATLAS_H);
        assertTrue(cell.tintRgb() >= 0 && cell.tintRgb() <= 0xFFFFFF);
    }
}
