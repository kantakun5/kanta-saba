package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.ElementSystem.ReactionType;
import dev.fugu.combat.core.ElementType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

final class PetTargetGuardTest {
    @Test
    void protectsTamedPetsAndRejectsWildOnes() {
        Wolf tamedWolf = tameable(Wolf.class, true);
        Wolf wildWolf = tameable(Wolf.class, false);
        Cat tamedCat = tameable(Cat.class, true);
        Cat wildCat = tameable(Cat.class, false);
        Parrot tamedParrot = tameable(Parrot.class, true);
        Parrot wildParrot = tameable(Parrot.class, false);

        assertTrue(PetTargetGuard.isProtectedPet(tamedWolf));
        assertFalse(PetTargetGuard.isProtectedPet(wildWolf));
        assertTrue(PetTargetGuard.isProtectedPet(tamedCat));
        assertFalse(PetTargetGuard.isProtectedPet(wildCat));
        assertTrue(PetTargetGuard.isProtectedPet(tamedParrot));
        assertFalse(PetTargetGuard.isProtectedPet(wildParrot));
    }

    @Test
    void protectsTrustedFoxesAndRejectsWildFoxes() {
        OfflinePlayer owner = offlinePlayer(UUID.randomUUID());
        Fox firstTrusted = fox(owner, null);
        Fox secondTrusted = fox(null, owner);
        Fox wildFox = fox(null, null);

        assertTrue(PetTargetGuard.isProtectedPet(firstTrusted));
        assertTrue(PetTargetGuard.isProtectedPet(secondTrusted));
        assertFalse(PetTargetGuard.isProtectedPet(wildFox));
    }

    @Test
    void protectsContractedAllaysAndAxolotlsViaPdcAndRejectsUncontracted() {
        String ownerId = UUID.randomUUID().toString();
        Allay contractedAllay = living(Allay.class, Map.of("fuguplayerux:pet_owner", ownerId));
        Allay uncontractedAllay = living(Allay.class, Map.of());
        Allay blankContractAllay = living(Allay.class, Map.of("fuguplayerux:pet_owner", "   "));

        Axolotl contractedAxolotl = living(Axolotl.class, Map.of("fuguplayerux:pet_owner", ownerId));
        Axolotl uncontractedAxolotl = living(Axolotl.class, Map.of());

        assertTrue(PetTargetGuard.isProtectedPet(contractedAllay));
        assertFalse(PetTargetGuard.isProtectedPet(uncontractedAllay));
        assertFalse(PetTargetGuard.isProtectedPet(blankContractAllay));
        assertTrue(PetTargetGuard.isProtectedPet(contractedAxolotl));
        assertFalse(PetTargetGuard.isProtectedPet(uncontractedAxolotl));
    }

    @Test
    void handlesNullAndNonPetLivingEntitiesSafely() {
        assertFalse(PetTargetGuard.isProtectedPet(null));
        assertFalse(PetTargetGuard.isProtectedPet(living(Zombie.class, Map.of())));
        LivingEntity nullPdcEntity = livingWithNullPdc(LivingEntity.class);
        assertFalse(PetTargetGuard.isProtectedPet(nullPdcEntity));
    }

