package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConcreteMixerStoreTest {

    @TempDir Path tempDir;

    private ConcreteMixerStore openStore(String name) throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve(name));
        db.open();
        return new ConcreteMixerStore(db);
    }

    /** Test-side async load (the blocking Future.get helper was removed from main sources). */
    private static ConcreteMixerStore.MixOp loadOp(ConcreteMixerStore store, String opId) throws Exception {
        return store.loadMixOp(opId).get(5, TimeUnit.SECONDS).orElse(null);
    }

    private static void insertRightClick(ConcreteMixerStore store, String opId) throws Exception {
        store.insertMixTx(
                        opId,
                        ConcreteMixerStore.Mode.RIGHT_CLICK,
                        "owner-1",
                        "session-1",
                        "cauldron:w:1,64,2",
                        "world",
                        1,
                        1,
                        1,
                        "w",
                        1, 64, 2,
                        3, 2,
                        null, null,
                        "WHITE_CONCRETE_POWDER",
                        64,
                        64, 54,
                        10, 10,
                        "WHITE_CONCRETE",
                        "drop-1",
                        opId,
                        ConcreteMixerStore.DropState.HOLDING_UNPERSISTED,
                        1000)
                .get(5, TimeUnit.SECONDS);
    }

    @Test
    void rightClickOneTxAndLiveApplied() throws Exception {
        var store = openStore("rc.db");
        try {
            insertRightClick(store, "op-rc");
            var op = loadOp(store, "op-rc");
            assertNotNull(op);
            assertEquals("APPLYING", op.qolStatus());
            assertEquals("PENDING", op.playerDatState(), "right-click requires .dat verification");
            assertEquals("HOLDING_UNPERSISTED", op.dropState());
            assertEquals(54, op.invAddedCount());
            assertEquals(10, op.remainingWorldCount());

            int rows =
                    store.markLiveAppliedTx("op-rc", "PENDING", "RELEASED_TO_WORLD", 2000)
                            .get(5, TimeUnit.SECONDS);
            assertEquals(1, rows);
            op = loadOp(store, "op-rc");
            assertEquals("LIVE_APPLIED", op.qolStatus());
            assertEquals("VERIFIED", op.playerDatState());
            assertEquals("RELEASED_TO_WORLD", op.dropState());
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void dropEventsSequenceAndRemainingAccounting() throws Exception {
        var store = openStore("ev.db");
        try {
            insertRightClick(store, "op-ev");
            store.markLiveAppliedTx("op-ev", "PENDING", "RELEASED_TO_WORLD", 2000).get(5, TimeUnit.SECONDS);
            String bagJson = "[{\"bag_instance_uuid\":\"bag-a\",\"before_count\":0,\"after_count\":4,\"delta\":4}]";
            int r1 =
                    store.appendDropEventTx(
                                    "op-ev",
                                    4,
                                    "recipient-1",
                                    bagJson,
                                    ConcretePickupClassifier.Channel.BAG_OR_CANCELLED_CONSUME,
                                    ConcretePickupClassifier.RecipientSaveState.EXTERNAL_ASYNC_STORE,
                                    3000)
                            .get(5, TimeUnit.SECONDS);
            assertEquals(1, r1);
            var events = store.loadDropEvents("op-ev").get(5, TimeUnit.SECONDS);
            assertEquals(1, events.size());
            assertEquals(1, events.getFirst().seq());
            assertEquals(4, events.getFirst().deltaCount());
            assertEquals(6, events.getFirst().remainingCount());
            assertEquals(bagJson, events.getFirst().bagDeltasJson());
            var op = loadOp(store, "op-ev");
            assertEquals(6, op.remainingWorldCount());

            store.appendDropEventTx(
                            "op-ev",
                            6,
                            "recipient-2",
                            null,
                            ConcretePickupClassifier.Channel.VANILLA_INVENTORY,
                            ConcretePickupClassifier.RecipientSaveState.VERIFIED,
                            4000)
                    .get(5, TimeUnit.SECONDS);
            events = store.loadDropEvents("op-ev").get(5, TimeUnit.SECONDS);
            assertEquals(2, events.size());
            assertEquals(2, events.get(1).seq());
            assertEquals(0, events.get(1).remainingCount());
            op = loadOp(store, "op-ev");
            assertEquals(0, op.remainingWorldCount());
            assertEquals("PICKED_UP_OBSERVED", op.dropState());
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void throwInIsNotApplicableAndRollbackWorks() throws Exception {
        var store = openStore("throw.db");
        try {
            store.insertMixTx(
                            "op-th",
                            ConcreteMixerStore.Mode.THROW_IN,
                            "owner-1",
                            null,
                            "cauldron:w:1,64,2",
                            "world",
                            1,
                            1,
                            1,
                            "w",
                            1, 64, 2,
                            2, 1,
                            "src-entity",
                            42L,
                            "RED_CONCRETE_POWDER",
                            100,
                            64,
                            0, 64,
                            64,
                            "RED_CONCRETE",
                            "drop-9",
                            "op-th",
                            ConcreteMixerStore.DropState.HOLDING_UNPERSISTED,
                            1000)
                    .get(5, TimeUnit.SECONDS);
            var op = loadOp(store, "op-th");
            assertEquals("NOT_APPLICABLE", op.playerDatState());
            int rows = store.rollbackThrowInTx("op-th", 2000).get(5, TimeUnit.SECONDS);
            assertEquals(1, rows);
            op = loadOp(store, "op-th");
            assertEquals("FAILED_ROLLED_BACK", op.qolStatus());
            assertEquals("NONE", op.dropState());
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void quarantineHoldsDrop() throws Exception {
        var store = openStore("quar.db");
        try {
            insertRightClick(store, "op-q");
            int rows = store.quarantineTx("op-q", "test", 2000).get(5, TimeUnit.SECONDS);
            assertEquals(1, rows);
            var op = loadOp(store, "op-q");
            assertEquals("REVIEW_REQUIRED", op.qolStatus());
            assertEquals("UNCONFIRMED_QUARANTINED", op.dropState());
            List<ConcreteMixerStore.MixOp> held =
                    store.loadByDropState("HOLDING_UNPERSISTED").get(5, TimeUnit.SECONDS);
            assertTrue(held.isEmpty());
        } finally {
            store.database().onDisable(false);
        }
    }
}
