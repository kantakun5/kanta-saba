package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.CombatMotionBroadcaster.BasicAttackVariant;
import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatActorMotionCodec.TargetPoint;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatMotionCodec;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatMotionTriggersV2Test {
    @Test
    void motionIdForPlungeAndDashAttackCoverAllJobsAndNullSafety() {
        assertEquals("", CombatMotionBroadcaster.motionIdForPlunge(null));
        assertEquals("", CombatMotionBroadcaster.motionIdForDashAttack(null));
        assertEquals("", CombatMotionBroadcaster.motionIdForMeleeVariant(null, BasicAttackVariant.PLUNGE));
        assertEquals("", CombatMotionBroadcaster.motionIdForMeleeVariant(CombatJob.WARRIOR, null));

        for (CombatJob job : CombatJob.values()) {
            String plunge = CombatMotionBroadcaster.motionIdForPlunge(job);
            String dash = CombatMotionBroadcaster.motionIdForDashAttack(job);
            assertEquals(job.id() + "_plunge", plunge);
            assertEquals(job.id() + "_dash_attack", dash);
            assertTrue(CombatMotionCodec.isValidMotionId(plunge), "invalid plunge id: " + plunge);
            assertTrue(CombatMotionCodec.isValidMotionId(dash), "invalid dash id: " + dash);

            assertEquals(
                    job.id() + "_basic_1",
                    CombatMotionBroadcaster.motionIdForMeleeVariant(job, BasicAttackVariant.BASIC_1));
            assertEquals(
                    job.id() + "_basic_2",
                    CombatMotionBroadcaster.motionIdForMeleeVariant(job, BasicAttackVariant.BASIC_2));
            assertEquals(
                    job.id() + "_basic_3",
                    CombatMotionBroadcaster.motionIdForMeleeVariant(job, BasicAttackVariant.BASIC_3));
            assertEquals(
                    plunge,
                    CombatMotionBroadcaster.motionIdForMeleeVariant(job, BasicAttackVariant.PLUNGE));
            assertEquals(
                    dash,
                    CombatMotionBroadcaster.motionIdForMeleeVariant(job, BasicAttackVariant.DASH_ATTACK));
        }
    }

    @Test
    void classifyMeleeAttackCoversPlungeDashBasicComboAndGuards() {
        // Plunge by fallDistance boundary (>= 1.15f)
        assertEquals(
                BasicAttackVariant.PLUNGE,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 1.15f, 0.0, false, false, false, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 1.14f, -0.17, false, false, false, false, 0, false, false));

        // Plunge by downward velocity boundary (<= -0.18)
        assertEquals(
                BasicAttackVariant.PLUNGE,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 0.0f, -0.18, false, false, false, true, 2, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_2,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 0.0f, -0.179, false, false, false, true, 1, false, false));

        // Guards that disable PLUNGE
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 2.0f, -0.5, false, false, false, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 2.0f, -0.5, true, false, false, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 2.0f, -0.5, false, true, false, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 2.0f, -0.5, false, false, true, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_3,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 2.0f, -0.5, false, false, false, false, 2, true, false));

        // Non-finite fallDistance / velocityY never trigger PLUNGE
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false,
                        Float.NaN,
                        Double.NaN,
                        false,
                        false,
                        false,
                        false,
                        0,
                        false,
                        false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false,
                        Float.POSITIVE_INFINITY,
                        Double.NEGATIVE_INFINITY,
                        false,
                        false,
                        false,
                        false,
                        0,
                        false,
                        false));

        // Dash attack when onGround + sprinting + off cooldown
        assertEquals(
                BasicAttackVariant.DASH_ATTACK,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, true, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_2,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, true, 1, false, true));
        assertEquals(
                BasicAttackVariant.BASIC_3,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        false, 0.0f, 0.0, false, false, false, true, 2, false, false));

        // Basic combo mapping including negative and >= 2
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, false, -1, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_1,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, false, 0, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_2,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, false, 1, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_3,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, false, 2, false, false));
        assertEquals(
                BasicAttackVariant.BASIC_3,
                CombatMotionBroadcaster.classifyMeleeAttack(
                        true, 0.0f, 0.0, false, false, false, false, 9, false, false));
    }

    @Test
    void hitstopFramesForMeleeMatchesExactSpec() {
        for (BasicAttackVariant variant : BasicAttackVariant.values()) {
            assertEquals(
                    0,
                    CombatMotionBroadcaster.hitstopFramesForMelee(variant, false, false),
                    "air swing must have 0 hitstop: " + variant);
            assertEquals(
                    0,
                    CombatMotionBroadcaster.hitstopFramesForMelee(variant, false, true),
                    "air swing crit must have 0 hitstop: " + variant);
        }
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForMelee(null, true, true));

        assertEquals(9, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.PLUNGE, true, false));
        assertEquals(10, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.PLUNGE, true, true));

        assertEquals(6, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.DASH_ATTACK, true, false));
        assertEquals(8, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.DASH_ATTACK, true, true));

        assertEquals(6, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_3, true, false));
        assertEquals(8, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_3, true, true));

        assertEquals(2, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_1, true, false));
        assertEquals(5, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_1, true, true));

        assertEquals(2, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_2, true, false));
        assertEquals(5, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_2, true, true));
    }

    @Test
    void hitstopFramesForSkillClassifiesUltsHeavyMediumAndUtilityCorrectly() {
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForSkill(null, false));
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForSkill("", true));
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForSkill("   ", true));

        // Ults (10F) including *_ult, *_ult_evolved, and evolved=true
        for (CombatJob job : CombatJob.values()) {
            String ult = job.id() + "_ult";
            assertEquals(10, CombatMotionBroadcaster.hitstopFramesForSkill(ult, false), ult);
            assertEquals(10, CombatMotionBroadcaster.hitstopFramesForSkill(ult, true), ult);
            assertEquals(
                    10,
                    CombatMotionBroadcaster.hitstopFramesForSkill(ult + "_evolved", false),
                    ult + "_evolved");
        }

        // Heavy impact skills (8F base, 10F evolved)
        List<String> heavySkills =
                List.of(
                        CombatSkills.WARRIOR_SLAM,
                        CombatSkills.WARRIOR_CLEAVE,
                        CombatSkills.WARRIOR_WHIRLWIND,
                        CombatSkills.WARRIOR_COUNTER,
                        CombatSkills.ASSASSIN_CULL,
                        CombatSkills.ASSASSIN_DETONATE,
                        CombatSkills.ASSASSIN_FLURRY,
                        HunterSkills.BLAST,
                        HunterSkills.RAIN,
                        CombatSkills.PRIEST_SMITE,
                        CombatSkills.PRIEST_LANCE,
                        CombatSkills.MAGE_FIREBALL,
                        CombatSkills.MAGE_ARCANE_ORB,
                        CombatSkills.MAGE_GRAVITY,
                        CombatSkills.MAGE_FROST_NOVA,
                        CombatSkills.NECROMANCER_FROST_SCYTHE,
                        CombatSkills.NECROMANCER_CORPSE_BURST,
                        "warrior_heavy",
                        "warrior_heavy_combo",
                        "hunter_heavy",
                        "hunter_heavy_combo");
        for (String skillId : heavySkills) {
            assertEquals(8, CombatMotionBroadcaster.hitstopFramesForSkill(skillId, false), skillId);
            assertEquals(10, CombatMotionBroadcaster.hitstopFramesForSkill(skillId, true), skillId + " evolved");
        }

        // Medium active skills (4F base; note necromancer_drain must NOT collide with _rain)
        List<String> mediumSkills =
                List.of(
                        HunterSkills.RAPID,
                        CombatSkills.WARRIOR_CHARGE,
                        CombatSkills.MAGE_CHAIN_LIGHTNING,
                        CombatSkills.ASSASSIN_VENOM,
                        CombatSkills.ASSASSIN_SHURIKEN,
                        CombatSkills.NECROMANCER_DRAIN,
                        CombatSkills.NECROMANCER_BONE_PRISON);
        for (String skillId : mediumSkills) {
            assertEquals(4, CombatMotionBroadcaster.hitstopFramesForSkill(skillId, false), skillId);
        }

        // Utility / buff / dodge / heal skills ALWAYS stay 0F (even if evolved=true)
        List<String> utilitySkills =
                List.of(
                        "hunter_dodge",
                        "hunter_just_dodge",
                        CombatSkills.MAGE_BLINK,
                        CombatSkills.ASSASSIN_SHADOW_STEP,
                        HunterSkills.BACKSTEP,
                        CombatSkills.ASSASSIN_SMOKE,
                        CombatSkills.WARRIOR_GUARD,
                        CombatSkills.WARRIOR_WARCRY,
                        CombatSkills.PRIEST_HEAL,
                        CombatSkills.PRIEST_PURIFY,
                        CombatSkills.PRIEST_BLESSING,
                        CombatSkills.PRIEST_AEGIS,
                        CombatSkills.PRIEST_BLOOM,
                        CombatSkills.MAGE_SANCTUARY,
                        CombatSkills.NECROMANCER_WRAITH_ARMOR,
                        CombatSkills.NECROMANCER_SUMMON,
                        CombatSkills.NECROMANCER_CURSE,
                        HunterSkills.MARK,
                        HunterSkills.TRAP,
                        HunterSkills.NET);
        for (String skillId : utilitySkills) {
            assertEquals(0, CombatMotionBroadcaster.hitstopFramesForSkill(skillId, false), skillId);
            assertEquals(0, CombatMotionBroadcaster.hitstopFramesForSkill(skillId, true), skillId + " evolved");
        }

        // Every registered skill produces a valid wire-safe hitstop value
        for (SkillDefinition def : CombatSkills.all()) {
            int base = CombatMotionBroadcaster.hitstopFramesForSkill(def.id(), false);
            assertTrue(base == 0 || base == 4 || base == 8 || base == 10, def.id() + " -> " + base);
            assertTrue(base <= CombatActorMotionCodec.MAX_HITSTOP_FRAMES);
        }
    }

    @Test
    void damageListenerTriggersAirSwingAndBowShootAndCleansState(@TempDir Path tempDir) throws Exception {
        var bowMethod = CombatDamageListener.class.getMethod("onBowShoot", EntityShootBowEvent.class);
        EventHandler handler = bowMethod.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, handler.priority());
        assertTrue(handler.ignoreCancelled());

        PlayerCombatStore store =
                new PlayerCombatStore(tempDir.toFile(), Logger.getLogger("CombatMotionTriggersV2Test"));
        SkillService skills = new SkillService(null, null, store, null, null, null, null, null);
        CombatDamageListener listener = new CombatDamageListener(null, store, null, null, skills);
        CombatMotionBroadcaster broadcaster = new CombatMotionBroadcaster(stubPlugin());
        listener.setMotionBroadcaster(broadcaster);

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> sent = new ArrayList<>();
        UUID playerId = UUID.randomUUID();
        StubPlayerState state = new StubPlayerState();
        state.mainHand = new FakeWeaponStack(Material.DIAMOND_SWORD);
        Player player = stubPlayer(playerId, world, state, sent);
        worldPlayers.add(player);

        store.getOrCreate(player).job(CombatJob.WARRIOR);

        // LEFT_CLICK_BLOCK must NEVER trigger melee air-swing (block mining unaffected)
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_BLOCK, state.mainHand, null, BlockFace.UP, EquipmentSlot.HAND));
        assertEquals(0, sent.size());

        // OFF_HAND must NEVER trigger melee air-swing
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_AIR, state.mainHand, null, BlockFace.SELF, EquipmentSlot.OFF_HAND));
        assertEquals(0, sent.size());

        // Grounded normal air-swing -> warrior_basic_1, hitstop = 0
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_AIR, state.mainHand, null, BlockFace.SELF, EquipmentSlot.HAND));
        assertEquals(1, sent.size());
        ActorMotionPacket air1 = CombatActorMotionCodec.decode(sent.get(0));
        assertEquals(ActorMotionOp.PLAY, air1.op());
        assertEquals("warrior_basic_1", air1.motionId());
        assertEquals(0, air1.hitstopFrames());

        // Immediate second swing throttled by AIR_SWING_COOLDOWN_MS
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_AIR, state.mainHand, null, BlockFace.SELF, EquipmentSlot.HAND));
        assertEquals(1, sent.size());

        // Clear resets cooldowns & combo; plunging air-swing fires warrior_plunge with hitstop = 0
        listener.clear(playerId);
        state.onGround = false;
        state.fallDistance = 1.5f;
        state.velocity = new Vector(0.0, -0.35, 0.0);
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_AIR, state.mainHand, null, BlockFace.SELF, EquipmentSlot.HAND));
        assertEquals(2, sent.size());
        ActorMotionPacket plunge = CombatActorMotionCodec.decode(sent.get(1));
        assertEquals("warrior_plunge", plunge.motionId());
        assertEquals(0, plunge.hitstopFrames());

        // Clear resets cooldowns; sprinting ground air-swing fires warrior_dash_attack with hitstop = 0
        listener.clear(playerId);
        state.onGround = true;
        state.fallDistance = 0.0f;
        state.velocity = new Vector(0.0, 0.0, 0.0);
        state.sprinting = true;
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player, Action.LEFT_CLICK_AIR, state.mainHand, null, BlockFace.SELF, EquipmentSlot.HAND));
        assertEquals(3, sent.size());
        ActorMotionPacket dash = CombatActorMotionCodec.decode(sent.get(2));
        assertEquals("warrior_dash_attack", dash.motionId());
        assertEquals(0, dash.hitstopFrames());

        // Bow shoot: Hunter normal shot -> hunter_basic_1, hitstop = 0
        sent.clear();
        listener.clear(playerId);
        store.getOrCreate(player).job(CombatJob.HUNTER);
        Entity arrow = stubEntity(world);
        ItemStack bow = new FakeWeaponStack(Material.BOW);
        listener.onBowShoot(
                new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 0.8f, false));
        assertEquals(1, sent.size());
        ActorMotionPacket bow1 = CombatActorMotionCodec.decode(sent.get(0));
        assertEquals("hunter_basic_1", bow1.motionId());
        assertEquals(0, bow1.hitstopFrames());

        // Immediate second shot throttled within 180ms
        listener.onBowShoot(
                new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 0.8f, false));
        assertEquals(1, sent.size());

        // Hunter sneaking + full charge (>= 0.95f) -> hunter_heavy, hitstop = 0
        listener.clear(playerId);
        state.sneaking = true;
        listener.onBowShoot(
                new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 0.95f, false));
        assertEquals(2, sent.size());
        ActorMotionPacket heavyShot = CombatActorMotionCodec.decode(sent.get(1));
        assertEquals("hunter_heavy", heavyShot.motionId());
        assertEquals(0, heavyShot.hitstopFrames());

        // Hunter sneaking + partial charge (< 0.95f) -> hunter_basic_1 (not hunter_heavy)
        listener.clear(playerId);
        listener.onBowShoot(
                new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 0.94f, false));
        assertEquals(3, sent.size());
        ActorMotionPacket partialShot = CombatActorMotionCodec.decode(sent.get(2));
        assertEquals("hunter_basic_1", partialShot.motionId());
        assertEquals(0, partialShot.hitstopFrames());

        // Non-Hunter sneaking + full charge -> cycles job basic combo, never hunter_heavy
        listener.clear(playerId);
        store.getOrCreate(player).job(CombatJob.ASSASSIN);
        listener.onBowShoot(
                new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 1.0f, false));
        assertEquals(4, sent.size());
        ActorMotionPacket assassinBow = CombatActorMotionCodec.decode(sent.get(3));
        assertEquals("assassin_basic_1", assassinBow.motionId());
        assertEquals(0, assassinBow.hitstopFrames());

        assertDoesNotThrow(() -> listener.clear(null));
        assertDoesNotThrow(() -> listener.clear(playerId));
    }

    @Test
    void airSwingAndBowCycleThreeHitCombosAndSkipMageCombatMode(@TempDir Path tempDir)
            throws Exception {
        PlayerCombatStore store =
                new PlayerCombatStore(tempDir.toFile(), Logger.getLogger("CombatMotionTriggersV2Test"));
        SkillService skills = new SkillService(null, null, store, null, null, null, null, null);
        CombatDamageListener listener = new CombatDamageListener(null, store, null, null, skills);
        CombatModeService modeService = new CombatModeService(store, null, null, listener, skills);
        CombatMotionBroadcaster broadcaster = new CombatMotionBroadcaster(stubPlugin());
        listener.setModeService(modeService);
        listener.setMotionBroadcaster(broadcaster);

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> sent = new ArrayList<>();
        UUID playerId = UUID.randomUUID();
        StubPlayerState state = new StubPlayerState();
        state.mainHand = new FakeWeaponStack(Material.DIAMOND_SWORD);
        Player player = stubPlayer(playerId, world, state, sent);
        worldPlayers.add(player);

        // Warrior air-swing cycles basic_1 -> basic_2 -> basic_3 -> basic_1 with hitstop=0
        store.getOrCreate(player).job(CombatJob.WARRIOR);
        List<String> expectedAir =
                List.of("warrior_basic_1", "warrior_basic_2", "warrior_basic_3", "warrior_basic_1");
        for (int i = 0; i < expectedAir.size(); i++) {
            if (i > 0) {
                Thread.sleep(CombatDamageListener.AIR_SWING_COOLDOWN_MS + 15L);
            }
            listener.onMageLeftClick(
                    new PlayerInteractEvent(
                            player,
                            Action.LEFT_CLICK_AIR,
                            state.mainHand,
                            null,
                            BlockFace.SELF,
                            EquipmentSlot.HAND));
            assertEquals(i + 1, sent.size());
            ActorMotionPacket pkt = CombatActorMotionCodec.decode(sent.get(i));
            assertEquals(expectedAir.get(i), pkt.motionId());
            assertEquals(0, pkt.hitstopFrames());
        }

        // Mage in COMBAT mode with sword must NOT double-broadcast via melee air-swing
        sent.clear();
        listener.clear(playerId);
        store.getOrCreate(player).job(CombatJob.MAGE);
        store.getOrCreate(player).mode(CombatMode.COMBAT);
        listener.onMageLeftClick(
                new PlayerInteractEvent(
                        player,
                        Action.LEFT_CLICK_AIR,
                        state.mainHand,
                        null,
                        BlockFace.SELF,
                        EquipmentSlot.HAND));
        assertEquals(0, sent.size());

        // Hunter bow shots cycle hunter_basic_1 -> hunter_basic_2 -> hunter_basic_3 -> hunter_basic_1
        sent.clear();
        listener.clear(playerId);
        store.getOrCreate(player).job(CombatJob.HUNTER);
        Entity arrow = stubEntity(world);
        ItemStack bow = new FakeWeaponStack(Material.BOW);
        List<String> expectedBow =
                List.of("hunter_basic_1", "hunter_basic_2", "hunter_basic_3", "hunter_basic_1");
        for (int i = 0; i < expectedBow.size(); i++) {
            if (i > 0) {
                Thread.sleep(CombatDamageListener.BOW_SHOOT_COOLDOWN_MS + 15L);
            }
            listener.onBowShoot(
                    new EntityShootBowEvent(player, bow, null, arrow, EquipmentSlot.HAND, 0.8f, false));
            assertEquals(i + 1, sent.size());
            ActorMotionPacket pkt = CombatActorMotionCodec.decode(sent.get(i));
            assertEquals(expectedBow.get(i), pkt.motionId());
            assertEquals(0, pkt.hitstopFrames());
        }
    }

    @Test
    void broadcastPlayTargetedPreservesUpgradedHitstopAndVictimTargetPoint() {
        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> sent = new ArrayList<>();
        UUID playerId = UUID.randomUUID();
        StubPlayerState state = new StubPlayerState();
        Player player = stubPlayer(playerId, world, state, sent);
        worldPlayers.add(player);

        CombatMotionBroadcaster broadcaster = new CombatMotionBroadcaster(stubPlugin());
        Location victimLoc = new Location(world, 3.5, 64.0, -2.25);

        int plungeCritHitstop =
                CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.PLUNGE, true, true);
        broadcaster.broadcastPlayTargeted(
                player,
                CombatMotionBroadcaster.motionIdForPlunge(CombatJob.WARRIOR),
                1.0f,
                plungeCritHitstop,
                List.of(victimLoc));

        assertEquals(1, sent.size());
        assertEquals(CombatActorMotionCodec.VERSION_V2, sent.get(0)[4]);
        ActorMotionPacket decoded = CombatActorMotionCodec.decode(sent.get(0));
        assertEquals("warrior_plunge", decoded.motionId());
        assertEquals(10, decoded.hitstopFrames());
        assertEquals(List.of(new TargetPoint(3.5f, 64.0f, -2.25f)), decoded.targets());
    }

    private static final class StubPlayerState {
        boolean onGround = true;
        float fallDistance = 0.0f;
        Vector velocity = new Vector(0.0, 0.0, 0.0);
        boolean inWater = false;
        boolean gliding = false;
        boolean flying = false;
        boolean sprinting = false;
        boolean sneaking = false;
        ItemStack mainHand;
    }

    private static final class FakeWeaponStack extends ItemStack {
        private final Material material;

        private FakeWeaponStack(Material material) {
            this.material = material;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public boolean hasItemMeta() {
            return false;
        }
    }

    private static Plugin stubPlugin() {
        Logger logger = Logger.getLogger("CombatMotionTriggersV2Test");
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getLogger" -> logger;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "StubPlugin";
                                    default -> null;
                                });
    }

    private static World stubWorld(List<Player> players) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPlayers" -> players;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "StubWorld";
                                    default -> null;
                                });
    }

    private static Entity stubEntity(World world) {
        UUID id = UUID.randomUUID();
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getWorld" -> world;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubEntity";
                                    default -> null;
                                });
    }

    private static Player stubPlayer(
            UUID id, World world, StubPlayerState state, List<byte[]> sentPayloads) {
        Location loc = new Location(world, 0.0, 64.0, 0.0);
        Set<String> channels = Set.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
        PlayerInventory inventory =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getItemInMainHand" -> state.mainHand;
                                            case "getItemInOffHand" -> null;
                                            default -> null;
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("sendPluginMessage".equals(method.getName())
                                    && args != null
                                    && args.length == 3
                                    && args[2] instanceof byte[] bytes) {
                                sentPayloads.add(bytes.clone());
                                return null;
                            }
                            return switch (method.getName()) {
                                case "getUniqueId" -> id;
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "isValid" -> true;
                                case "getWorld" -> world;
                                case "getLocation" -> loc.clone();
                                case "getEyeLocation" -> loc.clone().add(0.0, 1.62, 0.0);
                                case "getInventory" -> inventory;
                                case "getListeningPluginChannels" -> channels;
                                case "isOnGround" -> state.onGround;
                                case "getFallDistance" -> state.fallDistance;
                                case "getVelocity" -> state.velocity.clone();
                                case "isInWater" -> state.inWater;
                                case "isGliding" -> state.gliding;
                                case "isFlying" -> state.flying;
                                case "isSprinting" -> state.sprinting;
                                case "isSneaking" -> state.sneaking;
                                case "getName" -> "TestPlayer";
                                case "equals" -> proxy == args[0];
                                case "hashCode" -> id.hashCode();
                                case "toString" -> "StubPlayer";
                                default -> null;
                            };
                        });
    }
}