    @Test
    void skillServiceIsHostileTargetRejectsProtectedPetsAndAcceptsHostiles() {
        SkillService skills = new SkillService(null, null, null, null, null, null, null, null);
        Player caster = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.randomUUID();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });

        String ownerId = UUID.randomUUID().toString();
        OfflinePlayer trusted = offlinePlayer(UUID.randomUUID());

        assertFalse(skills.isHostileTarget(caster, tameable(Wolf.class, true)));
        assertFalse(skills.isHostileTarget(caster, tameable(Cat.class, true)));
        assertFalse(skills.isHostileTarget(caster, tameable(Parrot.class, true)));
        assertFalse(skills.isHostileTarget(caster, fox(trusted, null)));
        assertFalse(skills.isHostileTarget(caster, fox(null, trusted)));
        assertFalse(skills.isHostileTarget(caster, living(Allay.class, Map.of("fuguplayerux:pet_owner", ownerId))));
        assertFalse(skills.isHostileTarget(caster, living(Axolotl.class, Map.of("fuguplayerux:pet_owner", ownerId))));

        assertTrue(skills.isHostileTarget(caster, living(Zombie.class, Map.of())));
        assertTrue(skills.isHostileTarget(caster, tameable(Wolf.class, false)));
        assertTrue(skills.isHostileTarget(caster, fox(null, null)));
        assertTrue(skills.isHostileTarget(caster, living(Allay.class, Map.of())));
        assertTrue(skills.isHostileTarget(caster, living(Axolotl.class, Map.of())));
    }

    @Test
    void elementalReactionSplashSkipsProtectedPetsAndNeverIgnitesThem() {
        List<LivingEntity> nearby = new ArrayList<>();
        World world = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getNearbyEntities" -> new ArrayList<>(nearby);
                    default -> null;
                });

        Location originLoc = new Location(world, 0.0, 64.0, 0.0);
        TrackedMob originMob = trackedMob(Zombie.class, world, originLoc, Map.of(), null, false);
        TrackedMob nearbyZombie = trackedMob(Zombie.class, world, originLoc, Map.of(), null, false);
        TrackedMob tamedWolf = trackedMob(Wolf.class, world, originLoc, Map.of(), null, true);
        TrackedMob trustedFox = trackedFox(world, originLoc, offlinePlayer(UUID.randomUUID()), null);
        String ownerId = UUID.randomUUID().toString();
        TrackedMob contractedAllay =
                trackedMob(Allay.class, world, originLoc, Map.of("fuguplayerux:pet_owner", ownerId), null, false);
        TrackedMob contractedAxolotl =
                trackedMob(Axolotl.class, world, originLoc, Map.of("fuguplayerux:pet_owner", ownerId), null, false);

        nearby.add(originMob.entity);
        nearby.add(nearbyZombie.entity);
        nearby.add(tamedWolf.entity);
        nearby.add(trustedFox.entity);
        nearby.add(contractedAllay.entity);
        nearby.add(contractedAxolotl.entity);

        ElementalReactionService reactions = new ElementalReactionService();
        List<UUID> splashed = new ArrayList<>();

        // Trigger BURN_SPREAD (FIRE + NATURE) to test both splash damage callback and fireTicks ignition.
        assertNull(reactions.recordHit(null, originMob.entity, ElementType.FIRE, 20.0, 0.0, 0.0, null));
        var outcome = reactions.recordHit(
                null,
                originMob.entity,
                ElementType.NATURE,
                20.0,
                0.0,
                0.0,
                (target, dmg) -> {
                    splashed.add(target.getUniqueId());
                    return true;
                });

        assertNotNull(outcome);
        assertEquals(ReactionType.BURN_SPREAD, outcome.type());
        assertEquals(List.of(nearbyZombie.id), splashed);
        assertTrue(nearbyZombie.fireTicks.get() >= 60);
        assertEquals(0, tamedWolf.fireTicks.get());
        assertEquals(0, trustedFox.fireTicks.get());
        assertEquals(0, contractedAllay.fireTicks.get());
        assertEquals(0, contractedAxolotl.fireTicks.get());

        // Direct hit on a protected pet must also never trigger elemental reactions or ignite it.
        assertNull(reactions.recordHit(null, contractedAllay.entity, ElementType.FIRE, 20.0, 0.0, 0.0, null));
        assertNull(reactions.recordHit(null, contractedAllay.entity, ElementType.LIGHTNING, 20.0, 0.0, 0.0, null));
    }

    @Test
    void necroMinionGuardProtectsAllPetTypes() {
        OfflinePlayer trusted = offlinePlayer(UUID.randomUUID());
        String ownerId = UUID.randomUUID().toString();

        assertTrue(NecroMinionManager.isProtectedMinionTarget(tameable(Wolf.class, true), false, false));
        assertTrue(NecroMinionManager.isProtectedMinionTarget(fox(trusted, null), false, false));
        assertTrue(NecroMinionManager.isProtectedMinionTarget(
                living(Allay.class, Map.of("fuguplayerux:pet_owner", ownerId)), false, false));
        assertTrue(NecroMinionManager.isProtectedMinionTarget(
                living(Axolotl.class, Map.of("fuguplayerux:pet_owner", ownerId)), false, false));
        assertFalse(NecroMinionManager.isProtectedMinionTarget(living(Zombie.class, Map.of()), false, false));
    }

    private static OfflinePlayer offlinePlayer(UUID id) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[] {OfflinePlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static <T extends LivingEntity> T tameable(Class<T> type, boolean tamed) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = pdc(Map.of());
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isTamed" -> tamed;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> pdc;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                }));
    }

    private static Fox fox(OfflinePlayer first, OfflinePlayer second) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = pdc(Map.of());
        return (Fox) Proxy.newProxyInstance(
                Fox.class.getClassLoader(),
                new Class<?>[] {Fox.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getFirstTrustedPlayer" -> first;
                    case "getSecondTrustedPlayer" -> second;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> pdc;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static <T extends LivingEntity> T living(Class<T> type, Map<String, String> pdcStrings) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = pdc(pdcStrings);
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> pdc;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                }));
    }

    private static <T extends LivingEntity> T livingWithNullPdc(Class<T> type) {
        UUID id = UUID.randomUUID();
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> null;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                }));
    }

    private record TrackedMob(UUID id, LivingEntity entity, AtomicInteger fireTicks) {}

    private static <T extends LivingEntity> TrackedMob trackedMob(
            Class<T> type,
            World world,
            Location loc,
            Map<String, String> pdcStrings,
            OfflinePlayer ignored,
            boolean tamed) {
        UUID id = UUID.randomUUID();
        AtomicInteger fireTicks = new AtomicInteger(0);
        PersistentDataContainer pdc = pdc(pdcStrings);
        LivingEntity entity = (LivingEntity) Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isTamed" -> tamed;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc.clone();
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> pdc;
                    case "getFireTicks" -> fireTicks.get();
                    case "setFireTicks" -> {
                        fireTicks.set((Integer) args[0]);
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
        return new TrackedMob(id, entity, fireTicks);
    }

    private static TrackedMob trackedFox(
            World world, Location loc, OfflinePlayer first, OfflinePlayer second) {
        UUID id = UUID.randomUUID();
        AtomicInteger fireTicks = new AtomicInteger(0);
        PersistentDataContainer pdc = pdc(Map.of());
        LivingEntity entity = (LivingEntity) Proxy.newProxyInstance(
                Fox.class.getClassLoader(),
                new Class<?>[] {Fox.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getFirstTrustedPlayer" -> first;
                    case "getSecondTrustedPlayer" -> second;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc.clone();
                    case "getScoreboardTags" -> Set.of();
                    case "getPersistentDataContainer" -> pdc;
                    case "getFireTicks" -> fireTicks.get();
                    case "setFireTicks" -> {
                        fireTicks.set((Integer) args[0]);
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
        return new TrackedMob(id, entity, fireTicks);
    }

    private static PersistentDataContainer pdc(Map<String, String> values) {
        Map<String, String> backing = new HashMap<>(values);
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    if ("get".equals(method.getName())
                            && args != null
                            && args.length == 2
                            && args[0] instanceof NamespacedKey key
                            && PersistentDataType.STRING.equals(args[1])) {
                        return backing.get(key.toString());
                    }
                    if ("has".equals(method.getName())
                            && args != null
                            && args.length >= 1
                            && args[0] instanceof NamespacedKey key) {
                        return backing.containsKey(key.toString());
                    }
                    return null;
                });
    }
}
