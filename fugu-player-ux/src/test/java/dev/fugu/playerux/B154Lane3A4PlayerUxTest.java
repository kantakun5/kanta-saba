package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.junit.jupiter.api.Test;

class B154Lane3A4PlayerUxTest {
    @Test
    void deathKeepGuiPreservesLoreAndRendersTrueLevelsAndCurses() {
        List<Component> existing =
                List.of(
                        Component.text("元のLore行1", NamedTextColor.GRAY),
                        Component.text("固有アフィックス", NamedTextColor.GOLD)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX));
        Map<String, Integer> enchants = new LinkedHashMap<>();
        enchants.put("sharpness", 2048);
        enchants.put("vanishing_curse", 2048);
        enchants.put("binding_curse", 1);

        List<Component> rendered =
                DeathKeepGui.buildDisplayLore(existing, enchants, true, "100.00", "80.00", "80");
        List<String> plainLines = rendered.stream().map(B154Lane3A4PlayerUxTest::plain).toList();

        assertTrue(plainLines.contains("元のLore行1"));
        assertTrue(plainLines.contains("固有アフィックス"));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("ダメージ増加 Lv2048")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("束縛の呪い Lv1")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("消滅の呪い Lv2048")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("✔ 買い戻す")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("80.00 coin")));

        // Curse warning lines must be RED
        assertTrue(
                rendered.stream()
                        .anyMatch(
                                c ->
                                        plain(c).contains("消滅の呪い Lv2048")
                                                && NamedTextColor.RED.equals(c.color())));
        assertTrue(
                rendered.stream()
                        .anyMatch(
                                c ->
                                        plain(c).contains("束縛の呪い Lv1")
                                                && NamedTextColor.RED.equals(c.color())));

        // Bridge-marked lore skips redundant enchant lines, yet keeps existing lore + curse warning
        List<Component> bridgeLore =
                List.of(
                        Component.text("Bridge行", NamedTextColor.AQUA)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE));
        List<Component> withBridge =
                DeathKeepGui.buildDisplayLore(bridgeLore, enchants, false, "50.00", "40.00", "80");
        List<String> bridgePlain = withBridge.stream().map(B154Lane3A4PlayerUxTest::plain).toList();
        assertTrue(bridgePlain.contains("Bridge行"));
        assertFalse(bridgePlain.stream().anyMatch(s -> s.contains("ダメージ増加 Lv2048")));
        assertTrue(bridgePlain.stream().anyMatch(s -> s.contains("消滅の呪い Lv2048")));

        // Legacy Bridge header also suppresses duplicate enchant lines
        List<Component> legacyBridgeLore =
                List.of(Component.text(EnchantBridgeContract.LEGACY_BRIDGE_HEADER_FULL + " ダメージ増加"));
        List<Component> withLegacyBridge =
                DeathKeepGui.buildDisplayLore(
                        legacyBridgeLore, Map.of("sharpness", 2048), false, "10", "8", "80");
        assertFalse(
                withLegacyBridge.stream().anyMatch(c -> plain(c).contains("ダメージ増加 Lv2048")));
    }

    @Test
    void deathKeepGuiAndListenerInspectPdcAndBagCurseSpi() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(DeathKeepPricing.TRUE_LEVEL, 500);
        pdcMap.put(DeathKeepPricing.TRUE_KEY, "minecraft:looting");
        Map<String, Integer> resolved =
                DeathKeepGui.resolveEffectiveEnchants(Map.of("sharpness", 255), pdcView(pdcMap));
        assertEquals(2048, resolved.get("sharpness"));
        assertEquals(500, resolved.get("looting"));

        UUID bagWithVanishing = UUID.randomUUID();
        UUID cleanBag = UUID.randomUUID();
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        return bagWithVanishing.equals(bagId) ? 2048 : 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        return bagWithVanishing.equals(bagId);
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        return 0;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        return false;
                    }
                };
        PersistentDataContainerView badBagPdc =
                pdcView(Map.of(NamespacedKey.fromString("fugu:bag_instance"), bagWithVanishing.toString()));
        PersistentDataContainerView cleanBagPdc =
                pdcView(Map.of(NamespacedKey.fromString("fugu:bag_instance"), cleanBag.toString()));
        PersistentDataContainerView malformedBagPdc =
                pdcView(Map.of(NamespacedKey.fromString("fugu:bag_instance"), "not-a-uuid"));

        assertTrue(DeathKeepListener.hasBagVanishingContents(badBagPdc, () -> spi));
        assertFalse(DeathKeepListener.hasBagVanishingContents(cleanBagPdc, () -> spi));
        assertFalse(DeathKeepListener.hasBagVanishingContents(badBagPdc, () -> null));
        assertFalse(DeathKeepListener.hasBagVanishingContents(malformedBagPdc, () -> spi));
    }

    @Test
    void petGearGuiStripOnlyRemovesPetGearLineAndProtectsBridgeAffixBag() {
        Component bridgeLine =
                Component.text("✦ 実効 ダメージ増加 Lv2048", NamedTextColor.AQUA)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component affixLine =
                Component.text("攻撃 +12%", NamedTextColor.GOLD)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);
        Component bagLine =
                Component.text("バッグ", NamedTextColor.BLUE)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
        Component petLine =
                Component.text("ペットの与ダメ +100", NamedTextColor.GRAY)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_PET_GEAR);

        // Marker removal strips ONLY pet gear line regardless of position
        List<Component> stripped =
                PetGearGui.stripLoreLines(List.of(bridgeLine, affixLine, petLine), true);
        assertEquals(List.of(bridgeLine, affixLine), stripped);

        // Legacy ui flag without marker does NOT delete Bridge/Affix/Bag/legacy-Bridge lines
        assertEquals(List.of(bridgeLine), PetGearGui.stripLoreLines(List.of(bridgeLine), true));
        assertEquals(List.of(affixLine), PetGearGui.stripLoreLines(List.of(affixLine), true));
        assertEquals(List.of(bagLine), PetGearGui.stripLoreLines(List.of(bagLine), true));
        Component legacyHeader =
                Component.text(EnchantBridgeContract.LEGACY_BRIDGE_HEADER_COMPACT + " 修繕");
        assertEquals(List.of(legacyHeader), PetGearGui.stripLoreLines(List.of(legacyHeader), true));

        // Legacy ui flag without marker still strips unmarked old pet line
        Component legacyUnmarked = Component.text("防具点 8、強靭 2", NamedTextColor.GRAY);
        assertEquals(
                List.of(affixLine),
                PetGearGui.stripLoreLines(List.of(affixLine, legacyUnmarked), true));
        assertNull(PetGearGui.stripLoreLines(List.of(petLine), true));
    }

    @Test
    void petGearItemsAndWeaponMathCapLv2048AndExtremeLevelsSafely() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(DeathKeepPricing.TRUE_LEVEL, 1200);
        pdcMap.put(DeathKeepPricing.TRUE_KEY, "minecraft:smite");
        PersistentDataContainerView pdc = pdcView(pdcMap);

        assertEquals(2048, PetGearItems.resolveEnchantLevel("sharpness", 255, pdc));
        assertEquals(1200, PetGearItems.resolveEnchantLevel("smite", 5, pdc));
        assertEquals(255, PetGearItems.resolveEnchantLevel("bane_of_arthropods", 255, pdc));

        // Lv2048 exact values within cap
        assertEquals(1024.5d, PetWeaponMath.enchantBonus(2048, 0, 0, false, false), 1.0e-9);
        assertEquals(5120.0d, PetWeaponMath.enchantBonus(0, 2048, 0, true, false), 1.0e-9);
        // Extreme levels clamp at MAX_ENCHANT_LEVEL (2048) and MAX_ENCHANT_BONUS_DAMAGE
        assertEquals(
                PetWeaponMath.enchantBonus(2048, 0, 0, false, false),
                PetWeaponMath.enchantBonus(Integer.MAX_VALUE, 0, 0, false, false),
                1.0e-9);
        double maxAll =
                PetWeaponMath.enchantBonus(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, true, true);
        assertTrue(Double.isFinite(maxAll));
        assertTrue(maxAll <= PetWeaponMath.MAX_ENCHANT_BONUS_DAMAGE);
        assertEquals(
                20,
                PetGearCombat.epf(
                        EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        0,
                        0,
                        0,
                        false,
                        false));
    }

    @Test
    void petGearListenerRejectsVanishingCurseAndFiltersOnRemove() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        assertTrue(PetGearListener.hasVanishingCurse(0, 0, pdcView(pdcMap)));
        assertTrue(PetGearListener.hasVanishingCurse(1, 0, pdcView(Map.of())));
        assertTrue(PetGearListener.hasVanishingCurse(0, 1, pdcView(Map.of())));
        assertFalse(PetGearListener.hasVanishingCurse(0, 0, pdcView(Map.of())));

        String msg = PetGearListener.equipCurseRejection(false, true);
        assertNotNull(msg);
        assertTrue(msg.contains("消滅の呪い"));
        assertNull(PetGearListener.equipCurseRejection(false, false));

        record GearPiece(String name, boolean vanishing) {}
        List<GearPiece> filtered =
                PetGearListener.filterNonVanishing(
                        List.of(
                                new GearPiece("helmet", false),
                                new GearPiece("vanish_sword", true),
                                new GearPiece("chest", false)),
                        GearPiece::vanishing);
        assertEquals(2, filtered.size());
        assertFalse(filtered.stream().anyMatch(GearPiece::vanishing));
    }

    @Test
    void deathKeepPricingContainerWithNullSlotsDoesNotThrowAndQuotesContents() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 50_000L, 0.8d);
        ItemStack[] nullableSlots = new ItemStack[] {null, null, null};
        Inventory invProxy =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (p, m, a) -> "getContents".equals(m.getName()) ? nullableSlots : null);
        Container containerProxy =
                (Container)
                        Proxy.newProxyInstance(
                                Container.class.getClassLoader(),
                                new Class<?>[] {Container.class},
                                (p, m, a) -> "getInventory".equals(m.getName()) ? invProxy : null);
        BlockStateMeta blockMetaProxy =
                (BlockStateMeta)
                        Proxy.newProxyInstance(
                                BlockStateMeta.class.getClassLoader(),
                                new Class<?>[] {BlockStateMeta.class},
                                (p, m, a) -> {
                                    if ("hasBlockState".equals(m.getName())) {
                                        return true;
                                    }
                                    if ("getBlockState".equals(m.getName())) {
                                        return containerProxy;
                                    }
                                    return null;
                                });

        // BlockStateMeta with null slots inside ItemStack[] must not throw NPE
        DeathKeepPricing.ContainerQuote emptyContainerQuote =
                pricing.quoteMetaContents(null, blockMetaProxy, id -> java.util.Optional.empty(), 1);
        assertEquals(0L, emptyContainerQuote.totalMinor());
        assertEquals(0L, pricing.quoteContainerContents(nullableSlots, id -> java.util.Optional.empty(), 1).totalMinor());

        // Arrays.asList over sparse slots skips nulls and sums non-null entries accurately
        DeathKeepPricing.AppraisalItem diamond =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:diamond", 2, Map.of(), null, List.of(), false);
        List<DeathKeepPricing.AppraisalItem> sparseSlots = Arrays.asList(null, diamond, null);
        DeathKeepPricing.ContainerQuote sparseQuote =
                DeathKeepPricing.quoteItemCollection(
                        sparseSlots,
                        item -> item.amount() <= 0,
                        item -> pricing.quoteNode(item, id -> java.util.Optional.of(
                                new dev.fugu.api.economy.PriceOracleService.Quote(id, 450.0d, 7L, 0L, "test"))),
                        "container");
        assertEquals(90_000L, sparseQuote.totalMinor());
        assertEquals(7L, sparseQuote.maxVersion());
        assertEquals("container", sparseQuote.tag());
    }

    @Test
    void deathKeepListenerOnDeathBagHelperStripsVanishingContentsAndDeletesVanishingShell() {
        UUID bagId = UUID.randomUUID();
        AtomicInteger stripCalls = new AtomicInteger();
        AtomicInteger deleteCalls = new AtomicInteger();
        boolean[] hasVanishingContents = {true};
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID id) {
                        return hasVanishingContents[0] ? 2048 : 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID id) {
                        return bagId.equals(id) && hasVanishingContents[0];
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID id) {
                        if (bagId.equals(id)) {
                            stripCalls.incrementAndGet();
                            hasVanishingContents[0] = false;
                            return 1;
                        }
                        return 0;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID id) {
                        if (bagId.equals(id)) {
                            deleteCalls.incrementAndGet();
                            return true;
                        }
                        return false;
                    }
                };

        // Clean bag shell with vanishing contents: strips contents and keeps bag in escrow (false = not excluded)
        assertFalse(DeathKeepListener.resolveDeathBagVanishing(bagId, false, spi));
        assertEquals(1, stripCalls.get());
        assertEquals(0, deleteCalls.get());
        assertFalse(spi.bagHasVanishingContents(bagId));

        // Vanishing bag shell itself: deletes BagInstance to avoid orphan rows and excludes bag from escrow
        assertTrue(DeathKeepListener.resolveDeathBagVanishing(bagId, true, spi));
        assertEquals(1, deleteCalls.get());

        // Pure query helper must not mutate SPI
        hasVanishingContents[0] = true;
        PersistentDataContainerView bagPdc =
                pdcView(Map.of(NamespacedKey.fromString("fugu:bag_instance"), bagId.toString()));
        assertTrue(DeathKeepListener.hasBagVanishingContents(bagPdc, () -> spi));
        assertEquals(1, stripCalls.get());
        assertEquals(1, deleteCalls.get());
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
