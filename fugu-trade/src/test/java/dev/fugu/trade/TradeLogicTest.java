package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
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
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class TradeLogicTest {
    @Test
    void cancelIsOnlySafeBeforeSettlement() {
        assertTrue(TradeLogic.canCancel(TradeSession.Phase.OFFERING));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.SETTLING));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.CAPTURED));
        assertFalse(TradeLogic.canCancel(TradeSession.Phase.DONE));
    }

    @Test
    void defaultTaxIsZeroPercentAndTaxFreeSettlementLineIsClean() throws Exception {
        assertEquals(0, TradeLogic.DEFAULT_TAX_PERCENT);
        assertEquals(0L, TradeLogic.taxMinor(10_000L, TradeLogic.DEFAULT_TAX_PERCENT));
        assertEquals(10_000L, TradeLogic.netMinor(10_000L, TradeLogic.DEFAULT_TAX_PERCENT));
        TradeLogic.SettlePlan plan = TradeLogic.SettlePlan.of(10_000L, 5_000L, 0);
        assertEquals(0L, plan.leftTax());
        assertEquals(0L, plan.rightTax());
        assertEquals(10_000L, plan.leftNet());
        assertEquals(5_000L, plan.rightNet());
        assertTrue(plan.coinsInvolved());
        assertEquals("税 0（対面直接取引は非課税）", TradeLogic.settlementTaxLine(0L, 0L, 2));
        String yaml = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(yaml.contains("tax-percent: 0"), yaml);
    }

    @Test
    void taxFloorTwoPercent() {
        assertEquals(0L, TradeLogic.taxMinor(0, 2));
        assertEquals(0L, TradeLogic.taxMinor(1, 2));
        assertEquals(0L, TradeLogic.taxMinor(49, 2));
        assertEquals(1L, TradeLogic.taxMinor(50, 2));
        assertEquals(2L, TradeLogic.taxMinor(100, 2));
        assertEquals(2L, TradeLogic.taxMinor(149, 2));
        assertEquals(3L, TradeLogic.taxMinor(150, 2));
        assertEquals(0L, TradeLogic.netMinor(0, 2));
        assertEquals(98L, TradeLogic.netMinor(100, 2));
        assertEquals(49L, TradeLogic.netMinor(50, 2));
    }

    @Test
    void treasuryShareFloorsHalfAndOddMinorBurns() {
        assertEquals(0L, TradeLogic.treasuryMinor(0, 50));
        assertEquals(0L, TradeLogic.burnMinor(0, 50));
        assertEquals(0L, TradeLogic.treasuryMinor(1, 50));
        assertEquals(1L, TradeLogic.burnMinor(1, 50));
        assertEquals(1L, TradeLogic.treasuryMinor(2, 50));
        assertEquals(1L, TradeLogic.burnMinor(2, 50));
        assertEquals(1L, TradeLogic.treasuryMinor(3, 50));
        assertEquals(2L, TradeLogic.burnMinor(3, 50));
        // 100.00 coin at scale 2 → tax 2.00 → treasury 1.00, burn 1.00, seller net 98.00
        assertEquals(200L, TradeLogic.taxMinor(10_000L, 2));
        assertEquals(100L, TradeLogic.treasuryMinor(200L, 50));
        assertEquals(100L, TradeLogic.burnMinor(200L, 50));
        assertEquals(9_800L, TradeLogic.netMinor(10_000L, 2));
        assertEquals(0L, TradeLogic.treasuryMinor(200L, 0));
        assertEquals(200L, TradeLogic.burnMinor(200L, 0));
        assertEquals(200L, TradeLogic.treasuryMinor(200L, 100));
        assertEquals(0L, TradeLogic.burnMinor(200L, 100));
        assertEquals(
                "税 2.00 / 0.00（半分は国庫へ）",
                TradeLogic.settlementTaxLine(200L, 0L, 2));
    }

    @Test
    void treasuryFailureBurnsTheShareAndRetryDoesNotPayAgain() {
        TaxSplit.FallbackMark mark = TaxSplit.FallbackMark.memory();
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult failed =
                TaxSplit.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor + ":pending=" + mark.pending());
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(failed.ok());
        assertTrue(failed.treasuryFellBack());
        assertFalse(failed.treasuryStuck());
        assertEquals(0L, failed.treasuryPaid());
        assertEquals(3L, failed.burned());
        assertEquals(3L, failed.treasuryPaid() + failed.burned());
        assertTrue(mark.pending());
        assertEquals(
                List.of("burn:2:pending=false", "treasury:1", "fallback:1:pending=true"), calls);

        calls.clear();
        TaxSplit.RouteResult retry =
                TaxSplit.route(
                                3L,
                                50,
                                minor -> {
                                    calls.add("treasury:" + minor);
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step + ":" + minor);
                                    return CompletableFuture.completedFuture(true);
                                },
                                mark)
                        .join();
        assertTrue(retry.ok());
        assertEquals(0L, retry.treasuryPaid());
        assertEquals(3L, retry.burned());
        assertEquals(List.of("burn:2", "fallback:1"), calls);
    }

    @Test
    void burnFailureDoesNotPayTreasury() {
        List<String> calls = new ArrayList<>();
        TaxSplit.RouteResult result =
                TaxSplit.route(
                                2L,
                                50,
                                minor -> {
                                    calls.add("treasury");
                                    return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                                },
                                (step, minor) -> {
                                    calls.add(step);
                                    return CompletableFuture.completedFuture(false);
                                },
                                TaxSplit.FallbackMark.memory())
                        .join();
        assertFalse(result.ok());
        assertEquals(List.of("burn"), calls);
    }

    @Test
    void itemOnlyHasZeroTax() {
        TradeLogic.SettlePlan plan = TradeLogic.SettlePlan.of(0, 0, 2);
        assertEquals(0L, plan.leftTax());
        assertEquals(0L, plan.rightTax());
        assertFalse(plan.coinsInvolved());
    }

    @Test
    void mixedAndOneSidedCoins() {
        TradeLogic.SettlePlan both = TradeLogic.SettlePlan.of(10_000L, 5_000L, 2);
        assertEquals(200L, both.leftTax());
        assertEquals(100L, both.rightTax());
        assertEquals(9_800L, both.leftNet());
        assertEquals(4_900L, both.rightNet());
        TradeLogic.SettlePlan one = TradeLogic.SettlePlan.of(10_000L, 0L, 2);
        assertEquals(200L, one.leftTax());
        assertEquals(0L, one.rightTax());
        assertEquals(0L, one.rightNet());
    }

    @Test
    void finalWindowThreeSeconds() {
        long t0 = 1_000_000L;
        assertFalse(TradeLogic.finalUnlocked(0, t0 + 10_000, 3_000));
        assertFalse(TradeLogic.finalUnlocked(t0, t0 + 2_999, 3_000));
        assertTrue(TradeLogic.finalUnlocked(t0, t0 + 3_000, 3_000));
        assertEquals(1L, TradeLogic.remainingWindowMs(t0, t0 + 2_999, 3_000));
        assertEquals(0L, TradeLogic.remainingWindowMs(t0, t0 + 3_000, 3_000));
    }

    @Test
    void confirmClearsOnOfferChange() {
        TradeLogic.ConfirmState st = new TradeLogic.ConfirmState();
        st.confirm(true, 10);
        st.confirm(false, 11);
        assertTrue(st.bothConfirmed());
        assertTrue(TradeLogic.finalUnlocked(st.bothConfirmedAtMs(), 11 + 3_000, 3_000));
        assertFalse(st.markFinal(true, 11 + 3_000, 3_000));
        assertTrue(st.markFinal(false, 11 + 3_000, 3_000));
        assertTrue(st.bothFinal());
        st.onOfferChanged();
        assertFalse(st.leftConfirmed());
        assertFalse(st.rightConfirmed());
        assertFalse(st.bothFinal());
        assertEquals(0L, st.bothConfirmedAtMs());
        assertFalse(st.markFinal(true, System.currentTimeMillis() + 10_000, 3_000));
    }

    @Test
    void emptyTradeDetected() {
        assertTrue(TradeLogic.bothSidesEmpty(0, 0, 0, 0));
        assertFalse(TradeLogic.bothSidesEmpty(1, 0, 0, 0));
        assertFalse(TradeLogic.bothSidesEmpty(0, 1, 0, 0));
    }

    @Test
    void idempotencyKeysAreStableAndHaveNoMillis() {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-hold-left", TradeLogic.idempotencyKey(id, "hold-left"));
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-sink-right", TradeLogic.idempotencyKey(id, "sink-right"));
        assertThrows(IllegalArgumentException.class, () -> TradeLogic.idempotencyKey(id, ""));
        String key = TradeLogic.idempotencyKey(id, "cap-left");
        assertEquals("trade-123e4567-e89b-12d3-a456-426614174000-cap-left", key);
        assertEquals(key, TradeLogic.idempotencyKey(id, "cap-left"));
    }

    @Test
    void fingerprintChangesWithCoinsOrItems() {
        byte[] diamond = "diamond".getBytes(StandardCharsets.UTF_8);
        String a = TradeLogic.offerFingerprint(100, java.util.Arrays.asList(diamond, null));
        String b = TradeLogic.offerFingerprint(100, java.util.Arrays.asList(diamond, null));
        String c = TradeLogic.offerFingerprint(101, java.util.Arrays.asList(diamond, null));
        String d =
                TradeLogic.offerFingerprint(
                        100, java.util.Arrays.asList("stone".getBytes(StandardCharsets.UTF_8), null));
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertNotEquals(a, d);
    }

    @Test
    void emptyBagAllowedFilledBagAndNestedForbidden() {
        assertFalse(TradeItemRules.rejectOffer(true, false, true, false));
        assertTrue(TradeItemRules.rejectOffer(true, true, true, false));
        assertTrue(TradeItemRules.rejectOffer(false, false, true, true));
        assertFalse(TradeItemRules.rejectOffer(false, false, true, false));
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false));
        assertEquals("内容入りバッグは取引できません（空なら可）", TradeItemRules.rejectReason(true, true, true, false));
        assertNull(TradeItemRules.rejectReason(true, false, true, false));
        assertTrue(TradeItemRules.isShulkerOrBundleName("RED_SHULKER_BOX"));
        assertTrue(TradeItemRules.isShulkerOrBundleName("BUNDLE"));
        assertTrue(TradeItemRules.isShulkerOrBundleName("WHITE_BUNDLE"));
        assertFalse(TradeItemRules.isShulkerOrBundleName("DIAMOND"));
        assertFalse(TradeItemRules.isShulkerOrBundleName("STONE"));
    }

    @Test
    void bossResidueNamespaceIsRejectedFromOffer() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        String ns = BossResidueCatalog.PDC_NAMESPACE + ":";
        assertFalse(TradeItemRules.hasBossResidue((PersistentDataContainerView) null));
        assertFalse(TradeItemRules.hasBossResidue(pdcWith()));
        assertTrue(TradeItemRules.hasBossResidue(
                pdcOf(ns + BossResidueCatalog.PDC_RESIDUE_ID, "nikillum_blade_residue")));
        assertTrue(TradeItemRules.hasBossResidue(
                pdcOf(ns + BossResidueCatalog.PDC_REFINED_ID, "nikillum_refined")));
        assertTrue(TradeItemRules.hasBossResidue(
                pdcOf(ns + BossResidueCatalog.PDC_BOSS_ONLY, (byte) 1)));
        assertTrue(TradeItemRules.hasBossResidue(
                pdcOf(ns + BossResidueCatalog.PDC_BOSS_ID, "nikillum")));
        assertTrue(TradeItemRules.hasBossResidue(
                pdcOf(ns + BossResidueCatalog.PDC_TIER, 2)));
        // Namespace-unit rule: future processed items in the same namespace are covered.
        assertTrue(TradeItemRules.hasBossResidue(pdcOf("fugu_bosslife:future_processed_id", "boss_dish")));
        assertTrue(TradeItemRules.hasBossResidue(pdcWith("fugu_bosslife:residue_id")));
        // Value type changes must NOT bypass protection.
        assertTrue(TradeItemRules.hasBossResidue(pdcOf("fugu_bosslife:residue_id", 42)));
        assertTrue(TradeItemRules.hasBossResidue(pdcOf("fugu_bosslife:boss_only", "yes")));

        // Offer-slot rejection: boss residue is rejected even for an otherwise plain item.
        assertTrue(TradeItemRules.rejectOffer(false, false, false, false, true));
        assertEquals(
                "ボス残滓は取引できません",
                TradeItemRules.rejectReason(false, false, false, false, true));
        assertEquals(
                "ボス残滓は取引できません",
                TradeItemRules.rejectReason(true, true, true, true, true));
        // Without the boss flag the existing bag/container behaviour is unchanged.
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false, false));
        assertNull(TradeItemRules.rejectReason(false, false, false, false, false));
        assertEquals(
                "内容入りバッグは取引できません（空なら可）",
                TradeItemRules.rejectReason(true, true, true, false, false));
        assertEquals(
                "中身のあるシュルカー/バンドルは取引できません",
                TradeItemRules.rejectReason(false, false, true, true, false));
    }

    @Test
    void bossResidueProtectionLeavesPlainAndOtherNamespaceItemsUnchanged() {
        assertFalse(TradeItemRules.hasBossResidue((PersistentDataContainerView) null));
        assertFalse(TradeItemRules.hasBossResidue(pdcWith()));
        assertFalse(TradeItemRules.hasBossResidue(pdcWith("fugu:gacha_prize")));
        assertFalse(TradeItemRules.hasBossResidue(pdcOf("fugu_bosslife_other:residue_id", "x")));
        assertFalse(TradeItemRules.hasBossResidue(pdcOf("fugu:residue_id", "x")));
        assertFalse(TradeItemRules.hasBossResidue(pdcWithNullKeys()));
        // ItemStack level: null / air / no-meta are not protected, boss PDC is.
        assertFalse(TradeItemRules.hasBossResidue((ItemStack) null));
        assertFalse(TradeItemRules.hasBossResidue(stackWithMeta(Material.PAPER, null)));
        assertFalse(TradeItemRules.hasBossResidue(stackWithMeta(Material.AIR,
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue"))));
        assertTrue(TradeItemRules.hasBossResidue(stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue"))));
        assertFalse(TradeItemRules.hasBossResidue(stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife_other:residue_id", "x"))));
    }

    @Test
    void bagSoftDepRejectReasonConnectionRejectsBossResidueItemStack() {
        // Connection test: ItemStack -> BagSoftDep (the delegate TradeService.tryPlace uses)
        // -> TradeItemRules. tryPlace itself stays untested here because TradeSession.isEmpty
        // uses Material.isAir() / the plugin constructor pulls Bukkit statics unavailable in
        // unit tests; the boss branch short-circuits before any bag-service lookup.
        ItemStack boss = stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue"));
        assertTrue(BagSoftDep.hasBossResidue(boss));
        assertEquals("ボス残滓は取引できません", BagSoftDep.rejectReason(boss));

        ItemStack refined = stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife:refined_id", "nikillum_refined"));
        assertTrue(BagSoftDep.hasBossResidue(refined));
        assertEquals("ボス残滓は取引できません", BagSoftDep.rejectReason(refined));

        assertFalse(BagSoftDep.hasBossResidue((ItemStack) null));
        assertNull(BagSoftDep.rejectReason(null));
        ItemStack airBoss = stackWithMeta(Material.AIR,
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue"));
        assertFalse(BagSoftDep.hasBossResidue(airBoss));
        assertNull(BagSoftDep.rejectReason(airBoss));
        assertFalse(BagSoftDep.hasBossResidue(stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife_other:residue_id", "x"))));
        assertFalse(BagSoftDep.hasBossResidue(stackWithMeta(Material.PAPER, null)));
    }

    @Test
    void ownAndPartnerSlotsDoNotOverlap() {
        for (int i = 0; i < 16; i++) {
            int own = TradeSlots.ownChestSlot(i);
            int partner = TradeSlots.partnerChestSlot(i);
            assertEquals(i, TradeSlots.ownIndex(own));
            assertEquals(i, TradeSlots.partnerIndex(partner));
            assertEquals(-1, TradeSlots.ownIndex(partner));
            assertEquals(-1, TradeSlots.partnerIndex(own));
            assertTrue(TradeSlots.isDivider(own + (4 - own % 9)));
        }
        assertEquals(-1, TradeSlots.ownIndex(45));
        assertEquals(45, TradeSlots.CONFIRM);
        assertEquals(53, TradeSlots.CANCEL);
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        for (String key : keys) {
            NamespacedKey nk = NamespacedKey.fromString(key);
            if (nk != null) {
                map.put(nk, (byte) 1);
            }
        }
        return pdcFromMap(map);
    }

    private static PersistentDataContainerView pdcOf(String key, Object value) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        NamespacedKey nk = NamespacedKey.fromString(key);
        if (nk != null) {
            map.put(nk, value);
        }
        return pdcFromMap(map);
    }

    private static PersistentDataContainerView pdcFromMap(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                NamespacedKey key = (NamespacedKey) args[0];
                                Object val = store.get(key);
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
                                    throw new IllegalArgumentException(
                                            "Type mismatch for " + args[0]);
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

    private static PersistentDataContainerView pdcWithNullKeys() {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "has" -> false;
                                    case "get" -> null;
                                    case "getKeys" -> null;
                                    case "isEmpty" -> true;
                                    default -> throw new UnsupportedOperationException(method.getName());
                                });
    }

    private static ItemStack stackWithMeta(Material type, PersistentDataContainer pdc) {
        ItemMeta meta = pdc == null ? null : metaWithPdc(pdc);
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static ItemMeta metaWithPdc(PersistentDataContainer pdc) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getEnchants" -> Map.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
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

    private static PersistentDataContainer pdcContainerOf(String key, Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString(key), value);
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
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
                                    throw new IllegalArgumentException(
                                            "Type mismatch for " + args[0]);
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

    @Test
    void b257DepositAndFinalRecheckRejectBossResidueAndBindingCurse() {
        // Deposit-time judgement (the same helper tryPlace delegates to).
        ItemStack boss = stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue"));
        assertEquals("ボス残滓は取引できません", TradeService.offerRejectReason(boss));
        ItemStack binding = stackWithMeta(Material.PAPER,
                pdcContainerOf("fugu:enchant_true_binding_curse", 1));
        assertEquals(TradeService.rejectBindingMessage(), TradeService.offerRejectReason(binding));
        // Plain item passes the same judgement.
        assertNull(TradeService.offerRejectReason(
                stackWithMeta(Material.PAPER, pdcContainerOf("fugu:some_key", "x"))));

        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        TradeSession session = new TradeSession(UUID.randomUUID(), left, "Left", right, "Right");
        assertNull(TradeService.firstBannedOfferReason(session), "empty session passes");

        // State change after deposit: a plain item is swapped for a banned one escrow-side.
        session.swapSlot(left, 0, stackWithMeta(Material.PAPER, pdcContainerOf("fugu:some_key", "x")));
        assertNull(TradeService.firstBannedOfferReason(session), "plain escrowed item may settle");
        session.swapSlot(left, 0, boss);
        assertEquals("ボス残滓は取引できません", TradeService.firstBannedOfferReason(session));

        // Rejection preserves ownership: the escrowed item is still held exactly once,
        // and taking it back twice yields it only the first time (no double return).
        assertEquals(1, session.itemCount(left));
        List<ItemStack> returned = session.takeAll(left);
        assertEquals(1, returned.size());
        assertTrue(session.takeAll(left).isEmpty(), "second takeAll must not return anything again");
        assertNull(TradeService.firstBannedOfferReason(session), "banned item removed: trade may proceed");

        // Binding curse appearing in escrow is likewise caught at final confirmation.
        session.swapSlot(right, 0, binding);
        assertEquals(TradeService.rejectBindingMessage(), TradeService.firstBannedOfferReason(session));
        assertEquals(1, session.itemCount(right), "partner escrow preserved after final rejection");
    }

    @Test
    void b257UndecidableItemStateFailsClosed() {
        ItemStack throwing = new ItemStack() {
            @Override
            public Material getType() {
                return Material.PAPER;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                throw new IllegalStateException("meta unavailable");
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
        assertEquals(TradeItemRules.UNDECIDABLE_REASON, TradeService.offerRejectReason(throwing));
        assertEquals(TradeItemRules.UNDECIDABLE_REASON,
                TradeService.firstBannedOfferReason((java.util.List<ItemStack>) null));
        assertEquals(TradeItemRules.UNDECIDABLE_REASON,
                TradeService.firstBannedOfferReason((TradeSession) null));
        // Empty/air entries are skipped, not treated as undecidable.
        assertNull(TradeService.firstBannedOfferReason(
                java.util.Arrays.asList(null, stackWithMeta(Material.AIR, null))));
    }

    @Test
    void sourcesDoNotImportSqlite() throws Exception {
        Path root = Path.of("src/main/java");
        assertTrue(Files.isDirectory(root), root.toAbsolutePath().toString());
        try (Stream<Path> walk = Files.walk(root)) {
            List<String> hits =
                    walk.filter(p -> p.toString().endsWith(".java"))
                            .flatMap(
                                    p -> {
                                        try {
                                            return Files.readAllLines(p).stream()
                                                    .filter(
                                                            line ->
                                                                    line.contains("import org.sqlite")
                                                                            || line.contains("import org.xerial")
                                                                            || line.contains("jdbc:sqlite"));
                                        } catch (Exception ex) {
                                            throw new RuntimeException(ex);
                                        }
                                    })
                            .toList();
            assertTrue(hits.isEmpty(), hits.toString());
        }
    }
}
