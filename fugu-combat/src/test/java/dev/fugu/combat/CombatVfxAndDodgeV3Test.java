package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.CombatSkillVfxEffects.SkillVfxProfile;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** Unit tests for B-171 V3: Hunter +3B dodge physics, 5-shot rapid pitch ramp, and 54-skill VFX profiles. */
final class CombatVfxAndDodgeV3Test {
    @Test
    void hunterDodgeSpeedIsBoostedWhileOtherFiveJobsRemainUnchanged() {
        assertEquals(1.62, CombatModeService.dodgeHorizontalSpeed(CombatJob.HUNTER), 1.0e-9);
        assertEquals(0.24, CombatModeService.dodgeVerticalSpeed(CombatJob.HUNTER), 1.0e-9);

        for (CombatJob job : CombatJob.all()) {
            if (job == CombatJob.HUNTER) {
                continue;
            }
            assertEquals(
                    1.05,
                    CombatModeService.dodgeHorizontalSpeed(job),
                    1.0e-9,
                    "horizontal dodge speed must stay 1.05 for " + job);
            assertEquals(
                    0.22,
                    CombatModeService.dodgeVerticalSpeed(job),
                    1.0e-9,
                    "vertical dodge speed must stay 0.22 for " + job);
        }
        assertEquals(1.05, CombatModeService.dodgeHorizontalSpeed(null), 1.0e-9);
        assertEquals(0.22, CombatModeService.dodgeVerticalSpeed(null), 1.0e-9);
    }

    @Test
    void hunterDodgeDistanceIncreasesByApproximatelyThreeBlocksUnderMinecraftAirDragPhysics() {
        double hunterDist = simulateMinecraftDodgeDistance(CombatJob.HUNTER);
        double warriorDist = simulateMinecraftDodgeDistance(CombatJob.WARRIOR);
        double delta = hunterDist - warriorDist;

        assertTrue(
                delta >= 2.8 && delta <= 3.3,
                "expected Hunter dodge gain in [2.8, 3.3] blocks, got " + delta
                        + " (hunter=" + hunterDist + ", default=" + warriorDist + ")");
    }

    @Test
    void allFortyEightSkillsAndSixEvolvedUltimatesHaveNonNullProfilesAndZeroIntraJobCollisions() {
        assertEquals(54, CombatSkillVfxEffects.allProfiles().size());

        for (SkillDefinition hunterSkill : HunterSkills.all()) {
            SkillVfxProfile profile = CombatSkillVfxEffects.profileFor(hunterSkill.id(), false);
            assertNotNull(profile, "missing hunter profile: " + hunterSkill.id());
        }

        for (CombatJob job : CombatJob.all()) {
            List<SkillDefinition> skills = CombatSkills.forJob(job);
            assertEquals(8, skills.size(), "expected 8 skills for " + job);

            Set<String> archetypeAndColorPairs = new HashSet<>();
            Set<String> archetypes = new HashSet<>();
            Set<Integer> primaryColors = new HashSet<>();
            for (SkillDefinition skill : skills) {
                SkillVfxProfile profile = CombatSkillVfxEffects.profileFor(skill.id(), false);
                assertNotNull(profile, "missing VFX profile for " + skill.id());
                assertEquals(skill.id(), profile.skillId());
                assertFalse(profile.archetype().isBlank(), "blank archetype for " + skill.id());
                assertFalse(profile.description().isBlank(), "blank description for " + skill.id());

                String pairKey = profile.archetype() + "#" + Integer.toHexString(profile.primaryRgb());
                assertTrue(
                        archetypeAndColorPairs.add(pairKey),
                        "duplicate (archetype, primaryRgb) in " + job + ": " + pairKey + " for " + skill.id());
                assertTrue(
                        archetypes.add(profile.archetype()),
                        "duplicate archetype in " + job + ": " + profile.archetype() + " for " + skill.id());
                assertTrue(
                        primaryColors.add(profile.primaryRgb()),
                        "duplicate primaryRgb in " + job + " for " + skill.id());

                // Non-ult evolved calls still resolve cleanly to a non-null profile.
                assertNotNull(CombatSkillVfxEffects.profileFor(skill.id(), true));
            }

            SkillDefinition ult = CombatSkills.ultForJob(job).orElseThrow();
            SkillVfxProfile baseUlt = CombatSkillVfxEffects.profileFor(ult.id(), false);
            SkillVfxProfile evolvedUltViaFlag = CombatSkillVfxEffects.profileFor(ult.id(), true);
            SkillVfxProfile evolvedUltViaId = CombatSkillVfxEffects.profileFor(ult.id() + "_evolved", false);
            assertNotNull(baseUlt);
            assertNotNull(evolvedUltViaFlag, "missing evolved ult profile via flag for " + ult.id());
            assertNotNull(evolvedUltViaId, "missing evolved ult profile via id for " + ult.id());
            assertEquals(evolvedUltViaFlag, evolvedUltViaId);
            assertNotEquals(baseUlt.archetype(), evolvedUltViaFlag.archetype());
            assertNotEquals(baseUlt.primaryRgb(), evolvedUltViaFlag.primaryRgb());
        }

        assertNull(CombatSkillVfxEffects.profileFor(null, false));
        assertNull(CombatSkillVfxEffects.profileFor("", false));
        assertNull(CombatSkillVfxEffects.profileFor("nonexistent_skill", false));
    }

