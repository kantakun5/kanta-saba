package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatMotionCodec;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import dev.fugu.combat.core.WeaponPowerMath;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatSixJobsCoreTest {
    @Test
    void allSixJobsAreImplementedWithMetadataAndRemoveLegacyJobs() {
        List<CombatJob> jobs = CombatJob.all();
        assertEquals(6, jobs.size());
        assertEquals(
                List.of(
                        CombatJob.HUNTER,
                        CombatJob.WARRIOR,
                        CombatJob.MAGE,
                        CombatJob.ASSASSIN,
                        CombatJob.PRIEST,
                        CombatJob.NECROMANCER),
                jobs);
        for (CombatJob job : jobs) {
            assertTrue(job.implemented(), "expected implemented: " + job);
            assertFalse(job.id().isBlank());
            assertFalse(job.display().isBlank());
            assertFalse(job.weapons().isBlank());
            assertFalse(job.defaultWeaponIcon().isBlank());
            assertFalse(job.roleSummary().isBlank());
            assertEquals(job, CombatJob.fromId(job.id()).orElseThrow());
        }
        assertEquals("CROSSBOW", CombatJob.HUNTER.defaultWeaponIcon());
        assertEquals("NETHERITE_AXE", CombatJob.WARRIOR.defaultWeaponIcon());
        assertEquals("BLAZE_ROD", CombatJob.MAGE.defaultWeaponIcon());
        assertEquals("DIAMOND_SWORD", CombatJob.ASSASSIN.defaultWeaponIcon());
        assertEquals("MACE", CombatJob.PRIEST.defaultWeaponIcon());
        assertEquals("NETHERITE_HOE", CombatJob.NECROMANCER.defaultWeaponIcon());
        assertTrue(CombatJob.fromId("farmer").isEmpty());
        assertTrue(CombatJob.fromId("miner").isEmpty());
    }

    @Test
    void fortyEightUniqueSkillsWithEightPerJobFourStartersAndHunterCompat() {
        List<SkillDefinition> all = CombatSkills.all();
        assertEquals(48, all.size());
        Set<String> ids = new HashSet<>();
        for (SkillDefinition def : all) {
            assertTrue(ids.add(def.id()), "duplicate skill id: " + def.id());
            assertEquals(def, CombatSkills.byId(def.id()).orElseThrow());
            assertTrue(CombatSkills.jobOf(def.id()).isPresent());
            assertEquals(def.jobId(), CombatSkills.jobOf(def.id()).orElseThrow().id());
        }
        assertEquals(48, ids.size());

        for (CombatJob job : CombatJob.all()) {
            List<SkillDefinition> jobSkills = CombatSkills.forJob(job);
            List<SkillDefinition> regular = CombatSkills.regularForJob(job);
            SkillDefinition ult = CombatSkills.ultForJob(job).orElseThrow();
            List<SkillDefinition> starter = CombatSkills.starterForJob(job);
            assertEquals(8, jobSkills.size(), "8 skills for " + job);
            assertEquals(7, regular.size(), "7 regular skills for " + job);
            assertTrue(ult.ultimate(), "ult flag for " + job);
            assertEquals(4, starter.size(), "4 starter skills for " + job);
            assertEquals(
                    List.of(regular.get(0), regular.get(1), regular.get(2), ult),
                    starter,
                    "starter order for " + job);
        }

        assertEquals(HunterSkills.all(), CombatSkills.forJob(CombatJob.HUNTER));
        assertEquals(HunterSkills.starter(), CombatSkills.starterForJob(CombatJob.HUNTER));
        assertEquals(HunterSkills.ult(), CombatSkills.ultForJob(CombatJob.HUNTER).orElseThrow());
        assertTrue(CombatSkills.forJob(null).isEmpty());
        assertTrue(CombatSkills.starterForJob(null).isEmpty());
        assertTrue(CombatSkills.byId("nonexistent").isEmpty());
        assertTrue(CombatSkills.jobOf(null).isEmpty());
    }

    @Test
    void allFortyEightEvolutionsAndElementMappingsAreComplete() {
        assertEquals(48, CombatEvolutions.all().size());
        for (SkillDefinition def : CombatSkills.all()) {
            assertTrue(CombatEvolutions.has(def.id()), "missing evolution: " + def.id());
            assertNotNull(CombatEvolutions.name(def.id()));
            assertFalse(CombatEvolutions.name(def.id()).isBlank());
            assertNotNull(CombatEvolutions.description(def.id()));
            assertFalse(CombatEvolutions.description(def.id()).isBlank());

            assertNotNull(ElementType.forSkill(def.id(), false), "missing base element: " + def.id());
            assertNotNull(ElementType.forSkill(def.id(), true), "missing evolved element: " + def.id());
        }
        for (HunterEvolutions.Evolution hunterEvo : HunterEvolutions.all()) {
            assertEquals(hunterEvo.name(), CombatEvolutions.name(hunterEvo.skillId()));
            assertEquals(hunterEvo.description(), CombatEvolutions.description(hunterEvo.skillId()));
        }
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.RAIN, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.RAIN, true));
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.NET, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.NET, true));
        assertNull(ElementType.forSkill(null, false));
        assertNull(ElementType.forSkill("unknown_skill", false));
    }

    @Test
    void allFortyEightSkillsHaveUniqueEffectDescriptionsForTiersOneToThree() {
        assertEquals(48, CombatSkills.all().size());
        for (SkillDefinition skill : CombatSkills.all()) {
            for (int tier = 1; tier <= 3; tier++) {
                String desc = UniqueEffects.describe(skill.id(), tier);
                assertNotNull(desc, "null unique effect for " + skill.id() + " tier " + tier);
                assertFalse(desc.isBlank(), "blank unique effect for " + skill.id() + " tier " + tier);
                assertEquals(desc, UniqueEffects.text(skill.id(), tier));
            }
        }
    }

    @Test
    void studioCanonicalClipsHasAll108ValidMotionIds() {
        List<String> clips = CombatStudioService.canonicalClips();
        assertEquals(108, clips.size());
        assertEquals(108, Set.copyOf(clips).size());
        for (String id : clips) {
            assertTrue(CombatMotionCodec.isValidMotionId(id), "invalid motion id: " + id);
            assertTrue(CombatStudioService.isValidMotionId(id));
        }
        for (CombatJob job : CombatJob.all()) {
            String p = job.id();
            assertTrue(clips.contains(p + "_basic_1"));
            assertTrue(clips.contains(p + "_basic_2"));
            assertTrue(clips.contains(p + "_basic_3"));
            assertTrue(clips.contains(p + "_heavy"));
            assertTrue(clips.contains(p + "_heavy_combo"));
            assertTrue(clips.contains(p + "_dodge"));
            assertTrue(clips.contains(p + "_just_dodge"));
            assertTrue(clips.contains(p + "_dash_attack"));
            assertTrue(clips.contains(p + "_plunge"));
            for (SkillDefinition skill : CombatSkills.forJob(job)) {
                assertTrue(clips.contains(skill.id()), "missing skill clip: " + skill.id());
            }
            assertTrue(clips.contains(p + "_ult_evolved"));
        }
    }

    @Test
    void weaponPowerMathSupportsRodsAndHoesWithoutRegressingExistingWeapons() {
        for (String material : List.of(
                "BLAZE_ROD",
                "BREEZE_ROD",
                "NETHERITE_HOE",
                "DIAMOND_HOE",
                "IRON_HOE",
                "GOLDEN_HOE",
                "STONE_HOE",
                "WOODEN_HOE")) {
            assertTrue(WeaponPowerMath.isWeaponMaterial(material), "expected weapon: " + material);
        }
        assertEquals(8.0, WeaponPowerMath.baseMaterialPower("BLAZE_ROD"), 0.0001);
        assertEquals(8.0, WeaponPowerMath.baseMaterialPower("BREEZE_ROD"), 0.0001);
        assertEquals(9.0, WeaponPowerMath.baseMaterialPower("NETHERITE_HOE"), 0.0001);
        assertEquals(8.0, WeaponPowerMath.baseMaterialPower("DIAMOND_HOE"), 0.0001);
        assertEquals(7.0, WeaponPowerMath.baseMaterialPower("IRON_HOE"), 0.0001);
        assertEquals(6.5, WeaponPowerMath.baseMaterialPower("GOLDEN_HOE"), 0.0001);
        assertEquals(6.0, WeaponPowerMath.baseMaterialPower("STONE_HOE"), 0.0001);
        assertEquals(5.5, WeaponPowerMath.baseMaterialPower("WOODEN_HOE"), 0.0001);

        assertEquals(9.0, WeaponPowerMath.baseMaterialPower("CROSSBOW"), 0.0001);
        assertEquals(10.0, WeaponPowerMath.baseMaterialPower("NETHERITE_AXE"), 0.0001);
        assertEquals(8.0, WeaponPowerMath.compute("BLAZE_ROD", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(9.0, WeaponPowerMath.compute("NETHERITE_HOE", 0, 0, 0, 0, 0), 0.0001);
    }

    @Test
    void jobLoadoutSwitchingAndStorePersistencePreservePerJobBindingsAndLegacyYaml(@TempDir Path dir)
            throws Exception {
        UUID playerId = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer player = store.getOrCreate(playerId);
        player.job(CombatJob.HUNTER);
        StoredSkill hunterRapid =
                player.addSkill(new SkillItem(HunterSkills.RAPID, 2, Rarity.RARE, 1, Map.of()));
        StoredSkill mageFireball =
                player.addSkill(new SkillItem(CombatSkills.MAGE_FIREBALL, 1, Rarity.COMMON, 0, Map.of()));
        assertTrue(player.hasAnySkillForJob(CombatJob.HUNTER));
        assertTrue(player.hasAnySkillForJob(CombatJob.MAGE));
        assertFalse(player.hasAnySkillForJob(CombatJob.WARRIOR));

        player.setLoadoutBinding(0, HunterSkills.RAPID, hunterRapid.uid());
        player.setLoadoutSlot(5, HunterSkills.ULT);

        player.switchJobLoadout(CombatJob.MAGE);
        assertEquals(CombatJob.MAGE, player.job());
        assertTrue(player.hasSavedLoadout(CombatJob.HUNTER));
        assertFalse(player.hasSavedLoadout(CombatJob.MAGE));
        assertEquals(List.of("", "", "", "", "", ""), player.loadout());
        assertEquals(List.of("", "", "", "", "", ""), player.loadoutUids());

        player.setLoadoutBinding(0, CombatSkills.MAGE_FIREBALL, mageFireball.uid());
        player.setLoadoutSlot(5, CombatSkills.MAGE_ULT);

        // Switch back to Hunter -> restores Hunter loadout and saves Mage loadout
        player.switchJobLoadout(CombatJob.HUNTER);
        assertEquals(CombatJob.HUNTER, player.job());
        assertTrue(player.hasSavedLoadout(CombatJob.MAGE));
        assertEquals(HunterSkills.RAPID, player.loadout().get(0));
        assertEquals(hunterRapid.uid(), player.loadoutUid(0));
        assertEquals(HunterSkills.ULT, player.loadout().get(5));

        store.save(player);
        store.flush();

        PlayerCombatStore reloaded = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(playerId);
        assertNotNull(loaded);
        assertEquals(CombatJob.HUNTER, loaded.job());
        assertTrue(loaded.hasSavedLoadout(CombatJob.MAGE));
        assertEquals(HunterSkills.RAPID, loaded.loadout().get(0));
        assertEquals(hunterRapid.uid(), loaded.loadoutUid(0));

        loaded.switchJobLoadout(CombatJob.MAGE);
        assertEquals(CombatSkills.MAGE_FIREBALL, loaded.loadout().get(0));
        assertEquals(mageFireball.uid(), loaded.loadoutUid(0));
        assertEquals(CombatSkills.MAGE_ULT, loaded.loadout().get(5));

        // Legacy YAML without job-loadouts loads cleanly
        UUID legacyId = UUID.randomUUID();
        Path legacyDir = dir.resolve("legacy");
        Files.createDirectories(legacyDir);
        Files.writeString(
                legacyDir.resolve("players.yml"),
                String.join(
                        "\n",
                        "players:",
                        "  " + legacyId + ":",
                        "    job: hunter",
                        "    loadout:",
                        "      - hunter_rapid",
                        "      - ''",
                        "      - ''",
                        "      - ''",
                        "      - ''",
                        "      - hunter_ult"));
        PlayerCombatStore legacyStore = new PlayerCombatStore(legacyDir.toFile(), Logger.getAnonymousLogger());
        legacyStore.load();
        CombatPlayer legacy = legacyStore.get(legacyId);
        assertNotNull(legacy);
        assertEquals(CombatJob.HUNTER, legacy.job());
        assertEquals(CombatMode.LIFE, legacy.mode());
        assertEquals("hunter_rapid", legacy.loadout().get(0));
        assertEquals("hunter_ult", legacy.loadout().get(5));
        assertTrue(legacy.jobLoadouts().isEmpty());
    }

    @Test
    void motionBroadcasterResolvesAllSixJobsAndEvolvedUlts() {
        assertEquals("hunter_basic_1", CombatMotionBroadcaster.motionIdForSwordCombo(0));
        assertEquals("hunter_basic_2", CombatMotionBroadcaster.motionIdForSwordCombo(1));
        assertEquals("hunter_basic_3", CombatMotionBroadcaster.motionIdForSwordCombo(2));
        assertEquals("hunter_basic_1", CombatMotionBroadcaster.motionIdForBasicCombo(null, 0));

        for (CombatJob job : CombatJob.all()) {
            String p = job.id();
            assertEquals(p + "_basic_1", CombatMotionBroadcaster.motionIdForBasicCombo(job, 0));
            assertEquals(p + "_basic_2", CombatMotionBroadcaster.motionIdForBasicCombo(job, 1));
            assertEquals(p + "_basic_3", CombatMotionBroadcaster.motionIdForBasicCombo(job, 2));
            assertEquals(p + "_heavy", CombatMotionBroadcaster.motionIdForHeavy(job, false));
            assertEquals(p + "_heavy_combo", CombatMotionBroadcaster.motionIdForHeavy(job, true));
            assertEquals(p + "_dodge", CombatMotionBroadcaster.motionIdForDodge(job, false));
            assertEquals(p + "_just_dodge", CombatMotionBroadcaster.motionIdForDodge(job, true));

            SkillDefinition ult = CombatSkills.ultForJob(job).orElseThrow();
            assertEquals(ult.id(), CombatMotionBroadcaster.motionIdForSkill(ult.id(), false));
            assertEquals(ult.id() + "_evolved", CombatMotionBroadcaster.motionIdForSkill(ult.id(), true));

            SkillDefinition regular = CombatSkills.regularForJob(job).get(0);
            assertEquals(regular.id(), CombatMotionBroadcaster.motionIdForSkill(regular.id(), false));
            assertEquals(regular.id(), CombatMotionBroadcaster.motionIdForSkill(regular.id(), true));
        }
        assertEquals("hunter_heavy", CombatMotionBroadcaster.motionIdForHeavy(null, false));
        assertEquals("hunter_just_dodge", CombatMotionBroadcaster.motionIdForDodge(null, true));
        assertEquals("", CombatMotionBroadcaster.motionIdForSkill(null, true));
    }

    private static Player stubPlayer(UUID id) {
        PlayerInventory emptyInventory =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getContents" -> new ItemStack[0];
                                            case "getSize" -> 0;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "toString" -> "EmptyPlayerInventory";
                                            default -> null;
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> false;
                                    case "getInventory" -> emptyInventory;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> null;
                                });
    }

    @Test
    void crossJobLoadoutsAreProtectedFromBulkDismantleAndCleanedUpAfterSingleDismantle(
            @TempDir Path dir) {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatStatsService statsService = new CombatStatsService(store, null);
        SkillForgeService forge = new SkillForgeService(null, store, null, statsService, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        data.job(CombatJob.HUNTER);
        StoredSkill hunterRapidMain =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 2, Rarity.COMMON, 0, Map.of()));
        StoredSkill hunterRapidBackup =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill hunterTrapBest =
                data.addSkill(
                        new SkillItem(
                                HunterSkills.TRAP, 1, Rarity.RARE, 1, Map.of(StatKey.DAMAGE, 3)));
        StoredSkill extraHunterNet =
                data.addSkill(new SkillItem(HunterSkills.NET, 1, Rarity.COMMON, 0, Map.of()));
        data.setLoadoutBinding(0, HunterSkills.RAPID, hunterRapidMain.uid());
        // Explicit empty UID to verify bestSkill fallback is protected across jobs.
        data.setLoadoutBinding(1, HunterSkills.TRAP, "");

        data.switchJobLoadout(CombatJob.MAGE);
        StoredSkill mageFireball =
                data.addSkill(
                        new SkillItem(CombatSkills.MAGE_FIREBALL, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill mageBlinkBest =
                data.addSkill(
                        new SkillItem(
                                CombatSkills.MAGE_BLINK,
                                1,
                                Rarity.RARE,
                                1,
                                Map.of(StatKey.CRIT_CHANCE, 2)));
        data.setLoadoutBinding(0, CombatSkills.MAGE_FIREBALL, mageFireball.uid());
        data.setLoadoutBinding(1, CombatSkills.MAGE_BLINK, "");

        data.switchJobLoadout(CombatJob.WARRIOR);
        StoredSkill warriorCleave =
                data.addSkill(
                        new SkillItem(CombatSkills.WARRIOR_CLEAVE, 1, Rarity.COMMON, 0, Map.of()));
        data.setLoadoutBinding(0, CombatSkills.WARRIOR_CLEAVE, warriorCleave.uid());

        SkillForgeService.BulkDismantleResult bulk = forge.bulkDismantle(player, Rarity.RARE);
        assertTrue(bulk.ok());
        assertEquals(2, bulk.count());
        assertEquals(2, bulk.proofsGained());
        assertNull(data.findSkill(extraHunterNet.uid()));
        assertNull(data.findSkill(hunterRapidBackup.uid()));
        assertNotNull(data.findSkill(hunterRapidMain.uid()));
        assertNotNull(data.findSkill(hunterTrapBest.uid()));
        assertNotNull(data.findSkill(mageFireball.uid()));
        assertNotNull(data.findSkill(mageBlinkBest.uid()));
        assertNotNull(data.findSkill(warriorCleave.uid()));

        // Add a fresh backup copy, then single dismantle while Warrior is active rebinds Hunter's saved loadout UID.
        StoredSkill hunterRapidBackup2 =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        assertTrue(forge.dismantleByUid(player, hunterRapidMain.uid()).ok());
        assertEquals(
                hunterRapidBackup2.uid(),
                data.jobLoadoutUids().get(CombatJob.HUNTER).get(0));
        assertEquals(HunterSkills.RAPID, data.jobLoadouts().get(CombatJob.HUNTER).get(0));

        // Dismantling the last copy clears Hunter's saved loadout slot.
        assertTrue(forge.dismantleByUid(player, hunterRapidBackup2.uid()).ok());
        assertEquals("", data.jobLoadoutUids().get(CombatJob.HUNTER).get(0));
        assertEquals("", data.jobLoadouts().get(CombatJob.HUNTER).get(0));
    }

    @Test
    void starterClaimedJobsPersistAcrossReloadAndInferFromLegacyYaml(@TempDir Path dir)
            throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.HUNTER);
        data.markStarterClaimed(CombatJob.HUNTER);
        data.markStarterClaimed(CombatJob.MAGE);
        store.save(data);
        store.flush();

        PlayerCombatStore reloaded = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(id);
        assertNotNull(loaded);
        assertTrue(loaded.hasClaimedStarter(CombatJob.HUNTER));
        assertTrue(loaded.hasClaimedStarter(CombatJob.MAGE));
        assertFalse(loaded.hasClaimedStarter(CombatJob.WARRIOR));

        // Legacy YAML without starter-claimed-jobs infers claimed from active job + stored skills.
        UUID legacyId = UUID.randomUUID();
        Path legacyDir = dir.resolve("legacy-starter");
        Files.createDirectories(legacyDir);
        Files.writeString(
                legacyDir.resolve("players.yml"),
                String.join(
                        "\n",
                        "players:",
                        "  " + legacyId + ":",
                        "    job: warrior",
                        "    skills:",
                        "      skill-1:",
                        "        skill-id: mage_fireball",
                        "        level: 1",
                        "        rarity: common"));
        PlayerCombatStore legacyStore = new PlayerCombatStore(legacyDir.toFile(), Logger.getAnonymousLogger());
        legacyStore.load();
        CombatPlayer legacy = legacyStore.get(legacyId);
        assertNotNull(legacy);
        assertTrue(legacy.hasClaimedStarter(CombatJob.WARRIOR));
        assertTrue(legacy.hasClaimedStarter(CombatJob.MAGE));
        assertFalse(legacy.hasClaimedStarter(CombatJob.HUNTER));

        // ClassService never re-grants starters after dismantling and binds non-starter owned skills.
        UUID classId = UUID.randomUUID();
        Player classPlayer = stubPlayer(classId);
        ClassService classes = new ClassService(store, null, null);
        int[] callbackCount = {0};
        classes.setOnJobChanged(p -> callbackCount[0]++);
        assertTrue(classes.select(classPlayer, CombatJob.WARRIOR));
        assertEquals(1, callbackCount[0]);
        CombatPlayer classData = store.getOrCreate(classId);
        assertTrue(classData.hasClaimedStarter(CombatJob.WARRIOR));
        assertEquals(4, classData.storage().size());
        classData.storage().clear();
        for (int s = 0; s < 6; s++) {
            classData.setLoadoutBinding(s, "", "");
        }
        assertTrue(classes.select(classPlayer, CombatJob.HUNTER));
        assertEquals(2, callbackCount[0]);
        assertTrue(classes.select(classPlayer, CombatJob.WARRIOR));
        assertEquals(3, callbackCount[0]);
        assertFalse(classData.hasAnySkillForJob(CombatJob.WARRIOR));

        // P2-8: pre-owned non-starter Mage skills bind cleanly without giving free starters.
        StoredSkill ownedGravity =
                classData.addSkill(
                        new SkillItem(CombatSkills.MAGE_GRAVITY, 2, Rarity.RARE, 1, Map.of()));
        StoredSkill ownedUlt =
                classData.addSkill(
                        new SkillItem(CombatSkills.MAGE_ULT, 1, Rarity.EPIC, 2, Map.of()));
        assertTrue(classes.select(classPlayer, CombatJob.MAGE));
        assertTrue(classData.hasClaimedStarter(CombatJob.MAGE));
        assertEquals(CombatSkills.MAGE_GRAVITY, classData.loadout().get(0));
        assertEquals(ownedGravity.uid(), classData.loadoutUid(0));
        assertEquals(CombatSkills.MAGE_ULT, classData.loadout().get(3));
        assertEquals(ownedUlt.uid(), classData.loadoutUid(3));
    }

    @Test
    void weaponPowerMathSupportsBooksForMage() {
        assertTrue(WeaponPowerMath.isWeaponMaterial("BOOK"));
        assertTrue(WeaponPowerMath.isWeaponMaterial("ENCHANTED_BOOK"));
        assertEquals(7.5, WeaponPowerMath.baseMaterialPower("BOOK"), 0.0001);
        assertEquals(7.5, WeaponPowerMath.baseMaterialPower("ENCHANTED_BOOK"), 0.0001);
        assertEquals(7.5, WeaponPowerMath.compute("BOOK", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(7.5, WeaponPowerMath.compute("ENCHANTED_BOOK", 0, 0, 0, 0, 0), 0.0001);
    }

    @Test
    void combatStatsServiceIgnoresForeignJobSkillsInLoadout(@TempDir Path dir) {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatStatsService statsService = new CombatStatsService(store, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.HUNTER);
        StoredSkill foreign =
                data.addSkill(
                        new SkillItem(
                                CombatSkills.WARRIOR_CLEAVE,
                                5,
                                Rarity.LEGENDARY,
                                3,
                                Map.of(StatKey.DAMAGE, 10)));
        StoredSkill own =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        data.setLoadoutBinding(0, CombatSkills.WARRIOR_CLEAVE, foreign.uid());
        data.setLoadoutBinding(1, HunterSkills.RAPID, own.uid());

        assertTrue(statsService.resolveSlot(player, 0).isEmpty());
        assertTrue(statsService.resolveSlot(player, 1).isPresent());
        assertEquals(1, statsService.equipped(player).size());
        assertEquals(HunterSkills.RAPID, statsService.equipped(player).get(0).skillId());
        assertEquals(0, statsService.stats(player).damagePercent());
    }
}
