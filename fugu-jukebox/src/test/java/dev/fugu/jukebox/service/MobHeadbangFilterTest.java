package dev.fugu.jukebox.service;

import dev.fugu.jukebox.service.MobHeadbangFilter.MobCandidate;
import dev.fugu.jukebox.service.MobHeadbangFilter.SessionCandidates;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MobHeadbangFilterTest {
    private static MobCandidate normalZombie(double distSq) {
        return new MobCandidate(
                UUID.randomUUID(), "ZOMBIE", false, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), distSq
        );
    }

    @Test
    void denyByDefaultExcludesBossesNpcsPluginMobsAndUnsafeStates() {
        assertTrue(MobHeadbangFilter.isEligible(normalZombie(9.0)));

        // Bosses & special entities
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "WITHER", true, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "WARDEN", false, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "ENDER_DRAGON", true, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "ELDER_GUARDIAN", false, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "ARMOR_STAND", false, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "PLAYER", false, true, true, false, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));

        // Invulnerable / NoAI / Silent / Leashed / Riding / Passengers / Sleeping / Sitting / Named Villager
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "PIG", false, true, true, true, true, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "PIG", false, true, true, false, false, false,
                false, false, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "PIG", false, true, true, false, true, false,
                false, true, false, false, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "VILLAGER", false, true, true, false, true, false,
                false, false, false, true, false, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "WOLF", false, true, true, false, true, false,
                false, false, false, false, true, false, Set.of(), Set.of(), 4.0)));
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "VILLAGER", false, true, true, false, true, false,
                false, false, false, false, false, true, Set.of(), Set.of(), 4.0)));

        // Cross-plugin PDC & scoreboard tags (fugu-raid, fugu-rpg, fugu-villager-bridge, fugu-mob-bridge, citizens)
        for (String pdc : List.of("fugu-raid:mob", "fugu-rpg:boss_id", "fugu-villager-bridge:npc", "fugu-mob-bridge:tier", "citizens:npc")) {
            assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                    UUID.randomUUID(), "ZOMBIE", false, true, true, false, true, false,
                    false, false, false, false, false, false, Set.of(pdc), Set.of(), 4.0)), pdc);
        }
        for (String tag : List.of("raid_wave_1", "world_boss", "shop_npc", "custom_trader")) {
            assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                    UUID.randomUUID(), "ZOMBIE", false, true, true, false, true, false,
                    false, false, false, false, false, false, Set.of(), Set.of(tag), 4.0)), tag);
        }
    }

    @Test
    void enforcesPerSession32AndGlobal64CapsAndSafeMicroHopGuard() {
        List<MobCandidate> s1 = new ArrayList<>();
        List<MobCandidate> s2 = new ArrayList<>();
        List<MobCandidate> s3 = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            s1.add(normalZombie(i + 1.0));
            s2.add(normalZombie(i + 1.0));
            s3.add(normalZombie(i + 1.0));
        }

        Map<String, List<UUID>> picked = MobHeadbangFilter.selectForTick(
                List.of(
                        new SessionCandidates("s1", s1),
                        new SessionCandidates("s2", s2),
                        new SessionCandidates("s3", s3)
                ),
                32,
                64
        );

        assertEquals(32, picked.get("s1").size());
        assertEquals(32, picked.get("s2").size());
        assertNull(picked.get("s3")); // Global cap 64 already reached

        // Safe micro-hop guard
        assertTrue(MobHeadbangFilter.canSafeMicroHop(true, true, 0.0));
        assertTrue(MobHeadbangFilter.canSafeMicroHop(true, true, -0.02));
        assertFalse(MobHeadbangFilter.canSafeMicroHop(false, true, 0.0));  // airborne
        assertFalse(MobHeadbangFilter.canSafeMicroHop(true, false, 0.0));  // solid block above
        assertFalse(MobHeadbangFilter.canSafeMicroHop(true, true, 0.25));  // already moving vertically
        assertFalse(MobHeadbangFilter.canSafeMicroHop(true, true, Double.NaN));
    }

    @Test
    void excludesStandingTamedPetsAndEnforcesDeduplicatedScanCap_JB28_JB29() {
        // JB-28: Standing tamed pet (tamed=true, sitting=false) MUST be excluded!
        MobCandidate standingTamedWolf = new MobCandidate(
                UUID.randomUUID(), "WOLF", false, true, true, false, true, false,
                false, false, false, false, true, false, false, Set.of(), Set.of(), 4.0
        );
        assertFalse(MobHeadbangFilter.isEligible(standingTamedWolf));

        // Wild untamed wolf (tamed=false, sitting=false) IS eligible
        MobCandidate wildWolf = new MobCandidate(
                UUID.randomUUID(), "WOLF", false, true, true, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), 4.0
        );
        assertTrue(MobHeadbangFilter.isEligible(wildWolf));

        // Verify MobHeadbangService.toCandidate inspects Tameable.isTamed() on standing pet
        org.bukkit.persistence.PersistentDataContainer emptyPdc =
                (org.bukkit.persistence.PersistentDataContainer) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[]{org.bukkit.persistence.PersistentDataContainer.class},
                        (p, m, a) -> "getKeys".equals(m.getName()) ? Set.of() : null
                );
        UUID petId = UUID.randomUUID();
        org.bukkit.entity.Wolf standingPet = (org.bukkit.entity.Wolf) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Wolf.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> petId;
                    case "getType" -> org.bukkit.entity.EntityType.WOLF;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "hasAI" -> true;
                    case "isTamed" -> true;
                    case "isSitting" -> false;
                    case "getOwnerUniqueId" -> UUID.randomUUID();
                    case "getPassengers" -> List.of();
                    case "getPersistentDataContainer" -> emptyPdc;
                    case "getScoreboardTags" -> Set.of();
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );
        MobCandidate mapped = MobHeadbangService.toCandidate(standingPet, 4.0);
        assertTrue(mapped.tamed());
        assertFalse(mapped.sittingTameable());
        assertFalse(MobHeadbangFilter.isEligible(mapped));

        // JB-29: Per-tick scan cap (256) + deduplication across overlapping sessions
        List<MobCandidate> shared = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            shared.add(normalZombie(i + 1.0));
        }
        List<MobCandidate> session2Extra = new ArrayList<>(shared); // overlapping 200 mobs!
        for (int i = 0; i < 100; i++) {
            session2Extra.add(normalZombie(i + 1.0)); // +100 unique -> 300 unique total > 256 scan cap
        }
        Map<String, List<UUID>> res = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", shared), new SessionCandidates("s2", session2Extra)),
                32, 64, 256
        );
        assertEquals(32, res.get("s1").size());
        assertEquals(32, res.get("s2").size());
        // Verify zero overlap between s1 and s2 selected sets
        java.util.Set<UUID> s1Set = new java.util.HashSet<>(res.get("s1"));
        for (UUID id : res.get("s2")) {
            assertFalse(s1Set.contains(id));
        }

        // Strict low scan cap (10) caps scanning even when perSessionCap & globalCap are higher
        List<MobCandidate> huge = new ArrayList<>();
        for (int i = 0; i < 100; i++) huge.add(normalZombie(i + 1.0));
        Map<String, List<UUID>> capped = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", huge)), 32, 64, 10
        );
        assertEquals(10, capped.get("s1").size());
    }
}
