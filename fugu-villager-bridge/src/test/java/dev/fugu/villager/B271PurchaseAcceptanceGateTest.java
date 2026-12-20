package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 受付d62765a7: purchase acceptance is stopped before any side effect. {@code tryBuy} (every
 * offer kind, including null/dummy input) and {@code tryCompanionBuy} (including a null trader
 * definition) refuse at the gate with fixed wording derived only from the player's pending
 * journal orders — no in-flight marker is taken, no {@code PREPARED} row is created, and nothing
 * is charged, removed, or delivered. The fixed notices distinguish coin-refund confirmed /
 * unknown / coin-zero / unresolved acquisition / legacy {@code RETURN_CONFIRMED} / other pending
 * without ever containing an order id, a player UUID, or a file path. Real Bukkit receipt and
 * recovery stay unverified in this harnessless module; the durable side is exercised against the
 * real SQLite journal through the service's test-only gate seam.
 */
final class B271PurchaseAcceptanceGateTest {

    @TempDir Path tempDir;

    private static final Pattern UUID_LIKE =
            Pattern.compile(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private Path dbPath() {
        return tempDir.resolve("purchase-orders.db");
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

    private static VillagerPurchaseJournal.OrderRecord pendingRecord(
            String orderId,
            UUID player,
            long priceMinor,
            VillagerPurchaseJournal.State state,
            VillagerPurchaseJournal.MaterialReturnState materialState,
            String snapshot,
            Long refundPriceMinor,
            boolean coinBound) {
        String chargeKey = "charge-" + orderId;
        String refundKey = chargeKey + "-refund-0";
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                player.toString(),
                snapshot.isBlank() ? "fixed" : "barter",
                "target-1",
                priceMinor,
                chargeKey,
                refundKey,
                refundPriceMinor,
                state,
                "reason-1",
                1_000L,
                1_300L,
                null,
                snapshot,
                materialState,
                coinBound ? 1_700L : null,
                coinBound ? refundKey : "");
    }

    private void assertFixedNoticeContainsNoIdentifiers(String message, String... forbidden) {
        for (String identifier : forbidden) {
            assertFalse(message.contains(identifier), "notice leaks identifier: " + identifier);
        }
        assertFalse(UUID_LIKE.matcher(message).find(), "notice contains a UUID-like identifier");
        assertFalse(message.contains("/"), "notice contains a path separator: " + message);
        assertFalse(message.contains("\\"), "notice contains a path separator: " + message);
        assertFalse(message.contains("purchase-orders"), "notice contains an internal file name");
        assertFalse(message.contains(".db"), "notice contains a database file name");
    }

    private static Player playerProxy(UUID playerUuid, List<Object> sentMessages) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getUniqueId".equals(name)) {
                        return playerUuid;
                    }
                    if ("sendMessage".equals(name)) {
                        sentMessages.add(args == null || args.length == 0 ? null : args[0]);
                        return null;
                    }
                    if ("isOnline".equals(name)) {
                        return true;
                    }
                    if ("getListeningPluginChannels".equals(name)) {
                        return java.util.Set.of();
                    }
                    if ("toString".equals(name)) {
                        return "harness-player";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == (args == null ? null : args[0]);
                    }
                    return defaultValue(method.getReturnType());
                };
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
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

    @SuppressWarnings("unchecked")
    private static Map<UUID, Boolean> inFlightOf(VillagerPurchaseService service) throws Exception {
        java.lang.reflect.Field field = VillagerPurchaseService.class.getDeclaredField("inFlight");
        field.setAccessible(true);
        return (Map<UUID, Boolean>) field.get(service);
    }

    private static TraderDefinition dummyTrader() {
        return new TraderDefinition(
                "trader-a",
                "A",
                "general",
                "farmer",
                "fixed",
                "model",
                1.0,
                false,
                false,
                false,
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void acceptanceGateDefaultsToReopenedAndNoPendingUsesFixedStoppedNotice() {
        // B-309: the static default gate is reopened; the fixed B-271 notices below remain the
        // wording used only while an individual service is stopped (purchases-enabled: false
        // equivalent, exercised through the test-only constructor in the tests below).
        assertFalse(
                VillagerPurchaseService.isPurchaseAcceptanceStopped(),
                "B-309 static default gate is reopened (false)");
        UUID player = UUID.randomUUID();
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(player, List.of());
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE, message);
        assertTrue(message.contains("購入受付を停止"));
        assertTrue(message.contains("照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(message, player.toString());

        // Another player's pending order does not change this player's notice.
        UUID other = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord others =
                pendingRecord(
                        "order-other-player",
                        other,
                        500L,
                        VillagerPurchaseJournal.State.PREPARED,
                        VillagerPurchaseJournal.MaterialReturnState.NONE,
                        "",
                        null,
                        false);
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(others)));
        // Null inputs never leak and fall back to the fixed stopped notice.
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(null, List.of(others)));
    }

    @Test
    void instanceGateDefaultsOpenAndTestOnlyStoppedInstanceStaysClosed() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal = initializeAt(db);
        // purchases-enabled default (true) equivalent: acceptance is open.
        assertFalse(
                new VillagerPurchaseService(journal, false).isAcceptanceStopped(),
                "B-309 default instance gate is reopened");
        // purchases-enabled: false equivalent: the test-only stopped instance stays closed.
        assertTrue(
                new VillagerPurchaseService(journal, true).isAcceptanceStopped(),
                "test-only stopped instance remains stoppable (emergency-stop equivalent)");
        journal.close();
    }

    @Test
    void unresolvedAcquisitionNoticeStatesUnknownAndMaterialPending() {
        UUID player = UUID.randomUUID();
        for (VillagerPurchaseJournal.MaterialReturnState materialState :
                new VillagerPurchaseJournal.MaterialReturnState[] {
                    VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_UNKNOWN,
                    VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING
                }) {
            VillagerPurchaseJournal.OrderRecord record =
                    pendingRecord(
                            "order-acq-" + materialState.name(),
                            player,
                            300L,
                            VillagerPurchaseJournal.State.PREPARED,
                            materialState,
                            "[\"aGVsbG8=\"]",
                            null,
                            false);
            assertTrue(record.hasUnresolvedMaterialAcquisition());
            String message =
                    VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                            player, List.of(record));
            assertEquals(
                    VillagerPurchaseService.PURCHASE_ACCEPTANCE_ACQUISITION_UNKNOWN_MESSAGE, message);
            assertTrue(message.contains("材料取得: 不明"), message);
            assertTrue(message.contains("材料の返却は照合待ち"), message);
            assertFalse(message.contains("コイン返金: 確定"), message);
            assertFixedNoticeContainsNoIdentifiers(
                    message, player.toString(), record.orderId());
        }
    }

    @Test
    void materialObligationNoticesDistinguishCoinConfirmedUnknownAndCoinZero() {
        UUID player = UUID.randomUUID();

        VillagerPurchaseJournal.OrderRecord coinConfirmed =
                pendingRecord(
                        "order-coin-confirmed-msg",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        true);
        assertTrue(coinConfirmed.isCoinRefundConfirmed());
        String confirmed =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(coinConfirmed));
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE, confirmed);
        assertTrue(confirmed.contains("コイン返金: 確定"), confirmed);
        assertTrue(confirmed.contains("材料の返却は照合待ち"), confirmed);
        assertFalse(confirmed.contains("コイン返金: 不明"), confirmed);
        assertFixedNoticeContainsNoIdentifiers(
                confirmed, player.toString(), coinConfirmed.orderId());

        VillagerPurchaseJournal.OrderRecord coinUnknown =
                pendingRecord(
                        "order-coin-unknown-msg",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        assertFalse(coinUnknown.isCoinRefundConfirmed());
        String unknown =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(coinUnknown));
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_UNKNOWN_MESSAGE, unknown);
        assertTrue(unknown.contains("コイン返金: 不明"), unknown);
        assertTrue(unknown.contains("材料の返却は照合待ち"), unknown);
        assertFalse(unknown.contains("コイン返金: 確定"), unknown);
        assertFixedNoticeContainsNoIdentifiers(
                unknown, player.toString(), coinUnknown.orderId());

        VillagerPurchaseJournal.OrderRecord coinZero =
                pendingRecord(
                        "order-coin-zero-msg",
                        player,
                        0L,
                        VillagerPurchaseJournal.State.PREPARED,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        null,
                        false);
        assertTrue(coinZero.hasMaterialReturnObligation());
        String zero =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(player, List.of(coinZero));
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_ZERO_MESSAGE, zero);
        assertTrue(zero.contains("コイン決済はありません"), zero);
        assertTrue(zero.contains("材料の返却は照合待ち"), zero);
        assertFalse(zero.contains("コイン返金: 確定"), zero);
        assertFalse(zero.contains("コイン返金: 不明"), zero);
        assertFixedNoticeContainsNoIdentifiers(zero, player.toString(), coinZero.orderId());
    }

    @Test
    void legacyReturnConfirmedIsNeverPresentedAsDurableReceipt() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord legacy =
                pendingRecord(
                        "order-legacy-return",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.RETURN_CONFIRMED,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        assertTrue(legacy.isMaterialReturnConfirmed(), "legacy row reads as RETURN_CONFIRMED");
        assertTrue(
                legacy.blocksTerminalTransition(),
                "legacy RETURN_CONFIRMED is read-compat only and blocks termination");
        assertFalse(legacy.isTerminal());
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(player, List.of(legacy));
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_LEGACY_RETURN_MESSAGE, message);
        assertTrue(message.contains("旧返却記録: 確定扱いせず"), message);
        assertTrue(message.contains("材料の返却は照合待ち"), message);
        assertFalse(message.contains("コイン返金: 確定"), message);
        assertFalse(message.contains("返却しました"), message);
        assertFixedNoticeContainsNoIdentifiers(message, player.toString(), legacy.orderId());
    }

    @Test
    void otherPendingNoticeUsesTransactionWaitingWording() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord plain =
                pendingRecord(
                        "order-plain-pending",
                        player,
                        500L,
                        VillagerPurchaseJournal.State.PREPARED,
                        VillagerPurchaseJournal.MaterialReturnState.NONE,
                        "",
                        null,
                        false);
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(player, List.of(plain));
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_OTHER_PENDING_MESSAGE, message);
        assertTrue(message.contains("取引の照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(message, player.toString(), plain.orderId());

        VillagerPurchaseJournal.OrderRecord coinConfirmedOther =
                pendingRecord(
                        "order-other-coin-confirmed",
                        player,
                        500L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.NONE,
                        "",
                        500L,
                        true);
        String withCoin =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(coinConfirmedOther));
        assertTrue(withCoin.contains("取引の照合待ち"), withCoin);
        assertTrue(withCoin.contains("コイン返金: 確定"), withCoin);
        assertFixedNoticeContainsNoIdentifiers(
                withCoin, player.toString(), coinConfirmedOther.orderId());
    }

    @Test
    void mixedCoinConfirmedAndCoinUnknownShowsBothCoinStatesAndMaterialWaiting() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord confirmed =
                pendingRecord(
                        "order-mixed-coin-confirmed",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        true);
        VillagerPurchaseJournal.OrderRecord unknown =
                pendingRecord(
                        "order-mixed-coin-unknown",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        assertTrue(confirmed.isCoinRefundConfirmed());
        assertFalse(unknown.isCoinRefundConfirmed());
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(confirmed, unknown));
        // Neither single-dimension constant may hide the other coin state.
        assertFalse(
                message.equals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE),
                message);
        assertFalse(
                message.equals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_UNKNOWN_MESSAGE),
                message);
        assertTrue(message.contains("コイン返金: 確定・不明が混在"), message);
        assertTrue(message.contains("コイン返金: 確定"), message);
        assertTrue(message.contains("コイン返金: 不明"), message);
        assertTrue(message.contains("材料の返却は照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(
                message, player.toString(), confirmed.orderId(), unknown.orderId());
    }

    @Test
    void mixedAcquisitionUnknownAndCoinConfirmedShowsBothStates() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord acquisition =
                pendingRecord(
                        "order-mixed-acquisition",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.PREPARED,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_UNKNOWN,
                        "[\"aGVsbG8=\"]",
                        null,
                        false);
        VillagerPurchaseJournal.OrderRecord confirmed =
                pendingRecord(
                        "order-mixed-acq-coin-confirmed",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        true);
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(acquisition, confirmed));
        assertFalse(
                message.equals(
                        VillagerPurchaseService.PURCHASE_ACCEPTANCE_ACQUISITION_UNKNOWN_MESSAGE),
                message);
        assertTrue(message.contains("材料取得: 不明"), message);
        assertTrue(message.contains("コイン返金: 確定"), message);
        assertTrue(message.contains("材料の返却は照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(
                message, player.toString(), acquisition.orderId(), confirmed.orderId());
    }

    @Test
    void mixedLegacyReturnConfirmedAndCoinConfirmedShowsBothStates() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord legacy =
                pendingRecord(
                        "order-mixed-legacy",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.RETURN_CONFIRMED,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        VillagerPurchaseJournal.OrderRecord confirmed =
                pendingRecord(
                        "order-mixed-legacy-coin-confirmed",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        true);
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(legacy, confirmed));
        assertFalse(
                message.equals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_LEGACY_RETURN_MESSAGE),
                message);
        assertTrue(message.contains("旧返却記録: 確定扱いせず"), message);
        assertTrue(message.contains("コイン返金: 確定"), message);
        assertTrue(message.contains("材料の返却は照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(
                message, player.toString(), legacy.orderId(), confirmed.orderId());
    }

    @Test
    void mixedLegacyAcquisitionAndCoinStatesShowsEveryDimension() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord legacy =
                pendingRecord(
                        "order-mixed-all-legacy",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.RETURN_CONFIRMED,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        VillagerPurchaseJournal.OrderRecord acquisition =
                pendingRecord(
                        "order-mixed-all-acquisition",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.PREPARED,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                        "[\"aGVsbG8=\"]",
                        null,
                        false);
        VillagerPurchaseJournal.OrderRecord confirmed =
                pendingRecord(
                        "order-mixed-all-confirmed",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        true);
        VillagerPurchaseJournal.OrderRecord unknown =
                pendingRecord(
                        "order-mixed-all-unknown",
                        player,
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        "[\"aGVsbG8=\"]",
                        300L,
                        false);
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(legacy, acquisition, confirmed, unknown));
        assertTrue(message.contains("旧返却記録: 確定扱いせず"), message);
        assertTrue(message.contains("材料取得: 不明"), message);
        assertTrue(message.contains("コイン返金: 確定・不明が混在"), message);
        assertTrue(message.contains("コイン返金: 確定"), message);
        assertTrue(message.contains("コイン返金: 不明"), message);
        assertTrue(message.contains("材料の返却は照合待ち"), message);
        assertFixedNoticeContainsNoIdentifiers(
                message,
                player.toString(),
                legacy.orderId(),
                acquisition.orderId(),
                confirmed.orderId(),
                unknown.orderId());
    }

    @Test
    void refundPendingWithoutMaterialObligationShowsCoinUnknown() {
        UUID player = UUID.randomUUID();
        VillagerPurchaseJournal.OrderRecord coinUnknownNoObligation =
                pendingRecord(
                        "order-coin-unknown-no-obligation",
                        player,
                        500L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        VillagerPurchaseJournal.MaterialReturnState.NONE,
                        "",
                        500L,
                        false);
        assertFalse(coinUnknownNoObligation.hasMaterialReturnObligation());
        assertFalse(coinUnknownNoObligation.isCoinRefundConfirmed());
        String message =
                VillagerPurchaseService.purchaseAcceptanceStoppedMessage(
                        player, List.of(coinUnknownNoObligation));
        assertFalse(
                message.equals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_OTHER_PENDING_MESSAGE),
                message);
        assertTrue(message.contains("コイン返金: 不明"), message);
        assertTrue(message.contains("取引の照合待ち"), message);
        assertFalse(message.contains("コイン返金: 確定"), message);
        assertFalse(
                message.contains("材料の返却は照合待ち"),
                "no material-related pending order: " + message);
        assertFixedNoticeContainsNoIdentifiers(
                message, player.toString(), coinUnknownNoObligation.orderId());
    }

    @Test
    void effectiveRefundOutcomeSeparatesCoinConfirmationFromMaterialHold() {
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        false, false, false));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        false, false, true),
                "coin confirmation not recorded durably: even a material-blocked terminal is UNKNOWN");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        false, true, false));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        false, true, true));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.CONFIRMED,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, true, false));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.CONFIRMED,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, true, true),
                "committed terminal after coin confirmation is CONFIRMED");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.CONFIRMED,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, false, true),
                "coin confirmed + terminal refused only by the material hold is CONFIRMED for the coin side");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, false, false),
                "a non-material terminal failure stays UNKNOWN");
    }

    @Test
    void tryBuyRefusesEveryKindBeforeAnySideEffect() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal = initializeAt(db);
        VillagerPurchaseService service = new VillagerPurchaseService(journal, true);
        UUID playerUuid = UUID.randomUUID();
        List<Object> sent = new ArrayList<>();
        Player player = playerProxy(playerUuid, sent);

        // Offer null: the gate runs before any dispatch/dereference and simply refuses.
        service.tryBuy(player, null, null);
        assertEquals(List.of(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE), sent);
        assertTrue(inFlightOf(service).isEmpty(), "gate never takes the in-flight slot");
        assertTrue(journal.listAll().isEmpty(), "gate creates no PREPARED journal order");

        // Every offer kind (and unknown / null kinds) meets the same gate first.
        List<String> kinds =
                List.of(
                        VillagerTradeGui.KIND_FIXED,
                        VillagerTradeGui.KIND_FUGU_POTION,
                        VillagerTradeGui.KIND_FUGU_COOKING,
                        VillagerTradeGui.KIND_EQUIPMENT,
                        VillagerTradeGui.KIND_BARTER,
                        "vanilla",
                        "unknown-kind");
        for (String kind : kinds) {
            sent.clear();
            VillagerTradeGui.OfferMeta offer =
                    new VillagerTradeGui.OfferMeta(
                            UUID.randomUUID(),
                            "trader-a",
                            0,
                            "item-1",
                            null,
                            null,
                            null,
                            0L,
                            0L,
                            "test",
                            kind,
                            List.of(),
                            null,
                            null);
            service.tryBuy(player, null, offer);
            assertEquals(
                    List.of(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE),
                    sent,
                    "kind=" + kind + " must be refused at the gate");
            assertTrue(inFlightOf(service).isEmpty(), "kind=" + kind + " took no in-flight slot");
            assertTrue(journal.listAll().isEmpty(), "kind=" + kind + " created no journal order");
        }
        sent.clear();
        VillagerTradeGui.OfferMeta nullKind =
                new VillagerTradeGui.OfferMeta(
                        UUID.randomUUID(),
                        "trader-a",
                        0,
                        "item-1",
                        null,
                        null,
                        null,
                        0L,
                        0L,
                        "test",
                        null,
                        List.of(),
                        null,
                        null);
        service.tryBuy(player, null, nullKind);
        assertEquals(List.of(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE), sent);
        assertTrue(journal.listAll().isEmpty());

        // Null player: minimal null handling, no exception and no side effect.
        service.tryBuy(null, null, nullKind);
        assertTrue(journal.listAll().isEmpty());
        assertTrue(inFlightOf(service).isEmpty());
        journal.close();
    }

    @Test
    void tryCompanionBuyRefusesBeforeResolutionAndNotifiesExactlyOnce() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal = initializeAt(db);
        VillagerPurchaseService service = new VillagerPurchaseService(journal, true);
        UUID playerUuid = UUID.randomUUID();
        Player player = playerProxy(playerUuid, new ArrayList<>());

        // Null trader definition: the gate still runs first (before product resolution).
        List<VillagerPurchaseService.CompanionBuyResult> results = new ArrayList<>();
        service.tryCompanionBuy(player, null, 0, 1, results::add);
        assertEquals(1, results.size(), "exactly one gate notification");
        assertFalse(results.get(0).ok());
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                results.get(0).message());
        assertEquals("", results.get(0).itemName());
        assertEquals(0L, results.get(0).priceMinor());
        assertTrue(inFlightOf(service).isEmpty(), "gate never takes the in-flight slot");
        assertTrue(journal.listAll().isEmpty(), "gate creates no PREPARED journal order");

        // A minimal valid definition with an out-of-range index still meets the gate first.
        results.clear();
        service.tryCompanionBuy(player, dummyTrader(), 99, 16, results::add);
        assertEquals(1, results.size());
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                results.get(0).message());
        assertTrue(journal.listAll().isEmpty());

        // Null player: still exactly one fixed gate notification, no exception escapes.
        results.clear();
        service.tryCompanionBuy(null, null, 0, 1, results::add);
        assertEquals(1, results.size());
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                results.get(0).message());

        // Null callback and a throwing callback both stay safe: OnceNotifier owns delivery.
        service.tryCompanionBuy(player, null, 0, 1, null);
        service.tryCompanionBuy(
                player,
                null,
                0,
                1,
                result -> {
                    throw new IllegalStateException("callback boom");
                });
        assertTrue(inFlightOf(service).isEmpty());
        assertTrue(journal.listAll().isEmpty());
        journal.close();
    }

    @Test
    void restoredCoinConfirmedPendingShowsConfirmedCoinAndMaterialWaitingAtGate()
            throws Exception {
        Path db = dbPath();
        String playerUuid = UUID.randomUUID().toString();
        UUID playerId = UUID.fromString(playerUuid);
        VillagerPurchaseJournal journal = initializeAt(db);
        // "[]" is the non-blank snapshot placeholder: restore-time decode of it needs no
        // ItemStack registry in this harnessless module (unlike a Base64 stack token).
        journal.createPrepared(
                new VillagerPurchaseJournal.OrderRecord(
                        "order-gate-coin",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-gate-coin",
                        "charge-gate-coin-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        1_000L,
                        1_000L,
                        null,
                        "[]",
                        VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-gate-coin", "[]", "materials_acquired", 1_100L));
        assertTrue(journal.markChargeConfirmed("order-gate-coin", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-gate-coin",
                        "charge-gate-coin-refund-0",
                        300L,
                        "villager_gone",
                        1_300L));
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "order-gate-coin", playerUuid, "charge-gate-coin-refund-0", 300L, 1_700L));
        journal.close();

        VillagerPurchaseJournal reopened = VillagerPurchaseJournal.openExisting(db);
        VillagerPurchaseService service = new VillagerPurchaseService(reopened, true);
        assertTrue(service.hasPendingPurchase(playerId), "restored order registers (blocking only)");
        assertEquals(1, service.pendingPurchaseOrders().size());
        Map<UUID, Boolean> inFlightBefore = inFlightOf(service);
        int inFlightSizeBefore = inFlightBefore.size();

        List<Object> sent = new ArrayList<>();
        Player player = playerProxy(playerId, sent);
        service.tryBuy(player, null, null);
        assertEquals(1, sent.size());
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE, sent.get(0));
        assertFixedNoticeContainsNoIdentifiers(
                (String) sent.get(0), playerUuid, "order-gate-coin", db.toString());

        List<VillagerPurchaseService.CompanionBuyResult> results = new ArrayList<>();
        service.tryCompanionBuy(player, null, 0, 1, results::add);
        assertEquals(1, results.size());
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE,
                results.get(0).message());
        assertFalse(results.get(0).ok());
        assertEquals(0L, results.get(0).priceMinor());

        assertEquals(
                1,
                reopened.listAll().size(),
                "gate created no new journal order for the pending player");
        assertEquals(
                VillagerPurchaseJournal.State.REFUND_PENDING,
                reopened.findById("order-gate-coin").orElseThrow().state(),
                "existing pending order is preserved unchanged (no automatic processing)");
        assertEquals(inFlightSizeBefore, inFlightOf(service).size(), "gate took no new in-flight slot");
        service.purchaseJournal().close();
    }

    @Test
    void restoredLegacyReturnConfirmedRowShowsNotConfirmedAtGate() throws Exception {
        Path db = dbPath();
        UUID playerId = UUID.randomUUID();
        String playerUuid = playerId.toString();
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(
                new VillagerPurchaseJournal.OrderRecord(
                        "order-gate-legacy",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-gate-legacy",
                        "charge-gate-legacy-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        1_000L,
                        1_000L,
                        null,
                        "[]",
                        VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-gate-legacy", "[]", "materials_acquired", 1_100L));
        journal.close();

        // Plant the legacy state the way an older build could have written it (raw row update).
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE purchase_orders SET material_return_state='RETURN_CONFIRMED'"
                                        + " WHERE order_id=?")) {
            ps.setString(1, "order-gate-legacy");
            assertEquals(1, ps.executeUpdate());
        }

        VillagerPurchaseJournal reopened = VillagerPurchaseJournal.openExisting(db);
        VillagerPurchaseService service = new VillagerPurchaseService(reopened, true);
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-gate-legacy").orElseThrow();
        assertTrue(restored.isMaterialReturnConfirmed(), "legacy row is readable as RETURN_CONFIRMED");
        assertTrue(
                restored.blocksTerminalTransition(),
                "legacy RETURN_CONFIRMED is read-compat only and blocks termination");
        assertFalse(
                reopened.markRefunded("order-gate-legacy", "refund_confirmed", 2_000L),
                "legacy RETURN_CONFIRMED never serves as durable receipt proof for REFUNDED");
        assertFalse(restored.isTerminal());

        List<Object> sent = new ArrayList<>();
        service.tryBuy(playerProxy(playerId, sent), null, null);
        assertEquals(1, sent.size());
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_LEGACY_RETURN_MESSAGE, sent.get(0));
        assertFixedNoticeContainsNoIdentifiers(
                (String) sent.get(0), playerUuid, "order-gate-legacy", db.toString());
        assertEquals(1, reopened.listAll().size(), "gate created no new journal order");
        service.purchaseJournal().close();
    }

    @Test
    void gateMessageHelperKeepsExistingMaterialReturnMessageCompatible() {
        assertTrue(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_MESSAGE.contains("照合待ち"));
        assertFalse(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_MESSAGE.contains("返却しました"),
                "compat notice never claims the return completed");
        assertFixedNoticeContainsNoIdentifiers(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_MESSAGE);
    }
}
