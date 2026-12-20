package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-309 Lane B wiring (harnessless, no Bukkit server): the {@code /shop claim} command guard and
 * tab completion, the reopened Companion equipment gate reaching the next BUY check, the fixed
 * {@link EquipmentOrderCoordinator} constructor contracts, and the {@code /fuguvillager status}
 * gate-token / {@code orders resolve} action-token mappings against a real SQLite journal.
 */
class B309EquipmentAndCommandWiringTest {

    @TempDir Path tempDir;

    private static Player playerProxy(UUID playerUuid, List<Object> sentMessages) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    String name = method.getName();
                    switch (name) {
                        case "getUniqueId" -> {
                            return playerUuid;
                        }
                        case "isOnline" -> {
                            return true;
                        }
                        case "getListeningPluginChannels" -> {
                            return Set.of();
                        }
                        case "sendMessage" -> {
                            sentMessages.add(args == null || args.length == 0 ? null : args[0]);
                            return null;
                        }
                        case "toString" -> {
                            return "b309-wiring-player";
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == (args == null ? null : args[0]);
                        }
                        default -> {
                            Class<?> type = method.getReturnType();
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type.isPrimitive()) {
                                return 0;
                            }
                            return null;
                        }
                    }
                };
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
    }

    private static VillagerPurchaseJournal initializeAt(Path db) throws Exception {
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        if (approval.getParent() != null) {
            Files.createDirectories(approval.getParent());
        }
        Files.writeString(
                approval,
                VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        return VillagerPurchaseJournal.initializeNew(db, approval);
    }

    @Test
    void shopClaimWithUnwiredPluginSendsUnavailableMessageInsteadOfThrowing() {
        List<Object> sent = new ArrayList<>();
        Player player = playerProxy(UUID.randomUUID(), sent);
        ShopCommand command = new ShopCommand(null);

        assertTrue(command.onCommand(player, null, "shop", new String[] {"claim"}));
        assertEquals(List.of("現在購入台帳が利用できないため受け取れません"), sent);
    }

    @Test
    void shopTabCompletionIncludesClaim() {
        ShopCommand command = new ShopCommand(null);

        List<String> all = command.onTabComplete(null, null, null, new String[] {""});
        assertTrue(all.contains("claim"), all::toString);
        assertTrue(all.contains("search"), all::toString);
        assertTrue(all.contains("sell"), all::toString);
        assertTrue(all.contains("classic"), all::toString);
        assertEquals(
                List.of("claim"),
                command.onTabComplete(null, null, null, new String[] {"clai"}));
    }

    @Test
    void openBridgeGateReachesBuyPermissionCheckPastTheGate() {
        // purchaseBlockedSupplier=false reopens the gate: handleBuy must proceed to the buy
        // permission check (proxy has none) instead of refusing with the stopped notice, and
        // must do so before any plugin access (plugin is null here).
        ShopCompanionBridge bridge = new ShopCompanionBridge(null, null, () -> false);
        ShopCompanionBridge.SessionState st = new ShopCompanionBridge.SessionState();
        Player player = playerProxy(UUID.randomUUID(), new ArrayList<>());
        var action =
                new ShopWireCodec.ShopAction(
                        "BUY", "general", "", 0, 1, 2, "EQ:example:dummy", "", "quote-1",
                        "order-op-1", 100L, 1L, 5L);

        bridge.handleBuy(player, st, action);

        assertEquals("購入権限がありません (fugu.villager.buy)", st.notice);
    }

    @Test
    void equipmentCoordinatorConstructorContractsExist() throws Exception {
        // Public 14-arg: default reopened acceptance.
        var public14 =
                EquipmentOrderCoordinator.class.getConstructor(
                        EquipmentOrderStore.class,
                        TraderEquipmentRegistry.class,
                        String.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        EquipmentOrderCoordinator.DummyOriginInventoryScanner.class,
                        EquipmentOrderCoordinator.InventorySpaceChecker.class,
                        Supplier.class,
                        boolean.class,
                        java.util.logging.Logger.class);
        assertTrue(Modifier.isPublic(public14.getModifiers()));
        assertEquals(14, public14.getParameterCount());

        // Public 15-arg: BooleanSupplier emergency-stop wiring.
        var public15 =
                EquipmentOrderCoordinator.class.getConstructor(
                        EquipmentOrderStore.class,
                        TraderEquipmentRegistry.class,
                        String.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        EquipmentOrderCoordinator.DummyOriginInventoryScanner.class,
                        EquipmentOrderCoordinator.InventorySpaceChecker.class,
                        Supplier.class,
                        boolean.class,
                        java.util.logging.Logger.class,
                        java.util.function.BooleanSupplier.class);
        assertTrue(Modifier.isPublic(public15.getModifiers()));
        assertEquals(15, public15.getParameterCount());

        // Package-private 15-arg boolean test seam is retained.
        var testSeam =
                EquipmentOrderCoordinator.class.getDeclaredConstructor(
                        EquipmentOrderStore.class,
                        TraderEquipmentRegistry.class,
                        String.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        Supplier.class,
                        EquipmentOrderCoordinator.DummyOriginInventoryScanner.class,
                        EquipmentOrderCoordinator.InventorySpaceChecker.class,
                        Supplier.class,
                        boolean.class,
                        java.util.logging.Logger.class,
                        boolean.class);
        assertTrue(!Modifier.isPublic(testSeam.getModifiers()));
        assertEquals(15, testSeam.getParameterCount());
    }

    @Test
    void purchaseGateStateTokensFollowJournalAndStopState() throws Exception {
        assertEquals(
                "FAIL_CLOSED_NO_JOURNAL", FuguVillagerCommand.purchaseGateState(null, null));

        VillagerPurchaseJournal journal = initializeAt(tempDir.resolve("purchase-orders.db"));
        try {
            VillagerPurchaseService open = new VillagerPurchaseService(journal, false);
            assertEquals("OPEN", FuguVillagerCommand.purchaseGateState(open, journal));
            assertEquals(0, FuguVillagerCommand.pendingOrderCount(open, journal));

            VillagerPurchaseService stopped = new VillagerPurchaseService(journal, true);
            assertEquals(
                    "STOPPED_BY_CONFIG", FuguVillagerCommand.purchaseGateState(stopped, journal));

            VillagerPurchaseService noJournal = new VillagerPurchaseService(null, false);
            assertEquals(
                    "FAIL_CLOSED_NO_JOURNAL",
                    FuguVillagerCommand.purchaseGateState(noJournal, noJournal.purchaseJournal()));
        } finally {
            journal.close();
        }
    }

    @Test
    void operatorResolveActionTokensMapToFixedActions() {
        assertEquals(
                VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED,
                FuguVillagerCommand.operatorResolveActionFor("complete-delivered"));
        assertEquals(
                VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS,
                FuguVillagerCommand.operatorResolveActionFor("reject-no-loss"));
        assertEquals(
                VillagerPurchaseService.OperatorResolveAction.ENABLE_MATERIAL_CLAIM,
                FuguVillagerCommand.operatorResolveActionFor("enable-material-claim"));
        assertEquals(
                VillagerPurchaseService.OperatorResolveAction.MARK_MATERIAL_RETURNED,
                FuguVillagerCommand.operatorResolveActionFor("mark-material-returned"));
        assertNotNull(FuguVillagerCommand.operatorResolveActionFor("COMPLETE_DELIVERED"));
        assertNull(FuguVillagerCommand.operatorResolveActionFor("no-such-action"));
        assertNull(FuguVillagerCommand.operatorResolveActionFor(null));
    }
}
