package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class B154Lane3A3BagsCurseAndLoreTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @TempDir Path tempDir;

    @Test
    void bagCurseRulesDetectsAppliedStoredPerEnchantAndLegacyPdcPlusNestedContainers() {
        // Pure applied + stored map resolution (without triggering Enchantment.<clinit>)
        Map<String, Integer> appliedOnly =
                BagCurseRules.effectiveEnchantsFromParts(
                        Map.of("minecraft:binding_curse", 1), Map.of(), null);
        assertEquals(1, appliedOnly.get(EnchantBridgeContract.BINDING_CURSE_KEY));
        assertTrue(EnchantBridgeContract.hasCurse(appliedOnly, EnchantBridgeContract.BINDING_CURSE_KEY));

        Map<String, Integer> storedBookOnly =
                BagCurseRules.effectiveEnchantsFromParts(
                        Map.of(), Map.of("minecraft:vanishing_curse", 3), null);
        assertEquals(3, storedBookOnly.get(EnchantBridgeContract.VANISHING_CURSE_KEY));
        assertTrue(EnchantBridgeContract.hasCurse(storedBookOnly, EnchantBridgeContract.VANISHING_CURSE_KEY));

        // Per-enchant >255 PDC on normal item & stored enchanted book
        Map<NamespacedKey, Object> bindingPdc = new LinkedHashMap<>();
        bindingPdc.put(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 2048);
        ItemStack boundArmor = new FakeItemStack(Material.DIAMOND_CHESTPLATE, 1, false, bindingPdc);
        assertEquals(2048, BagCurseRules.bindingLevel(boundArmor));
        assertEquals(0, BagCurseRules.vanishingLevel(boundArmor));
        assertTrue(BagCurseRules.hasBindingOrVanishingCurse(boundArmor));
        assertTrue(BagItems.cannotDeposit(boundArmor));

        Map<NamespacedKey, Object> vanishingBookPdc = new LinkedHashMap<>();
        vanishingBookPdc.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 1024);
        ItemStack vanishingBook =
                new FakeItemStack(Material.ENCHANTED_BOOK, 1, true, vanishingBookPdc);
        assertTrue(vanishingBook.getItemMeta() instanceof EnchantmentStorageMeta);
        assertEquals(1024, BagCurseRules.vanishingLevel(vanishingBook));
        assertTrue(BagCurseRules.hasBindingOrVanishingCurse(vanishingBook));
        assertTrue(BagItems.cannotDeposit(vanishingBook));

        // Legacy PDC pair
        Map<NamespacedKey, Object> legacyPdc = new LinkedHashMap<>();
        legacyPdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:vanishing_curse");
        legacyPdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), 777);
        ItemStack legacyCurse = new FakeItemStack(Material.DIAMOND_SWORD, 1, false, legacyPdc);
        assertEquals(777, BagCurseRules.vanishingLevel(legacyCurse));
        assertTrue(BagCurseRules.hasBindingOrVanishingCurse(legacyCurse));

        // Clean item is allowed
        Map<NamespacedKey, Object> sharpPdc = new LinkedHashMap<>();
        sharpPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        ItemStack sharpSword = new FakeItemStack(Material.DIAMOND_SWORD, 1, false, sharpPdc);
        assertEquals(0, BagCurseRules.bindingLevel(sharpSword));
        assertEquals(0, BagCurseRules.vanishingLevel(sharpSword));
        assertFalse(BagCurseRules.hasBindingOrVanishingCurse(sharpSword));
        assertFalse(BagItems.cannotDeposit(sharpSword));

        // BagInstance deposit & depositMatchingOnly reject cursed items while allowing clean items
        BagInstance bag = new BagInstance(UUID.randomUUID(), BagRarity.COMMON);
        assertEquals(1L, bag.deposit(sharpSword));
        assertEquals(0L, bag.deposit(boundArmor));
        assertEquals(0L, bag.deposit(vanishingBook));
        assertEquals(0L, bag.deposit(legacyCurse));
        assertEquals(0L, bag.depositMatchingOnly(legacyCurse));

        // Recursive container inspection (BundleMeta & BlockStateMeta) up to depth 4
        ItemStack bundle = fakeBundleStack(List.of(vanishingBook));
        assertTrue(BagCurseRules.hasBindingOrVanishingCurse(bundle));

        ItemStack shulker = fakeShulkerStack(new ItemStack[] {boundArmor});
        assertTrue(BagCurseRules.hasBindingOrVanishingCurse(shulker));

        // Air enum checks work offline
        assertTrue(BagCurseRules.isAir(null));
        assertTrue(BagCurseRules.isAir(Material.AIR));
        assertTrue(BagCurseRules.isAir(Material.CAVE_AIR));
        assertTrue(BagCurseRules.isAir(Material.VOID_AIR));
        assertFalse(BagCurseRules.isAir(Material.DIAMOND));
    }

    @Test
    void mergeBagLorePreservesBridgeAffixAndCustomLoreAndPlacesBagBeforeBridgeAffix() {
        Component customTop = Component.text("カスタム説明", NamedTextColor.LIGHT_PURPLE);
        Component oldBagTagged =
                Component.text("旧バッグ行", NamedTextColor.GRAY)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
        Component legacyBagLine = Component.text("空", NamedTextColor.DARK_GRAY);
        Component bridgeHeader =
                Component.text("✦ 実効 ×1", NamedTextColor.AQUA)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component bridgeStat =
                Component.text("防護 Lv100", NamedTextColor.GRAY)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component affixLine =
                Component.text("攻撃+ 5%", NamedTextColor.WHITE)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);
        Component customTail = Component.text("記念アイテム", NamedTextColor.GOLD);

        List<Component> existing =
                List.of(customTop, oldBagTagged, legacyBagLine, bridgeHeader, bridgeStat, affixLine, customTail);
        List<Component> freshBag = BagItems.buildBagLore(BagRarity.RARE, false);

        List<Component> merged = BagItems.mergeBagLore(existing, freshBag);
        List<String> plainLines = merged.stream().map(PLAIN::serialize).toList();

        assertFalse(plainLines.contains("旧バッグ行"));
        assertFalse(plainLines.contains("空"));
        assertTrue(plainLines.contains("カスタム説明"));
        assertTrue(plainLines.contains("中身あり — 取引・チェスト不可"));
        assertTrue(plainLines.contains("✦ 実効 ×1"));
        assertTrue(plainLines.contains("防護 Lv100"));
        assertTrue(plainLines.contains("攻撃+ 5%"));
        assertTrue(plainLines.contains("記念アイテム"));

        // Bag lines must appear cleanly BEFORE Bridge and Affix lines.
        int bagIdx = plainLines.indexOf("中身あり — 取引・チェスト不可");
        int bridgeIdx = plainLines.indexOf("✦ 実効 ×1");
        int affixIdx = plainLines.indexOf("攻撃+ 5%");
        assertTrue(bagIdx >= 0 && bridgeIdx > bagIdx && affixIdx > bridgeIdx);

        // Every emitted bag line carries the fugubags/bag_lore insertion marker.
        for (Component line : freshBag) {
            assertTrue(EnchantBridgeContract.isBagLoreInsertion(line.insertion()));
        }

        // Even if Bridge/Affix lines appeared before old bag lines, refreshed bag lines move before Bridge/Affix.
        List<Component> reordered =
                BagItems.mergeBagLore(
                        List.of(bridgeHeader, affixLine, oldBagTagged), freshBag);
        List<String> reorderedPlain = reordered.stream().map(PLAIN::serialize).toList();
        assertTrue(
                reorderedPlain.indexOf("中身あり — 取引・チェスト不可")
                        < reorderedPlain.indexOf("✦ 実効 ×1"));

        // Refreshing a FakeItemStack bag shell keeps Bridge/Affix lore intact.
        UUID bagId = UUID.randomUUID();
        BagInstance bag = new BagInstance(bagId, BagRarity.LEGENDARY);
        Map<NamespacedKey, Object> bagPdc = new LinkedHashMap<>();
        bagPdc.put(BagItems.INSTANCE_KEY, bagId.toString());
        bagPdc.put(BagItems.RARITY_KEY, BagRarity.LEGENDARY.name());
        bagPdc.put(BagItems.GENERATION_KEY, 0);
        FakeItemMeta shellMeta = new FakeItemMeta(false, bagPdc);
        shellMeta.lore = List.of(oldBagTagged, bridgeHeader, affixLine);
        ItemStack bagShell = new FakeItemStack(Material.BUNDLE, 1, shellMeta);
        BagItems.refreshLore(bagShell, bag);
        List<String> shellPlain = bagShell.getItemMeta().lore().stream().map(PLAIN::serialize).toList();
        assertTrue(shellPlain.contains("空"));
        assertTrue(shellPlain.contains("✦ 実効 ×1"));
        assertTrue(shellPlain.contains("攻撃+ 5%"));
        assertFalse(shellPlain.contains("旧バッグ行"));
    }

    @Test
    void bagCurseSpiInspectsStripsAndDeletesBagInstanceWithoutLeavingOrphanInStore() throws Exception {
        Path storePath = tempDir.resolve("bags.yml");
        BagStore store = new BagStore(storePath.toFile(), Logger.getLogger("BagSpiTest"));
        BagService service = new BagService(store, new BagGui());
        BagCurseSpi spi = service;

        BagInstance bag = store.create(BagRarity.EPIC);
        UUID bagId = bag.id();

        // Pre-populate slots directly (simulating legacy/pre-patch stored items inside bag)
        Map<NamespacedKey, Object> vanishHighPdc = new LinkedHashMap<>();
        vanishHighPdc.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        ItemStack vanishSword = new FakeItemStack(Material.DIAMOND_SWORD, 1, false, vanishHighPdc);

        Map<NamespacedKey, Object> vanishLowPdc = new LinkedHashMap<>();
        vanishingLegacyPair(vanishLowPdc, 3);
        ItemStack vanishBook = new FakeItemStack(Material.ENCHANTED_BOOK, 1, true, vanishLowPdc);

        ItemStack cleanDiamond = new FakeItemStack(Material.DIAMOND, 1, false, Map.of());
        bag.setSlot(0, cleanDiamond, 64L);
        bag.setSlot(1, vanishSword, 1L);
        bag.setSlot(2, vanishBook, 1L);

        assertEquals(2048, spi.maxVanishingLevelInBag(bagId));
        assertTrue(spi.bagHasVanishingContents(bagId));
        assertEquals(0, spi.maxVanishingLevelInBag(UUID.randomUUID()));
        assertFalse(spi.bagHasVanishingContents(UUID.randomUUID()));

        long revBefore = bag.revision();
        int cleared = spi.stripVanishingItemsInBag(bagId);
        assertEquals(2, cleared);
        assertTrue(bag.revision() > revBefore);
        assertFalse(spi.bagHasVanishingContents(bagId));
        assertEquals(0, spi.maxVanishingLevelInBag(bagId));
        assertFalse(bag.slot(0).isEmpty());
        assertTrue(bag.slot(1).isEmpty());
        assertTrue(bag.slot(2).isEmpty());
        assertTrue(Files.exists(storePath));

        // Deleting bag instance removes it from memory and persisted bags.yml with no orphan
        assertTrue(spi.deleteBagInstance(bagId));
        assertFalse(spi.deleteBagInstance(bagId));
        assertNull(store.get(bagId));
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storePath.toFile());
        assertFalse(yaml.contains("bags." + bagId));
    }

    @Test
    void listenerAnnotationsAndServiceContractMatchCurseProtectionRequirements() throws Exception {
        Method guiClick = BagGuiListener.class.getDeclaredMethod("onClick", InventoryClickEvent.class);
        EventHandler guiAnn = guiClick.getAnnotation(EventHandler.class);
        assertNotNull(guiAnn);
        assertEquals(EventPriority.HIGH, guiAnn.priority());
        assertTrue(guiAnn.ignoreCancelled());

        Method prepareAnvil =
                BagProtectListener.class.getDeclaredMethod("onPrepareAnvil", PrepareAnvilEvent.class);
        EventHandler anvilAnn = prepareAnvil.getAnnotation(EventHandler.class);
        assertNotNull(anvilAnn);
        assertEquals(EventPriority.HIGH, anvilAnn.priority());
        assertTrue(anvilAnn.ignoreCancelled());

        Method enchantItem =
                BagProtectListener.class.getDeclaredMethod("onEnchantItem", EnchantItemEvent.class);
        EventHandler enchantAnn = enchantItem.getAnnotation(EventHandler.class);
        assertNotNull(enchantAnn);
        assertEquals(EventPriority.HIGH, enchantAnn.priority());
        assertTrue(enchantAnn.ignoreCancelled());

        Method deathSweep =
                BagInteractListener.class.getDeclaredMethod("onDeathCurseSweep", PlayerDeathEvent.class);
        EventHandler deathAnn = deathSweep.getAnnotation(EventHandler.class);
        assertNotNull(deathAnn);
        assertEquals(EventPriority.HIGHEST, deathAnn.priority());
        assertTrue(deathAnn.ignoreCancelled());

        assertTrue(BagCurseSpi.class.isAssignableFrom(BagService.class));
    }

    private static void vanishingLegacyPair(Map<NamespacedKey, Object> pdc, int level) {
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "vanishing_curse");
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), level);
    }

    private static ItemStack fakeBundleStack(List<ItemStack> children) {
        PersistentDataContainer pdc = fakePdc(new LinkedHashMap<>());
        BundleMeta meta =
                (BundleMeta)
                        Proxy.newProxyInstance(
                                BundleMeta.class.getClassLoader(),
                                new Class<?>[] {BundleMeta.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "hasItems" -> children != null && !children.isEmpty();
                                            case "getItems" -> children == null ? List.of() : children;
                                            case "getEnchants" -> Map.of();
                                            case "hasEnchants" -> false;
                                            case "getPersistentDataContainer" -> pdc;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return new FakeItemStack(Material.BUNDLE, 1, new FakeItemMeta(meta));
    }

    private static ItemStack fakeShulkerStack(ItemStack[] contents) {
        PersistentDataContainer pdc = fakePdc(new LinkedHashMap<>());
        Inventory inv =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) ->
                                        "getContents".equals(method.getName())
                                                ? contents
                                                : defaultReturn(method.getReturnType()));
        Container containerState =
                (Container)
                        Proxy.newProxyInstance(
                                Container.class.getClassLoader(),
                                new Class<?>[] {Container.class, BlockState.class},
                                (proxy, method, args) ->
                                        "getInventory".equals(method.getName())
                                                ? inv
                                                : defaultReturn(method.getReturnType()));
        BlockStateMeta meta =
                (BlockStateMeta)
                        Proxy.newProxyInstance(
                                BlockStateMeta.class.getClassLoader(),
                                new Class<?>[] {BlockStateMeta.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "hasBlockState" -> true;
                                            case "getBlockState" -> containerState;
                                            case "getEnchants" -> Map.of();
                                            case "hasEnchants" -> false;
                                            case "getPersistentDataContainer" -> pdc;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return new FakeItemStack(Material.SHULKER_BOX, 1, new FakeItemMeta(meta));
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private final FakeItemMeta state;
        private ItemMeta proxyMeta;

        FakeItemStack(Material type, int amount, boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this(type, amount, new FakeItemMeta(storageMeta, pdc));
        }

        FakeItemStack(Material type, int amount, FakeItemMeta state) {
            this.type = type;
            this.amount = amount;
            this.state = state;
            this.proxyMeta = state == null ? null : state.proxyOrFixed();
        }

        @Override
        public Material getType() {
            return type;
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
        public boolean hasItemMeta() {
            return proxyMeta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return proxyMeta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.proxyMeta = itemMeta;
            return true;
        }

        @Override
        public byte[] serializeAsBytes() {
            return type.name().getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, state == null ? null : state.copy());
        }
    }

    private static final class FakeItemMeta {
        private final boolean storageMeta;
        private final Map<NamespacedKey, Object> pdc;
        private final ItemMeta fixedProxy;
        Component displayName;
        List<Component> lore = new ArrayList<>();

        FakeItemMeta(boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this.storageMeta = storageMeta;
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
            this.fixedProxy = null;
        }

        FakeItemMeta(ItemMeta fixedProxy) {
            this.storageMeta = false;
            this.pdc = new LinkedHashMap<>();
            this.fixedProxy = fixedProxy;
        }

        FakeItemMeta copy() {
            if (fixedProxy != null) {
                return new FakeItemMeta(fixedProxy);
            }
            FakeItemMeta copy = new FakeItemMeta(storageMeta, pdc);
            copy.displayName = displayName;
            copy.lore = new ArrayList<>(lore);
            return copy;
        }

        ItemMeta proxyOrFixed() {
            if (fixedProxy != null) {
                return fixedProxy;
            }
            PersistentDataContainer pdcProxy = fakePdc(pdc);
            Class<?>[] interfaces =
                    storageMeta
                            ? new Class<?>[] {EnchantmentStorageMeta.class}
                            : new Class<?>[] {ItemMeta.class};
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            interfaces,
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "displayName", "customName" -> {
                                            if (args != null && args.length == 1) {
                                                displayName = (Component) args[0];
                                                yield null;
                                            }
                                            yield displayName;
                                        }
                                        case "hasDisplayName", "hasCustomName" -> displayName != null;
                                        case "lore" -> {
                                            if (args != null && args.length == 1) {
                                                @SuppressWarnings("unchecked")
                                                List<? extends Component> next =
                                                        (List<? extends Component>) args[0];
                                                lore =
                                                        next == null
                                                                ? new ArrayList<>()
                                                                : new ArrayList<>(next);
                                                yield null;
                                            }
                                            yield List.copyOf(lore);
                                        }
                                        case "hasLore" -> !lore.isEmpty();
                                        case "getEnchants", "getStoredEnchants" -> Map.of();
                                        case "hasEnchants", "hasStoredEnchants" -> false;
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }
}
