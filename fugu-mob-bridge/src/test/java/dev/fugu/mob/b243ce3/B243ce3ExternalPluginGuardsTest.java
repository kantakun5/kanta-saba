package dev.fugu.mob.b243ce3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Allay;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Pig;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the B-243c-e3 protection rules and reflective guards. This module declares no
 * mocking library, so entities, containers, item meta and plugin objects are dynamic-proxy
 * fakes in the same style as {@code CrazyGearCatalogTest}.
 */
class B243ce3ExternalPluginGuardsTest {

    @Test
    void protectedWorldNames() {
        assertFalse(B243ce3EntityProtectionRules.isProtectedFuguWorld(null));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFuguWorld("world"));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFuguWorld("fuguxxx"));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFuguWorld("fugu_raid"));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFuguWorld("fugu_hunt_arena"));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFuguWorld("fugu_lounge"));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFuguWorld("FUGU_CUSTOM_ARENA"));
    }

    @Test
    void nullEntityFailsClosed() {
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromStacking(null));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(null));
        assertTrue(B243ce3EntityProtectionRules.isProtectedDroppedItem(null));
        assertFalse(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(null, null));
    }

    @Test
    void companionPetIsProtectedFromStackingAndClearing() {
        EntityState tamedState = new EntityState();
        tamedState.tamed = true;
        tamedState.ownerId = UUID.randomUUID();
        tamedState.pdcPut("fuguplayerux:pet_owner", "owner-uuid");
        Wolf tamedPet = fakeEntity(Wolf.class, tamedState);
        assertProtectedFromBoth(tamedPet);

        EntityState ownedState = new EntityState();
        ownedState.ownerId = UUID.randomUUID();
        Wolf ownedPet = fakeEntity(Wolf.class, ownedState);
        assertProtectedFromBoth(ownedPet);

        EntityState wildState = new EntityState();
        Wolf wildWolf = fakeEntity(Wolf.class, wildState);
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromStacking(wildWolf));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromClearing(wildWolf));
    }

    @Test
    void traderVillagerIsProtectedFromStackingAndClearing() {
        EntityState state = new EntityState();
        state.invulnerable = true;
        state.hasAI = false;
        state.pdcPut("fuguvillagerbridge:trader_id", "garudo");
        assertProtectedFromBoth(fakeEntity(Villager.class, state));

        EntityState keyOnlyState = new EntityState();
        keyOnlyState.pdcPut("someplugin:trader_id", "shop-1");
        assertProtectedFromBoth(fakeEntity(Villager.class, keyOnlyState));

        assertProtectedFromBoth(fakeEntity(WanderingTrader.class, new EntityState()));
    }

    @Test
    void huntBossAndAddsAreProtected() {
        EntityState tagged = new EntityState();
        tagged.tags.add("fugu_hunt_boss");
        assertProtectedFromBoth(fakeEntity(Zombie.class, tagged));

        EntityState addTagged = new EntityState();
        addTagged.tags.add("fugu_hunt_add");
        addTagged.tags.add("fugu_hunt_encounter");
        assertProtectedFromBoth(fakeEntity(Zombie.class, addTagged));

        EntityState pdcOnly = new EntityState();
        pdcOnly.pdcPut("fugurpg:boss_id", "ashvald");
        assertProtectedFromBoth(fakeEntity(Zombie.class, pdcOnly));

        EntityState worldOnly = new EntityState();
        worldOnly.worldName = "fugu_hunt_arena";
        assertProtectedFromBoth(fakeEntity(Zombie.class, worldOnly));
    }

    @Test
    void raidMobsAreProtected() {
        EntityState state = new EntityState();
        state.worldName = "fugu_raid";
        state.pdcPut("fuguraid:raid_id", "raid-1");
        assertProtectedFromBoth(fakeEntity(Zombie.class, state));

        EntityState worldOnly = new EntityState();
        worldOnly.worldName = "fugu_raid";
        assertProtectedFromBoth(fakeEntity(Zombie.class, worldOnly));
    }

    @Test
    void crazyAndRainbowMobsAreProtected() {
        EntityState crazyState = new EntityState();
        crazyState.tags.add("fugu_crazy_mob");
        crazyState.glowing = true;
        crazyState.legacyName = "Crazy Zombie";
        crazyState.pdcPut("fugumobbridge:crazy_mob", (byte) 1);
        crazyState.pdcPut("fugumobbridge:crazy_pack_id", "pack-1");
        assertProtectedFromBoth(fakeEntity(Zombie.class, crazyState));

        EntityState rainbowState = new EntityState();
        rainbowState.tags.add("fugu_rainbow_mob");
        rainbowState.componentName = Component.text("RGB Zombie");
        rainbowState.pdcPut("fugumobbridge:rainbow_mob", (byte) 1);
        assertProtectedFromBoth(fakeEntity(Zombie.class, rainbowState));

        EntityState glowingOnly = new EntityState();
        glowingOnly.glowing = true;
        assertProtectedFromBoth(fakeEntity(Zombie.class, glowingOnly));

        EntityState noAiOnly = new EntityState();
        noAiOnly.hasAI = false;
        assertProtectedFromBoth(fakeEntity(Zombie.class, noAiOnly));

        EntityState invulnerableOnly = new EntityState();
        invulnerableOnly.invulnerable = true;
        assertProtectedFromBoth(fakeEntity(Zombie.class, invulnerableOnly));
    }

    @Test
    void ordinaryMobIsNotProtectedAndBlankNameDoesNotProtect() {
        EntityState state = new EntityState();
        state.legacyName = "   ";
        Zombie zombie = fakeEntity(Zombie.class, state);
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromStacking(zombie));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromClearing(zombie));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromStacking(fakeEntity(Pig.class, new EntityState())));
    }

    @Test
    void levelledMobsLevelCompatibilityAndClearProtection() {
        Zombie level10A = zombieWithLevel(Integer.valueOf(10));
        Zombie level10B = zombieWithLevel(Integer.valueOf(10));
        Zombie level12 = zombieWithLevel(Integer.valueOf(12));
        Zombie noLevel = fakeEntity(Zombie.class, new EntityState());

        assertFalse(B243ce3EntityProtectionRules.isProtectedFromStacking(level10A));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(level10A));
        assertTrue(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(level10A, level10B));
        assertFalse(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(level10A, level12));
        assertFalse(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(level10A, noLevel));
        assertFalse(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(noLevel, level10A));
        assertTrue(B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(noLevel, fakeEntity(Zombie.class, new EntityState())));

        assertTrue(
                B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(
                        level10A, zombieWithLevel(Long.valueOf(10L))));
        assertTrue(
                B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(
                        level10A, zombieWithLevel("10")));
        assertTrue(
                B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(
                        level10A, zombieWithLevel(Double.valueOf(10.0d))));
        assertTrue(
                B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(
                        level10A, zombieWithLevel(Byte.valueOf((byte) 10))));
    }

    @Test
    void levelledMobsBossKeysAreProtectedFromStacking() {
        EntityState customBoss = new EntityState();
        customBoss.pdcPut("levelledmobs:level", Integer.valueOf(99));
        customBoss.pdcPut("levelledmobs:custom_boss", (byte) 1);
        assertProtectedFromBoth(fakeEntity(Zombie.class, customBoss));

        EntityState boss = new EntityState();
        boss.pdcPut("levelledmobs:boss", (byte) 1);
        assertProtectedFromBoth(fakeEntity(Zombie.class, boss));
    }

    @Test
    void protectedTagsAndPdcNamespacesAndKeys() {
        for (String tag :
                List.of("boss", "mythic_mob", "trader", "npc", "minion", "axminion", "cle_protected")) {
            EntityState state = new EntityState();
            state.tags.add(tag);
            assertProtectedFromBoth(fakeEntity(Zombie.class, state));
        }

        EntityState fuguTag = new EntityState();
        fuguTag.tags.add("fugu_anything_custom");
        assertProtectedFromBoth(fakeEntity(Zombie.class, fuguTag));

        for (String namespacedKey :
                List.of(
                        "axminions:minion",
                        "mythicmobs:mob",
                        "citizens:npc",
                        "oraxen:item",
                        "myfurniture:id",
                        "somewhere:pet_owner",
                        "somewhere:npc_id",
                        "somewhere:furniture_id")) {
            EntityState state = new EntityState();
            state.pdcPut(namespacedKey, (byte) 1);
            assertProtectedFromBoth(fakeEntity(Zombie.class, state));
        }
    }

    @Test
    void axMinionsAndNonMobEntitiesAreProtected() {
        EntityState axState = new EntityState();
        axState.pdcPut("axminions:minion", (byte) 1);
        assertProtectedFromBoth(fakeEntity(Zombie.class, axState));

        List<Class<? extends Entity>> protectedTypes =
                List.of(
                        ArmorStand.class,
                        ItemDisplay.class,
                        BlockDisplay.class,
                        TextDisplay.class,
                        Interaction.class,
                        TropicalFish.class,
                        Minecart.class,
                        ItemFrame.class,
                        Allay.class,
                        Warden.class,
                        ElderGuardian.class,
                        EnderDragon.class,
                        Wither.class);
        for (Class<? extends Entity> type : protectedTypes) {
            assertProtectedFromBoth(fakeEntity(type, new EntityState()));
        }
    }

    @Test
    void customPdcDroppedItemsAreProtectedFromClearing() {
        MetaState enchantMeta = new MetaState();
        enchantMeta.pdcPut("fugu:enchant_true_level", Integer.valueOf(2048));
        Item enchantedDrop = droppedItem(Material.PAPER, fakeMeta(ItemMeta.class, enchantMeta), new EntityState());
        assertTrue(B243ce3EntityProtectionRules.isProtectedDroppedItem(enchantedDrop));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(enchantedDrop));

        MetaState furnitureMeta = new MetaState();
        furnitureMeta.pdcPut("myfurniture:id", "chair-1");
        Item furnitureDrop =
                droppedItem(Material.PAPER, fakeMeta(ItemMeta.class, furnitureMeta), new EntityState());
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(furnitureDrop));
    }

    @Test
    void namedLoreModelAndEnchantedDroppedItemsAreProtected() {
        MetaState displayName = new MetaState();
        displayName.displayName = true;
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.STONE, fakeMeta(ItemMeta.class, displayName), new EntityState())));

        MetaState lore = new MetaState();
        lore.lore = true;
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.STONE, fakeMeta(ItemMeta.class, lore), new EntityState())));

        MetaState modelData = new MetaState();
        modelData.customModelData = true;
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.STONE, fakeMeta(ItemMeta.class, modelData), new EntityState())));

        MetaState enchants = new MetaState();
        enchants.enchants = true;
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.STONE, fakeMeta(ItemMeta.class, enchants), new EntityState())));

        MetaState stored = new MetaState();
        stored.storedEnchants = true;
        Item storedDrop =
                droppedItem(
                        Material.BOOK,
                        fakeMeta(EnchantmentStorageMeta.class, stored),
                        new EntityState());
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(storedDrop));
    }

    @Test
    void preciousAndPlainDroppedItems() {
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.SHULKER_BOX, null, new EntityState())));
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.RED_SHULKER_BOX, null, new EntityState())));
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.NETHERITE_SWORD, null, new EntityState())));
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.TOTEM_OF_UNDYING, null, new EntityState())));

        Item cobble = droppedItem(Material.COBBLESTONE, null, new EntityState());
        assertFalse(B243ce3EntityProtectionRules.isProtectedDroppedItem(cobble));
        assertFalse(B243ce3EntityProtectionRules.isProtectedFromClearing(cobble));
        assertFalse(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.DIRT, null, new EntityState())));

        EntityState taggedItemState = new EntityState();
        taggedItemState.tags.add("fugu_custom_drop");
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.COBBLESTONE, null, taggedItemState)));

        EntityState raidItemState = new EntityState();
        raidItemState.worldName = "fugu_raid";
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.COBBLESTONE, null, raidItemState)));

        EntityState invulnerableItemState = new EntityState();
        invulnerableItemState.invulnerable = true;
        assertTrue(
                B243ce3EntityProtectionRules.isProtectedFromClearing(
                        droppedItem(Material.COBBLESTONE, null, invulnerableItemState)));
    }

    @Test
    void fakeStackSpawnEventsCancelFailClosed() {
        B243ce3ExternalPluginGuards guards = new B243ce3ExternalPluginGuards(fakeOwnerPlugin());

        FakeStackSpawnEvent normal = new FakeStackSpawnEvent(fakeEntity(Zombie.class, new EntityState()));
        guards.handleStackSpawnEvent(normal);
        assertFalse(normal.isCancelled());

        EntityState crazyState = new EntityState();
        crazyState.pdcPut("fugumobbridge:crazy_mob", (byte) 1);
        FakeStackSpawnEvent crazy =
                new FakeStackSpawnEvent(fakeEntity(Zombie.class, crazyState));
        guards.handleStackSpawnEvent(crazy);
        assertTrue(crazy.isCancelled());

        FakeStackSpawnEvent missing = new FakeStackSpawnEvent(null);
        guards.handleStackSpawnEvent(missing);
        assertTrue(missing.isCancelled());

        ThrowingStackSpawnEvent throwing = new ThrowingStackSpawnEvent();
        guards.handleStackSpawnEvent(throwing);
        assertTrue(throwing.isCancelled());

        guards.handleStackSpawnEvent(null);
    }

    @Test
    void fakeStackMergeEventsRespectProtectionAndLevels() {
        B243ce3ExternalPluginGuards guards = new B243ce3ExternalPluginGuards(fakeOwnerPlugin());

        FakeStackMergeEvent sameLevel =
                new FakeStackMergeEvent(
                        new FakeStackEntity(zombieWithLevel(Integer.valueOf(10))),
                        new FakeStackEntity(zombieWithLevel(Integer.valueOf(10))));
        guards.handleStackMergeEvent(sameLevel);
        assertFalse(sameLevel.isCancelled());

        FakeStackMergeEvent noLevels =
                new FakeStackMergeEvent(
                        new FakeStackEntity(fakeEntity(Zombie.class, new EntityState())),
                        new FakeStackEntity(fakeEntity(Zombie.class, new EntityState())));
        guards.handleStackMergeEvent(noLevels);
        assertFalse(noLevels.isCancelled());

        FakeStackMergeEvent differentLevels =
                new FakeStackMergeEvent(
                        new FakeStackEntity(zombieWithLevel(Integer.valueOf(10))),
                        new FakeStackEntity(zombieWithLevel(Integer.valueOf(12))));
        guards.handleStackMergeEvent(differentLevels);
        assertTrue(differentLevels.isCancelled());

        EntityState crazyState = new EntityState();
        crazyState.tags.add("fugu_crazy_mob");
        FakeStackMergeEvent protectedSide =
                new FakeStackMergeEvent(
                        new FakeStackEntity(fakeEntity(Zombie.class, new EntityState())),
                        new FakeStackEntity(fakeEntity(Zombie.class, crazyState)));
        guards.handleStackMergeEvent(protectedSide);
        assertTrue(protectedSide.isCancelled());

        FakeStackMergeEvent missingEntity =
                new FakeStackMergeEvent(
                        new FakeStackEntity(null),
                        new FakeStackEntity(fakeEntity(Zombie.class, new EntityState())));
        guards.handleStackMergeEvent(missingEntity);
        assertTrue(missingEntity.isCancelled());

        ThrowingStackMergeEvent throwing = new ThrowingStackMergeEvent();
        guards.handleStackMergeEvent(throwing);
        assertTrue(throwing.isCancelled());
    }

    @Test
    void entityProtectionProxySemantics() {
        B243ce3ExternalPluginGuards guards = new B243ce3ExternalPluginGuards(fakeOwnerPlugin());
        FakeEntityProtection protection =
                (FakeEntityProtection) guards.createEntityProtectionProxy(FakeEntityProtection.class);
        FakeEntityProtection other =
                (FakeEntityProtection) guards.createEntityProtectionProxy(FakeEntityProtection.class);

        EntityState petState = new EntityState();
        petState.tamed = true;
        petState.pdcPut("fuguplayerux:pet_owner", "owner-uuid");
        assertTrue(protection.isProtected(fakeEntity(Wolf.class, petState)));
        assertFalse(protection.isProtected(fakeEntity(Zombie.class, new EntityState())));
        assertFalse(protection.isProtected(droppedItem(Material.COBBLESTONE, null, new EntityState())));

        MetaState meta = new MetaState();
        meta.pdcPut("fugu:enchant_true_level", Integer.valueOf(2048));
        assertTrue(
                protection.isProtected(
                        droppedItem(Material.PAPER, fakeMeta(ItemMeta.class, meta), new EntityState())));

        assertFalse(protection.countsTowardsMobLimits());
        assertFalse(other.countsTowardsMobLimits());
        assertEquals("B243ce3ClearLaggEntityProtection", protection.toString());
        assertEquals(System.identityHashCode(protection), protection.hashCode());
        assertTrue(protection.equals(protection));
        assertFalse(protection.equals(other));
        assertFalse(protection.equals(null));

        Set<FakeEntityProtection> protections = new HashSet<>();
        protections.add(protection);
        assertTrue(protections.contains(protection));
        protections.add(other);
        assertEquals(2, protections.size());
    }

    @Test
    void clearLaggDisableThenShutdownIsIdempotentAndSilentAfterTeardown() throws Exception {
        List<LogRecord> records = new ArrayList<>();
        B243ce3ExternalPluginGuards guards =
                new B243ce3ExternalPluginGuards(fakeOwnerPlugin(capturingLogger(records)));
        FakeClearLaggApi.reset();
        injectClearLaggState(guards, new FakeClearLaggApi());
        Plugin clearLaggPlugin =
                fakePlugin("ClearLaggEnhanced", Logger.getLogger("B243ce3ClearLaggFake"), true);

        guards.handlePluginDisable(clearLaggPlugin);
        assertEquals(1, FakeClearLaggApi.unregisterCalls);
        assertFalse(clearLaggRegistered(guards));

        // The API singleton is torn down by ClearLaggEnhanced's own disable;
        // any further reflective call into it would now fail.
        FakeClearLaggApi.tornDown = true;

        guards.shutdown();
        guards.shutdown();
        guards.handlePluginDisable(clearLaggPlugin);
        guards.onPluginDisable(null);

        assertEquals(1, FakeClearLaggApi.unregisterCalls);
        assertEquals(0, warningCount(records));
        assertFalse(clearLaggRegistered(guards));
    }

    @Test
    void clearLaggUnregisterAfterTeardownIsSilent() throws Exception {
        List<LogRecord> records = new ArrayList<>();
        B243ce3ExternalPluginGuards guards =
                new B243ce3ExternalPluginGuards(fakeOwnerPlugin(capturingLogger(records)));
        FakeClearLaggApi.reset();
        injectClearLaggState(guards, new FakeClearLaggApi());
        FakeClearLaggApi.tornDown = true;

        guards.shutdown();
        assertEquals(1, FakeClearLaggApi.unregisterCalls);
        assertEquals(0, warningCount(records));
        assertFalse(clearLaggRegistered(guards));

        guards.shutdown();
        assertEquals(1, FakeClearLaggApi.unregisterCalls);
        assertEquals(0, warningCount(records));
    }

    private static void assertProtectedFromBoth(Entity entity) {
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromStacking(entity));
        assertTrue(B243ce3EntityProtectionRules.isProtectedFromClearing(entity));
    }

    private static Zombie zombieWithLevel(Object level) {
        EntityState state = new EntityState();
        state.pdcPut("levelledmobs:level", level);
        return fakeEntity(Zombie.class, state);
    }

    private static NamespacedKey key(String namespaced) {
        return Objects.requireNonNull(NamespacedKey.fromString(namespaced));
    }

    private static Item droppedItem(Material material, ItemMeta meta, EntityState state) {
        state.itemStack = new FakeItemStack(material, meta);
        return fakeEntity(Item.class, state);
    }

    private static Plugin fakeOwnerPlugin() {
        return fakePlugin(
                "FuguMobBridge", Logger.getLogger("B243ce3ExternalPluginGuardsTest"), true);
    }

    private static Plugin fakeOwnerPlugin(Logger logger) {
        return fakePlugin("FuguMobBridge", logger, true);
    }

    private static Plugin fakePlugin(String name, Logger logger, boolean enabled) {
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "equals":
                                    return args != null && args.length == 1 && proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakePlugin[" + name + "]";
                                case "getName":
                                    return name;
                                case "getLogger":
                                    return logger;
                                case "getServer":
                                    return null;
                                case "isEnabled":
                                    return enabled;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Logger capturingLogger(List<LogRecord> records) {
        Logger logger = Logger.getLogger("B243ce3Capture-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        records.add(record);
                    }

                    @Override
                    public void flush() {
                        // No buffered output to flush.
                    }

                    @Override
                    public void close() {
                        // No resources to release.
                    }
                });
        return logger;
    }

    private static void injectClearLaggState(B243ce3ExternalPluginGuards guards, FakeClearLaggApi api)
            throws Exception {
        Method unregister =
                FakeClearLaggApi.class.getMethod("unregisterProtections", Plugin.class);
        Field registeredField =
                B243ce3ExternalPluginGuards.class.getDeclaredField("clearLaggRegistered");
        registeredField.setAccessible(true);
        registeredField.setBoolean(guards, true);
        Field apiField = B243ce3ExternalPluginGuards.class.getDeclaredField("clearLaggApi");
        apiField.setAccessible(true);
        apiField.set(guards, api);
        Field methodField =
                B243ce3ExternalPluginGuards.class.getDeclaredField("clearLaggUnregisterMethod");
        methodField.setAccessible(true);
        methodField.set(guards, unregister);
    }

    private static boolean clearLaggRegistered(B243ce3ExternalPluginGuards guards) throws Exception {
        Field registeredField =
                B243ce3ExternalPluginGuards.class.getDeclaredField("clearLaggRegistered");
        registeredField.setAccessible(true);
        return registeredField.getBoolean(guards);
    }

    private static long warningCount(List<LogRecord> records) {
        return records.stream().filter(record -> record.getLevel() == Level.WARNING).count();
    }

    private static <T extends Entity> T fakeEntity(Class<T> type, EntityState state) {
        Object proxy =
                Proxy.newProxyInstance(
                        loader(type),
                        new Class<?>[] {type},
                        (proxyInstance, method, args) -> {
                            switch (method.getName()) {
                                case "equals":
                                    return args != null && args.length == 1 && proxyInstance == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxyInstance);
                                case "toString":
                                    return "FakeEntity[" + type.getSimpleName() + "]";
                                case "getWorld":
                                    return state.worldName == null ? null : state.world();
                                case "getScoreboardTags":
                                    return state.tags;
                                case "getPersistentDataContainer":
                                    return state.pdc();
                                case "customName":
                                    return state.componentName;
                                case "getCustomName":
                                    return state.legacyName;
                                case "isInvulnerable":
                                    return state.invulnerable;
                                case "isGlowing":
                                    return state.glowing;
                                case "hasAI":
                                    return state.hasAI;
                                case "isTamed":
                                    return state.tamed;
                                case "getOwnerUniqueId":
                                    return state.ownerId;
                                case "getUniqueId":
                                    return state.uuid;
                                case "getItemStack":
                                    return state.itemStack;
                                case "isValid":
                                    return true;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
        return type.cast(proxy);
    }

    private static World fakeWorld(String name) {
        return (World)
                Proxy.newProxyInstance(
                        loader(World.class),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "equals":
                                    return args != null && args.length == 1 && proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakeWorld[" + name + "]";
                                case "getName":
                                    return name;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static PersistentDataContainer createPdc(Map<NamespacedKey, Object> values) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        loader(PersistentDataContainer.class),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "equals":
                                    return args != null && args.length == 1 && proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakePersistentDataContainer";
                                case "getKeys":
                                    return new HashSet<>(values.keySet());
                                case "has":
                                    return args != null
                                            && args.length > 0
                                            && args[0] instanceof NamespacedKey namespacedKey
                                            && values.containsKey(namespacedKey);
                                case "get":
                                    {
                                        if (args == null || args.length < 2 || !(args[0] instanceof NamespacedKey namespacedKey)) {
                                            return null;
                                        }
                                        Object stored = values.get(namespacedKey);
                                        if (stored == null) {
                                            return null;
                                        }
                                        Object type = args[1];
                                        if (type == PersistentDataType.INTEGER) {
                                            return stored instanceof Integer ? stored : null;
                                        }
                                        if (type == PersistentDataType.LONG) {
                                            return stored instanceof Long ? stored : null;
                                        }
                                        if (type == PersistentDataType.SHORT) {
                                            return stored instanceof Short ? stored : null;
                                        }
                                        if (type == PersistentDataType.BYTE) {
                                            return stored instanceof Byte ? stored : null;
                                        }
                                        if (type == PersistentDataType.STRING) {
                                            return stored instanceof String ? stored : null;
                                        }
                                        if (type == PersistentDataType.DOUBLE) {
                                            return stored instanceof Double ? stored : null;
                                        }
                                        return stored;
                                    }
                                case "set":
                                    if (args != null && args.length == 3 && args[0] instanceof NamespacedKey namespacedKey) {
                                        values.put(namespacedKey, args[2]);
                                    }
                                    return null;
                                case "remove":
                                    if (args != null && args.length > 0) {
                                        values.remove(args[0]);
                                    }
                                    return null;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static <T extends ItemMeta> T fakeMeta(Class<T> type, MetaState state) {
        Object proxy =
                Proxy.newProxyInstance(
                        loader(type),
                        new Class<?>[] {type},
                        (proxyInstance, method, args) -> {
                            switch (method.getName()) {
                                case "equals":
                                    return args != null && args.length == 1 && proxyInstance == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxyInstance);
                                case "toString":
                                    return "FakeItemMeta";
                                case "getPersistentDataContainer":
                                    return state.pdc();
                                case "hasDisplayName":
                                    return state.displayName;
                                case "hasLore":
                                    return state.lore;
                                case "hasCustomModelData":
                                case "hasCustomModelDataComponent":
                                    return state.customModelData;
                                case "hasEnchants":
                                    return state.enchants;
                                case "hasStoredEnchants":
                                    return state.storedEnchants;
                                case "getEnchants":
                                    return Map.of();
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
        return type.cast(proxy);
    }

    private static ClassLoader loader(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return loader != null ? loader : B243ce3ExternalPluginGuardsTest.class.getClassLoader();
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == float.class) {
            return 0f;
        }
        if (returnType == double.class) {
            return 0d;
        }
        if (returnType == char.class) {
            return '\0';
        }
        if (returnType == Optional.class) {
            return Optional.empty();
        }
        return null;
    }

    private static final class EntityState {
        private String worldName = "world";
        private World world;
        private final Set<String> tags = new HashSet<>();
        private final Map<NamespacedKey, Object> pdcValues = new HashMap<>();
        private PersistentDataContainer pdc;
        private boolean invulnerable;
        private boolean glowing;
        private boolean hasAI = true;
        private boolean tamed;
        private UUID ownerId;
        private final UUID uuid = UUID.randomUUID();
        private Component componentName;
        private String legacyName;
        private ItemStack itemStack;

        private void pdcPut(String namespaced, Object value) {
            pdcValues.put(key(namespaced), value);
        }

        private World world() {
            if (world == null) {
                world = fakeWorld(worldName);
            }
            return world;
        }

        private PersistentDataContainer pdc() {
            if (pdc == null) {
                pdc = createPdc(pdcValues);
            }
            return pdc;
        }
    }

    private static final class MetaState {
        private final Map<NamespacedKey, Object> pdcValues = new HashMap<>();
        private PersistentDataContainer pdc;
        private boolean displayName;
        private boolean lore;
        private boolean customModelData;
        private boolean enchants;
        private boolean storedEnchants;

        private void pdcPut(String namespaced, Object value) {
            pdcValues.put(key(namespaced), value);
        }

        private PersistentDataContainer pdc() {
            if (pdc == null) {
                pdc = createPdc(pdcValues);
            }
            return pdc;
        }
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material material;
        private final ItemMeta meta;

        private FakeItemStack(Material material, ItemMeta meta) {
            super();
            this.material = material;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }
    }

    public static final class FakeStackEntity {
        private final Entity entity;

        public FakeStackEntity(Entity entity) {
            this.entity = entity;
        }

        public Entity getEntity() {
            return entity;
        }
    }

    public static final class FakeStackSpawnEvent {
        private final Entity entity;
        private boolean cancelled;

        public FakeStackSpawnEvent(Entity entity) {
            this.entity = entity;
        }

        public Entity getLivingEntity() {
            return entity;
        }

        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    public static final class ThrowingStackSpawnEvent {
        private boolean cancelled;

        public Entity getLivingEntity() {
            throw new IllegalStateException("fake reflection failure");
        }

        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    public static final class FakeStackMergeEvent {
        private final FakeStackEntity stackEntity;
        private final FakeStackEntity nearbyStackEntity;
        private boolean cancelled;

        public FakeStackMergeEvent(FakeStackEntity stackEntity, FakeStackEntity nearbyStackEntity) {
            this.stackEntity = stackEntity;
            this.nearbyStackEntity = nearbyStackEntity;
        }

        public FakeStackEntity getStackEntity() {
            return stackEntity;
        }

        public FakeStackEntity getNearbyStackEntity() {
            return nearbyStackEntity;
        }

        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    public static final class ThrowingStackMergeEvent {
        private boolean cancelled;

        public FakeStackEntity getStackEntity() {
            throw new IllegalStateException("fake reflection failure");
        }

        public FakeStackEntity getNearbyStackEntity() {
            return new FakeStackEntity(null);
        }

        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    public static final class FakeClearLaggApi {
        private static boolean tornDown;
        private static int unregisterCalls;

        private static void reset() {
            tornDown = false;
            unregisterCalls = 0;
        }

        public void unregisterProtections(Plugin plugin) {
            unregisterCalls++;
            if (tornDown) {
                throw new IllegalStateException("FakeClearLaggApi already shut down");
            }
        }
    }

    public interface FakeEntityProtection {
        boolean isProtected(Entity entity);

        default boolean countsTowardsMobLimits() {
            return true;
        }
    }
}
