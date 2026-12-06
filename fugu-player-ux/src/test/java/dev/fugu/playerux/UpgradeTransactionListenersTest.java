package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.CoreLocalState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P1-04 & P1-05 (real DeathKeepUpgradeListener & PetUpgradeListener). */
final class UpgradeTransactionListenersTest {
    @Test
    void deathKeepUpgradeUnknownReusesExactIdemAndBlocksDifferentUpgrade(@TempDir Path tempDir) throws Exception {
        AtomicInteger captureMode = new AtomicInteger(1); // 1=exception(UNKNOWN), 0=OK
        List<String> holdIdems = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        CurrencyService currency = scriptableCurrency(captureMode, new AtomicBoolean(false), new AtomicBoolean(true), holdIdems, new ArrayList<>());
        Fixture fx = createFixture(tempDir, currency, new AtomicBoolean(true));
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000f01");
            Player player = fakePlayer(playerId, fx.world(), messages);
            fx.players().put(playerId, player);
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepUpgradeGui upgradeGui = new DeathKeepUpgradeGui(fx.plugin(), upgradeStore, pricing, fx.plugin().economy());
            UpgradeTransactionStore txStore = new UpgradeTransactionStore(fx.plugin());
            DeathKeepUpgradeListener listener = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), txStore);

            NamespacedKey actionKey = new NamespacedKey(fx.plugin(), "dk_upgrade_action");
            NamespacedKey typeKey = new NamespacedKey(fx.plugin(), "dk_upgrade_type");
            ItemStack discountBtn = buttonItem(Material.GOLD_INGOT, actionKey, "upgrade", typeKey, DeathKeepUpgradeType.DISCOUNT.name());
            ItemStack ttlBtn = buttonItem(Material.CLOCK, actionKey, "upgrade", typeKey, DeathKeepUpgradeType.TTL.name());

            DeathKeepUpgradeGui.Holder holder = new DeathKeepUpgradeGui.Holder(playerId, false);
            Inventory top = fakeInventory(27, holder, Map.of(DeathKeepUpgradeGui.DISCOUNT_SLOT, discountBtn, DeathKeepUpgradeGui.TTL_SLOT, ttlBtn));
            InventoryView view = proxyView(player, top);

            // 1) Click DISCOUNT -> OUTCOME_UNKNOWN -> PENDING_CHARGE persisted on disk
            listener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));
            assertEquals(1, holdIdems.size());
            assertTrue(txStore.pendingChargeFor(playerId).isPresent());
            assertEquals(0, upgradeStore.get(playerId).discountLevel());
            assertTrue(Files.exists(tempDir.resolve("upgrade-transactions.yml")));

            // 2) Click different upgrade (TTL) -> MUST be blocked without new charge
            listener.onClick(click(view, DeathKeepUpgradeGui.TTL_SLOT));
            assertEquals(1, holdIdems.size(), "different upgrade must not send a second charge");

            // 3) Restart store & click same upgrade (DISCOUNT) -> MUST replay EXACT same idem
            captureMode.set(0);
            UpgradeTransactionStore reloadedTxStore = new UpgradeTransactionStore(fx.plugin());
            DeathKeepUpgradeListener reloadedListener = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), reloadedTxStore);
            reloadedListener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));

            assertEquals(2, holdIdems.size());
            assertEquals(holdIdems.get(0), holdIdems.get(1), "retry must reuse identical idem");
            assertTrue(reloadedTxStore.pendingChargeFor(playerId).isEmpty());
            assertEquals(1, upgradeStore.get(playerId).discountLevel());
        } finally {
            fx.restore();
        }
    }

    @Test
    void deathKeepUpgradeSaveFailurePersistsPendingRefundAndCompletesAfterRestartSweep(@TempDir Path tempDir) throws Exception {
        AtomicBoolean coreActive = new AtomicBoolean(true);
        AtomicBoolean failRefund = new AtomicBoolean(true);
        List<String> holdIdems = new ArrayList<>();
        List<String> refundIdems = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        CurrencyService currency = scriptableCurrency(new AtomicInteger(0), failRefund, coreActive, holdIdems, refundIdems);
        Fixture fx = createFixture(tempDir, currency, coreActive);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000f02");
            Player player = fakePlayer(playerId, fx.world(), messages);
            fx.players().put(playerId, player);
            // Inject save failure on DeathKeepUpgradeStore
            DeathKeepUpgradeStore failingUpgradeStore = new DeathKeepUpgradeStore(
                    tempDir.resolve("deathkeep-upgrades.yml").toFile(),
                    fx.plugin().getLogger(),
                    DeathKeepUpgradeConfig.defaults(),
                    (yaml, target) -> false);
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepUpgradeGui upgradeGui = new DeathKeepUpgradeGui(fx.plugin(), failingUpgradeStore, pricing, fx.plugin().economy());
            UpgradeTransactionStore txStore = new UpgradeTransactionStore(fx.plugin());
            DeathKeepUpgradeListener listener = new DeathKeepUpgradeListener(
                    fx.plugin(), failingUpgradeStore, upgradeGui, null, null, fx.plugin().economy(), txStore);

            NamespacedKey actionKey = new NamespacedKey(fx.plugin(), "dk_upgrade_action");
            NamespacedKey typeKey = new NamespacedKey(fx.plugin(), "dk_upgrade_type");
            ItemStack discountBtn = buttonItem(Material.GOLD_INGOT, actionKey, "upgrade", typeKey, DeathKeepUpgradeType.DISCOUNT.name());
            DeathKeepUpgradeGui.Holder holder = new DeathKeepUpgradeGui.Holder(playerId, false);
            Inventory top = fakeInventory(27, holder, Map.of(DeathKeepUpgradeGui.DISCOUNT_SLOT, discountBtn));
            InventoryView view = proxyView(player, top);

            // Charge succeeds, store save fails, and refund fails (Core error) -> must persist PENDING_REFUND
            failRefund.set(true);
            listener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));

            assertEquals(1, holdIdems.size());
            assertEquals(1, refundIdems.size());
            assertTrue(txStore.hasPendingRefund(playerId));
            assertTrue(messages.stream().anyMatch(m -> m.contains("返金を保留中")));
            assertFalse(messages.stream().anyMatch(m -> m.contains("返金しました")));

            // Clicking again while refund pending is blocked
            listener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));
            assertEquals(1, holdIdems.size(), "new charge must be blocked while refund is pending");

            // Restart with healthy Core -> sweep via onJoin completes refund with exact refundIdem and deletes tx
            failRefund.set(false);
            UpgradeTransactionStore reloadedTxStore = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore.hasPendingRefund(playerId));
            String expectedRefundIdem = reloadedTxStore.pendingRefundsFor(playerId).get(0).refundIdem();
            DeathKeepUpgradeListener reloadedListener = new DeathKeepUpgradeListener(
                    fx.plugin(), failingUpgradeStore, upgradeGui, null, null, fx.plugin().economy(), reloadedTxStore);
            reloadedListener.onJoin(new PlayerJoinEvent(player, (net.kyori.adventure.text.Component) null));

            assertFalse(reloadedTxStore.hasPendingRefund(playerId));
            assertTrue(reloadedTxStore.allPendingRefunds().isEmpty());
            assertEquals("refund-deathkeep_upgrade-" + playerId + "-" + expectedRefundIdem, refundIdems.get(refundIdems.size() - 1));
            assertTrue(messages.stream().anyMatch(m -> m.contains("返金しました")));
        } finally {
            fx.restore();
        }
    }

    @Test
    void petUpgradeUnknownReusesIdemAndFailedPdcWritePersistsAndSweepsPendingRefund(@TempDir Path tempDir) throws Exception {
        AtomicInteger captureMode = new AtomicInteger(1); // UNKNOWN first
        AtomicBoolean failRefund = new AtomicBoolean(true);
        List<String> holdIdems = new ArrayList<>();
        List<String> refundIdems = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        CurrencyService currency = scriptableCurrency(captureMode, failRefund, new AtomicBoolean(true), holdIdems, refundIdems);
        Fixture fx = createFixture(tempDir, currency, new AtomicBoolean(true));
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000f03");
            UUID petId = UUID.fromString("00000000-0000-0000-0000-000000000a03");
            Player player = fakePlayer(playerId, fx.world(), messages);
            fx.players().put(playerId, player);
            Map<NamespacedKey, Object> petPdcMap = new LinkedHashMap<>();
            AtomicBoolean failPdcSet = new AtomicBoolean(false);
            Fox pet = fakeFox(petId, playerId, fx.world(), petPdcMap, failPdcSet);
            fx.entities().put(petId, pet);

            PetUpgradeStore petStore = new PetUpgradeStore(fx.plugin(), PetUpgradeConfig.defaults());
            PetPickupService pickupService = new PetPickupService(fx.plugin(), petStore);
            PetUpgradeGui upgradeGui = new PetUpgradeGui(fx.plugin(), petStore, fx.plugin().economy(), null);
            UpgradeTransactionStore txStore = new UpgradeTransactionStore(fx.plugin());
            PetUpgradeListener listener = new PetUpgradeListener(
                    fx.plugin(), petStore, upgradeGui, null, fx.plugin().economy(), txStore, pickupService);

            NamespacedKey actionKey = new NamespacedKey(fx.plugin(), "pet_upg_action");
            NamespacedKey typeKey = new NamespacedKey(fx.plugin(), "pet_upg_type");
            ItemStack attackBtn = buttonItem(Material.IRON_SWORD, actionKey, "upgrade", typeKey, PetUpgradeType.ATTACK.name());
            ItemStack healthBtn = buttonItem(Material.GOLDEN_APPLE, actionKey, "upgrade", typeKey, PetUpgradeType.HEALTH.name());

            PetUpgradeGui.Holder holder = new PetUpgradeGui.Holder(petId, playerId, false);
            Inventory top = fakeInventory(27, holder, Map.of(PetUpgradeGui.ATTACK_SLOT, attackBtn, PetUpgradeGui.HEALTH_SLOT, healthBtn));
            InventoryView view = proxyView(player, top);

            // 1) UNKNOWN -> retains PENDING_CHARGE, rejects different upgrade, replays identical idem for ATTACK
            listener.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));
            assertEquals(1, holdIdems.size());
            assertTrue(txStore.pendingChargeFor(playerId).isPresent());
            listener.onClick(click(view, PetUpgradeGui.HEALTH_SLOT));
            assertEquals(1, holdIdems.size());

            captureMode.set(0);
            listener.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));
            assertEquals(2, holdIdems.size());
            assertEquals(holdIdems.get(0), holdIdems.get(1));
            assertEquals(1, petStore.level(pet, PetUpgradeType.ATTACK));
            assertTrue(txStore.pendingChargeFor(playerId).isEmpty());
            assertTrue(pickupService.trackedPetsSnapshot().contains(petId));

            // 2) Next upgrade (HEALTH) succeeds charge, PDC write fails, refund fails -> PENDING_REFUND persisted -> sweep completes
            failPdcSet.set(true);
            failRefund.set(true);
            listener.onClick(click(view, PetUpgradeGui.HEALTH_SLOT));
            assertTrue(txStore.hasPendingRefund(playerId));
            assertEquals(0, petStore.level(pet, PetUpgradeType.HEALTH));
            assertTrue(messages.stream().anyMatch(m -> m.contains("返金を保留中")));

            failRefund.set(false);
            UpgradeTransactionStore reloadedTxStore = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore.hasPendingRefund(playerId));
            reloadedTxStore.sweepAllPendingRefunds(fx.plugin().economy(), fx.plugin().treasuryUuid(), fx.plugin());
            assertFalse(reloadedTxStore.hasPendingRefund(playerId));
            assertTrue(reloadedTxStore.allPendingRefunds().isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void r2N2DeathKeepCompleteChargeFailureSelfHealsOnRetryAndJoinWithoutExtraCharge(@TempDir Path tempDir) throws Exception {
        AtomicBoolean failCompleteCharge = new AtomicBoolean(true);
        AtomicBoolean sawPendingRecord = new AtomicBoolean(false);
        List<String> holdIdems = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        CurrencyService currency = scriptableCurrency(new AtomicInteger(0), new AtomicBoolean(false), new AtomicBoolean(true), holdIdems, new ArrayList<>());
        Fixture fx = createFixture(tempDir, currency, new AtomicBoolean(true));
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000f04");
            Player player = fakePlayer(playerId, fx.world(), messages);
            fx.players().put(playerId, player);
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepUpgradeGui upgradeGui = new DeathKeepUpgradeGui(fx.plugin(), upgradeStore, pricing, fx.plugin().economy());
            UpgradeTransactionStore.SyncPersistence hook = (yaml, target) -> {
                boolean hasPlayerTx = yaml.saveToString().contains(playerId.toString());
                if (hasPlayerTx) {
                    sawPendingRecord.set(true);
                } else if (sawPendingRecord.get() && failCompleteCharge.get()) {
                    return false;
                }
                yaml.save(target);
                return true;
            };
            UpgradeTransactionStore txStore = new UpgradeTransactionStore(
                    tempDir.resolve("upgrade-transactions.yml").toFile(), fx.plugin().getLogger(), hook);
            DeathKeepUpgradeListener listener = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), txStore, null);

            NamespacedKey actionKey = new NamespacedKey(fx.plugin(), "dk_upgrade_action");
            NamespacedKey typeKey = new NamespacedKey(fx.plugin(), "dk_upgrade_type");
            ItemStack discountBtn = buttonItem(Material.GOLD_INGOT, actionKey, "upgrade", typeKey, DeathKeepUpgradeType.DISCOUNT.name());
            DeathKeepUpgradeGui.Holder holder = new DeathKeepUpgradeGui.Holder(playerId, false);
            Inventory top = fakeInventory(27, holder, Map.of(DeathKeepUpgradeGui.DISCOUNT_SLOT, discountBtn));
            InventoryView view = proxyView(player, top);

            // 1) Charge succeeds & setLevel succeeds (Lv1), but completeCharge persistence fails -> PENDING_CHARGE remains
            listener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));
            assertEquals(1, holdIdems.size());
            assertEquals(1, upgradeStore.get(playerId).discountLevel());
            assertTrue(messages.stream().anyMatch(m -> m.contains("取引記録の完了保存に失敗")));
            assertFalse(messages.stream().anyMatch(m -> m.contains("強化完了")));

            // Reload from disk -> PENDING_CHARGE is still present; retry click self-heals WITHOUT re-charging or incrementing
            failCompleteCharge.set(false);
            UpgradeTransactionStore reloadedTxStore = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore.pendingChargeFor(playerId).isPresent());
            DeathKeepUpgradeListener reloadedListener = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), reloadedTxStore, null);
            reloadedListener.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));

            assertTrue(reloadedTxStore.pendingChargeFor(playerId).isEmpty());
            assertEquals(1, holdIdems.size(), "self-heal on retry must NOT charge again");
            assertEquals(1, upgradeStore.get(playerId).discountLevel(), "self-heal must NOT extra-increment level");

            // 2) Repeat failure for Lv2, then heal onJoin instead of click, and verify Lv3 proceeds cleanly afterwards
            sawPendingRecord.set(false);
            failCompleteCharge.set(true);
            UpgradeTransactionStore txStore2 = new UpgradeTransactionStore(
                    tempDir.resolve("upgrade-transactions.yml").toFile(), fx.plugin().getLogger(), hook);
            DeathKeepUpgradeListener listener2 = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), txStore2, null);
            listener2.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));
            assertEquals(2, holdIdems.size());
            assertEquals(2, upgradeStore.get(playerId).discountLevel());

            failCompleteCharge.set(false);
            UpgradeTransactionStore reloadedTxStore2 = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore2.pendingChargeFor(playerId).isPresent());
            DeathKeepUpgradeListener reloadedListener2 = new DeathKeepUpgradeListener(
                    fx.plugin(), upgradeStore, upgradeGui, null, null, fx.plugin().economy(), reloadedTxStore2, null);
            reloadedListener2.onJoin(new PlayerJoinEvent(player, (net.kyori.adventure.text.Component) null));

            assertTrue(reloadedTxStore2.pendingChargeFor(playerId).isEmpty());
            assertEquals(2, holdIdems.size(), "self-heal on join must NOT charge again");
            assertEquals(2, upgradeStore.get(playerId).discountLevel());

            reloadedListener2.onClick(click(view, DeathKeepUpgradeGui.DISCOUNT_SLOT));
            assertEquals(3, holdIdems.size());
            assertEquals(3, upgradeStore.get(playerId).discountLevel());
        } finally {
            fx.restore();
        }
    }

    @Test
    void r2N2PetCompleteChargeFailureSelfHealsOnRetryAndReconcileWithoutExtraCharge(@TempDir Path tempDir) throws Exception {
        AtomicBoolean failCompleteCharge = new AtomicBoolean(true);
        AtomicBoolean sawPendingRecord = new AtomicBoolean(false);
        List<String> holdIdems = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        CurrencyService currency = scriptableCurrency(new AtomicInteger(0), new AtomicBoolean(false), new AtomicBoolean(true), holdIdems, new ArrayList<>());
        Fixture fx = createFixture(tempDir, currency, new AtomicBoolean(true));
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000f05");
            UUID petId = UUID.fromString("00000000-0000-0000-0000-000000000a05");
            Player player = fakePlayer(playerId, fx.world(), messages);
            fx.players().put(playerId, player);
            Map<NamespacedKey, Object> petPdcMap = new LinkedHashMap<>();
            Fox pet = fakeFox(petId, playerId, fx.world(), petPdcMap, new AtomicBoolean(false));
            fx.entities().put(petId, pet);

            PetUpgradeStore petStore = new PetUpgradeStore(fx.plugin(), PetUpgradeConfig.defaults());
            PetPickupService pickupService = new PetPickupService(fx.plugin(), petStore);
            PetUpgradeGui upgradeGui = new PetUpgradeGui(fx.plugin(), petStore, fx.plugin().economy(), null);
            UpgradeTransactionStore.SyncPersistence hook = (yaml, target) -> {
                boolean hasPlayerTx = yaml.saveToString().contains(playerId.toString());
                if (hasPlayerTx) {
                    sawPendingRecord.set(true);
                } else if (sawPendingRecord.get() && failCompleteCharge.get()) {
                    return false;
                }
                yaml.save(target);
                return true;
            };
            UpgradeTransactionStore txStore = new UpgradeTransactionStore(
                    tempDir.resolve("upgrade-transactions.yml").toFile(), fx.plugin().getLogger(), hook);
            PetUpgradeListener listener = new PetUpgradeListener(
                    fx.plugin(), petStore, upgradeGui, null, fx.plugin().economy(), txStore, pickupService, null);

            NamespacedKey actionKey = new NamespacedKey(fx.plugin(), "pet_upg_action");
            NamespacedKey typeKey = new NamespacedKey(fx.plugin(), "pet_upg_type");
            ItemStack attackBtn = buttonItem(Material.IRON_SWORD, actionKey, "upgrade", typeKey, PetUpgradeType.ATTACK.name());
            PetUpgradeGui.Holder holder = new PetUpgradeGui.Holder(petId, playerId, false);
            Inventory top = fakeInventory(27, holder, Map.of(PetUpgradeGui.ATTACK_SLOT, attackBtn));
            InventoryView view = proxyView(player, top);

            // 1) Charge & PDC upgrade succeed (Lv1), completeCharge persistence fails -> warns player without claiming completion
            listener.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));
            assertEquals(1, holdIdems.size());
            assertEquals(1, petStore.level(pet, PetUpgradeType.ATTACK));
            assertTrue(messages.stream().anyMatch(m -> m.contains("取引記録の完了保存に失敗")));
            assertFalse(messages.stream().anyMatch(m -> m.contains("強化完了")));

            // Reload & retry click -> heals without extra charge or level bump
            failCompleteCharge.set(false);
            UpgradeTransactionStore reloadedTxStore = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore.pendingChargeFor(playerId).isPresent());
            PetUpgradeListener reloadedListener = new PetUpgradeListener(
                    fx.plugin(), petStore, upgradeGui, null, fx.plugin().economy(), reloadedTxStore, pickupService, null);
            reloadedListener.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));

            assertTrue(reloadedTxStore.pendingChargeFor(playerId).isEmpty());
            assertEquals(1, holdIdems.size());
            assertEquals(1, petStore.level(pet, PetUpgradeType.ATTACK));

            // 2) Fail completeCharge on Lv2, heal via periodic reconcileAppliedCharges, then Lv3 proceeds
            sawPendingRecord.set(false);
            failCompleteCharge.set(true);
            UpgradeTransactionStore txStore2 = new UpgradeTransactionStore(
                    tempDir.resolve("upgrade-transactions.yml").toFile(), fx.plugin().getLogger(), hook);
            PetUpgradeListener listener2 = new PetUpgradeListener(
                    fx.plugin(), petStore, upgradeGui, null, fx.plugin().economy(), txStore2, pickupService, null);
            listener2.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));
            assertEquals(2, holdIdems.size());
            assertEquals(2, petStore.level(pet, PetUpgradeType.ATTACK));

            failCompleteCharge.set(false);
            UpgradeTransactionStore reloadedTxStore2 = new UpgradeTransactionStore(fx.plugin());
            assertTrue(reloadedTxStore2.pendingChargeFor(playerId).isPresent());
            reloadedTxStore2.reconcileAppliedCharges(null, petStore);
            assertTrue(reloadedTxStore2.pendingChargeFor(playerId).isEmpty());

            PetUpgradeListener reloadedListener2 = new PetUpgradeListener(
                    fx.plugin(), petStore, upgradeGui, null, fx.plugin().economy(), reloadedTxStore2, pickupService, null);
            reloadedListener2.onClick(click(view, PetUpgradeGui.ATTACK_SLOT));
            assertEquals(3, holdIdems.size());
            assertEquals(3, petStore.level(pet, PetUpgradeType.ATTACK));
        } finally {
            fx.restore();
        }
    }

    private static InventoryClickEvent click(InventoryView view, int slot) {
        return new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
    }

    private static CurrencyService scriptableCurrency(
            AtomicInteger captureMode,
            AtomicBoolean failRefund,
            AtomicBoolean coreActive,
            List<String> holdIdems,
            List<String> refundIdems) {
        return new CurrencyService() {
            @Override
            public BalanceResult getBalance(BalanceRequest request) {
                return BalanceResult.error(FuguErrorCode.OK);
            }

            @Override
            public PostingResult postSourceReward(PostingRequest request) {
                return PostingResult.committed(new OperationId("src"), false);
            }

            @Override
            public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                holdIdems.add(request.idempotencyKey().value());
                return CompletableFuture.completedFuture(
                        PostingResult.held(new OperationId("hold-" + holdIdems.size()), false));
            }

            @Override
            public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                if (captureMode.get() == 1) {
                    return CompletableFuture.failedFuture(new RuntimeException("timeout"));
                }
                return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
            }

            @Override
            public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
                refundIdems.add(request.idempotencyKey().value());
                if (!coreActive.get() || failRefund.get()) {
                    return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
                }
                return CompletableFuture.completedFuture(PostingResult.committed(new OperationId("ref-" + refundIdems.size()), false));
            }
        };
    }

    private static ItemStack buttonItem(
            Material material,
            NamespacedKey actionKey,
            String action,
            NamespacedKey typeKey,
            String typeName) {
        Map<NamespacedKey, Object> map = Map.of(actionKey, action, typeKey, typeName);
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "get" -> map.get(a[0]);
                    case "has" -> map.containsKey(a[0]);
                    default -> null;
                });
        ItemMeta meta = (ItemMeta) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (p, m, a) -> "getPersistentDataContainer".equals(m.getName()) ? pdc : defaultValue(m.getReturnType()));
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }
        };
    }

    private static Inventory fakeInventory(int size, InventoryHolder holder, Map<Integer, ItemStack> items) {
        return (Inventory) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getSize" -> size;
                    case "getHolder" -> holder;
                    case "getType" -> InventoryType.CHEST;
                    case "getItem" -> items.get(a[0]);
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static InventoryView proxyView(Player player, Inventory top) {
        PlayerInventory bottom = (PlayerInventory) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (p, m, a) -> defaultValue(m.getReturnType()));
        return (InventoryView) Proxy.newProxyInstance(
                InventoryView.class.getClassLoader(),
                new Class<?>[] {InventoryView.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getPlayer" -> player;
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> bottom;
                    case "getInventory" -> ((Integer) a[0]) < top.getSize() ? top : bottom;
                    case "getItem" -> ((Integer) a[0]) < top.getSize() ? top.getItem((Integer) a[0]) : null;
                    case "convertSlot" -> a[0];
                    case "getType" -> InventoryType.CHEST;
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Fox fakeFox(
            UUID petId,
            UUID ownerId,
            World world,
            Map<NamespacedKey, Object> pdcMap,
            AtomicBoolean failSet) {
        org.bukkit.entity.AnimalTamer owner = (org.bukkit.entity.AnimalTamer) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.entity.AnimalTamer.class},
                (p, m, a) -> "getUniqueId".equals(m.getName()) ? ownerId : null);
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "get" -> pdcMap.get(a[0]);
                    case "set" -> {
                        if (failSet.get()) {
                            throw new IllegalStateException("pdc write failed");
                        }
                        pdcMap.put((NamespacedKey) a[0], a[2]);
                        yield null;
                    }
                    case "remove" -> {
                        pdcMap.remove(a[0]);
                        yield null;
                    }
                    case "has" -> pdcMap.containsKey(a[0]);
                    default -> null;
                });
        Location loc = new Location(world, 0, 64, 0);
        return (Fox) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {Fox.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> petId;
                    case "getType" -> org.bukkit.entity.EntityType.FOX;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "getFirstTrustedPlayer" -> owner;
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Player fakePlayer(UUID playerId, World world, List<String> messages) {
        Location loc = new Location(world, 0, 64, 0);
        return (Player) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> playerId;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "sendMessage" -> {
                        if (a.length > 0 && a[0] != null) {
                            messages.add(a[0].toString());
                        }
                        yield null;
                    }
                    default -> defaultValue(m.getReturnType());
                });
    }

    private record Fixture(
            FuguPlayerUxPlugin plugin,
            World world,
            Map<UUID, org.bukkit.entity.Entity> entities,
            Map<UUID, Player> players,
            Server previous) {
        void restore() {
            setBukkitServer(previous);
        }
    }

    private static Fixture createFixture(Path tempDir, CurrencyService currencyService, AtomicBoolean coreActive) throws Exception {
        Logger logger = Logger.getLogger("UpgradeTxTest");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);
        World world = (World) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (p, m, a) -> "getName".equals(m.getName()) ? "world" : defaultValue(m.getReturnType()));
        Map<UUID, org.bukkit.entity.Entity> entities = new LinkedHashMap<>();
        Map<UUID, Player> players = new LinkedHashMap<>();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-upg-test"), 1L);
        ControlPlaneService controlPlane = new ControlPlaneService() {
            @Override
            public AdoptResult adoptContract(AdoptRequest request) {
                return AdoptResult.ok(ctx, CoreLocalState.ACTIVE);
            }

            @Override
            public StatusResult status() {
                return coreActive.get()
                        ? new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(ctx))
                        : new StatusResult(FuguErrorCode.MAINTENANCE_REQUIRED, CoreLocalState.MAINTENANCE, Optional.empty());
            }
        };
        FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
        ServicesManager services = (ServicesManager) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {ServicesManager.class},
                (p, m, a) -> {
                    if ("getRegistration".equals(m.getName()) && a.length == 1) {
                        if (a[0] == CurrencyService.class) {
                            return new RegisteredServiceProvider<>(CurrencyService.class, currencyService, ServicePriority.Normal, plugin);
                        }
                        if (a[0] == ControlPlaneService.class) {
                            return new RegisteredServiceProvider<>(ControlPlaneService.class, controlPlane, ServicePriority.Normal, plugin);
                        }
                    }
                    return null;
                });
        Server server = (Server) Proxy.newProxyInstance(
                UpgradeTransactionListenersTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isPrimaryThread" -> true;
                    case "getServicesManager" -> services;
                    case "getEntity" -> entities.get(a[0]);
                    case "getPlayer" -> players.get(a[0]);
                    case "getLogger" -> logger;
                    default -> defaultValue(m.getReturnType());
                });
        Server prev = setBukkitServer(server);
        YamlConfiguration cfg = new YamlConfiguration();
        setField(JavaPlugin.class, plugin, "isEnabled", true);
        setField(JavaPlugin.class, plugin, "server", server);
        setField(JavaPlugin.class, plugin, "dataFolder", tempDir.toFile());
        setField(JavaPlugin.class, plugin, "newConfig", cfg);
        var desc = new org.bukkit.plugin.PluginDescriptionFile(
                "FuguPlayerUx", "0.1.0-UX", "dev.fugu.playerux.FuguPlayerUxPlugin");
        setField(JavaPlugin.class, plugin, "logger", logger);
        setField(JavaPlugin.class, plugin, "description", desc);
        setField(JavaPlugin.class, plugin, "pluginMeta", desc);
        setField(FuguPlayerUxPlugin.class, plugin, "economy", new EconomyClient(plugin));
        return new Fixture(plugin, world, entities, players, prev);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        Method alloc = unsafeClass.getMethod("allocateInstance", Class.class);
        return (T) alloc.invoke(unsafe, type);
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Server setBukkitServer(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            Server prev = (Server) field.get(null);
            field.set(null, server);
            return prev;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot update Bukkit.server", ex);
        }
    }
}
