package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class JobSkillMaterialsTest {
    @Test
    void classifiesGatherBlocks() {
        assertTrue(JobSkillMaterials.isLog(Material.OAK_LOG));
        assertTrue(JobSkillMaterials.isLog(Material.STRIPPED_BIRCH_WOOD));
        assertTrue(JobSkillMaterials.isLog(Material.WARPED_STEM));
        assertFalse(JobSkillMaterials.isLog(Material.OAK_LEAVES));
        assertTrue(JobSkillMaterials.isLeaf(Material.OAK_LEAVES));
        assertTrue(JobSkillMaterials.isOre(Material.DEEPSLATE_IRON_ORE));
        assertTrue(JobSkillMaterials.isOre(Material.ANCIENT_DEBRIS));
        assertFalse(JobSkillMaterials.isOre(Material.STONE));
        assertTrue(JobSkillMaterials.isDiggable(Material.SAND));
        assertTrue(JobSkillMaterials.isDiggable(Material.GRAVEL));
        assertFalse(JobSkillMaterials.isDiggable(Material.STONE));
        assertTrue(JobSkillMaterials.sameWoodFamily(Material.OAK_LOG, Material.STRIPPED_OAK_WOOD));
        assertFalse(JobSkillMaterials.sameWoodFamily(Material.OAK_LOG, Material.BIRCH_LOG));
    }
}