    @Test
    void rapidShotPitchIncreasesStrictlyMonotonicallyAcrossFiveShotsAndThreeShots() {
        float prev5 = 0.0f;
        for (int i = 0; i < 5; i++) {
            float pitch = CombatSkillVfxEffects.rapidShotPitch(i, 5);
            assertTrue(
                    pitch > prev5,
                    "expected strictly increasing pitch at shot " + i + ": " + pitch + " <= " + prev5);
            prev5 = pitch;
        }
        assertEquals(1.05f, CombatSkillVfxEffects.rapidShotPitch(0, 5), 1.0e-5f);
        assertEquals(1.55f, CombatSkillVfxEffects.rapidShotPitch(4, 5), 1.0e-5f);

        float prev3 = 0.0f;
        for (int i = 0; i < 3; i++) {
            float pitch = CombatSkillVfxEffects.rapidShotPitch(i, 3);
            assertTrue(
                    pitch > prev3,
                    "expected strictly increasing 3-shot pitch at shot " + i + ": " + pitch + " <= " + prev3);
            prev3 = pitch;
        }
    }

    @Test
    void vfxEntryPointsGuardNullPlayersWithoutThrowing() {
        assertDoesNotThrow(() -> CombatSkillVfxEffects.playRapidShot(null, null, 0, 5, true));
        assertDoesNotThrow(() -> CombatSkillVfxEffects.playHunterDodgeWake(null, null, null));
        assertDoesNotThrow(() -> CombatSkillVfxEffects.playSkillSignature(null, null, HunterSkills.NET, false));
    }

    @Test
    void allFiftyFourSkillSignaturesAndHunterDodgeWakeEmitLightweightParticles() {
        List<Particle> spawned = new ArrayList<>();
        int[] totalCount = {0};
        World world = recordingWorld(spawned, totalCount);
        Location loc = new Location(world, 10.0, 64.0, 10.0, 0.0f, 0.0f);
        Player player = onlineStubPlayer(world, loc);

        for (SkillVfxProfile profile : CombatSkillVfxEffects.allProfiles().values()) {
            spawned.clear();
            totalCount[0] = 0;
            boolean evolved = profile.skillId().endsWith("_evolved");
            String baseId = evolved
                    ? profile.skillId().substring(0, profile.skillId().length() - "_evolved".length())
                    : profile.skillId();
            CombatSkillVfxEffects.playSkillSignature(null, player, baseId, evolved);
            assertTrue(
                    totalCount[0] >= 20 && totalCount[0] <= 60,
                    "expected lightweight particle budget [20, 60] for " + profile.skillId() + ", got " + totalCount[0]);
            assertTrue(
                    spawned.contains(Particle.DUST),
                    "expected colored DUST silhouette for " + profile.skillId());
        }

        spawned.clear();
        totalCount[0] = 0;
        CombatSkillVfxEffects.playHunterDodgeWake(null, player, new Vector(0.0, 0.0, 1.0));
        Set<Particle> wakeTypes = EnumSet.copyOf(spawned);
        assertTrue(wakeTypes.contains(Particle.END_ROD), "Hunter dodge wake should emit END_ROD");
        assertTrue(wakeTypes.contains(Particle.CLOUD), "Hunter dodge wake should emit CLOUD");
        assertTrue(wakeTypes.contains(Particle.DUST), "Hunter dodge wake should emit colored wind DUST");
        assertTrue(totalCount[0] >= 12 && totalCount[0] <= 30, "unexpected wake particle count: " + totalCount[0]);
    }

    private static World recordingWorld(List<Particle> spawned, int[] totalCount) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    if ("spawnParticle".equals(method.getName()) && args != null && args.length >= 3) {
                        if (args[0] instanceof Particle particle) {
                            spawned.add(particle);
                        }
                        if (args[2] instanceof Integer count) {
                            totalCount[0] += count;
                        }
                        return null;
                    }
                    return switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "RecordingWorld";
                        default -> null;
                    };
                });
    }

    private static Player onlineStubPlayer(World world, Location loc) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getWorld" -> world;
                    case "getLocation" -> loc.clone();
                    case "getEyeLocation" -> loc.clone().add(0.0, 1.62, 0.0);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "OnlineStubPlayer";
                    default -> null;
                });
    }

    private static double simulateMinecraftDodgeDistance(CombatJob job) {
        double vx = CombatModeService.dodgeHorizontalSpeed(job);
        double vy = CombatModeService.dodgeVerticalSpeed(job);
        double x = 0.0;
        double y = 0.0;
        for (int tick = 0; tick < 40; tick++) {
            x += vx;
            y += vy;
            if (y <= 0.0) {
                break;
            }
            vx *= 0.91;
            vy = (vy - 0.08) * 0.98;
        }
        return x;
    }
}
