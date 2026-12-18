package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EquipmentOrderStoreTest {

    @TempDir Path tempDir;

    private EquipmentOrderStore newStore() {
        return new EquipmentOrderStore(tempDir.resolve("equipment-orders.db"));
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private EquipmentOrderStore.QuoteRow quoteRow(String quoteId, String reservedOrderId, String playerUuid) {
        long now = System.currentTimeMillis();
        return new EquipmentOrderStore.QuoteRow(
                quoteId,
                playerUuid,
                42L,
                "blocks",
                "fugu-lounge",
                1L,
                1L,
                7L,
                "EQ:fugu-lounge:billiards",
                "",
                150_000L,
                1,
                1,
                150_000L,
                reservedOrderId,
                "{\"id\":\"minecraft:dark_oak_slab\",\"count\":1}",
                "a".repeat(64),
                3955,
                now,
                now + 60_000L,
                false,
                null,
                "test-item-seal");
    }

    private EquipmentOrderStore.OrderRow orderRow(
            String orderId,
            String quoteId,
            String playerUuid,
            String state,
            long ownerEpoch) {
        long now = System.currentTimeMillis();
        return new EquipmentOrderStore.OrderRow(
                orderId,
                quoteId,
                "client-" + orderId,
                playerUuid,
                "blocks",
                "fugu-lounge",
                1L,
                1L,
                7L,
                "EQ:fugu-lounge:billiards",
                "",
                1,
                1,
                150_000L,
                "eq-ord-" + orderId,
                "{\"id\":\"minecraft:dark_oak_slab\",\"count\":1}",
                "a".repeat(64),
                "b".repeat(64),
                "c".repeat(64),
                state,
                ownerEpoch,
                null,
                null,
                null,
                now,
                now);
    }

    @Test
    void quoteRoundTripsWithNullConsumed() {
        try (EquipmentOrderStore store = newStore()) {
            String quoteId = id();
            store.insertQuote(quoteRow(quoteId, id(), id()));
            Optional<EquipmentOrderStore.QuoteRow> found = store.findQuote(quoteId);
            assertTrue(found.isPresent());
            assertEquals(42L, found.get().connectionEpoch());
            assertEquals(7L, found.get().viewEpoch());
            assertEquals("", found.get().optionArg());
            assertEquals(null, found.get().consumedAtMsOrNull());
            assertEquals("test-item-seal", found.get().itemSealOrNull());
            assertTrue(found.get().isUsableAt(System.currentTimeMillis()));
        }
    }

    @Test
    void reservedOrderIdIsUniqueAtQuoteInsert() {
        try (EquipmentOrderStore store = newStore()) {
            String reserved = id();
            store.insertQuote(quoteRow(id(), reserved, id()));
            assertThrows(
                    RuntimeException.class,
                    () -> store.insertQuote(quoteRow(id(), reserved, id())));
        }
    }

    @Test
    void orderInsertConsumesQuoteAtomicallyAndRejectsSecondConsume() {
        try (EquipmentOrderStore store = newStore()) {
            String player = id();
            String quoteId = id();
            String orderId = id();
            store.insertQuote(quoteRow(quoteId, orderId, player));
            store.insertOrderWithQuoteConsumption(
                    orderRow(orderId, quoteId, player, "SUBMITTING_PREFLIGHT", 11L),
                    System.currentTimeMillis());
            assertTrue(store.findQuote(quoteId).orElseThrow().consumedAtMsOrNull() != null);
            assertTrue(store.findOrderByQuoteId(quoteId).isPresent());
            assertTrue(
                    store.findOrderByPlayerAndClientRequest(player, "client-" + orderId).isPresent());

            // A second order against the consumed quote must fail the whole transaction.
            String otherOrder = id();
            assertThrows(
                    RuntimeException.class,
                    () ->
                            store.insertOrderWithQuoteConsumption(
                                    orderRow(otherOrder, quoteId, player, "SUBMITTING_PREFLIGHT", 11L),
                                    System.currentTimeMillis()));
            assertTrue(store.findOrderById(otherOrder).isEmpty());
        }
    }

    @Test
    void inFlightUniqueIndexBlocksSecondOrderForSamePlayerSku() {
        try (EquipmentOrderStore store = newStore()) {
            String player = id();
            String q1 = id();
            String q2 = id();
            store.insertQuote(quoteRow(q1, id(), player));
            store.insertQuote(quoteRow(q2, id(), player));
            store.insertOrder(orderRow(id(), q1, player, "SUBMITTING_PREFLIGHT", 11L));
            assertThrows(
                    RuntimeException.class,
                    () -> store.insertOrder(orderRow(id(), q2, player, "CORE_IN_FLIGHT", 11L)));
            assertTrue(
                    store.findInFlightOrder(player, "EQ:fugu-lounge:billiards", "").isPresent());
        }
    }

    @Test
    void manualReviewIsInvisibleToRecoveryButBlocksInFlight() {
        try (EquipmentOrderStore store = newStore()) {
            String player = id();
            String quoteId = id();
            String orderId = id();
            store.insertQuote(quoteRow(quoteId, orderId, player));
            store.insertOrder(orderRow(orderId, quoteId, player, "MANUAL_REVIEW", 99L));
            assertTrue(store.listOrdersByStates(EquipmentOrderStore.RECOVERABLE_ORDER_STATES).isEmpty());
            assertFalse(
                    store.claimOrderForRecovery(
                            orderId, 99L, 100L, System.currentTimeMillis()));
            assertTrue(
                    store.findInFlightOrder(player, "EQ:fugu-lounge:billiards", "").isPresent());
        }
    }

    @Test
    void recoveryClaimMovesRecoverableStatesToReconcilingOnly() {
        try (EquipmentOrderStore store = newStore()) {
            String player = id();
            String quoteId = id();
            String orderId = id();
            store.insertQuote(quoteRow(quoteId, orderId, player));
            store.insertOrder(orderRow(orderId, quoteId, player, "CORE_IN_FLIGHT", 5L));
            assertFalse(store.claimOrderForRecovery(orderId, 999L, 6L, System.currentTimeMillis()));
            assertTrue(store.claimOrderForRecovery(orderId, 5L, 6L, System.currentTimeMillis()));
            EquipmentOrderStore.OrderRow claimed = store.findOrderById(orderId).orElseThrow();
            assertEquals("RECONCILING", claimed.state());
            assertEquals(6L, claimed.ownerEpoch());
        }
    }

    @Test
    void encounterUnknownKeepsNullOutcomeAndCompletedIsImmutable() {
        try (EquipmentOrderStore store = newStore()) {
            String encounterId = id();
            long now = System.currentTimeMillis();
            store.insertEncounter(
                    new EquipmentOrderStore.EncounterRow(
                            encounterId,
                            id(),
                            "blocks",
                            id(),
                            1L,
                            42L,
                            "d".repeat(64),
                            "world",
                            1.0,
                            64.0,
                            2.0,
                            "CORE_UNKNOWN",
                            null,
                            now,
                            now));
            EquipmentOrderStore.EncounterRow row = store.findEncounter(encounterId).orElseThrow();
            assertEquals("CORE_UNKNOWN", row.auditState());
            assertEquals(null, row.unlockOutcomeOrNull());

            assertTrue(
                    store.updateEncounterOutcome(
                            encounterId, "COMPLETED", "NEWLY_UNLOCKED", now + 1));
            assertFalse(
                    store.updateEncounterOutcome(
                            encounterId, "CORE_UNKNOWN", null, now + 2));
            assertEquals(
                    "NEWLY_UNLOCKED",
                    store.findEncounter(encounterId).orElseThrow().unlockOutcomeOrNull());
        }
    }

    @Test
    void sellOrderPromotionRequires64CharSavedDatSha() {
        try (EquipmentOrderStore store = newStore()) {
            String sellOpId =
                    "trader-sell-2026-12-15-" + id() + "-blackmarket-" + id();
            long now = System.currentTimeMillis();
            store.insertSellOrder(
                    new EquipmentOrderStore.SellOrderRow(
                            sellOpId,
                            id(),
                            "blackmarket",
                            500L,
                            "fugu_coin",
                            3L,
                            4L,
                            "{\"1\":\"" + "e".repeat(64) + "\"}",
                            "[\"AA==\"]",
                            null,
                            "PREPARING",
                            now,
                            now));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.promoteSellOrderToProven(sellOpId, "short", now));
            assertTrue(store.promoteSellOrderToProven(sellOpId, "f".repeat(64), now + 1));
            EquipmentOrderStore.SellOrderRow promoted = store.findSellOrder(sellOpId).orElseThrow();
            assertEquals("REMOVED_SAVED_PROVEN", promoted.state());
            assertEquals(64, promoted.savedDatSha256OrNull().length());
            // Terminal-ish rows leave the recovery set.
            assertTrue(store.listRecoverableSellOrders().stream().noneMatch(r -> r.sellOpId().equals(sellOpId) && "MANUAL_REVIEW".equals(r.state())));
        }
    }

    @Test
    void sellOrderProvenInsertWithoutShaViolatesConstraint() {
        try (EquipmentOrderStore store = newStore()) {
            long now = System.currentTimeMillis();
            assertThrows(
                    RuntimeException.class,
                    () ->
                            store.insertSellOrder(
                                    new EquipmentOrderStore.SellOrderRow(
                                            "trader-sell-2026-12-15-" + id() + "-blackmarket-" + id(),
                                            id(),
                                            "blackmarket",
                                            500L,
                                            "fugu_coin",
                                            3L,
                                            4L,
                                            "{}",
                                            "[]",
                                            null,
                                            "REMOVED_SAVED_PROVEN",
                                            now,
                                            now)));
        }
    }

    @Test
    void npcRegistryAndRevocationRoundTrip() {
        try (EquipmentOrderStore store = newStore()) {
            String npcUuid = id();
            store.upsertNpcRegistry(
                    new EquipmentOrderStore.NpcRegistryRow(
                            "blocks", npcUuid, "world", 1.0, 64.0, 2.0, 1L, true, "spawn",
                            System.currentTimeMillis()));
            assertTrue(store.findNpcRegistry("blocks").orElseThrow().active());
            store.insertRevokedNpcUuid(npcUuid, "blocks", "admin", System.currentTimeMillis());
            assertTrue(store.isRevokedNpcUuid(npcUuid));
        }
    }

    @Test
    void transitionOrderStateRequiresExpectedOwnerEpoch() {
        // Gate-3 P2 (design §4.2 Phase D/E): the CAS includes owner_epoch, so a transition by a
        // non-owner (stale coordinator epoch) loses even when the state matches.
        try (EquipmentOrderStore store = newStore()) {
            String player = id();
            String quoteId = id();
            String orderId = id();
            store.insertQuote(quoteRow(quoteId, orderId, player));
            store.insertOrder(orderRow(orderId, quoteId, player, "SUBMITTING_PREFLIGHT", 11L));
            long now = System.currentTimeMillis();

            assertFalse(
                    store.transitionOrderState(
                            orderId, 999L, java.util.List.of("SUBMITTING_PREFLIGHT"),
                            "CORE_IN_FLIGHT", null, null, null, now));
            EquipmentOrderStore.OrderRow untouched = store.findOrderById(orderId).orElseThrow();
            assertEquals("SUBMITTING_PREFLIGHT", untouched.state());
            assertEquals(11L, untouched.ownerEpoch());

            assertTrue(
                    store.transitionOrderState(
                            orderId, 11L, java.util.List.of("SUBMITTING_PREFLIGHT"),
                            "CORE_IN_FLIGHT", null, null, null, now + 1));
            EquipmentOrderStore.OrderRow moved = store.findOrderById(orderId).orElseThrow();
            assertEquals("CORE_IN_FLIGHT", moved.state());
            assertEquals(11L, moved.ownerEpoch());

            // Right owner, wrong expected state: still a CAS loss.
            assertFalse(
                    store.transitionOrderState(
                            orderId, 11L, java.util.List.of("SUBMITTING_PREFLIGHT"),
                            "COMPLETED", null, null, null, now + 2));
        }
    }

    @Test
    void everyConnectionSetsSynchronousFull() throws Exception {
        // Gate-3 P2 (design §3.5/§4.1): synchronous=FULL is per-connection, so open() must
        // re-assert it on each new connection (2 == FULL in SQLite).
        try (EquipmentOrderStore store = newStore()) {
            var open = EquipmentOrderStore.class.getDeclaredMethod("open");
            open.setAccessible(true);
            try (java.sql.Connection conn = (java.sql.Connection) open.invoke(store);
                    java.sql.Statement st = conn.createStatement();
                    java.sql.ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
        }
    }
}
