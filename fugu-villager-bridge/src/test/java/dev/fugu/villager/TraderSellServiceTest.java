package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class TraderSellServiceTest {
    @Test
    void isPlainMetaRejectsBundleMetaEvenWhenNonEmpty() {
        assertTrue(TraderSellService.isPlainMeta(null));
        assertTrue(TraderSellService.isPlainMeta(plainMeta()));
        assertFalse(TraderSellService.isPlainMeta(bundleMeta(true)));
        assertFalse(TraderSellService.isPlainMeta(bundleMeta(false)));
    }

    @Test
    void partialReturnProofRequiresChangedSlotFingerprintsAndDatReadBack() {
        // Gate-3 P2 (design §7.2 step 4): the inventory-restored portion of a partial return
        // is exactly the changed-slot set, and true requires the .dat proof over it.
        Map<Integer, String> before = Map.of(0, "a", 1, "b", 2, "c");
        Map<Integer, String> after = Map.of(0, "a", 1, "B2", 2, "c", 3, "d");
        assertEquals(Map.of(1, "B2", 3, "d"), TraderSellService.changedSlotFingerprints(before, after));
        assertEquals(Map.of(), TraderSellService.changedSlotFingerprints(before, before));
        assertEquals(Map.of(), TraderSellService.changedSlotFingerprints(before, null));
        assertEquals(
                Map.of(0, "a", 1, "b", 2, "c"),
                TraderSellService.changedSlotFingerprints(null, before));

        String sha = "e".repeat(64);
        assertTrue(TraderSellService.isRestoredDatProof(true, 5L, 5L, sha, true));
        assertTrue(TraderSellService.isRestoredDatProof(true, 9L, 5L, sha, true));
        assertFalse(TraderSellService.isRestoredDatProof(false, 9L, 5L, sha, true));
        assertFalse(TraderSellService.isRestoredDatProof(true, 4L, 5L, sha, true));
        assertFalse(TraderSellService.isRestoredDatProof(true, 9L, 5L, "short", true));
        assertFalse(TraderSellService.isRestoredDatProof(true, 9L, 5L, null, true));
        assertFalse(TraderSellService.isRestoredDatProof(true, 9L, 5L, sha, false));
    }

    @Test
    void isPlainMetaRejectsChargedCrossbowOnly() {
        assertFalse(TraderSellService.isPlainMeta(crossbowMeta(true)));
        assertTrue(TraderSellService.isPlainMeta(crossbowMeta(false)));
    }

    @Test
    void isPlainMetaRejectsNonEmptyPdcSoFixedTradersRejectRaidArtifacts() {
        assertFalse(TraderSellService.isPlainMeta(metaWithNonEmptyPdc()));
    }

    @Test
    void blackmarketAppraisesExtractedArtifactExactlyWithoutOracleOrEnchantBonus() {
        PersistentDataContainerView pdc =
                pdcFromMap(
                        Map.of(
                                TraderEnchantments.RAID_ARTIFACT_ID, "clockwork_heart",
                                TraderEnchantments.RAID_ARTIFACT_TIER, 3,
                                TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 6_500_000L));
        // Even if Oracle price is null/different and item carries enchant levels, artifact uses exact appraisal
        TraderSellService.SlotAppraisal app =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdc, false, true, false, false, 1_000L, 8_000, new int[] {5, 3}, 45, 2000, 2);
        assertTrue(app.sellable());
        assertEquals(6_500_000L, app.unitSellMinor());
        assertEquals(6_500_000L, app.baseMinor());
        assertEquals(0L, app.enchantBonusMinor());
        assertEquals(0, app.enchantLevels());
        assertFalse(app.gachaPrize());
        assertEquals("", app.rejectReason());
    }

    @Test
    void blackmarketRejectsInvalidArtifactWithoutFallingBackToOracle() {
        PersistentDataContainerView zeroVal =
                pdcFromMap(
                        Map.of(
                                TraderEnchantments.RAID_ARTIFACT_ID, "broken",
                                TraderEnchantments.RAID_ARTIFACT_TIER, 1,
                                TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 0L));
        TraderSellService.SlotAppraisal appZero =
                TraderSellService.appraiseBlackmarketNonBag(
                        zeroVal, false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appZero.sellable());
        assertEquals(0L, appZero.unitSellMinor());

        PersistentDataContainerView overflowVal =
                pdcFromMap(
                        Map.of(
                                TraderEnchantments.RAID_ARTIFACT_ID, "overflow",
                                TraderEnchantments.RAID_ARTIFACT_TIER, 4,
                                TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, Long.MAX_VALUE));
        TraderSellService.SlotAppraisal appOver =
                TraderSellService.appraiseBlackmarketNonBag(
                        overflowVal, false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appOver.sellable());
        assertEquals(0L, appOver.unitSellMinor());
    }

    @Test
    void blackmarketStrictlyRejectsUnextractedRaidLootSealedSkillAndRaidKey() {
        Map<NamespacedKey, Object> unextracted = new LinkedHashMap<>();
        unextracted.put(TraderEnchantments.RAID_LOOT, (byte) 1);
        unextracted.put(TraderEnchantments.RAID_ARTIFACT_ID, "unextracted_relic");
        unextracted.put(TraderEnchantments.RAID_ARTIFACT_TIER, 3);
        unextracted.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 5_000_000L);
        TraderSellService.SlotAppraisal appLoot =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(unextracted), false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appLoot.sellable());
        assertEquals(0L, appLoot.unitSellMinor());

        PersistentDataContainerView sealed =
                pdcFromMap(Map.of(TraderEnchantments.RAID_SEALED_SKILL_TIER, 2));
        TraderSellService.SlotAppraisal appSealed =
                TraderSellService.appraiseBlackmarketNonBag(
                        sealed, false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appSealed.sellable());

        PersistentDataContainerView raidKey =
                pdcFromMap(Map.of(TraderEnchantments.RAID_KEY_TIER, 1));
        TraderSellService.SlotAppraisal appKey =
                TraderSellService.appraiseBlackmarketNonBag(
                        raidKey, false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appKey.sellable());

        Map<NamespacedKey, Object> runOnly = new LinkedHashMap<>();
        runOnly.put(TraderEnchantments.RAID_RUN_ID, "run-abc");
        runOnly.put(TraderEnchantments.RAID_ARTIFACT_ID, "run_relic");
        runOnly.put(TraderEnchantments.RAID_ARTIFACT_TIER, 2);
        runOnly.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 1_500_000L);
        TraderSellService.SlotAppraisal appRun =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(runOnly), false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(appRun.sellable());
        assertEquals(0L, appRun.unitSellMinor());
    }

    @Test
    void excludesRaidArtifactsAndBagsFromVanillaItemTradeLog() {
        PersistentDataContainerView artifactPdc =
                pdcFromMap(
                        Map.of(
                                TraderEnchantments.RAID_ARTIFACT_ID, "clockwork_heart",
                                TraderEnchantments.RAID_ARTIFACT_TIER, 3,
                                TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 6_500_000L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, artifactPdc));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(true, pdcFromMap(Map.of())));
        assertFalse(
                TraderSellService.shouldRecordVanillaSaleLog(
                        false, pdcFromMap(Map.of(TraderEnchantments.RAID_LOOT, (byte) 1))));
        assertFalse(
                TraderSellService.shouldRecordVanillaSaleLog(
                        false, pdcFromMap(Map.of(TraderEnchantments.RAID_RUN_ID, "run-1"))));

        assertTrue(TraderSellService.shouldRecordVanillaSaleLog(false, pdcFromMap(Map.of())));
        assertTrue(
                TraderSellService.shouldRecordVanillaSaleLog(
                        false, pdcFromMap(Map.of(TraderEnchantments.GACHA_PRIZE, (byte) 1))));
    }

    @Test
    void nonBlackmarketAndBlackmarketBagRoutesRejectRaidTaggedEmptyBags() {
        NamespacedKey bagInstance = NamespacedKey.fromString("fugu:bag_instance");
        PersistentDataContainerView cleanBag = pdcFromMap(Map.of(bagInstance, "bag-1"));
        TraderSellService.SlotAppraisal generalOk =
                TraderSellService.appraiseBagSlot(
                        cleanBag, true, true, 2_500_000L, 8_000, false, null, 45, 2000, 2);
        assertTrue(generalOk.sellable());
        assertEquals(2_000_000L, generalOk.unitSellMinor());
        assertEquals(0L, generalOk.enchantBonusMinor());

        for (Map.Entry<NamespacedKey, Object> blocked :
                Map.<NamespacedKey, Object>of(
                                TraderEnchantments.RAID_LOOT, (byte) 1,
                                TraderEnchantments.RAID_RUN_ID, "run-99",
                                TraderEnchantments.RAID_SEALED_SKILL_TIER, 2,
                                TraderEnchantments.RAID_KEY_TIER, 1)
                        .entrySet()) {
            Map<NamespacedKey, Object> tagged = new LinkedHashMap<>();
            tagged.put(bagInstance, "bag-tagged");
            tagged.put(blocked.getKey(), blocked.getValue());
            TraderSellService.SlotAppraisal generalRejected =
                    TraderSellService.appraiseBagSlot(
                            pdcFromMap(tagged), true, true, 2_500_000L, 8_000, false, null, 45, 2000, 2);
            assertFalse(generalRejected.sellable());
            assertEquals(0L, generalRejected.unitSellMinor());

            TraderSellService.SlotAppraisal bmRejected =
                    TraderSellService.appraiseBagSlot(
                            pdcFromMap(tagged), true, true, 2_500_000L, 8_000, true, new int[] {5}, 45, 2000, 2);
            assertFalse(bmRejected.sellable());
            assertEquals(0L, bmRejected.unitSellMinor());
        }
    }

    @Test
    void bossResidueAppraisalsRejectWithDedicatedMessageWhileOtherSpecialsKeepGenericMessage() {
        PersistentDataContainerView bossPdc =
                pdcFromMap(
                        Map.of(
                                NamespacedKey.fromString("fugu_bosslife:residue_id"),
                                "nikillum_blade_residue"));

        TraderSellService.SlotAppraisal bm =
                TraderSellService.appraiseBlackmarketNonBag(
                        bossPdc, false, true, false, false, 50_000L, 8_000, new int[0], 45, 2000, 2);
        assertFalse(bm.sellable());
        assertEquals(0L, bm.unitSellMinor());
        assertEquals("ボス残滓は買い取れません", bm.rejectReason());
        assertEquals(TraderSellService.BOSS_RESIDUE_REJECT_MESSAGE, bm.rejectReason());

        TraderSellService.SlotAppraisal bag =
                TraderSellService.appraiseBagSlot(
                        bossPdc, true, true, 2_500_000L, 8_000, false, null, 45, 2000, 2);
        assertFalse(bag.sellable());
        assertEquals(0L, bag.unitSellMinor());
        assertTrue(bag.isBag());
        assertEquals("ボス残滓は買い取れません", bag.rejectReason());

        Map<NamespacedKey, Object> mixedArtifact = new LinkedHashMap<>();
        mixedArtifact.put(TraderEnchantments.RAID_ARTIFACT_ID, "mixed_boss_relic");
        mixedArtifact.put(TraderEnchantments.RAID_ARTIFACT_TIER, 2);
        mixedArtifact.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 100_000L);
        mixedArtifact.put(
                NamespacedKey.fromString("fugu_bosslife:refined_id"), "nikillum_refined");
        TraderSellService.SlotAppraisal artifact =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(mixedArtifact),
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2);
        assertFalse(artifact.sellable());
        assertEquals(0L, artifact.unitSellMinor());
        assertEquals("ボス残滓は買い取れません", artifact.rejectReason());

        // Existing special items keep the generic rejection messages.
        TraderSellService.SlotAppraisal raidLoot =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(Map.of(TraderEnchantments.RAID_LOOT, (byte) 1)),
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2);
        assertFalse(raidLoot.sellable());
        assertEquals("特殊品のため買取不可", raidLoot.rejectReason());

        TraderSellService.SlotAppraisal sealed =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(Map.of(TraderEnchantments.RAID_SEALED_SKILL_TIER, 2)),
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2);
        assertFalse(sealed.sellable());
        assertEquals("特殊品のため買取不可", sealed.rejectReason());
    }

    @Test
    void blackmarketPreservesEnchantAppraisalGachaZeroBonusAndEmptyBagEightyPercent() {
        // Normal enchanted item: 80% of 10_000 Oracle = 8_000 + level 1 enchant bonus 4_500
        int[] levels = TraderEnchantments.extractLevels(Map.of("sharpness", 1), pdcFromMap(Map.of()));
        TraderSellService.SlotAppraisal enchanted =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(Map.of()), false, true, false, false, 10_000L, 8_000, levels, 45, 2000, 2);
        assertTrue(enchanted.sellable());
        assertEquals(8_000L, enchanted.baseMinor());
        assertEquals(4_500L, enchanted.enchantBonusMinor());
        assertEquals(12_500L, enchanted.unitSellMinor());
        assertFalse(enchanted.gachaPrize());

        // Gacha prize: enchant bonus must remain 0
        PersistentDataContainerView gachaPdc =
                pdcFromMap(Map.of(TraderEnchantments.GACHA_PRIZE, (byte) 1));
        int[] gachaLevels = TraderEnchantments.extractLevels(Map.of("sharpness", 5), gachaPdc);
        TraderSellService.SlotAppraisal gacha =
                TraderSellService.appraiseBlackmarketNonBag(
                        gachaPdc, false, true, false, false, 10_000L, 8_000, gachaLevels, 45, 2000, 2);
        assertTrue(gacha.sellable());
        assertEquals(8_000L, gacha.unitSellMinor());
        assertEquals(0L, gacha.enchantBonusMinor());
        assertTrue(gacha.gachaPrize());

        // Empty bag 80% buyback math regression check
        assertEquals(2_000_000L, TraderBuybackMath.listedSellMinor(2_500_000L, 8_000));
    }

    private static ItemMeta metaWithNonEmptyPdc() {
        PersistentDataContainer nonEmptyPdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("isEmpty".equals(method.getName())) {
                                        return false;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "hasDisplayName", "hasLore" -> false;
                                    case "getEnchants" -> Map.of();
                                    case "getPersistentDataContainer" -> nonEmptyPdc;
                                    default -> throw new UnsupportedOperationException(method.getName());
                                });
    }

    private static PersistentDataContainerView pdcFromMap(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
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
                                    throw new IllegalArgumentException("Type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            throw new UnsupportedOperationException(name);
                        });
    }

    private static ItemMeta plainMeta() {
        return metaProxy(ItemMeta.class, false, false);
    }

    private static BundleMeta bundleMeta(boolean hasItems) {
        return metaProxy(BundleMeta.class, hasItems, false);
    }

    private static CrossbowMeta crossbowMeta(boolean charged) {
        return metaProxy(CrossbowMeta.class, false, charged);
    }

    private static <T extends ItemMeta> T metaProxy(
            Class<T> iface, boolean bundleHasItems, boolean crossbowCharged) {
        PersistentDataContainer emptyPdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("isEmpty".equals(method.getName())) {
                                        return true;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        return iface.cast(
                Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[] {iface},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "hasDisplayName", "hasLore" -> false;
                                case "getEnchants" -> Map.of();
                                case "getPersistentDataContainer" -> emptyPdc;
                                case "hasItems" -> bundleHasItems;
                                case "hasChargedProjectiles" -> crossbowCharged;
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        }));
    }
}
