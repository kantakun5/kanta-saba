package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PetBackAccessoryTest {
    @Test
    void carrierStyleMappingAndMiniScalesCoverAllSevenSpecies() {
        assertEquals("BONESY_CRATE", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.WOLF));
        assertEquals("AQUARIUM_TANK", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.AXOLOTL));
        assertEquals("AQUARIUM_TANK", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.TROPICAL_FISH));
        assertEquals("WOVEN_BASKET", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.CAT));
        assertEquals("WOVEN_BASKET", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.FOX));
        assertEquals("PERCH_CAGE", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.PARROT));
        assertEquals("FAIRY_LANTERN", PetBackpackCarrierBuilder.carrierStyleFor(EntityType.ALLAY));

        assertTrue(PetBackpackCarrierBuilder.isAquariumStyle(EntityType.AXOLOTL));
        assertTrue(PetBackpackCarrierBuilder.isAquariumStyle(EntityType.TROPICAL_FISH));
        assertFalse(PetBackpackCarrierBuilder.isAquariumStyle(EntityType.WOLF));

        assertEquals(0.52, PetVisualService.backpackMiniScale(EntityType.WOLF), 1.0e-9);
        assertEquals(0.56, PetVisualService.backpackMiniScale(EntityType.CAT), 1.0e-9);
        assertEquals(0.56, PetVisualService.backpackMiniScale(EntityType.FOX), 1.0e-9);
        assertEquals(0.62, PetVisualService.backpackMiniScale(EntityType.AXOLOTL), 1.0e-9);
        assertEquals(0.75, PetVisualService.backpackMiniScale(EntityType.PARROT), 1.0e-9);
        assertEquals(0.75, PetVisualService.backpackMiniScale(EntityType.ALLAY), 1.0e-9);
        assertEquals(0.80, PetVisualService.backpackMiniScale(EntityType.TROPICAL_FISH), 1.0e-9);

        assertEquals(1.0, PetVisualService.resolveRestoredScale(null), 1.0e-9);
        assertEquals(1.0, PetVisualService.resolveRestoredScale(0.0), 1.0e-9);
        assertEquals(1.0, PetVisualService.resolveRestoredScale(-0.5), 1.0e-9);
        assertEquals(1.0, PetVisualService.resolveRestoredScale(Double.NaN), 1.0e-9);
        assertEquals(1.25, PetVisualService.resolveRestoredScale(1.25), 1.0e-9);
    }

    @Test
    void speciesPalettesAndHelmetColorsResolveAccurately() {
        assertEquals(0x4AEDD9, PetVisualService.helmetRgbForMaterial(Material.DIAMOND_HELMET, null));
        assertEquals(0xF5D04E, PetVisualService.helmetRgbForMaterial(Material.GOLDEN_HELMET, null));
        assertEquals(0xD8D8D8, PetVisualService.helmetRgbForMaterial(Material.IRON_HELMET, null));
        assertEquals(0x4C444C, PetVisualService.helmetRgbForMaterial(Material.NETHERITE_HELMET, null));
        assertEquals(0x123456, PetVisualService.helmetRgbForMaterial(Material.LEATHER_HELMET, 0x123456));

        var wolfWoods = PetVisualService.paletteForWolfVariant("minecraft:woods", 0xFF0000);
        assertEquals(0x7A5739, wolfWoods.primaryColor());
        assertEquals(0xFF0000, wolfWoods.accentColor());
        assertEquals("minecraft:woods", wolfWoods.variantKey());

        var catCalico = PetVisualService.paletteForCatVariant("minecraft:calico", 0x00FF00);
        assertEquals(0xF2EDE4, catCalico.primaryColor());
        assertEquals(0xD17B30, catCalico.secondaryColor());
        assertEquals(0x00FF00, catCalico.accentColor());

        var snowFox = PetVisualService.paletteForFox(Fox.Type.SNOW);
        assertEquals(0xF3F7FA, snowFox.primaryColor());
        assertEquals("SNOW", snowFox.variantKey());

        var axoLucy = PetVisualService.paletteForAxolotl(Axolotl.Variant.LUCY);
        assertEquals(0xF6A6C1, axoLucy.primaryColor());
        assertEquals("LUCY", axoLucy.variantKey());

        var fish = PetVisualService.paletteForTropicalFish(0xD87F33, 0xFFFFFF, "STRIPEY");
        assertEquals(0xD87F33, fish.primaryColor());
        assertEquals(0xFFFFFF, fish.secondaryColor());
        assertEquals("STRIPEY", fish.variantKey());

        var parrot = PetVisualService.paletteForParrot(Parrot.Variant.CYAN);
        assertEquals(0x3EC4CF, parrot.primaryColor());
        assertEquals("CYAN", parrot.variantKey());

        var allay = PetVisualService.paletteForAllay();
        assertEquals(0x5EE8FF, allay.primaryColor());
    }

    @Test
    void tropicalFishAppearanceSnapshotRoundTripsThroughRegistryStore(@TempDir Path tempDir) {
        Map<String, String> state = new HashMap<>();
        state.put("body", "ORANGE");
        state.put("patternColor", "WHITE");
        state.put("pattern", "STRIPEY");
        TropicalFish fish = (TropicalFish) Proxy.newProxyInstance(
                TropicalFish.class.getClassLoader(),
                new Class<?>[] {TropicalFish.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBodyColor" -> DyeColor.valueOf(state.get("body"));
                    case "getPatternColor" -> DyeColor.valueOf(state.get("patternColor"));
                    case "getPattern" -> TropicalFish.Pattern.valueOf(state.get("pattern"));
                    case "setBodyColor" -> { state.put("body", ((DyeColor) args[0]).name()); yield null; }
                    case "setPatternColor" -> { state.put("patternColor", ((DyeColor) args[0]).name()); yield null; }
                    case "setPattern" -> { state.put("pattern", ((TropicalFish.Pattern) args[0]).name()); yield null; }
                    default -> defaultReturn(method.getReturnType());
                });

        Map<String, String> captured = PetRecord.captureAppearance(fish);
        assertEquals("ORANGE", captured.get("fishBodyColor"));
        assertEquals("WHITE", captured.get("fishPatternColor"));
        assertEquals("STRIPEY", captured.get("fishPattern"));

        Path storePath = tempDir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(storePath);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(
                petId, ownerId, EntityType.TROPICAL_FISH, "ニモ", "world", 10, 64, 10, 3.0, 3.0, captured);
        store.putPet(record);
        store.saveSync();

        PetRegistryStore reloaded = new PetRegistryStore(storePath);
        PetRecord restored = reloaded.getPet(petId);
        assertNotNull(restored);
        assertEquals(EntityType.TROPICAL_FISH, restored.species());

        state.put("body", "BLACK");
        state.put("patternColor", "RED");
        state.put("pattern", "KOB");
        PetRecord.applyAppearance(fish, restored.appearance());
        assertEquals("ORANGE", state.get("body"));
        assertEquals("WHITE", state.get("patternColor"));
        assertEquals("STRIPEY", state.get("pattern"));
    }

    @Test
    @SuppressWarnings("removal")
    void backpackSafeProtectionAndOrphanScaleRecoveryWorkEndToEnd(@TempDir Path tempDir) {
        PetGearKeys keys = new PetGearKeys("fuguplayerux");
        PetGearSettings gearSettings = PetGearSettings.defaults();
        PetRpgSettings rpgSettings = PetRpgSettings.defaults();
        PetGearStore gearStore = new PetGearStore(null, keys);
        PetRegistryStore registryStore = new PetRegistryStore(tempDir.resolve("pets.yml"));
        Map<UUID, Double> scales = new HashMap<>();
        PetVisualService.RuntimeBridge testBridge = new PetVisualService.RuntimeBridge() {
            @Override
            public Double getBaseScale(LivingEntity entity) {
                return scales.getOrDefault(entity.getUniqueId(), 1.0d);
            }

            @Override
            public void setBaseScale(LivingEntity entity, double value) {
                scales.put(entity.getUniqueId(), value);
            }

            @Override
            public Entity entity(UUID id) {
                return null;
            }

            @Override
            public Player player(UUID id) {
                return null;
            }

            @Override
            public World world(UUID id) {
                return null;
            }

            @Override
            public List<Display> spawnCarrier(
                    World world,
                    Location anchor,
                    UUID petId,
                    EntityType species,
                    PetGearKeys k,
                    Consumer<Display> preRegister) {
                return List.of();
            }
        };
        PetVisualService visualService = new PetVisualService(
                null, rpgSettings, keys, gearStore, registryStore, testBridge);
        PetRpgService rpgService = new PetRpgService(
                null, gearSettings, rpgSettings, keys, gearStore, registryStore, visualService);
        PetGearListener gearListener = new PetGearListener(
                null, gearSettings, gearStore, null, new PetGearTexts(gearSettings), keys, rpgService, null, null);

        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        PersistentDataContainer pdc = pdcProxy(pdcMap);

        boolean[] gravity = {false};
        boolean[] collidable = {false};
        boolean[] silent = {true};
        boolean[] aware = {false};
        boolean[] sitting = {true};
        int[] air = {10};

        // Simulate an orphaned backpacked Wolf after server restart/crash
        pdcMap.put(keys.backpackPet, (byte) 1);
        pdcMap.put(keys.backpackBaseScale, 1.25d);
        scales.put(petId, 0.52d);

        Wolf orphanWolf = (Wolf) Proxy.newProxyInstance(
                Wolf.class.getClassLoader(),
                new Class<?>[] {Wolf.class, Sittable.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> petId;
                    case "getType" -> EntityType.WOLF;
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getPersistentDataContainer" -> pdc;
                    case "setGravity" -> { gravity[0] = (boolean) a[0]; yield null; }
                    case "setCollidable" -> { collidable[0] = (boolean) a[0]; yield null; }
                    case "setSilent" -> { silent[0] = (boolean) a[0]; yield null; }
                    case "setAware" -> { aware[0] = (boolean) a[0]; yield null; }
                    case "setSitting" -> { sitting[0] = (boolean) a[0]; yield null; }
                    case "isSitting" -> sitting[0];
                    case "getRemainingAir" -> air[0];
                    case "setRemainingAir" -> { air[0] = (int) a[0]; yield null; }
                    case "getMaximumAir" -> 300;
                    default -> defaultReturn(m.getReturnType());
                });

        assertTrue(visualService.isInBackpack(orphanWolf));

        // Damage protection cancels ALL causes while in backpack
        DamageSource src = (DamageSource) Proxy.newProxyInstance(
                DamageSource.class.getClassLoader(),
                new Class<?>[] {DamageSource.class},
                (p, m, a) -> defaultReturn(m.getReturnType()));
        for (EntityDamageEvent.DamageCause cause : List.of(
                EntityDamageEvent.DamageCause.SUFFOCATION,
                EntityDamageEvent.DamageCause.FALL,
                EntityDamageEvent.DamageCause.FIRE,
                EntityDamageEvent.DamageCause.DRYOUT,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                EntityDamageEvent.DamageCause.ENTITY_EXPLOSION,
                EntityDamageEvent.DamageCause.VOID)) {
            EntityDamageEvent rpgEvent = new EntityDamageEvent(orphanWolf, cause, src, 6.0d);
            rpgService.onBackpackPetDamage(rpgEvent);
            assertTrue(rpgEvent.isCancelled(), "RPG service must cancel " + cause);

            EntityDamageEvent gearEvent = new EntityDamageEvent(orphanWolf, cause, src, 6.0d);
            gearListener.onDamaged(gearEvent);
            assertTrue(gearEvent.isCancelled(), "Gear listener must cancel " + cause);
        }

        // Orphan recovery restores saved base scale (1.25), physics, sitting, and clears PDC
        PetRecord rec = PetRecord.createNew(
                petId, ownerId, EntityType.WOLF, "ポチ", "world", 0, 64, 0, 20, 20, Map.of());
        rec.setBackpack(true);
        rec.setSitting(true);
        registryStore.putPet(rec);

        visualService.recoverOrphanedBackpack(orphanWolf);
        assertFalse(visualService.isInBackpack(orphanWolf));
        assertFalse(pdcMap.containsKey(keys.backpackPet));
        assertFalse(pdcMap.containsKey(keys.backpackBaseScale));
        assertEquals(1.25d, scales.get(petId), 1.0e-9);
        assertTrue(gravity[0]);
        assertTrue(collidable[0]);
        assertFalse(silent[0]);
        assertTrue(aware[0]);
        assertFalse(sitting[0]);
        assertFalse(rec.backpack());
        assertFalse(rec.sitting());

        // Also verify orphaned TropicalFish recovery restores default scale 1.0 and maximum air
        UUID fishId = UUID.randomUUID();
        Map<NamespacedKey, Object> fishPdcMap = new HashMap<>();
        fishPdcMap.put(keys.backpackPet, (byte) 1);
        PersistentDataContainer fishPdc = pdcProxy(fishPdcMap);
        scales.put(fishId, 0.80d);
        int[] fishAir = {25};
        TropicalFish orphanFish = (TropicalFish) Proxy.newProxyInstance(
                TropicalFish.class.getClassLoader(),
                new Class<?>[] {TropicalFish.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> fishId;
                    case "getType" -> EntityType.TROPICAL_FISH;
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getPersistentDataContainer" -> fishPdc;
                    case "getRemainingAir" -> fishAir[0];
                    case "setRemainingAir" -> { fishAir[0] = (int) a[0]; yield null; }
                    case "getMaximumAir" -> 300;
                    default -> defaultReturn(m.getReturnType());
                });
        visualService.recoverOrphanedBackpack(orphanFish);
        assertFalse(visualService.isInBackpack(orphanFish));
        assertEquals(1.0d, scales.get(fishId), 1.0e-9);
        assertEquals(300, fishAir[0]);
    }

    @Test
    void orphanBackpackRecoveryDoesNothingWhileLedgerBlocked(@TempDir Path tempDir)
            throws Exception {
        // P3: 遮断/保留時はPDCを消さず何もしない（write-blocked判定をPDC削除より前へ）。
        PetGearKeys keys = new PetGearKeys("fuguplayerux");
        Path storePath = tempDir.resolve("pets.yml");
        Files.writeString(storePath, "pets:\n  bad: [unclosed\n", StandardCharsets.UTF_8);
        PetRegistryStore registryStore = new PetRegistryStore(storePath);
        assertTrue(registryStore.isWriteBlocked());
        PetVisualService visualService = new PetVisualService(
                null, PetRpgSettings.defaults(), keys, new PetGearStore(null, keys), registryStore);

        UUID petId = UUID.randomUUID();
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(keys.backpackPet, (byte) 1);
        pdcMap.put(keys.backpackBaseScale, 1.25d);
        PersistentDataContainer pdc = pdcProxy(pdcMap);
        Wolf orphanWolf = (Wolf) Proxy.newProxyInstance(
                Wolf.class.getClassLoader(),
                new Class<?>[] {Wolf.class, Sittable.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> petId;
                    case "getType" -> EntityType.WOLF;
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultReturn(m.getReturnType());
                });
        visualService.recoverOrphanedBackpack(orphanWolf);
        assertTrue(pdcMap.containsKey(keys.backpackPet), "blocked recovery must keep PDC keys");
        assertTrue(pdcMap.containsKey(keys.backpackBaseScale));
    }

    @Test
    void orphanBackpackRecoveryDoesNothingWhenJournalMissing(@TempDir Path tempDir) throws Exception {
        // §8.1/§8.7-2 startup gate: an existing ledger without its operation journal is
        // opsDegraded, so the visual backpack recovery must not touch entity PDC either
        // (PDC must never diverge from a blocked ledger).
        PetGearKeys keys = new PetGearKeys("fuguplayerux");
        Path storePath = tempDir.resolve("pets.yml");
        PetRegistryStore seed = new PetRegistryStore(storePath);
        seed.saveSyncWithResult();
        Files.delete(tempDir.resolve("pet-ops.tsv"));
        PetRegistryStore registryStore = new PetRegistryStore(storePath);
        assertTrue(registryStore.isWriteBlocked(), "missing journal over an existing ledger must block");
        assertFalse(registryStore.saveSyncWithResult(), "result alias must report the refusal");
        PetVisualService visualService = new PetVisualService(
                null, PetRpgSettings.defaults(), keys, new PetGearStore(null, keys), registryStore);

        UUID petId = UUID.randomUUID();
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(keys.backpackPet, (byte) 1);
        pdcMap.put(keys.backpackBaseScale, 1.25d);
        PersistentDataContainer pdc = pdcProxy(pdcMap);
        Wolf orphanWolf = (Wolf) Proxy.newProxyInstance(
                Wolf.class.getClassLoader(),
                new Class<?>[] {Wolf.class, Sittable.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> petId;
                    case "getType" -> EntityType.WOLF;
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultReturn(m.getReturnType());
                });
        visualService.recoverOrphanedBackpack(orphanWolf);
        assertTrue(pdcMap.containsKey(keys.backpackPet), "degraded recovery must keep PDC keys");
        assertTrue(pdcMap.containsKey(keys.backpackBaseScale));
    }

    @Test
    void spawningGuardProtectsDisplaysAndTransitionVsUnloadRemoveHandledCleanly(@TempDir Path tempDir) {
        PetGearKeys keys = new PetGearKeys("fuguplayerux");
        PetGearSettings gearSettings = PetGearSettings.defaults();
        PetRpgSettings rpgSettings = PetRpgSettings.defaults();
        PetGearStore gearStore = new PetGearStore(null, keys);
        PetRegistryStore registryStore = new PetRegistryStore(tempDir.resolve("pets.yml"));

        Map<UUID, Double> scales = new HashMap<>();
        Map<UUID, Entity> entities = new HashMap<>();
        Map<UUID, Player> players = new HashMap<>();
        List<Display> worldDisplays = new ArrayList<>();
        PetVisualService[] serviceHolder = new PetVisualService[1];
        PetRpgService[] rpgHolder = new PetRpgService[1];

        UUID worldId = UUID.randomUUID();
        World world = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "world";
                    case "equals" -> p == a[0];
                    case "hashCode" -> System.identityHashCode(p);
                    case "getEntitiesByClass" -> {
                        Class<?> cls = (Class<?>) a[0];
                        if (Display.class.isAssignableFrom(cls)) {
                            yield worldDisplays.stream().filter(cls::isInstance).toList();
                        }
                        yield List.of();
                    }
                    default -> defaultReturn(m.getReturnType());
                });

        // Pre-existing truly orphaned display in world
        UUID orphanPetId = UUID.randomUUID();
        boolean[] orphanRemoved = {false};
        Display orphanDisplay = displayProxy(UUID.randomUUID(), orphanPetId, world, keys, orphanRemoved);
        worldDisplays.add(orphanDisplay);

        boolean[] activeDisplayRemoved = {false};
        Display[] activeDisplayHolder = new Display[1];

        PetVisualService.RuntimeBridge bridge = new PetVisualService.RuntimeBridge() {
            @Override
            public Double getBaseScale(LivingEntity entity) {
                return scales.getOrDefault(entity.getUniqueId(), 1.0d);
            }

            @Override
            public void setBaseScale(LivingEntity entity, double value) {
                scales.put(entity.getUniqueId(), value);
            }

            @Override
            public Entity entity(UUID id) {
                return entities.get(id);
            }

            @Override
            public Player player(UUID id) {
                return players.get(id);
            }

            @Override
            public World world(UUID id) {
                return worldId.equals(id) ? world : null;
            }

            @Override
            public List<Display> spawnCarrier(
                    World w,
                    Location anchor,
                    UUID petId,
                    EntityType species,
                    PetGearKeys k,
                    Consumer<Display> preRegister) {
                Display spawned = displayProxy(UUID.randomUUID(), petId, w, k, activeDisplayRemoved);
                activeDisplayHolder[0] = spawned;
                worldDisplays.add(spawned);
                preRegister.accept(spawned);
                // Simulate synchronous Paper EntityAddToWorldEvent + sweep during world.spawn
                rpgHolder[0].onEntityAdd(new EntityAddToWorldEvent(spawned, w));
                serviceHolder[0].sweepOrphanedDisplays(w);
                return List.of(spawned);
            }
        };

        PetVisualService visualService = new PetVisualService(
                null, rpgSettings, keys, gearStore, registryStore, bridge);
        PetRpgService rpgService = new PetRpgService(
                null, gearSettings, rpgSettings, keys, gearStore, registryStore, visualService);
        serviceHolder[0] = visualService;
        rpgHolder[0] = rpgService;

        UUID ownerId = UUID.randomUUID();
        Player owner = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> ownerId;
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, 10, 64, 10);
                    case "getPassengers" -> List.of();
                    default -> defaultReturn(m.getReturnType());
                });
        players.put(ownerId, owner);

        UUID wolfId = UUID.randomUUID();
        Map<NamespacedKey, Object> wolfPdcMap = new HashMap<>();
        PersistentDataContainer wolfPdc = pdcProxy(wolfPdcMap);
        scales.put(wolfId, 1.25d);
        boolean[] gravity = {true};
        boolean[] collidable = {true};
        boolean[] silent = {false};
        boolean[] aware = {true};
        boolean[] sitting = {false};
        Wolf wolf = (Wolf) Proxy.newProxyInstance(
                Wolf.class.getClassLoader(),
                new Class<?>[] {Wolf.class, Sittable.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> wolfId;
                    case "getType" -> EntityType.WOLF;
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, 10, 64, 10);
                    case "teleport" -> {
                        // Simulate synchronous EntityRemoveEvent(UNLOAD) during cross-world pet.teleport(...)
                        rpgHolder[0].onEntityRemove(new EntityRemoveEvent((Entity) p, EntityRemoveEvent.Cause.UNLOAD));
                        yield true;
                    }
                    case "getPersistentDataContainer" -> wolfPdc;
                    case "setGravity" -> { gravity[0] = (boolean) a[0]; yield null; }
                    case "setCollidable" -> { collidable[0] = (boolean) a[0]; yield null; }
                    case "setSilent" -> { silent[0] = (boolean) a[0]; yield null; }
                    case "setAware" -> { aware[0] = (boolean) a[0]; yield null; }
                    case "setSitting" -> { sitting[0] = (boolean) a[0]; yield null; }
                    case "isSitting" -> sitting[0];
                    default -> defaultReturn(m.getReturnType());
                });
        entities.put(wolfId, wolf);

        // 1. startBackpack spawns display while synchronous sweep runs: display must survive
        assertTrue(visualService.startBackpack(owner, wolf));
        assertNotNull(activeDisplayHolder[0]);
        assertFalse(activeDisplayRemoved[0], "Spawning guard must protect newly spawned display");
        assertTrue(orphanRemoved[0], "Truly orphaned display must still be swept");
        assertEquals(0.52d, scales.get(wolfId), 1.0e-9);

        // 2. Cross-world teleport (synchronous UNLOAD inside teleportBackpackOnPlayerMove) must NOT dismount
        Location netherDest = new Location(world, 50, 64, 50);
        visualService.teleportBackpackOnPlayerMove(owner, netherDest);
        assertTrue(visualService.isInBackpack(wolf));
        assertFalse(activeDisplayRemoved[0]);
        assertEquals(0.52d, scales.get(wolfId), 1.0e-9);

        // 3. EntityRemoveEvent.Cause.UNLOAD when lookup returns null must STILL dismount & restore via knownEntity
        entities.remove(wolfId);
        rpgService.onEntityRemove(new EntityRemoveEvent(wolf, EntityRemoveEvent.Cause.UNLOAD));
        assertFalse(visualService.isInBackpack(wolf));
        assertTrue(activeDisplayRemoved[0]);
        assertEquals(1.25d, scales.get(wolfId), 1.0e-9);
        assertTrue(gravity[0]);
        assertTrue(collidable[0]);
        assertFalse(silent[0]);
        assertTrue(aware[0]);
        assertFalse(sitting[0]);
    }

    private static Display displayProxy(
            UUID displayId, UUID petId, World world, PetGearKeys keys, boolean[] removedFlag) {
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(keys.backpackDisplay, (byte) 1);
        pdcMap.put(keys.petId, petId.toString());
        PersistentDataContainer pdc = pdcProxy(pdcMap);
        return (BlockDisplay) Proxy.newProxyInstance(
                BlockDisplay.class.getClassLoader(),
                new Class<?>[] {BlockDisplay.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> displayId;
                    case "getWorld" -> world;
                    case "equals" -> p == a[0];
                    case "hashCode" -> System.identityHashCode(p);
                    case "teleport" -> true;
                    case "isValid" -> !removedFlag[0];
                    case "remove" -> { removedFlag[0] = true; yield null; }
                    case "getScoreboardTags" -> Set.of(PetBackpackCarrierBuilder.BACKPACK_DISPLAY_TAG);
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultReturn(m.getReturnType());
                });
    }

    @SuppressWarnings("unchecked")
    private static PersistentDataContainer pdcProxy(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> { store.put((NamespacedKey) args[0], args[2]); yield null; }
                    case "get" -> store.get((NamespacedKey) args[0]);
                    case "has" -> store.containsKey((NamespacedKey) args[0]);
                    case "remove" -> { store.remove((NamespacedKey) args[0]); yield null; }
                    case "getKeys" -> Set.copyOf(store.keySet());
                    case "isEmpty" -> store.isEmpty();
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0f;
        if (type == double.class) return 0.0d;
        return null;
    }
}
