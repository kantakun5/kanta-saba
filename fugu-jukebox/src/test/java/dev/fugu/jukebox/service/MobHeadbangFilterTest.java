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

    // ---------- B-260 additions: EligibilityOptions / group gate ----------

    private static final MobHeadbangFilter.EligibilityOptions ALLOW_BOTH =
            new MobHeadbangFilter.EligibilityOptions(true, true);
    private static final MobHeadbangFilter.EligibilityOptions STRICT = MobHeadbangFilter.EligibilityOptions.DEFAULT;

    /** Canonical 18-arg candidate with alive/valid=true and clean defaults, then overridden fields. */
    private static MobCandidate cand(
            UUID id, String type,
            boolean boss, boolean invulnerable, boolean hasAi, boolean silent,
            boolean leashed, boolean insideVehicle, boolean hasPassengers, boolean sleeping,
            boolean tamed, boolean sitting, boolean namedVillager,
            Set<String> pdc, Set<String> tags, double distSq) {
        return new MobCandidate(id, type, boss, true, true, invulnerable, hasAi, silent,
                leashed, insideVehicle, hasPassengers, sleeping, tamed, sitting, namedVillager,
                pdc, tags, distSq);
    }

    private static MobCandidate clean(String type, double distSq) {
        return cand(UUID.randomUUID(), type, false, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), distSq);
    }

    private static MobCandidate standingTamed(String type, double distSq) {
        return cand(UUID.randomUUID(), type, false, false, true, false,
                false, false, false, false, true, false, false, Set.of(), Set.of(), distSq);
    }

    private static MobCandidate namedVillager(String type, double distSq) {
        return cand(UUID.randomUUID(), type, false, false, true, false,
                false, false, false, false, false, false, true, Set.of(), Set.of(), distSq);
    }

    @Test
    void eligibilityOptionsDefaultAndNullNormalization() {
        assertFalse(STRICT.allowTamedPets());
        assertFalse(STRICT.allowNamedVillagers());
        assertEquals(new MobHeadbangFilter.EligibilityOptions(false, false), STRICT);

        MobCandidate tamed = standingTamed("WOLF", 1.0);
        MobCandidate itrader = namedVillager("WANDERING_TRADER", 1.0);
        assertFalse(MobHeadbangFilter.isEligible(tamed, null), "null options -> strict DEFAULT");
        assertFalse(MobHeadbangFilter.isEligible(itrader, null));
        assertTrue(MobHeadbangFilter.isEligible(clean("PIG", 1.0), null));
        assertFalse(MobHeadbangFilter.isEligible(null, ALLOW_BOTH));
        assertFalse(MobHeadbangFilter.isEligible(null, null));
        assertFalse(MobHeadbangFilter.isEligible(null));
        // Single-arg API stays strict (legacy).
        assertFalse(MobHeadbangFilter.isEligible(tamed));
        assertFalse(MobHeadbangFilter.isEligible(itrader));
        assertTrue(MobHeadbangFilter.isEligible(clean("PIG", 1.0)));
    }

    @Test
    void eligibilityRelaxationAllowsStandingTamedAndNamedVillagersIndependently() {
        assertTrue(MobHeadbangFilter.isEligible(standingTamed("WOLF", 1.0), ALLOW_BOTH));
        assertTrue(MobHeadbangFilter.isEligible(standingTamed("CAT", 1.0),
                new MobHeadbangFilter.EligibilityOptions(true, false)));
        assertTrue(MobHeadbangFilter.isEligible(namedVillager("VILLAGER", 1.0), ALLOW_BOTH));
        assertTrue(MobHeadbangFilter.isEligible(namedVillager("WANDERING_TRADER", 1.0),
                new MobHeadbangFilter.EligibilityOptions(false, true)));

        // The two relaxations are independent.
        assertFalse(MobHeadbangFilter.isEligible(namedVillager("VILLAGER", 1.0),
                new MobHeadbangFilter.EligibilityOptions(true, false)));
        assertFalse(MobHeadbangFilter.isEligible(standingTamed("WOLF", 1.0),
                new MobHeadbangFilter.EligibilityOptions(false, true)));
        assertFalse(MobHeadbangFilter.isEligible(standingTamed("WOLF", 1.0), STRICT));
        assertFalse(MobHeadbangFilter.isEligible(namedVillager("VILLAGER", 1.0), STRICT));
    }

    @Test
    void eligibilityAllowTrueStillExcludesEveryOtherAxis() {
        // Control: tamed + named together is eligible when both relaxations are on.
        MobCandidate relaxedClean = cand(UUID.randomUUID(), "VILLAGER", false, false, true, false,
                false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0);
        assertTrue(MobHeadbangFilter.isEligible(relaxedClean, ALLOW_BOTH));

        // Each variant: tamed+named true (relaxed) plus exactly one other disqualifier.
        List<MobCandidate> excluded = List.of(
                cand(UUID.randomUUID(), "VILLAGER", true, false, true, false, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // boss
                cand(UUID.randomUUID(), "VILLAGER", false, true, true, false, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // invulnerable
                cand(UUID.randomUUID(), "VILLAGER", false, false, false, false, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // no AI
                cand(UUID.randomUUID(), "VILLAGER", false, false, true, true, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // silent
                cand(UUID.randomUUID(), "VILLAGER", false, false, true, false, true, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // leashed
                cand(UUID.randomUUID(), "VILLAGER", false, false, true, false, false, true, false, false, true, false, true, Set.of(), Set.of(), 1.0), // inside vehicle
                cand(UUID.randomUUID(), "VILLAGER", false, false, true, false, false, false, true, false, true, false, true, Set.of(), Set.of(), 1.0), // passengers
                cand(UUID.randomUUID(), "VILLAGER", false, false, true, false, false, false, false, true, true, false, true, Set.of(), Set.of(), 1.0), // sleeping
                cand(UUID.randomUUID(), "WOLF", false, false, true, false, false, false, false, false, true, true, false, Set.of(), Set.of(), 1.0), // sitting tamed
                new MobCandidate(UUID.randomUUID(), "VILLAGER", false, false, true, false, true, false, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0), // dead
                new MobCandidate(UUID.randomUUID(), "VILLAGER", false, true, false, false, true, false, false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0) // invalid
        );
        for (MobCandidate c : excluded) {
            assertFalse(MobHeadbangFilter.isEligible(c, ALLOW_BOTH), c.entityTypeName() + " must stay excluded");
        }
        // Denied entity types stay denied even with relaxations on.
        for (String denied : List.of("PLAYER", "ENDER_DRAGON", "WITHER", "WARDEN", "ELDER_GUARDIAN", "ARMOR_STAND")) {
            MobCandidate c = cand(UUID.randomUUID(), denied, false, false, true, false,
                    false, false, false, false, true, false, true, Set.of(), Set.of(), 1.0);
            assertFalse(MobHeadbangFilter.isEligible(c, ALLOW_BOTH), denied);
        }
        // Sitting via the short constructor (tamed := sitting) also stays excluded.
        assertFalse(MobHeadbangFilter.isEligible(new MobCandidate(
                UUID.randomUUID(), "CAT", false, true, true, false, true, false,
                false, false, false, false, true, false, Set.of(), Set.of(), 1.0), ALLOW_BOTH));
    }

    @Test
    void eligibilityPdcAndTagVillagersStayExcludedEvenWhenAllowed() {
        for (String pdc : List.of("fugu-villager-bridge:npc", "citizens:npc", "fugu-mob-bridge:tier")) {
            MobCandidate c = cand(UUID.randomUUID(), "VILLAGER", false, false, true, false,
                    false, false, false, false, false, false, true, Set.of(pdc), Set.of(), 1.0);
            assertFalse(MobHeadbangFilter.isEligible(c, ALLOW_BOTH), pdc);
        }
        for (String tag : List.of("trader", "shop_npc", "raid_wave_1")) {
            MobCandidate c = cand(UUID.randomUUID(), "WANDERING_TRADER", false, false, true, false,
                    false, false, false, false, false, false, true, Set.of(), Set.of(tag), 1.0);
            assertFalse(MobHeadbangFilter.isEligible(c, ALLOW_BOTH), tag);
        }
        // PDC/tagged tamed pets likewise stay excluded when pets are allowed.
        MobCandidate taggedPet = cand(UUID.randomUUID(), "WOLF", false, false, true, false,
                false, false, false, false, true, false, false, Set.of(), Set.of("fugu_rpg_pet"), 1.0);
        assertFalse(MobHeadbangFilter.isEligible(taggedPet, ALLOW_BOTH));
    }

    @Test
    void wanderingTraderCleanNamedViaServiceMappingIsAllowedOnlyWithOption() {
        org.bukkit.persistence.PersistentDataContainer emptyPdc =
                (org.bukkit.persistence.PersistentDataContainer) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[]{org.bukkit.persistence.PersistentDataContainer.class},
                        (p, m, a) -> "getKeys".equals(m.getName()) ? Set.of() : null
                );
        UUID traderId = UUID.randomUUID();
        org.bukkit.entity.WanderingTrader trader = (org.bukkit.entity.WanderingTrader) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.entity.WanderingTrader.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> traderId;
                    case "getType" -> org.bukkit.entity.EntityType.WANDERING_TRADER;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "hasAI" -> true;
                    case "customName" -> net.kyori.adventure.text.Component.text("Travelling Trader");
                    case "getPassengers" -> List.of();
                    case "getPersistentDataContainer" -> emptyPdc;
                    case "getScoreboardTags" -> Set.of();
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );
        MobCandidate mapped = MobHeadbangService.toCandidate(trader, 4.0);
        assertEquals("WANDERING_TRADER", mapped.entityTypeName());
        assertTrue(mapped.villagerOrTraderWithCustomName());
        assertFalse(mapped.tamed());
        assertFalse(MobHeadbangFilter.isEligible(mapped), "strict default must exclude named trader");
        assertTrue(MobHeadbangFilter.isEligible(mapped, ALLOW_BOTH));
        assertTrue(MobHeadbangFilter.isEligible(mapped,
                new MobHeadbangFilter.EligibilityOptions(false, true)));
        assertFalse(MobHeadbangFilter.isEligible(mapped,
                new MobHeadbangFilter.EligibilityOptions(true, false)));
    }

    @Test
    void isGroupEnabledNullEmptyAndClassifiedCases() {
        MobHeadbangFilter.MobCandidate pig = clean("PIG", 1.0);
        assertFalse(MobHeadbangFilter.isGroupEnabled(null, null));
        assertFalse(MobHeadbangFilter.isGroupEnabled(null, Set.of(MobHeadbangChoreography.MobGroup.QUAD)));
        assertTrue(MobHeadbangFilter.isGroupEnabled(pig, null), "null groups = all enabled");
        assertFalse(MobHeadbangFilter.isGroupEnabled(pig, Set.of()), "empty = all excluded (fail-closed)");
        assertTrue(MobHeadbangFilter.isGroupEnabled(pig, Set.of(MobHeadbangChoreography.MobGroup.QUAD)));
        assertFalse(MobHeadbangFilter.isGroupEnabled(pig, Set.of(MobHeadbangChoreography.MobGroup.HUMANOID)));
        assertFalse(MobHeadbangFilter.isGroupEnabled(clean("ZOMBIE", 1.0),
                Set.of(MobHeadbangChoreography.MobGroup.QUAD)));
        // Unknown types classify as DEFAULT.
        assertTrue(MobHeadbangFilter.isGroupEnabled(clean("CREEPER", 1.0),
                Set.of(MobHeadbangChoreography.MobGroup.DEFAULT)));
        assertFalse(MobHeadbangFilter.isGroupEnabled(clean("CREEPER", 1.0),
                Set.of(MobHeadbangChoreography.MobGroup.QUAD)));
        // Null entity type name classifies as DEFAULT too.
        MobHeadbangFilter.MobCandidate noType = cand(UUID.randomUUID(), null, false, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), 1.0);
        assertTrue(MobHeadbangFilter.isGroupEnabled(noType,
                Set.of(MobHeadbangChoreography.MobGroup.DEFAULT)));
        assertFalse(MobHeadbangFilter.isGroupEnabled(noType,
                Set.of(MobHeadbangChoreography.MobGroup.QUAD)));
    }

    @Test
    void selectForTickGroupGateAndNullEmptyContracts() {
        MobHeadbangFilter.MobCandidate pig = clean("PIG", 1.0);
        MobHeadbangFilter.MobCandidate zombie = clean("ZOMBIE", 2.0);
        MobHeadbangFilter.MobCandidate spider = clean("SPIDER", 3.0);
        List<SessionCandidates> sessions = List.of(new SessionCandidates("s1", List.of(pig, zombie, spider)));

        Map<String, List<UUID>> quadOnly = MobHeadbangFilter.selectForTick(
                sessions, 32, 64, 256, STRICT, Set.of(MobHeadbangChoreography.MobGroup.QUAD));
        assertEquals(List.of(pig.entityId()), quadOnly.get("s1"));

        Map<String, List<UUID>> all = MobHeadbangFilter.selectForTick(
                sessions, 32, 64, 256, STRICT, null);
        assertEquals(3, all.get("s1").size(), "null enabledGroups enables all groups");

        Map<String, List<UUID>> none = MobHeadbangFilter.selectForTick(
                sessions, 32, 64, 256, STRICT, Set.of());
        assertTrue(none.isEmpty(), "empty enabledGroups excludes every candidate");

        // Null options in selectForTick normalize to strict DEFAULT.
        MobHeadbangFilter.MobCandidate tamed = standingTamed("WOLF", 1.0);
        Map<String, List<UUID>> strictNull = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(tamed))), 32, 64, 256, null, null);
        assertTrue(strictNull.isEmpty(), "null options must behave as strict DEFAULT");
        Map<String, List<UUID>> relaxed = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(tamed))), 32, 64, 256, ALLOW_BOTH, null);
        assertEquals(List.of(tamed.entityId()), relaxed.get("s1"));
    }

    @Test
    void selectForTickGroupExcludedCandidatesConsumeScanBudget() {
        // scanCap=2: zombie (excluded group) is scanned first and counts, then pig; pig2 never scanned.
        MobHeadbangFilter.MobCandidate zombie = clean("ZOMBIE", 1.0);
        MobHeadbangFilter.MobCandidate pig = clean("PIG", 2.0);
        MobHeadbangFilter.MobCandidate pig2 = clean("PIG", 3.0);
        Map<String, List<UUID>> res = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(zombie, pig, pig2))),
                32, 64, 2, STRICT, Set.of(MobHeadbangChoreography.MobGroup.QUAD));
        assertEquals(List.of(pig.entityId()), res.get("s1"),
                "group-excluded zombie must consume scan budget (pig2 stays unscanned)");

        // Relaxed candidates likewise consume the scan budget.
        MobHeadbangFilter.MobCandidate tamed = standingTamed("WOLF", 1.0);
        MobHeadbangFilter.MobCandidate pig3 = clean("PIG", 2.0);
        Map<String, List<UUID>> relaxedFirst = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(tamed, pig3))),
                32, 64, 1, ALLOW_BOTH, null);
        assertEquals(List.of(tamed.entityId()), relaxedFirst.get("s1"));
        Map<String, List<UUID>> strictFirst = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(tamed, pig3))),
                32, 64, 1, STRICT, null);
        assertTrue(strictFirst.isEmpty(), "scanCap=1: tamed excluded, pig unscanned");
    }

    @Test
    void selectForTickLegacyOverloadsStayStrictAndEnableAllGroups() {
        MobHeadbangFilter.MobCandidate tamed = standingTamed("WOLF", 1.0);
        MobHeadbangFilter.MobCandidate named = namedVillager("VILLAGER", 2.0);
        MobHeadbangFilter.MobCandidate creeper = clean("CREEPER", 3.0); // DEFAULT group
        MobHeadbangFilter.MobCandidate warden = clean("WARDEN", 4.0); // denied type
        List<SessionCandidates> sessions = List.of(
                new SessionCandidates("s1", List.of(tamed, named, creeper, warden)));

        Map<String, List<UUID>> threeArg = MobHeadbangFilter.selectForTick(sessions, 32, 64);
        assertEquals(List.of(creeper.entityId()), threeArg.get("s1"),
                "legacy 3-arg: strict + all groups enabled");

        Map<String, List<UUID>> fourArg = MobHeadbangFilter.selectForTick(sessions, 32, 64, 256);
        assertEquals(List.of(creeper.entityId()), fourArg.get("s1"),
                "legacy 4-arg: strict + all groups enabled");
    }

    @Test
    void selectForTickDistanceTiesKeepInputOrder() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000003");
        UUID third = UUID.fromString("00000000-0000-0000-0000-000000000002");
        MobHeadbangFilter.MobCandidate a = cand(first, "PIG", false, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), 5.0);
        MobHeadbangFilter.MobCandidate b = cand(second, "PIG", false, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), 5.0);
        MobHeadbangFilter.MobCandidate c = cand(third, "PIG", false, false, true, false,
                false, false, false, false, false, false, false, Set.of(), Set.of(), 5.0);
        Map<String, List<UUID>> res = MobHeadbangFilter.selectForTick(
                List.of(new SessionCandidates("s1", List.of(a, b, c))), 32, 64, 256, STRICT, null);
        assertEquals(List.of(first, second, third), res.get("s1"),
                "equal distances must keep input order (stable sort)");
    }
}
