package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.collect.Multimap;
import io.papermc.paper.enchantments.EnchantmentRarity;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.BlockType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.enchantments.EnchantmentTarget;
import org.bukkit.entity.EntityCategory;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P5 Patrol Round 2 runtime contract tests for {@link RaidLootTag} (P0-01 vanilla normalization &
 * custom-gear preservation, P0-06 no orphan tag generation &amp; no runId overwrite).
 */
final class RaidLootTagVanillaTest {
    private static final NamespacedKey FOREIGN_PLUGIN_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_rpg:relic_id"));

    @BeforeAll
    static void bootstrapPaperRuntime() {
        PaperRuntime.ensureInitialized();
    }

    @Test
    void clearToVanillaRestoresAllFourTiersTreasureItemsToPureVanillaWithServerFactory() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        try {
            int checked = 0;
            for (RaidLootTier tier : RaidLootTier.values()) {
                if (!tier.hasLoot()) {
                    continue;
                }
                for (RaidTreasureGenerator.LootEntry entry : RaidTreasureGenerator.entries(tier)) {
                    Material type = entry.material();
                    int amount = Math.min(entry.maxAmount(), type.getMaxStackSize());
                    ItemStack stack = new ItemStack(type, amount);
                    assertFalse(stack.hasItemMeta(), type + " must start without ItemMeta");
                    assertTrue(stack.isSimilar(new ItemStack(type)), type + " starts vanilla");

                    RaidLootTag.mark(stack, "R5-tier-" + tier.name());
                    assertTrue(RaidLootTag.isRaidLoot(stack), type + " must be tagged");
                    assertEquals("R5-tier-" + tier.name(), RaidLootTag.runId(stack));
                    assertTrue(stack.hasItemMeta());
                    assertFalse(
                            stack.isSimilar(new ItemStack(type)),
                            type + " tagged loot must differ from vanilla");

                    assertTrue(
                            RaidLootTag.clearToVanilla(stack),
                            type + " clearToVanilla must return true");
                    assertFalse(RaidLootTag.isRaidLoot(stack), type + " raid tag must be gone");
                    assertNull(RaidLootTag.runId(stack), type + " runId must be gone");
                    assertFalse(
                            stack.hasItemMeta(),
                            type + " clean vanilla loot must reset via setItemMeta(null)");
                    assertEquals(type, stack.getType());
                    assertEquals(amount, stack.getAmount());
                    assertTrue(
                            stack.isSimilar(new ItemStack(type)),
                            type + " must satisfy stack.isSimilar(new ItemStack(type)) == true");
                    assertTrue(
                            new ItemStack(type).isSimilar(stack),
                            type + " similarity must be symmetric");
                    checked++;
                }
            }
            assertEquals(
                    13 + 14 + 12 + 11,
                    checked,
                    "all 4 treasure tier catalog entries must be verified");
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void clearToVanillaAlsoRestoresAllMobDropItemsAndWorksViaSettlementHelper() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        boolean restored = false;
        try {
            int checked = 0;
            for (RaidMobArchetype archetype : RaidMobArchetype.values()) {
                for (RaidTreasureGenerator.MobDropEntry entry :
                        RaidTreasureGenerator.mobDropEntries(archetype)) {
                    ItemStack stack = new ItemStack(entry.material(), entry.maxAmount());
                    assertTrue(RaidLootTag.markActiveRun(stack, "R5-mob-run"));
                    assertTrue(RaidLootSettlement.clearSettledLoot(stack));
                    assertFalse(stack.hasItemMeta());
                    assertTrue(stack.isSimilar(new ItemStack(entry.material())));
                    checked++;
                }
            }
            assertTrue(checked >= 24, "all 11 mob drop tables must be covered");

            // Verify fallback path without Bukkit.server installed as well.
            BukkitServerTestSupport.restore(previous);
            restored = true;
            ItemStack diamond = new ItemStack(Material.DIAMOND, 3);
            RaidLootTag.mark(diamond, "R5-fallback");
            assertTrue(RaidLootTag.clearToVanilla(diamond));
            assertFalse(diamond.hasItemMeta());
            assertTrue(diamond.isSimilar(new ItemStack(Material.DIAMOND)));
        } finally {
            if (!restored) {
                BukkitServerTestSupport.restore(previous);
            }
        }
    }

