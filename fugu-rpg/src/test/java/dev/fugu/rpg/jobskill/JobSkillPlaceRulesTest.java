package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class JobSkillPlaceRulesTest {
    @Test
    void allowsFastPlaceOnlyForPlainMatchingBlockWithoutMeta() {
        assertTrue(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.STONE, Material.STONE, false));
        assertTrue(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.OAK_PLANKS, Material.OAK_PLANKS, false));
    }

    @Test
    void rejectsFastPlaceWhenItemHasMetaOrMismatchedType() {
        assertFalse(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.STONE, Material.STONE, true));
        assertFalse(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.SHULKER_BOX, Material.SHULKER_BOX, true));
        assertFalse(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.DIAMOND_HOE, Material.FARMLAND, false));
        assertFalse(
                JobSkillPlaceListener.canFastPlaceAttributes(
                        Material.AIR, Material.AIR, false));
        assertFalse(JobSkillPlaceListener.canFastPlace(null, Material.STONE));
    }

    @Test
    void consumeMatchRejectsAnyMetaOrTypeMismatch() {
        assertTrue(
                JobSkillPlaceListener.canConsumeAttributes(
                        Material.COBBLESTONE, Material.COBBLESTONE, 5, false, false));
        assertFalse(
                JobSkillPlaceListener.canConsumeAttributes(
                        Material.COBBLESTONE, Material.COBBLESTONE, 5, true, false));
        assertFalse(
                JobSkillPlaceListener.canConsumeAttributes(
                        Material.COBBLESTONE, Material.COBBLESTONE, 5, false, true));
        assertFalse(
                JobSkillPlaceListener.canConsumeAttributes(
                        Material.COBBLESTONE, Material.STONE, 5, false, false));
        assertFalse(
                JobSkillPlaceListener.canConsumeAttributes(
                        Material.COBBLESTONE, Material.COBBLESTONE, 0, false, false));
        assertFalse(JobSkillPlaceListener.isConsumableMatch(null, null));
    }
}