    @Test
    void clearToVanillaRemovesEmptyComponentThatLegacyClearLeavesBehind() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        try {
            ItemStack legacyStack = new ItemStack(Material.EMERALD, 5);
            RaidLootTag.mark(legacyStack, "R5-legacy");
            assertTrue(RaidLootTag.clear(legacyStack));
            assertFalse(RaidLootTag.isRaidLoot(legacyStack));
            assertTrue(
                    legacyStack.hasItemMeta(),
                    "legacy clear() leaves an empty meta wrapper instead of setItemMeta(null)");
            assertFalse(legacyStack.isSimilar(new ItemStack(Material.EMERALD)));

            // Calling clearToVanilla normalizes the residual empty meta to pure vanilla.
            assertTrue(RaidLootTag.clearToVanilla(legacyStack));
            assertFalse(legacyStack.hasItemMeta());
            assertTrue(legacyStack.isSimilar(new ItemStack(Material.EMERALD)));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void clearToVanillaPreservesAllCustomGearMetadataWhileStrippingOnlyTwoRaidKeys() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        try {
            ItemStack sword = new ItemStack(Material.DIAMOND_SWORD, 1);
            ItemMeta meta = sword.getItemMeta();
            assertNotNull(meta);
            meta.addEnchant(Enchantment.SHARPNESS, 5, true);
            meta.addEnchant(Enchantment.UNBREAKING, 3, true);
            meta.customName(Component.text("深層攻略の宝剣"));
            meta.lore(List.of(Component.text("自前装備"), Component.text("精錬済み")));
            ((Damageable) meta).setDamage(42);
            meta.getPersistentDataContainer()
                    .set(FOREIGN_PLUGIN_KEY, PersistentDataType.STRING, "blade_007");
            sword.setItemMeta(meta);

            RaidLootTag.mark(sword, "R5-custom");
            assertTrue(RaidLootTag.isRaidLoot(sword));
            assertEquals("R5-custom", RaidLootTag.runId(sword));

            assertTrue(RaidLootTag.clearToVanilla(sword));
            assertFalse(RaidLootTag.isRaidLoot(sword));
            assertNull(RaidLootTag.runId(sword));
            assertTrue(sword.hasItemMeta(), "custom gear must NEVER have setItemMeta(null)");

            ItemMeta after = sword.getItemMeta();
            assertNotNull(after);
            assertTrue(after.hasEnchants());
            assertEquals(5, after.getEnchantLevel(Enchantment.SHARPNESS));
            assertEquals(3, after.getEnchantLevel(Enchantment.UNBREAKING));
            assertTrue(after.hasCustomName());
            assertEquals(Component.text("深層攻略の宝剣"), after.customName());
            assertTrue(after.hasLore());
            assertEquals(
                    List.of(Component.text("自前装備"), Component.text("精錬済み")), after.lore());
            assertTrue(((Damageable) after).hasDamage());
            assertEquals(42, ((Damageable) after).getDamage());
            assertEquals(
                    "blade_007",
                    after.getPersistentDataContainer()
                            .get(FOREIGN_PLUGIN_KEY, PersistentDataType.STRING));
            assertFalse(after.getPersistentDataContainer().has(RaidLootTag.RAID_LOOT_KEY));
            assertFalse(after.getPersistentDataContainer().has(RaidLootTag.RAID_RUN_ID_KEY));

            // Second call on already-cleaned custom gear is a no-op returning false.
            assertFalse(RaidLootTag.clearToVanilla(sword));
            assertTrue(sword.hasItemMeta());
            assertEquals(5, sword.getItemMeta().getEnchantLevel(Enchantment.SHARPNESS));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void clearToVanillaPreservesEachSingleCustomMetadataAttributeIndependently() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        try {
            // 1. Enchantment only
            ItemStack enchanted = new ItemStack(Material.DIAMOND_PICKAXE);
            ItemMeta enchMeta = enchanted.getItemMeta();
            enchMeta.addEnchant(Enchantment.EFFICIENCY, 4, true);
            enchanted.setItemMeta(enchMeta);
            RaidLootTag.mark(enchanted, "R5-single");
            assertTrue(RaidLootTag.clearToVanilla(enchanted));
            assertTrue(enchanted.hasItemMeta());
            assertEquals(4, enchanted.getItemMeta().getEnchantLevel(Enchantment.EFFICIENCY));

            // 2. Custom name only
            ItemStack named = new ItemStack(Material.GOLD_INGOT);
            ItemMeta namedMeta = named.getItemMeta();
            namedMeta.customName(Component.text("記念インゴット"));
            named.setItemMeta(namedMeta);
            RaidLootTag.mark(named, "R5-single");
            assertTrue(RaidLootTag.clearToVanilla(named));
            assertTrue(named.hasItemMeta());
            assertEquals(Component.text("記念インゴット"), named.getItemMeta().customName());

            // 3. Lore only
            ItemStack lored = new ItemStack(Material.IRON_INGOT);
            ItemMeta loreMeta = lored.getItemMeta();
            loreMeta.lore(List.of(Component.text("限定品")));
            lored.setItemMeta(loreMeta);
            RaidLootTag.mark(lored, "R5-single");
            assertTrue(RaidLootTag.clearToVanilla(lored));
            assertTrue(lored.hasItemMeta());
            assertEquals(List.of(Component.text("限定品")), lored.getItemMeta().lore());

            // 4. Durability damage only
            ItemStack damaged = new ItemStack(Material.IRON_SWORD);
            ItemMeta dmgMeta = damaged.getItemMeta();
            ((Damageable) dmgMeta).setDamage(15);
            damaged.setItemMeta(dmgMeta);
            RaidLootTag.mark(damaged, "R5-single");
            assertTrue(RaidLootTag.clearToVanilla(damaged));
            assertTrue(damaged.hasItemMeta());
            assertEquals(15, ((Damageable) damaged.getItemMeta()).getDamage());

            // 5. Foreign PDC key only
            ItemStack foreignPdc = new ItemStack(Material.EMERALD);
            ItemMeta pdcMeta = foreignPdc.getItemMeta();
            pdcMeta.getPersistentDataContainer()
                    .set(FOREIGN_PLUGIN_KEY, PersistentDataType.STRING, "keep-me");
            foreignPdc.setItemMeta(pdcMeta);
            RaidLootTag.mark(foreignPdc, "R5-single");
            assertTrue(RaidLootTag.clearToVanilla(foreignPdc));
            assertTrue(foreignPdc.hasItemMeta());
            assertEquals(
                    "keep-me",
                    foreignPdc
                            .getItemMeta()
                            .getPersistentDataContainer()
                            .get(FOREIGN_PLUGIN_KEY, PersistentDataType.STRING));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void markAndMarkActiveRunNeverCreateOrphanTagAndNeverOverwriteExistingRunId() {
        Server previous = BukkitServerTestSupport.install(PaperRuntime.defaultServer());
        try {
            ItemStack nullRun = new ItemStack(Material.GOLD_INGOT, 4);
            RaidLootTag.mark(nullRun, null);
            assertFalse(RaidLootTag.isRaidLoot(nullRun));
            assertNull(RaidLootTag.runId(nullRun));
            assertFalse(nullRun.hasItemMeta(), "mark(stack, null) must not create orphan meta");

            ItemStack blankRun = new ItemStack(Material.GOLD_INGOT, 4);
            RaidLootTag.mark(blankRun, "   ");
            assertFalse(RaidLootTag.isRaidLoot(blankRun));
            assertNull(RaidLootTag.runId(blankRun));
            assertFalse(blankRun.hasItemMeta(), "mark(stack, blank) must not create orphan meta");

            ItemStack activeNull = new ItemStack(Material.DIAMOND, 2);
            assertFalse(RaidLootTag.markActiveRun(activeNull, null));
            assertFalse(RaidLootTag.markActiveRun(activeNull, ""));
            assertFalse(RaidLootTag.markActiveRun(activeNull, " \t "));
            assertFalse(RaidLootTag.isRaidLoot(activeNull));
            assertNull(RaidLootTag.runId(activeNull));
            assertFalse(activeNull.hasItemMeta());

            // Existing runId must NEVER be overwritten by markActiveRun with another runId.
            ItemStack tagged = new ItemStack(Material.EMERALD, 3);
            assertTrue(RaidLootTag.markActiveRun(tagged, "R1-original"));
            assertEquals("R1-original", RaidLootTag.runId(tagged));
            assertFalse(
                    RaidLootTag.markActiveRun(tagged, "R2-newer"),
                    "markActiveRun must not overwrite an existing runId");
            assertEquals("R1-original", RaidLootTag.runId(tagged));
            assertTrue(RaidLootTag.isCurrentRunLoot(tagged, "R1-original"));
            assertFalse(RaidLootTag.isCurrentRunLoot(tagged, "R2-newer"));

            // Null and air stacks are safely ignored.
            assertNull(RaidLootTag.mark(null, "R1"));
            assertFalse(RaidLootTag.markActiveRun(null, "R1"));
            assertFalse(RaidLootTag.clearToVanilla(null));
            ItemStack air = new PaperRuntime.FakeItemStack(Material.AIR, 0, null);
            assertFalse(RaidLootTag.markActiveRun(air, "R1"));
            assertFalse(RaidLootTag.clearToVanilla(air));
            assertFalse(RaidLootTag.clearToVanilla(new ItemStack(Material.DIAMOND)));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    // =========================================================================
    // Shared headless Paper 26.2 Registry / ItemStack / ItemMeta / PDC runtime
    // =========================================================================

    /**
     * Package-private headless Paper 26.2 runtime bootstrap shared by all P5 unit tests.
     *
     * <p>Installs a deterministic {@link RegistryAccess} into {@code RegistryAccessHolder.INSTANCE}
     * once per JVM so Paper 26.2 API calls ({@link Material#isBlock()}, {@link Material#isAir()},
     * {@link ItemStack#ItemStack(Material, int)}, {@link Attribute}, {@link Enchantment},
     * {@link PotionEffectType}) work cleanly without a running Paper server or extra dependencies.
     */
    static final class PaperRuntime {
        private static final Set<String> AIR_BLOCKS = Set.of("AIR", "CAVE_AIR", "VOID_AIR");
        private static final Set<String> BLOCK_NAMES = collectStaticFieldNames(BlockType.class);
        private static final Set<String> ITEM_NAMES = collectStaticFieldNames(ItemType.class);

        private static final Map<NamespacedKey, BlockType> BLOCK_TYPES = new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, ItemType> ITEM_TYPES = new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, Attribute> ATTRIBUTES = new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, PotionEffectType> MOB_EFFECTS =
                new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, Enchantment> ENCHANTMENTS =
                new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, org.bukkit.inventory.MenuType> MENU_TYPES =
                new ConcurrentHashMap<>();
        private static final Map<NamespacedKey, org.bukkit.Sound> SOUNDS =
                new ConcurrentHashMap<>();

        private static final Logger SILENT_LOGGER = createSilentLogger();
        private static final ItemFactory ITEM_FACTORY = createItemFactory();
        @SuppressWarnings("deprecation")
        private static final org.bukkit.UnsafeValues UNSAFE_VALUES = createUnsafeValues();
        private static final PluginManager EMPTY_PLUGIN_MANAGER =
                BukkitServerTestSupport.proxy(PluginManager.class, (method, args) -> null);

        private static volatile boolean initialized;

        private PaperRuntime() {}

        static synchronized void ensureInitialized() {
            if (initialized) {
                return;
            }
            try {
                Class<?> holderClass =
                        Class.forName("io.papermc.paper.registry.RegistryAccessHolder");
                Field instanceField = holderClass.getDeclaredField("INSTANCE");
                instanceField.setAccessible(true);
                Optional<?> existing = (Optional<?>) instanceField.get(null);
                if (existing == null || existing.isEmpty()) {
                    RegistryAccess access = createRegistryAccess();
                    setStaticFinalField(instanceField, Optional.of(access));
                }
                initialized = true;
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(
                        "Failed to bootstrap headless Paper 26.2 RegistryAccess", ex);
            }
        }

        static Logger silentLogger() {
            return SILENT_LOGGER;
        }

        static ItemFactory itemFactory() {
            return ITEM_FACTORY;
        }

        static Server defaultServer() {
            return serverWith((method, args) -> null);
        }

        static Server serverWith(BiFunction<Method, Object[], Object> customHandler) {
            return BukkitServerTestSupport.server(
                    (method, args) -> {
                        Object custom = customHandler.apply(method, args);
                        if (custom != null) {
                            return custom;
                        }
                        return switch (method.getName()) {
                            case "getItemFactory" -> ITEM_FACTORY;
                            case "getUnsafe" -> UNSAFE_VALUES;
                            case "getPluginManager" -> EMPTY_PLUGIN_MANAGER;
                            case "getLogger" -> SILENT_LOGGER;
                            case "getOnlinePlayers" -> List.of();
                            default -> null;
                        };
                    });
        }

        static PersistentDataContainer newPdc() {
            return new InMemoryPdc(new LinkedHashMap<>());
        }

        static ItemMeta newItemMeta() {
            return createItemMetaProxy(new MetaState());
        }

        private static Set<String> collectStaticFieldNames(Class<?> type) {
            Set<String> names = new HashSet<>();
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    names.add(field.getName());
                }
            }
            return Set.copyOf(names);
        }

        private static Logger createSilentLogger() {
            Logger logger = Logger.getLogger("FuguRaidP5Test");
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.OFF);
            return logger;
        }

        private static void setStaticFinalField(Field field, Object value)
                throws ReflectiveOperationException {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            Object unsafe = unsafeField.get(null);
            Method staticFieldBase = unsafeClass.getMethod("staticFieldBase", Field.class);
            Method staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", Field.class);
            Method putObject =
                    unsafeClass.getMethod("putObject", Object.class, long.class, Object.class);
            Object base = staticFieldBase.invoke(unsafe, field);
            long offset = (Long) staticFieldOffset.invoke(unsafe, field);
            putObject.invoke(unsafe, base, offset, value);
        }

        private static RegistryAccess createRegistryAccess() {
            // Defer DynamicRegistry instantiation until after RegistryAccessHolder.INSTANCE is set,
            // because initializing a class implementing org.bukkit.Registry triggers Registry.<clinit>
            // which queries RegistryAccess.registryAccess().
            return new RegistryAccess() {
                private Registry<BlockType> blockRegistry;
                private Registry<ItemType> itemRegistry;
                private Registry<Attribute> attributeRegistry;
                private Registry<PotionEffectType> mobEffectRegistry;
                private Registry<Enchantment> enchantmentRegistry;
                private Registry<org.bukkit.inventory.MenuType> menuRegistry;
                private Registry<org.bukkit.Sound> soundRegistry;
                private Registry<Keyed> emptyRegistry;

                private synchronized Registry<BlockType> blockRegistry() {
                    if (blockRegistry == null) {
                        blockRegistry =
                                new DynamicRegistry<>(BLOCK_TYPES, PaperRuntime::resolveBlockType);
                    }
                    return blockRegistry;
                }

                private synchronized Registry<ItemType> itemRegistry() {
                    if (itemRegistry == null) {
                        itemRegistry =
                                new DynamicRegistry<>(ITEM_TYPES, PaperRuntime::resolveItemType);
                    }
                    return itemRegistry;
                }

                private synchronized Registry<Attribute> attributeRegistry() {
                    if (attributeRegistry == null) {
                        attributeRegistry =
                                new DynamicRegistry<>(
                                        ATTRIBUTES, PaperRuntime::createAttributeProxy);
                    }
                    return attributeRegistry;
                }

                private synchronized Registry<PotionEffectType> mobEffectRegistry() {
                    if (mobEffectRegistry == null) {
                        mobEffectRegistry =
                                new DynamicRegistry<>(MOB_EFFECTS, TestPotionEffectType::new);
                    }
                    return mobEffectRegistry;
                }

                private synchronized Registry<Enchantment> enchantmentRegistry() {
                    if (enchantmentRegistry == null) {
                        enchantmentRegistry =
                                new DynamicRegistry<>(ENCHANTMENTS, TestEnchantment::new);
                    }
                    return enchantmentRegistry;
                }

                private synchronized Registry<org.bukkit.inventory.MenuType> menuRegistry() {
                    if (menuRegistry == null) {
                        menuRegistry =
                                new DynamicRegistry<>(MENU_TYPES, PaperRuntime::createMenuTypeProxy);
                    }
                    return menuRegistry;
                }

                private synchronized Registry<org.bukkit.Sound> soundRegistry() {
                    if (soundRegistry == null) {
                        soundRegistry =
                                new DynamicRegistry<>(SOUNDS, PaperRuntime::createSoundProxy);
                    }
                    return soundRegistry;
                }

                private synchronized Registry<Keyed> emptyRegistry() {
                    if (emptyRegistry == null) {
                        emptyRegistry =
                                new DynamicRegistry<>(new ConcurrentHashMap<>(), key -> null);
                    }
                    return emptyRegistry;
                }

                @Override
                @SuppressWarnings({"unchecked", "rawtypes"})
                public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
                    if (type == BlockType.class) {
                        return (Registry) blockRegistry();
                    }
                    if (type == ItemType.class) {
                        return (Registry) itemRegistry();
                    }
                    if (type == Attribute.class) {
                        return (Registry) attributeRegistry();
                    }
                    if (type == PotionEffectType.class) {
                        return (Registry) mobEffectRegistry();
                    }
                    if (type == Enchantment.class) {
                        return (Registry) enchantmentRegistry();
                    }
                    if (type == org.bukkit.inventory.MenuType.class) {
                        return (Registry) menuRegistry();
                    }
                    if (type == org.bukkit.Sound.class) {
                        return (Registry) soundRegistry();
                    }
                    return (Registry) emptyRegistry();
                }

                @Override
                @SuppressWarnings({"unchecked", "rawtypes"})
                public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
                    if (registryKey == RegistryKey.BLOCK) {
                        return (Registry) blockRegistry();
                    }
                    if (registryKey == RegistryKey.ITEM) {
                        return (Registry) itemRegistry();
                    }
                    if (registryKey == RegistryKey.ATTRIBUTE) {
                        return (Registry) attributeRegistry();
                    }
                    if (registryKey == RegistryKey.MOB_EFFECT) {
                        return (Registry) mobEffectRegistry();
                    }
                    if (registryKey == RegistryKey.ENCHANTMENT) {
                        return (Registry) enchantmentRegistry();
                    }
                    if (registryKey == RegistryKey.MENU) {
                        return (Registry) menuRegistry();
                    }
                    if (registryKey == RegistryKey.SOUND_EVENT) {
                        return (Registry) soundRegistry();
                    }
                    return (Registry) emptyRegistry();
                }
            };
        }

        private static BlockType resolveBlockType(NamespacedKey key) {
            String upper = key.getKey().toUpperCase(Locale.ROOT);
            if (!BLOCK_NAMES.contains(upper)) {
                return null;
            }
            Material mat = safeMaterial(upper);
            boolean air = AIR_BLOCKS.contains(upper);
            return (BlockType)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {BlockType.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getKey", "key" -> key;
                                        case "isAir" -> air;
                                        case "asMaterial" -> mat;
                                        case "toString" -> "TestBlockType[" + key + "]";
                                        case "hashCode" -> key.hashCode();
                                        case "equals" ->
                                                args[0] == proxy
                                                        || (args[0] instanceof BlockType bt
                                                                && key.equals(bt.getKey()));
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static ItemType resolveItemType(NamespacedKey key) {
            String upper = key.getKey().toUpperCase(Locale.ROOT);
            if (!ITEM_NAMES.contains(upper)) {
                return null;
            }
            Material mat = safeMaterial(upper);
            int maxStack = inferMaxStackSize(upper);
            short maxDurability = inferMaxDurability(upper);
            return (ItemType)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {ItemType.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getKey", "key" -> key;
                                        case "asMaterial" -> mat;
                                        case "getMaxStackSize" -> maxStack;
                                        case "getMaxDurability" -> maxDurability;
                                        case "createItemStack" -> {
                                            int amount =
                                                    (args != null && args.length == 1)
                                                            ? ((Number) args[0]).intValue()
                                                            : 1;
                                            yield new FakeItemStack(mat, amount, null);
                                        }
                                        case "toString" -> "TestItemType[" + key + "]";
                                        case "hashCode" -> key.hashCode();
                                        case "equals" ->
                                                args[0] == proxy
                                                        || (args[0] instanceof ItemType it
                                                                && key.equals(it.getKey()));
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static org.bukkit.inventory.MenuType createMenuTypeProxy(NamespacedKey key) {
            return (org.bukkit.inventory.MenuType)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {org.bukkit.inventory.MenuType.Typed.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getKey", "key" -> key;
                                        case "typed" -> proxy;
                                        case "toString" -> "TestMenuType[" + key + "]";
                                        case "hashCode" -> key.hashCode();
                                        case "equals" ->
                                                args[0] == proxy
                                                        || (args[0]
                                                                        instanceof
                                                                        org.bukkit.inventory.MenuType
                                                                                mt
                                                                && key.equals(mt.getKey()));
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static org.bukkit.Sound createSoundProxy(NamespacedKey key) {
            return (org.bukkit.Sound)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {org.bukkit.Sound.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getKey", "key" -> key;
                                        case "toString" -> "TestSound[" + key + "]";
                                        case "hashCode" -> key.hashCode();
                                        case "equals" ->
                                                args[0] == proxy
                                                        || (args[0] instanceof org.bukkit.Sound snd
                                                                && key.equals(snd.getKey()));
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static Attribute createAttributeProxy(NamespacedKey key) {
            return (Attribute)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {Attribute.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getKey", "key" -> key;
                                        case "getTranslationKey", "translationKey" ->
                                                "attribute.name." + key.getKey();
                                        case "name" -> key.getKey().toUpperCase(Locale.ROOT);
                                        case "toString" -> "TestAttribute[" + key + "]";
                                        case "hashCode" -> key.hashCode();
                                        case "equals" ->
                                                args[0] == proxy
                                                        || (args[0] instanceof Attribute attr
                                                                && key.equals(attr.getKey()));
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static Material safeMaterial(String upper) {
            try {
                return Material.valueOf(upper);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        private static int inferMaxStackSize(String upper) {
            if ("ENDER_PEARL".equals(upper)
                    || "SNOWBALL".equals(upper)
                    || "EGG".equals(upper)
                    || "HONEY_BOTTLE".equals(upper)
                    || "BUCKET".equals(upper)
                    || upper.endsWith("_SIGN")
                    || upper.endsWith("_BANNER")) {
                return 16;
            }
            if ("TOTEM_OF_UNDYING".equals(upper)
                    || "BOW".equals(upper)
                    || "CROSSBOW".equals(upper)
                    || "SHIELD".equals(upper)
                    || "ENCHANTED_BOOK".equals(upper)
                    || "WRITABLE_BOOK".equals(upper)
                    || "WRITTEN_BOOK".equals(upper)
                    || "POTION".equals(upper)
                    || "SPLASH_POTION".equals(upper)
                    || "LINGERING_POTION".equals(upper)
                    || "BUNDLE".equals(upper)
                    || upper.endsWith("_BUNDLE")
                    || upper.endsWith("_SWORD")
                    || upper.endsWith("_AXE")
                    || upper.endsWith("_PICKAXE")
                    || upper.endsWith("_SHOVEL")
                    || upper.endsWith("_HOE")
                    || upper.endsWith("_HELMET")
                    || upper.endsWith("_CHESTPLATE")
                    || upper.endsWith("_LEGGINGS")
                    || upper.endsWith("_BOOTS")
                    || upper.endsWith("_BED")
                    || upper.endsWith("SHULKER_BOX")
                    || upper.startsWith("MUSIC_DISC_")) {
                return 1;
            }
            return 64;
        }

        private static short inferMaxDurability(String upper) {
            if (upper.endsWith("_SWORD")
                    || upper.endsWith("_AXE")
                    || upper.endsWith("_PICKAXE")
                    || upper.endsWith("_HELMET")
                    || upper.endsWith("_CHESTPLATE")
                    || upper.endsWith("_LEGGINGS")
                    || upper.endsWith("_BOOTS")
                    || "BOW".equals(upper)
                    || "CROSSBOW".equals(upper)) {
                return (short) 1561;
            }
            return 0;
        }

        @SuppressWarnings("deprecation")
        private static org.bukkit.UnsafeValues createUnsafeValues() {
            return BukkitServerTestSupport.proxy(
                    org.bukkit.UnsafeValues.class,
                    (method, args) ->
                            switch (method.getName()) {
                                case "serializeItem" -> {
                                    ItemStack stack = (ItemStack) args[0];
                                    String encoded =
                                            stack.getType().name() + ":" + stack.getAmount();
                                    yield encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                }
                                case "deserializeItem" -> {
                                    byte[] bytes = (byte[]) args[0];
                                    String decoded =
                                            new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                                    String[] parts = decoded.split(":", 2);
                                    if (parts.length != 2) {
                                        throw new IllegalArgumentException("Invalid fake item bytes");
                                    }
                                    Material mat = Material.valueOf(parts[0]);
                                    int amt = Integer.parseInt(parts[1]);
                                    yield new ItemStack(mat, amt);
                                }
                                default -> null;
                            });
        }

        private static ItemFactory createItemFactory() {
            return BukkitServerTestSupport.proxy(
                    ItemFactory.class,
                    (method, args) ->
                            switch (method.getName()) {
                                case "getItemMeta" -> {
                                    Material mat = (Material) args[0];
                                    yield (mat == null || mat.isAir()) ? null : newItemMeta();
                                }
                                case "isApplicable" -> true;
                                case "asMetaFor" ->
                                        args[0] == null ? null : ((ItemMeta) args[0]).clone();
                                case "equals" -> metaEquals((ItemMeta) args[0], (ItemMeta) args[1]);
                                default -> null;
                            });
        }

        private static boolean metaEquals(ItemMeta a, ItemMeta b) {
            if (a == b) {
                return true;
            }
            MetaState stateA = a == null ? new MetaState() : extractMetaState(a);
            MetaState stateB = b == null ? new MetaState() : extractMetaState(b);
            return stateA.contentEquals(stateB);
        }

        private static MetaState extractMetaState(ItemMeta meta) {
            if (meta != null && Proxy.isProxyClass(meta.getClass())) {
                InvocationHandler handler = Proxy.getInvocationHandler(meta);
                if (handler instanceof MetaInvocationHandler metaHandler) {
                    return metaHandler.state;
                }
            }
            return new MetaState();
        }

        private interface TestItemMeta extends ItemMeta, Damageable, Repairable {
            @Override
            TestItemMeta clone();
        }

        private static TestItemMeta createItemMetaProxy(MetaState state) {
            return (TestItemMeta)
                    Proxy.newProxyInstance(
                            PaperRuntime.class.getClassLoader(),
                            new Class<?>[] {TestItemMeta.class},
                            new MetaInvocationHandler(state));
        }

        private static Object defaultReturn(Class<?> type) {
            if (!type.isPrimitive() || type == void.class) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == float.class) {
                return 0f;
            }
            if (type == double.class) {
                return 0d;
            }
            if (type == char.class) {
                return '\0';
            }
            return null;
        }

        private record StoredPdcValue(Class<?> complexType, Object value) {}

        private static final class InMemoryPdc implements PersistentDataContainer {
            private final Map<NamespacedKey, StoredPdcValue> entries;

            private InMemoryPdc(Map<NamespacedKey, StoredPdcValue> entries) {
                this.entries = entries;
            }

            @Override
            public <P, C> void set(
                    NamespacedKey key, PersistentDataType<P, C> type, C value) {
                Objects.requireNonNull(key, "key");
                Objects.requireNonNull(type, "type");
                if (value == null) {
                    entries.remove(key);
                } else {
                    entries.put(key, new StoredPdcValue(type.getComplexType(), value));
                }
            }

            @Override
            public void remove(NamespacedKey key) {
                entries.remove(key);
            }

            @Override
            public <P, C> boolean has(NamespacedKey key, PersistentDataType<P, C> type) {
                StoredPdcValue stored = entries.get(key);
                return stored != null && type.getComplexType().isAssignableFrom(stored.complexType());
            }

            @Override
            public boolean has(NamespacedKey key) {
                return entries.containsKey(key);
            }

            @Override
            public <P, C> C get(NamespacedKey key, PersistentDataType<P, C> type) {
                StoredPdcValue stored = entries.get(key);
                if (stored == null || !type.getComplexType().isAssignableFrom(stored.complexType())) {
                    return null;
                }
                return type.getComplexType().cast(stored.value());
            }

            @Override
            public <P, C> C getOrDefault(
                    NamespacedKey key, PersistentDataType<P, C> type, C defaultValue) {
                C value = get(key, type);
                return value != null ? value : defaultValue;
            }

            @Override
            public Set<NamespacedKey> getKeys() {
                return Set.copyOf(entries.keySet());
            }

            @Override
            public boolean isEmpty() {
                return entries.isEmpty();
            }

            @Override
            public int getSize() {
                return entries.size();
            }

            @Override
            public void copyTo(PersistentDataContainer other, boolean replace) {
                if (other instanceof InMemoryPdc target) {
                    for (Map.Entry<NamespacedKey, StoredPdcValue> entry : entries.entrySet()) {
                        if (replace || !target.entries.containsKey(entry.getKey())) {
                            target.entries.put(entry.getKey(), entry.getValue());
                        }
                    }
                }
            }

            @Override
            public PersistentDataAdapterContext getAdapterContext() {
                return null;
            }

            @Override
            public byte[] serializeToBytes() throws IOException {
                return new byte[0];
            }

            @Override
            public void readFromBytes(byte[] bytes, boolean clear) throws IOException {
                if (clear) {
                    entries.clear();
                }
            }

            @Override
            public boolean equals(Object obj) {
                return obj instanceof InMemoryPdc other && entries.equals(other.entries);
            }

            @Override
            public int hashCode() {
                return entries.hashCode();
            }
        }

        private static final class MetaState {
            private final Map<NamespacedKey, StoredPdcValue> pdcEntries = new LinkedHashMap<>();
            private final InMemoryPdc pdc = new InMemoryPdc(pdcEntries);
            private Component customName;
            private String legacyDisplayName;
            private Component itemName;
            private String legacyItemName;
            private List<Component> lore;
            private List<String> legacyLore;
            private final Map<Enchantment, Integer> enchants = new LinkedHashMap<>();
            private final Set<ItemFlag> flags = EnumSet.noneOf(ItemFlag.class);
            private final ListMultimap<Attribute, AttributeModifier> attributeModifiers =
                    ArrayListMultimap.create();
            private Integer customModelData;
            private NamespacedKey itemModel;
            private Boolean enchantmentGlintOverride;
            private boolean unbreakable;
            private boolean hideTooltip;
            private int damage;
            private int repairCost;

            private MetaState copy() {
                MetaState copy = new MetaState();
                copy.pdcEntries.putAll(this.pdcEntries);
                copy.customName = this.customName;
                copy.legacyDisplayName = this.legacyDisplayName;
                copy.itemName = this.itemName;
                copy.legacyItemName = this.legacyItemName;
                copy.lore = this.lore == null ? null : new ArrayList<>(this.lore);
                copy.legacyLore = this.legacyLore == null ? null : new ArrayList<>(this.legacyLore);
                copy.enchants.putAll(this.enchants);
                copy.flags.addAll(this.flags);
                copy.attributeModifiers.putAll(this.attributeModifiers);
                copy.customModelData = this.customModelData;
                copy.itemModel = this.itemModel;
                copy.enchantmentGlintOverride = this.enchantmentGlintOverride;
                copy.unbreakable = this.unbreakable;
                copy.hideTooltip = this.hideTooltip;
                copy.damage = this.damage;
                copy.repairCost = this.repairCost;
                return copy;
            }

            private boolean contentEquals(MetaState other) {
                if (other == null) {
                    return false;
                }
                return pdcEntries.equals(other.pdcEntries)
                        && Objects.equals(customName, other.customName)
                        && Objects.equals(legacyDisplayName, other.legacyDisplayName)
                        && Objects.equals(itemName, other.itemName)
                        && Objects.equals(legacyItemName, other.legacyItemName)
                        && Objects.equals(lore, other.lore)
                        && Objects.equals(legacyLore, other.legacyLore)
                        && enchants.equals(other.enchants)
                        && flags.equals(other.flags)
                        && attributeModifiers.equals(other.attributeModifiers)
                        && Objects.equals(customModelData, other.customModelData)
                        && Objects.equals(itemModel, other.itemModel)
                        && Objects.equals(enchantmentGlintOverride, other.enchantmentGlintOverride)
                        && unbreakable == other.unbreakable
                        && hideTooltip == other.hideTooltip
                        && damage == other.damage
                        && repairCost == other.repairCost;
            }

            private int contentHashCode() {
                return Objects.hash(
                        pdcEntries,
                        customName,
                        legacyDisplayName,
                        itemName,
                        legacyItemName,
                        lore,
                        legacyLore,
                        enchants,
                        flags,
                        attributeModifiers,
                        customModelData,
                        itemModel,
                        enchantmentGlintOverride,
                        unbreakable,
                        hideTooltip,
                        damage,
                        repairCost);
            }
        }

        private static final class MetaInvocationHandler implements InvocationHandler {
            private final MetaState state;

            private MetaInvocationHandler(MetaState state) {
                this.state = state;
            }

            @Override
            @SuppressWarnings("unchecked")
            public Object invoke(Object proxy, Method method, Object[] rawArgs) {
                Object[] args = rawArgs == null ? new Object[0] : rawArgs;
                return switch (method.getName()) {
                    case "equals" ->
                            args[0] == proxy
                                    || (args[0] instanceof ItemMeta other
                                            && state.contentEquals(extractMetaState(other)));
                    case "hashCode" -> state.contentHashCode();
                    case "toString" -> "TestItemMeta";
                    case "clone" -> createItemMetaProxy(state.copy());
                    case "getPersistentDataContainer" -> state.pdc;
                    case "hasDisplayName", "hasCustomName" ->
                            state.customName != null || state.legacyDisplayName != null;
                    case "customName", "displayName" -> {
                        if (args.length == 0) {
                            yield state.customName;
                        }
                        state.customName = (Component) args[0];
                        yield null;
                    }
                    case "getDisplayName" ->
                            state.legacyDisplayName == null ? "" : state.legacyDisplayName;
                    case "setDisplayName" -> {
                        state.legacyDisplayName = (String) args[0];
                        yield null;
                    }
                    case "hasItemName" ->
                            state.itemName != null || state.legacyItemName != null;
                    case "itemName" -> {
                        if (args.length == 0) {
                            yield state.itemName;
                        }
                        state.itemName = (Component) args[0];
                        yield null;
                    }
                    case "getItemName" ->
                            state.legacyItemName == null ? "" : state.legacyItemName;
                    case "setItemName" -> {
                        state.legacyItemName = (String) args[0];
                        yield null;
                    }
                    case "hasLore" ->
                            (state.lore != null && !state.lore.isEmpty())
                                    || (state.legacyLore != null && !state.legacyLore.isEmpty());
                    case "lore" -> {
                        if (args.length == 0) {
                            yield state.lore == null ? null : List.copyOf(state.lore);
                        }
                        List<? extends Component> list = (List<? extends Component>) args[0];
                        state.lore = list == null ? null : new ArrayList<>(list);
                        yield null;
                    }
                    case "getLore" ->
                            state.legacyLore == null ? null : new ArrayList<>(state.legacyLore);
                    case "setLore" -> {
                        List<String> list = (List<String>) args[0];
                        state.legacyLore = list == null ? null : new ArrayList<>(list);
                        yield null;
                    }
                    case "hasEnchants" -> !state.enchants.isEmpty();
                    case "hasEnchant" -> state.enchants.containsKey((Enchantment) args[0]);
                    case "getEnchantLevel" ->
                            state.enchants.getOrDefault((Enchantment) args[0], 0);
                    case "getEnchants" -> Collections.unmodifiableMap(state.enchants);
                    case "addEnchant" -> {
                        state.enchants.put((Enchantment) args[0], (Integer) args[1]);
                        yield true;
                    }
                    case "removeEnchant" -> state.enchants.remove((Enchantment) args[0]) != null;
                    case "removeEnchantments" -> {
                        state.enchants.clear();
                        yield null;
                    }
                    case "getItemFlags" -> Collections.unmodifiableSet(state.flags);
                    case "addItemFlags" -> {
                        Collections.addAll(state.flags, (ItemFlag[]) args[0]);
                        yield null;
                    }
                    case "removeItemFlags" -> {
                        for (ItemFlag flag : (ItemFlag[]) args[0]) {
                            state.flags.remove(flag);
                        }
                        yield null;
                    }
                    case "hasItemFlag" -> state.flags.contains((ItemFlag) args[0]);
                    case "hasAttributeModifiers" -> !state.attributeModifiers.isEmpty();
                    case "getAttributeModifiers" -> {
                        if (args.length == 0) {
                            yield state.attributeModifiers.isEmpty()
                                    ? null
                                    : ArrayListMultimap.create(state.attributeModifiers);
                        }
                        if (args[0] instanceof Attribute attr) {
                            Collection<AttributeModifier> vals = state.attributeModifiers.get(attr);
                            yield vals.isEmpty() ? null : List.copyOf(vals);
                        }
                        yield ArrayListMultimap.create(state.attributeModifiers);
                    }
                    case "addAttributeModifier" ->
                            state.attributeModifiers.put(
                                    (Attribute) args[0], (AttributeModifier) args[1]);
                    case "setAttributeModifiers" -> {
                        state.attributeModifiers.clear();
                        if (args[0] instanceof Multimap<?, ?> mm) {
                            state.attributeModifiers.putAll(
                                    (Multimap<Attribute, AttributeModifier>) mm);
                        }
                        yield null;
                    }
                    case "removeAttributeModifier" -> {
                        if (args.length == 1 && args[0] instanceof Attribute attr) {
                            yield !state.attributeModifiers.removeAll(attr).isEmpty();
                        }
                        if (args.length == 2) {
                            yield state.attributeModifiers.remove(args[0], args[1]);
                        }
                        yield false;
                    }
                    case "hasCustomModelData" -> state.customModelData != null;
                    case "getCustomModelData" ->
                            state.customModelData == null ? 0 : state.customModelData;
                    case "setCustomModelData" -> {
                        state.customModelData = (Integer) args[0];
                        yield null;
                    }
                    case "hasItemModel" -> state.itemModel != null;
                    case "getItemModel" -> state.itemModel;
                    case "setItemModel" -> {
                        state.itemModel = (NamespacedKey) args[0];
                        yield null;
                    }
                    case "hasEnchantmentGlintOverride" -> state.enchantmentGlintOverride != null;
                    case "getEnchantmentGlintOverride" ->
                            Boolean.TRUE.equals(state.enchantmentGlintOverride);
                    case "setEnchantmentGlintOverride" -> {
                        state.enchantmentGlintOverride = (Boolean) args[0];
                        yield null;
                    }
                    case "isUnbreakable" -> state.unbreakable;
                    case "setUnbreakable" -> {
                        state.unbreakable = (Boolean) args[0];
                        yield null;
                    }
                    case "isHideTooltip" -> state.hideTooltip;
                    case "setHideTooltip" -> {
                        state.hideTooltip = (Boolean) args[0];
                        yield null;
                    }
                    case "hasDamage", "hasDamageValue" -> state.damage > 0;
                    case "getDamage" -> state.damage;
                    case "setDamage" -> {
                        state.damage = Math.max(0, (Integer) args[0]);
                        yield null;
                    }
                    case "resetDamage" -> {
                        state.damage = 0;
                        yield null;
                    }
                    case "hasRepairCost" -> state.repairCost > 0;
                    case "getRepairCost" -> state.repairCost;
                    case "setRepairCost" -> {
                        state.repairCost = Math.max(0, (Integer) args[0]);
                        yield null;
                    }
                    default -> defaultReturn(method.getReturnType());
                };
            }
        }

        static final class FakeItemStack extends ItemStack {
            private Material type;
            private int amount;
            private MetaState meta;

            FakeItemStack(Material type, int amount, MetaState meta) {
                super();
                this.type = Objects.requireNonNull(type, "type");
                this.amount = amount;
                this.meta = meta;
            }

            @Override
            public Material getType() {
                return type;
            }

            @Override
            public void setType(Material type) {
                this.type = Objects.requireNonNull(type, "type");
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public void setAmount(int amount) {
                this.amount = amount;
            }

            @Override
            public int getMaxStackSize() {
                return type.getMaxStackSize();
            }

            @Override
            public boolean isEmpty() {
                return type.isAir() || amount <= 0;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                if (type.isAir()) {
                    return null;
                }
                return createItemMetaProxy(meta == null ? new MetaState() : meta.copy());
            }

            @Override
            public boolean setItemMeta(ItemMeta itemMeta) {
                if (type.isAir()) {
                    return false;
                }
                if (itemMeta == null) {
                    this.meta = null;
                    return true;
                }
                this.meta = extractMetaState(itemMeta).copy();
                return true;
            }

            @Override
            public boolean isSimilar(ItemStack stack) {
                if (stack == null) {
                    return false;
                }
                if (stack == this) {
                    return true;
                }
                if (this.type != stack.getType()) {
                    return false;
                }
                boolean thisHasMeta = this.hasItemMeta();
                boolean otherHasMeta = stack.hasItemMeta();
                if (thisHasMeta != otherHasMeta) {
                    return false;
                }
                if (!thisHasMeta) {
                    return true;
                }
                return Objects.equals(this.getItemMeta(), stack.getItemMeta());
            }

            @Override
            public byte[] serializeAsBytes() {
                return (type.name() + ":" + amount)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }

            @Override
            public ItemStack clone() {
                return new FakeItemStack(type, amount, meta == null ? null : meta.copy());
            }

            @Override
            public boolean equals(Object obj) {
                return obj instanceof ItemStack other
                        && this.amount == other.getAmount()
                        && isSimilar(other);
            }

            @Override
            public int hashCode() {
                return Objects.hash(type, amount, meta == null ? 0 : meta.contentHashCode());
            }
        }

        private static final class DynamicRegistry<T extends Keyed> implements Registry<T> {
            private final Map<NamespacedKey, T> cache;
            private final Function<NamespacedKey, T> factory;

            private DynamicRegistry(
                    Map<NamespacedKey, T> cache, Function<NamespacedKey, T> factory) {
                this.cache = cache;
                this.factory = factory;
            }

            @Override
            public T get(NamespacedKey key) {
                if (key == null) {
                    return null;
                }
                T existing = cache.get(key);
                if (existing != null) {
                    return existing;
                }
                T created = factory.apply(key);
                if (created != null) {
                    T raced = cache.putIfAbsent(key, created);
                    return raced != null ? raced : created;
                }
                return null;
            }

            @Override
            public NamespacedKey getKey(T value) {
                return value == null ? null : value.getKey();
            }

            @Override
            public boolean hasTag(TagKey<T> key) {
                return false;
            }

            @Override
            public Tag<T> getTag(TagKey<T> key) {
                return null;
            }

            @Override
            public Collection<Tag<T>> getTags() {
                return List.of();
            }

            @Override
            public Stream<T> stream() {
                return cache.values().stream();
            }

            @Override
            public Stream<NamespacedKey> keyStream() {
                return cache.keySet().stream();
            }

            @Override
            public int size() {
                return cache.size();
            }

            @Override
            public Iterator<T> iterator() {
                return cache.values().iterator();
            }
        }

        private static final class TestPotionEffectType extends PotionEffectType {
            private final NamespacedKey key;

            private TestPotionEffectType(NamespacedKey key) {
                this.key = key;
            }

            @Override
            public NamespacedKey getKey() {
                return key;
            }

            @Override
            public String getTranslationKey() {
                return "effect.minecraft." + key.getKey();
            }

            @Override
            public String translationKey() {
                return getTranslationKey();
            }

            @Override
            public PotionEffect createEffect(int duration, int amplifier) {
                return new PotionEffect(this, duration, amplifier);
            }

            @Override
            public boolean isInstant() {
                return false;
            }

            @Override
            public PotionEffectTypeCategory getCategory() {
                return PotionEffectTypeCategory.NEUTRAL;
            }

            @Override
            public Color getColor() {
                return Color.WHITE;
            }

            @Override
            public double getDurationModifier() {
                return 1.0;
            }

            @Override
            public int getId() {
                return Math.abs(key.hashCode()) + 1;
            }

            @Override
            public String getName() {
                return key.getKey().toUpperCase(Locale.ROOT);
            }

            @Override
            public Map<Attribute, AttributeModifier> getEffectAttributes() {
                return Map.of();
            }

            @Override
            public double getAttributeModifierAmount(Attribute attribute, int effectAmplifier) {
                return 0.0;
            }

            @Override
            public PotionEffectType.Category getEffectCategory() {
                return PotionEffectType.Category.NEUTRAL;
            }

            @Override
            public boolean equals(Object obj) {
                return obj instanceof TestPotionEffectType other && key.equals(other.key);
            }

            @Override
            public int hashCode() {
                return key.hashCode();
            }
        }

        private static final class TestEnchantment extends Enchantment {
            private final NamespacedKey key;

            private TestEnchantment(NamespacedKey key) {
                this.key = key;
            }

            @Override
            public NamespacedKey getKey() {
                return key;
            }

            @Override
            public String getName() {
                return key.getKey().toUpperCase(Locale.ROOT);
            }

            @Override
            public int getMaxLevel() {
                return 5;
            }

            @Override
            public int getStartLevel() {
                return 1;
            }

            @Override
            public EnchantmentTarget getItemTarget() {
                return EnchantmentTarget.ALL;
            }

            @Override
            public boolean isTreasure() {
                return false;
            }

            @Override
            public boolean isCursed() {
                return false;
            }

            @Override
            public boolean conflictsWith(Enchantment other) {
                return false;
            }

            @Override
            public boolean canEnchantItem(ItemStack item) {
                return true;
            }

            @Override
            public Component displayName(int level) {
                return Component.text(key.getKey() + " " + level);
            }

            @Override
            public boolean isTradeable() {
                return true;
            }

            @Override
            public boolean isDiscoverable() {
                return true;
            }

            @Override
            public int getMinModifiedCost(int level) {
                return level;
            }

            @Override
            public int getMaxModifiedCost(int level) {
                return level + 10;
            }

            @Override
            public int getAnvilCost() {
                return 1;
            }

            @Override
            public EnchantmentRarity getRarity() {
                return EnchantmentRarity.COMMON;
            }

            @Override
            public float getDamageIncrease(int level, EntityCategory entityCategory) {
                return 0f;
            }

            @Override
            public float getDamageIncrease(int level, EntityType entityType) {
                return 0f;
            }

            @Override
            public Set<EquipmentSlotGroup> getActiveSlotGroups() {
                return Set.of(EquipmentSlotGroup.ANY);
            }

            @Override
            public Component description() {
                return Component.text(key.getKey());
            }

            @Override
            public RegistryKeySet<ItemType> getSupportedItems() {
                return null;
            }

            @Override
            public RegistryKeySet<ItemType> getPrimaryItems() {
                return null;
            }

            @Override
            public int getWeight() {
                return 1;
            }

            @Override
            public RegistryKeySet<Enchantment> getExclusiveWith() {
                return null;
            }

            @Override
            public String getTranslationKey() {
                return "enchantment.minecraft." + key.getKey();
            }

            @Override
            public String translationKey() {
                return getTranslationKey();
            }

            @Override
            public boolean equals(Object obj) {
                return obj instanceof TestEnchantment other && key.equals(other.key);
            }

            @Override
            public int hashCode() {
                return key.hashCode();
            }
        }
    }
}
