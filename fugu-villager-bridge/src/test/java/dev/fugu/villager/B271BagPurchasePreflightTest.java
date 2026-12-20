package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 §8.2: bag purchases are refused before any charge or stock/purchase reservation unless
 * the bag ledger is writable, and a null generation result never displays "refunded" until the
 * refund posting itself confirms. This module's tests have no Bukkit/MockBukkit harness (and
 * the build file is out of scope), so the production preflight/refund decisions are factored
 * into the pure helpers exercised here: both purchase paths (single fixed offer and companion
 * quantity buy) call {@link BagSoftDep#isLedgerWritable()} before quoting/reserving/charging
 * and return with no reservation and no charge when it is false; generation-failure paths call
 * {@code refundWithConfirmation} and display {@code generationFailureMessage(outcome)}.
 * B-271追加: every charge callback (fixed/potion/cooking/vanilla/barter/companion quantity)
 * classifies its completion through {@code chargeOutcome} — only OK with a COMMITTED status
 * confirms and only explicit pre-commit rejection codes roll back;
 * exception/null/INTERNAL/COMMIT_UNKNOWN/other codes (and OK without COMMITTED) are UNKNOWN and
 * hold reservations, materials, and in-flight without refunding or re-charging. The same hold
 * applies when the {@code postSinkChargeAsync} dispatch itself fails after the call was reached
 * (synchronous exception, null future, registration or callback-scheduling failure), decided by
 * {@code chargeDispatchDecision}; only a provably pre-send failure may release.
 * B-271 P2: potion/cooking/vanilla/barter refunds no longer use the fire-and-forget random-key
 * refund; every compensation posts once via {@code refundWithConfirmation} under a key derived
 * from the original charge key and shows a refund-complete message only on {@code CONFIRMED}
 * (otherwise a pending message, with no automatic retry).
 * B-271 追加P2: all six charge paths now dispatch through the shared {@code
 * dispatchChargeAsync} skeleton, the companion callback through the exactly-once {@code
 * OnceNotifier}, and refund delivery through {@code deliverOnMainOrPending}. The fake-driven
 * tests below exercise that shared wiring end-to-end (a {@code FakePurchase} mirrors the
 * production caller flow: pre-send failure releases, any post-send dispatch failure holds
 * reservations/materials/in-flight, and the completion handler runs only on the drained
 * main-thread scheduler).
 * 受付e1916442 P1: every charge path now records a durable {@code PREPARED} journal order
 * (order id + original charge key + derived refund key) before sending, records {@code
 * CHARGE_CONFIRMED} before delivery, {@code COMPLETED} only after delivery, {@code
 * REFUND_PENDING} (bound to the original charge key) before any refund posting, and releases
 * the in-flight slot only on a committed terminal record ({@code COMPLETED}/{@code REFUNDED}/
 * {@code REJECTED}) with no other pending order for the player. The pure release decisions are
 * exercised below; {@code VillagerPurchaseJournalTest} covers the durable store itself.
 * Patrol P2: the journaled-refund sequence records {@code REFUND_PENDING} durably before any
 * reservation release / material hold and before the posting (a failed record releases and
 * posts nothing), {@code REFUND_PENDING} is locked to its first key/price, and the charge-send
 * gate refuses a null/unavailable journal. Direct {@code VillagerPurchaseService} construction
 * is not exercised here: it requires a live Bukkit plugin ({@code getConfig()} etc.) and this
 * module has no MockBukkit/Mockito harness (build file out of scope), so the production-used
 * pure wiring helpers ({@code runRefundPendingSequence}, {@code isChargeSendAllowed},
 * {@code hasPendingOrderForPlayer}, {@code companionRemainingRefundMinor}) are tested instead.
 * 受付8ecaa77c conditional P1: normal opening is {@code openExisting} only (never recreates a
 * deleted journal; {@code initializeNew(db, approval)} is the sole creation path and requires
 * all four journal files absent plus a valid one-time operator approval file, consumed on
 * success — 受付bf019c00 P1-1: all-absent alone never initializes),
 * and after delivery every charge path runs {@code runDeliveredCompletionSequence} —
 * delivered-pending record, then COMPLETED record, then (only on both) the success side
 * effects — exercised below against the real SQLite journal with close-based fault injection.
 * The six Bukkit-bound callbacks themselves cannot run in this harnessless module; they share
 * this helper, and the wiring is asserted structurally by the helper/journal tests.
 * 受付25e9f50a conditional P1: the bound-approval consumption sequence (ledger + CONSUMED meta),
 * the durable barter material snapshot/return obligation with confirmation-before-terminal, and
 * the committed-vs-pre-commit failure distinction ({@code JournalCommitUnknownException} held,
 * never pre-send released) are covered against real SQLite in {@code VillagerPurchaseJournalTest};
 * the service-side classification/encoding decisions are exercised below. The physical Bukkit
 * material return itself has no harness in this module — its confirmation point is documented
 * on the barter material-return hold. 受付318939f2 conditional P1: an inventory {@code addItem}
 * success never proves durable owner receipt (the inventory may revert to its pre-return
 * state), so production no longer auto-returns materials at all — every return-needed barter
 * path holds the full snapshot unconfirmed ({@code ACQUIRED_PENDING_RETURN} + fixed reason
 * {@code material_return_unconfirmed}) with no inventory add, no ground drop, no
 * {@code RETURN_CONFIRMED} writer, and no partial-remainder narrowing; the durable hold,
 * restart block, and coin/material separation are exercised against real SQLite in {@code
 * VillagerPurchaseJournalTest} and the service-side messages/helpers below. Real Bukkit
 * inventory behaviour cannot run in this harnessless module (interface proxies in the older
 * return tests are gone with the production return path); cases needing a real {@code
 * ItemStack} registry abort via {@code Assumptions} instead of guessing.
 */
final class B271BagPurchasePreflightTest {

    @TempDir Path tempDir;

    @Test
    void ledgerPreflightFailsClosedUnlessWritable() {
        // Unconnected (no supplier/service) and blocked ledger both reject before any side effect.
        assertFalse(BagSoftDep.isLedgerWritable(null));
        assertFalse(BagSoftDep.isLedgerWritable(() -> false));
        // A supplier that cannot even answer (unregistered/legacy linkage failure) rejects.
        assertFalse(
                BagSoftDep.isLedgerWritable(
                        () -> {
                            throw new IllegalStateException("no bag service");
                        }));
        // Normal writable ledger: the preflight passes and the purchase proceeds as before.
        assertTrue(BagSoftDep.isLedgerWritable(() -> true));
    }

    @Test
    void generationFailureShowsRefundedOnlyOnConfirmedRefund() {
        assertEquals(
                "商品を生成できなかったため返金しました",
                VillagerPurchaseService.generationFailureMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        // Rejected/unknown (and even a null outcome) must show pending, never "refunded".
        for (VillagerPurchaseService.RefundOutcome outcome :
                new VillagerPurchaseService.RefundOutcome[] {
                    VillagerPurchaseService.RefundOutcome.REJECTED,
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    null
                }) {
            String message = VillagerPurchaseService.generationFailureMessage(outcome);
            assertTrue(message.contains("保留中"), message);
            assertFalse(message.contains("返金しました"), message);
        }
    }

    @Test
    void refundOutcomeDistinguishesConfirmedRejectedAndUnknown() {
        // CONFIRMED requires OK *and* a COMMITTED status; the OK code alone never confirms.
        assertEquals(
                VillagerPurchaseService.RefundOutcome.CONFIRMED,
                VillagerPurchaseService.refundOutcome(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-1"), OperationStatus.COMMITTED, false),
                        null));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.refundOutcome(
                        new CurrencyService.PostingResult(
                                FuguErrorCode.OK,
                                Optional.of(new OperationId("op-1")),
                                Optional.empty(),
                                false),
                        null),
                "OK with empty status must stay UNKNOWN");
        for (OperationStatus status :
                new OperationStatus[] {OperationStatus.HELD, OperationStatus.RELEASED}) {
            assertEquals(
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    VillagerPurchaseService.refundOutcome(
                            CurrencyService.PostingResult.ok(new OperationId("op-1"), status, false),
                            null),
                    "OK with status " + status + " must stay UNKNOWN");
        }
        // Only explicit pre-commit codes are REJECTED (provably nothing was committed).
        for (FuguErrorCode code :
                new FuguErrorCode[] {
                    FuguErrorCode.VALIDATION_FAILED,
                    FuguErrorCode.INVALID_ARGUMENT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    FuguErrorCode.QUEUE_FULL,
                    FuguErrorCode.STALE_CONTROL_EPOCH
                }) {
            assertEquals(
                    VillagerPurchaseService.RefundOutcome.REJECTED,
                    VillagerPurchaseService.refundOutcome(
                            CurrencyService.PostingResult.error(code), null),
                    code.name() + " is an explicit pre-commit rejection");
        }
        // COMMIT_UNKNOWN / INTERNAL / any other code, null result, and exceptional completion
        // are UNKNOWN: never display "refunded" on this evidence.
        for (FuguErrorCode code :
                new FuguErrorCode[] {
                    FuguErrorCode.COMMIT_UNKNOWN,
                    FuguErrorCode.INTERNAL,
                    FuguErrorCode.NOT_FOUND
                }) {
            assertEquals(
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    VillagerPurchaseService.refundOutcome(
                            CurrencyService.PostingResult.error(code), null),
                    code.name() + " must stay UNKNOWN");
        }
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.refundOutcome(null, null));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.refundOutcome(null, new RuntimeException("boom")));
    }

    @Test
    void chargeOutcomeConfirmsOnlyOnOkCommitted() {
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.CONFIRMED,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-1"), OperationStatus.COMMITTED, false),
                        null));
        // OK code alone never confirms: empty status / HELD / RELEASED are all UNKNOWN-held,
        // so reservations, materials, and in-flight must stay put (no release/refund/grant).
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        new CurrencyService.PostingResult(
                                FuguErrorCode.OK,
                                Optional.of(new OperationId("op-1")),
                                Optional.empty(),
                                false),
                        null),
                "OK with empty status must stay UNKNOWN");
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.held(new OperationId("op-1"), false), null),
                "OK with HELD status must stay UNKNOWN");
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.released(new OperationId("op-1"), false), null),
                "OK with RELEASED status must stay UNKNOWN");
        // An exceptional completion overrides even an OK-looking result: never confirmed.
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-1"), OperationStatus.COMMITTED, false),
                        new RuntimeException("boom")));
    }

    @Test
    void chargeOutcomeExplicitPreChargeRejectionsOnly() {
        // Only codes CurrencyCore returns before committing anything may roll back a purchase.
        for (FuguErrorCode code :
                new FuguErrorCode[] {
                    FuguErrorCode.VALIDATION_FAILED,
                    FuguErrorCode.INVALID_ARGUMENT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    FuguErrorCode.QUEUE_FULL,
                    FuguErrorCode.STALE_CONTROL_EPOCH
                }) {
            assertEquals(
                    VillagerPurchaseService.ChargeOutcome.REJECTED_UNCHARGED,
                    VillagerPurchaseService.chargeOutcome(
                            CurrencyService.PostingResult.error(code), null),
                    code.name() + " is an explicit pre-charge rejection");
        }
    }

    @Test
    void chargeOutcomeUnknownForExceptionNullInternalCommitUnknownAndOtherCodes() {
        // B-271追加 (P1): exception / null result / null code / INTERNAL / COMMIT_UNKNOWN and
        // every other code are UNKNOWN — callers must hold reservations, materials, and the
        // in-flight guard instead of releasing/returning/refunding or re-charging.
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(null, new RuntimeException("boom")));
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(null, null));
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.error(null), null));
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL), null));
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN), null));
        for (FuguErrorCode code :
                new FuguErrorCode[] {
                    FuguErrorCode.NOT_FOUND,
                    FuguErrorCode.INVARIANT_VIOLATION,
                    FuguErrorCode.CORE_BACKPRESSURE,
                    FuguErrorCode.MAINTENANCE_REQUIRED
                }) {
            assertEquals(
                    VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                    VillagerPurchaseService.chargeOutcome(
                            CurrencyService.PostingResult.error(code), null),
                    code.name() + " must stay UNKNOWN (held), never a rollback");
        }
        // The held notice is the fixed checking message: it must claim neither success nor refund.
        String message = VillagerPurchaseService.CHARGE_UNKNOWN_MESSAGE;
        assertTrue(message.contains("決済結果を確認中"), message);
        assertFalse(message.contains("返金"), message);
        assertFalse(message.contains("購入完了"), message);
    }

    @Test
    void chargeDispatchDecisionHoldsOnlyAfterSendCallReached() {
        // B-271 P0/P1 regression: every charge path (fixed/potion/cooking/vanilla/barter/
        // companion) builds its PostingRequest first, then flips dispatchReached immediately
        // before invoking postSinkChargeAsync. A failure before that point provably sent
        // nothing, so reservations, consumed materials, and in-flight may be released.
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.RELEASE_BEFORE_SEND,
                VillagerPurchaseService.chargeDispatchDecision(false, true));
        // Once the call is reached, a synchronous exception, a null future, a whenComplete
        // registration failure, or an unschedulable main-thread callback is UNKNOWN-held:
        // reservations/materials/in-flight are retained and nothing is refunded, returned,
        // granted, or re-charged until the original idempotency key is reconciled.
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.HOLD_UNKNOWN,
                VillagerPurchaseService.chargeDispatchDecision(true, true));
        // A clean dispatch hands the decision to the completion callback: in-flight stays set.
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.AWAITING_CALLBACK,
                VillagerPurchaseService.chargeDispatchDecision(true, false));
        // The same evidence is UNKNOWN as a charge outcome too: a post-send dispatch failure
        // surfaces as a null/exceptional result, never as CONFIRMED or REJECTED_UNCHARGED.
        assertEquals(
                VillagerPurchaseService.ChargeOutcome.UNKNOWN,
                VillagerPurchaseService.chargeOutcome(
                        null, new RuntimeException("postSinkChargeAsync dispatch boom")));
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.refundOutcome(
                        null, new RuntimeException("refund dispatch boom")));
    }

    @Test
    void potionAndCookingGenerationFailureShowRefundedOnlyOnConfirmed() {
        // B-271 P2: generation-failure refunds on the potion/cooking paths confirm first.
        assertEquals(
                "ポーションを生成できなかったため返金しました",
                VillagerPurchaseService.potionGenerationFailureMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        assertEquals(
                "調理器具を生成できなかったため返金しました",
                VillagerPurchaseService.cookingGenerationFailureMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        for (VillagerPurchaseService.RefundOutcome outcome :
                new VillagerPurchaseService.RefundOutcome[] {
                    VillagerPurchaseService.RefundOutcome.REJECTED,
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    null
                }) {
            assertRefundPending(VillagerPurchaseService.potionGenerationFailureMessage(outcome));
            assertRefundPending(VillagerPurchaseService.cookingGenerationFailureMessage(outcome));
        }
    }

    @Test
    void vanillaAndBarterFailureShowRefundCompleteOnlyOnConfirmed() {
        // B-271 P2 + 受付318939f2: vanilla/barter failure refunds confirm first, and the barter
        // messages keep the two obligations separate in every outcome — the coin clause follows
        // the refund outcome while the material clause always states the unconfirmed
        // 照合待ち hold and never claims the materials were returned/received.
        assertEquals(
                "失敗: 村人消失（返金しました）",
                VillagerPurchaseService.vanillaVillagerGoneMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        assertEquals(
                "失敗: 取引枠が変更されたため返金しました",
                VillagerPurchaseService.vanillaRecipeChangedMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        assertEquals(
                "失敗: 村人消失（コインは返金しました。材料の返却は照合待ちです）",
                VillagerPurchaseService.barterVillagerGoneMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        assertEquals(
                "失敗: 取引枠が変更されたためコインは返金しました。材料の返却は照合待ちです",
                VillagerPurchaseService.barterRecipeChangedMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED));
        for (VillagerPurchaseService.RefundOutcome outcome :
                new VillagerPurchaseService.RefundOutcome[] {
                    VillagerPurchaseService.RefundOutcome.CONFIRMED,
                    VillagerPurchaseService.RefundOutcome.REJECTED,
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    null
                }) {
            if (outcome != VillagerPurchaseService.RefundOutcome.CONFIRMED) {
                assertRefundPending(VillagerPurchaseService.vanillaVillagerGoneMessage(outcome));
                assertRefundPending(VillagerPurchaseService.vanillaRecipeChangedMessage(outcome));
                assertRefundPending(VillagerPurchaseService.barterVillagerGoneMessage(outcome));
                assertRefundPending(VillagerPurchaseService.barterRecipeChangedMessage(outcome));
            }
            // Whatever the coin outcome, the material clause must state the 照合待ち hold and
            // must never claim a completed return/receipt.
            for (String barterMessage :
                    new String[] {
                        VillagerPurchaseService.barterVillagerGoneMessage(outcome),
                        VillagerPurchaseService.barterRecipeChangedMessage(outcome)
                    }) {
                assertTrue(barterMessage.contains("材料の返却は照合待ちです"), barterMessage);
                assertFalse(barterMessage.contains("材料は返却"), barterMessage);
                assertFalse(barterMessage.contains("返却しました"), barterMessage);
                assertFalse(barterMessage.contains("受領しました"), barterMessage);
            }
        }
        // The shared dispatch itself is null-safe: only CONFIRMED selects the done text.
        assertEquals(
                "done",
                VillagerPurchaseService.confirmedOrPendingRefundMessage(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED, "done", "pending"));
        assertEquals(
                "pending",
                VillagerPurchaseService.confirmedOrPendingRefundMessage(null, "done", "pending"));
    }

    @Test
    void barterUnchargedRejectionNeverClaimsMaterialReturn() {
        // 受付318939f2: the uncharged-rejection notice states only the 照合待ち hold for the
        // materials (fixed reason material_return_unconfirmed on the journal row) and never a
        // completed return/receipt, for the insufficient-balance code, any other code, and null.
        assertEquals(
                "material_return_unconfirmed",
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON);
        assertTrue(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_MESSAGE.contains("照合待ち"));
        assertFalse(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_MESSAGE.contains("返却しました"));
        assertEquals(
                "失敗: 残高不足（材料の返却は照合待ちです）",
                VillagerPurchaseService.barterRejectedUnchargedMessage(
                        FuguErrorCode.VALIDATION_FAILED));
        assertEquals(
                "失敗: 決済失敗（材料の返却は照合待ちです） INTERNAL",
                VillagerPurchaseService.barterRejectedUnchargedMessage(FuguErrorCode.INTERNAL));
        assertEquals(
                "失敗: 決済失敗（材料の返却は照合待ちです）",
                VillagerPurchaseService.barterRejectedUnchargedMessage(null));
        for (FuguErrorCode code : FuguErrorCode.values()) {
            String message = VillagerPurchaseService.barterRejectedUnchargedMessage(code);
            assertTrue(message.contains("材料の返却は照合待ちです"), code.name());
            assertFalse(message.contains("材料は返却"), message);
            assertFalse(message.contains("返却しました"), message);
            assertFalse(message.contains("返金"), message);
        }
    }

    private static void assertRefundPending(String message) {
        assertTrue(message.contains("保留中"), message);
        assertFalse(message.contains("返金しました"), message);
    }

    @Test
    void refundKeyIsDerivedDeterministicallyFromChargeKey() {
        String chargeKey = "trader-buy-t1-00000000-0000-0000-0000-000000000000-1-123-abc";
        assertEquals(
                chargeKey + "-refund-0", VillagerPurchaseService.refundIdempotencyKey(chargeKey, 0));
        assertEquals(
                VillagerPurchaseService.refundIdempotencyKey(chargeKey, 2),
                VillagerPurchaseService.refundIdempotencyKey(chargeKey, 2));
        assertFalse(
                VillagerPurchaseService.refundIdempotencyKey(chargeKey, 0)
                        .equals(VillagerPurchaseService.refundIdempotencyKey(chargeKey, 1)));
        // No charge key to derive from: fall back to a fresh unique key (never a shared one).
        assertTrue(VillagerPurchaseService.refundIdempotencyKey(null, 0).startsWith("villager-refund-"));
        assertTrue(VillagerPurchaseService.refundIdempotencyKey(" ", 0).startsWith("villager-refund-"));
    }

    private static final long TOTAL_PRICE = 500L;

    /** Operator-approved first run: explicit approval file, then initializeNew(db, approval). */
    private static VillagerPurchaseJournal initializeAt(Path db) {
        try {
            Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
            if (approval.getParent() != null) {
                Files.createDirectories(approval.getParent());
            }
            Files.writeString(
                    approval,
                    VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                    StandardCharsets.UTF_8);
            return VillagerPurchaseJournal.initializeNew(db, approval);
        } catch (java.io.IOException ex) {
            throw new AssertionError("test init-approval setup failed for " + db, ex);
        }
    }

    /** Queues like {@code Bukkit.getScheduler().runTask} (never inline); can be made to fail. */
    private static final class FakeScheduler implements VillagerPurchaseService.MainThreadScheduler {
        private final List<Runnable> queued = new ArrayList<>();
        private boolean fail;

        @Override
        public void runTask(Runnable task) {
            if (fail) {
                throw new IllegalStateException("scheduler boom");
            }
            queued.add(task);
        }

        void drain() {
            List<Runnable> tasks = new ArrayList<>(queued);
            queued.clear();
            for (Runnable task : tasks) {
                task.run();
            }
        }
    }

    /**
     * Mirrors the production caller flow around {@code dispatchChargeAsync}: reservations,
     * materials, and the in-flight guard are taken first; the request is then built (a pre-send
     * failure releases via {@code chargeDispatchDecision}); only after that is dispatch reached.
     * The main-thread handler decides via {@code chargeOutcome} exactly like production:
     * UNKNOWN holds everything, REJECTED_UNCHARGED releases, CONFIRMED grants and clears
     * in-flight. Notifications go through {@code OnceNotifier} like the companion path (its
     * delegate optionally throws, like a misbehaving onDone).
     */
    private static final class FakePurchase {
        private int reservations = 2;
        private int materials = 1;
        private boolean inFlight = true;
        private boolean granted;
        private boolean dispatchReached;
        private int heldCount;
        private int mainCalls;
        private final List<VillagerPurchaseService.CompanionBuyResult> notifications = new ArrayList<>();
        private final VillagerPurchaseService.OnceNotifier<VillagerPurchaseService.CompanionBuyResult>
                notifier;

        FakePurchase(boolean notificationThrows) {
            notifier =
                    new VillagerPurchaseService.OnceNotifier<>(
                            result -> {
                                notifications.add(result);
                                if (notificationThrows) {
                                    throw new IllegalStateException("onDone boom");
                                }
                            });
        }

        boolean run(
                boolean failBeforeSend,
                Supplier<CompletableFuture<CurrencyService.PostingResult>> send,
                FakeScheduler scheduler) {
            try {
                if (failBeforeSend) {
                    throw new IllegalStateException("request build boom");
                }
                dispatchReached = true;
                return VillagerPurchaseService.dispatchChargeAsync(
                        send,
                        scheduler,
                        (result, error) -> onMain(result, error),
                        dispatchEx -> {
                            heldCount++;
                            notifier.deliver(heldResult());
                        });
            } catch (RuntimeException ex) {
                if (VillagerPurchaseService.chargeDispatchDecision(dispatchReached, true)
                        == VillagerPurchaseService.ChargeDispatchDecision.RELEASE_BEFORE_SEND) {
                    reservations = 0;
                    materials = 0;
                    inFlight = false;
                }
                notifier.deliver(
                        new VillagerPurchaseService.CompanionBuyResult(false, "failed", "item", 0L));
                return false;
            }
        }

        private void onMain(CurrencyService.PostingResult result, Throwable error) {
            mainCalls++;
            switch (VillagerPurchaseService.chargeOutcome(result, error)) {
                case UNKNOWN -> notifier.deliver(heldResult());
                case REJECTED_UNCHARGED -> {
                    reservations = 0;
                    materials = 0;
                    inFlight = false;
                    notifier.deliver(
                            new VillagerPurchaseService.CompanionBuyResult(
                                    false, "rejected", "item", TOTAL_PRICE));
                }
                case CONFIRMED -> {
                    granted = true;
                    inFlight = false;
                    notifier.deliver(
                            new VillagerPurchaseService.CompanionBuyResult(
                                    true, "ok", "item", TOTAL_PRICE));
                }
            }
        }

        private static VillagerPurchaseService.CompanionBuyResult heldResult() {
            return new VillagerPurchaseService.CompanionBuyResult(
                    false, VillagerPurchaseService.CHARGE_UNKNOWN_MESSAGE, "item", TOTAL_PRICE);
        }
    }

    private static CurrencyService.PostingResult okCommitted() {
        return CurrencyService.PostingResult.ok(
                new OperationId("op-1"), OperationStatus.COMMITTED, false);
    }

    private static void assertHeld(FakePurchase purchase) {
        // Post-send UNKNOWN: reservations, consumed materials, and in-flight all stay put.
        assertEquals(2, purchase.reservations, "reservations must stay held");
        assertEquals(1, purchase.materials, "materials must stay held");
        assertTrue(purchase.inFlight, "in-flight guard must stay set");
        assertFalse(purchase.granted, "nothing may be granted on unknown evidence");
    }

    private static void assertSingleHeldNotification(FakePurchase purchase) {
        assertEquals(1, purchase.notifications.size(), "exactly one notification");
        VillagerPurchaseService.CompanionBuyResult result = purchase.notifications.get(0);
        assertFalse(result.ok());
        assertEquals(VillagerPurchaseService.CHARGE_UNKNOWN_MESSAGE, result.message());
        assertEquals(
                TOTAL_PRICE,
                result.priceMinor(),
                "held notice keeps the total price (never overwritten with 0)");
    }

    @Test
    void dispatchSyncExceptionAfterSendHoldsEverything() {
        FakePurchase purchase = new FakePurchase(false);
        FakeScheduler scheduler = new FakeScheduler();
        boolean awaiting =
                purchase.run(
                        false,
                        () -> {
                            throw new IllegalStateException("postSinkChargeAsync boom");
                        },
                        scheduler);
        assertFalse(awaiting);
        assertHeld(purchase);
        assertEquals(1, purchase.heldCount);
        assertEquals(0, purchase.mainCalls);
        assertSingleHeldNotification(purchase);
        scheduler.drain();
        assertHeld(purchase);
    }

    @Test
    void dispatchNullFutureAfterSendHoldsEverything() {
        FakePurchase purchase = new FakePurchase(false);
        boolean awaiting = purchase.run(false, () -> null, new FakeScheduler());
        assertFalse(awaiting);
        assertHeld(purchase);
        assertEquals(1, purchase.heldCount);
        assertEquals(0, purchase.mainCalls);
        assertSingleHeldNotification(purchase);
    }

    @Test
    void dispatchRegistrationFailureAfterSendHoldsEverything() {
        CompletableFuture<CurrencyService.PostingResult> failingRegistration =
                new CompletableFuture<>() {
                    @Override
                    public CompletableFuture<CurrencyService.PostingResult> whenComplete(
                            BiConsumer<? super CurrencyService.PostingResult, ? super Throwable>
                                    action) {
                        throw new IllegalStateException("whenComplete boom");
                    }
                };
        FakePurchase purchase = new FakePurchase(false);
        boolean awaiting = purchase.run(false, () -> failingRegistration, new FakeScheduler());
        assertFalse(awaiting);
        assertHeld(purchase);
        assertEquals(1, purchase.heldCount);
        assertEquals(0, purchase.mainCalls);
        assertSingleHeldNotification(purchase);
    }

    @Test
    void dispatchSchedulerFailureHoldsAndNeverRunsHandlerOnCompletionThread() {
        // B-271 追加P2: runTask failure after a successful send must not fall back to running
        // the main-thread handler on the completing thread; the purchase stays UNKNOWN-held.
        FakePurchase purchase = new FakePurchase(false);
        FakeScheduler scheduler = new FakeScheduler();
        scheduler.fail = true;
        CompletableFuture<CurrencyService.PostingResult> future = new CompletableFuture<>();
        boolean awaiting = purchase.run(false, () -> future, scheduler);
        assertTrue(awaiting, "registration itself succeeded; the decision is the held notice");
        future.complete(okCommitted()); // completes on this (test) thread
        assertEquals(0, purchase.mainCalls, "handler must not run on the completion thread");
        assertHeld(purchase);
        assertEquals(1, purchase.heldCount);
        assertSingleHeldNotification(purchase);
        scheduler.drain();
        assertEquals(0, purchase.mainCalls);
        assertHeld(purchase);
    }

    @Test
    void dispatchCompletionRunsHandlerOnlyOnMainThread() {
        FakePurchase purchase = new FakePurchase(false);
        FakeScheduler scheduler = new FakeScheduler();
        CompletableFuture<CurrencyService.PostingResult> future = new CompletableFuture<>();
        assertTrue(purchase.run(false, () -> future, scheduler));
        assertEquals(0, purchase.mainCalls, "nothing decided before completion");
        assertTrue(purchase.inFlight);
        future.complete(okCommitted());
        assertEquals(0, purchase.mainCalls, "completion alone must not run the handler");
        assertFalse(purchase.granted);
        scheduler.drain();
        assertEquals(1, purchase.mainCalls);
        assertTrue(purchase.granted);
        assertFalse(purchase.inFlight);
        assertEquals(1, purchase.notifications.size());
        assertTrue(purchase.notifications.get(0).ok());
        assertEquals(TOTAL_PRICE, purchase.notifications.get(0).priceMinor());
    }

    @Test
    void dispatchUnknownCompletionHoldsAfterDrain() {
        FakePurchase purchase = new FakePurchase(false);
        FakeScheduler scheduler = new FakeScheduler();
        CompletableFuture<CurrencyService.PostingResult> future = new CompletableFuture<>();
        assertTrue(purchase.run(false, () -> future, scheduler));
        future.completeExceptionally(new RuntimeException("completion boom"));
        scheduler.drain();
        assertEquals(1, purchase.mainCalls);
        assertEquals(0, purchase.heldCount, "callback UNKNOWN holds without a dispatch failure");
        assertHeld(purchase);
        assertSingleHeldNotification(purchase);
    }

    @Test
    void dispatchRejectedCompletionReleasesOnlyAfterDrain() {
        FakePurchase purchase = new FakePurchase(false);
        FakeScheduler scheduler = new FakeScheduler();
        CompletableFuture<CurrencyService.PostingResult> future = new CompletableFuture<>();
        assertTrue(purchase.run(false, () -> future, scheduler));
        future.complete(CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
        assertTrue(purchase.inFlight, "no release before the main-thread handler runs");
        scheduler.drain();
        assertEquals(0, purchase.reservations);
        assertEquals(0, purchase.materials);
        assertFalse(purchase.inFlight);
        assertFalse(purchase.granted);
        assertEquals(1, purchase.notifications.size());
        assertEquals("rejected", purchase.notifications.get(0).message());
    }

    @Test
    void preSendFailureOnlyReleases() {
        // A failure while building the request provably sent nothing: the only path that
        // may release reservations/materials/in-flight (and must never reach send).
        FakePurchase purchase = new FakePurchase(false);
        boolean awaiting =
                purchase.run(
                        true,
                        () -> {
                            throw new AssertionError("send must not be reached");
                        },
                        new FakeScheduler());
        assertFalse(awaiting);
        assertFalse(purchase.dispatchReached);
        assertEquals(0, purchase.reservations);
        assertEquals(0, purchase.materials);
        assertFalse(purchase.inFlight);
        assertEquals(0, purchase.heldCount);
        assertEquals(1, purchase.notifications.size());
        assertEquals("failed", purchase.notifications.get(0).message());
    }

    @Test
    void throwingOnDoneCannotPropagateOrDoubleNotifyAtZeroPrice() {
        // B-271 追加P2-1: a throwing onDone is swallowed by OnceNotifier, and a second held
        // attempt (outer catch, price 0) is dropped instead of overwriting the first notice.
        List<VillagerPurchaseService.CompanionBuyResult> seen = new ArrayList<>();
        VillagerPurchaseService.OnceNotifier<VillagerPurchaseService.CompanionBuyResult> notifier =
                new VillagerPurchaseService.OnceNotifier<>(
                        result -> {
                            seen.add(result);
                            throw new IllegalStateException("onDone boom");
                        });
        assertTrue(notifier.deliver(FakePurchase.heldResult()));
        assertFalse(
                notifier.deliver(
                        new VillagerPurchaseService.CompanionBuyResult(
                                false,
                                VillagerPurchaseService.CHARGE_UNKNOWN_MESSAGE,
                                "item",
                                0L)));
        assertTrue(notifier.isDelivered());
        assertEquals(1, seen.size());
        assertEquals(TOTAL_PRICE, seen.get(0).priceMinor());

        // Same guarantee through the dispatch wiring: the sync dispatch failure returns
        // normally (no propagation) and keeps exactly one priced held notification.
        FakePurchase purchase = new FakePurchase(true);
        boolean awaiting =
                purchase.run(
                        false,
                        () -> {
                            throw new IllegalStateException("postSinkChargeAsync boom");
                        },
                        new FakeScheduler());
        assertFalse(awaiting);
        assertHeld(purchase);
        assertSingleHeldNotification(purchase);
        assertFalse(
                purchase.notifier.deliver(
                        new VillagerPurchaseService.CompanionBuyResult(false, "failed", "item", 0L)));
        assertSingleHeldNotification(purchase);

        // A null delegate is a delivered no-op, never an exception.
        VillagerPurchaseService.OnceNotifier<String> nullSafe =
                new VillagerPurchaseService.OnceNotifier<>(null);
        assertTrue(nullSafe.deliver("x"));
        assertFalse(nullSafe.deliver("y"));
    }

    @Test
    void dispatchHeldNotificationFailureNeverPropagates() {
        boolean awaiting =
                VillagerPurchaseService.dispatchChargeAsync(
                        () -> {
                            throw new IllegalStateException("postSinkChargeAsync boom");
                        },
                        new FakeScheduler(),
                        (result, error) -> {},
                        dispatchEx -> {
                            throw new IllegalStateException("held notice boom");
                        });
        assertFalse(awaiting);
    }

    @Test
    void refundDeliveryNeverRunsOnCompletionThreadWhenSchedulingFails() {
        // B-271 追加P2-2: deliverOnMainOrPending is the refund path's main-thread hop. On
        // scheduling failure the deliver runnable (and with it the caller callback) must
        // not run on the calling/completion thread; only the pending fallback fires.
        AtomicBoolean delivered = new AtomicBoolean(false);
        List<Throwable> failures = new ArrayList<>();
        boolean scheduled =
                VillagerPurchaseService.deliverOnMainOrPending(
                        task -> {
                            throw new IllegalStateException("scheduler boom");
                        },
                        () -> delivered.set(true),
                        ex -> failures.add(ex));
        assertFalse(scheduled);
        assertFalse(delivered.get(), "callback must not run on the completion thread");
        assertEquals(1, failures.size());
        assertEquals("scheduler boom", failures.get(0).getMessage());

        // Success path queues like Bukkit runTask: not run inline, run only on drain.
        FakeScheduler scheduler = new FakeScheduler();
        assertTrue(
                VillagerPurchaseService.deliverOnMainOrPending(
                        scheduler, () -> delivered.set(true), ex -> failures.add(ex)));
        assertFalse(delivered.get(), "queued deliveries never run inline");
        scheduler.drain();
        assertTrue(delivered.get());
        assertEquals(1, failures.size(), "no pending fallback on the success path");
    }

    @Test
    void refundCompletesOnlyOnConfirmedPlusTerminalJournalRecord() {
        // e1916442 P1: a CONFIRMED refund posting alone is not completion — the REFUNDED
        // terminal journal record must also commit before callers show "refunded"/release.
        assertTrue(
                VillagerPurchaseService.isRefundTerminalSuccess(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED, true));
        assertFalse(
                VillagerPurchaseService.isRefundTerminalSuccess(
                        VillagerPurchaseService.RefundOutcome.CONFIRMED, false),
                "confirmed posting with a failed terminal record stays held");
        for (VillagerPurchaseService.RefundOutcome outcome :
                new VillagerPurchaseService.RefundOutcome[] {
                    VillagerPurchaseService.RefundOutcome.REJECTED,
                    VillagerPurchaseService.RefundOutcome.UNKNOWN,
                    null
                }) {
            assertFalse(
                    VillagerPurchaseService.isRefundTerminalSuccess(outcome, true),
                    "callback/UNKNOWN notice alone never completes a refund");
            assertFalse(
                    VillagerPurchaseService.isRefundTerminalSuccess(outcome, false));
        }
        // The PREPARED record binds the fixed refund key derived from the original charge key,
        // so REFUND_PENDING (and any later REFUNDED) is tied to that exact charge.
        String chargeKey = "trader-buy-t1-00000000-0000-0000-0000-000000000000-1-123-abc";
        assertEquals(
                VillagerPurchaseService.refundIdempotencyKey(chargeKey, 0),
                chargeKey + "-refund-0");
    }

    @Test
    void inFlightReleaseRequiresNoPendingOrderLeft() {
        // Pending entries unregister only on a committed terminal record, so any remaining
        // pending order for the player (including a restored unknown one) keeps the guard set;
        // with none left, the slot releases.
        assertTrue(VillagerPurchaseService.shouldReleaseInFlight(false));
        assertFalse(VillagerPurchaseService.shouldReleaseInFlight(true));
    }

    @Test
    void journalPendingStatesBlockUntilTerminal() {
        // PREPARED (sent-but-unknown included), CHARGE_CONFIRMED, and REFUND_PENDING are
        // non-terminal: after a restart they restore as pending and block re-acceptance.
        for (VillagerPurchaseJournal.State state :
                new VillagerPurchaseJournal.State[] {
                    VillagerPurchaseJournal.State.PREPARED,
                    VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                    VillagerPurchaseJournal.State.REFUND_PENDING
                }) {
            assertTrue(state.isPending(), state.name() + " must stay pending");
            assertTrue(state.isNonTerminal(), state.name());
            assertFalse(state.isTerminal(), state.name());
        }
        for (VillagerPurchaseJournal.State state :
                new VillagerPurchaseJournal.State[] {
                    VillagerPurchaseJournal.State.COMPLETED,
                    VillagerPurchaseJournal.State.REFUNDED,
                    VillagerPurchaseJournal.State.REJECTED
                }) {
            assertTrue(state.isTerminal(), state.name() + " must be terminal");
            assertFalse(state.isPending(), state.name());
            assertFalse(state.isNonTerminal(), state.name());
        }
    }

    @Test
    void acquisitionUnknownHoldRetainsNotAcquiredProof() {
        // 追加P2 (service side): holdBarterAcquisitionUnknown retains a proven NOT_ACQUIRED row
        // as-is (failed REJECTED record: retry/reconciliation pending) instead of marking it
        // ACQUISITION_UNKNOWN, in every non-terminal state; every other material state (and no
        // readable row) keeps the existing acquisition-unknown marking path. The durable guard
        // itself is covered against real SQLite in VillagerPurchaseJournalTest.
        for (VillagerPurchaseJournal.State state :
                new VillagerPurchaseJournal.State[] {
                    VillagerPurchaseJournal.State.PREPARED,
                    VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                    VillagerPurchaseJournal.State.REFUND_PENDING
                }) {
            assertTrue(
                    VillagerPurchaseService.shouldRetainNotAcquiredProof(
                            barterRecordForHold(
                                    state, VillagerPurchaseJournal.MaterialReturnState.NOT_ACQUIRED)),
                    state.name() + " NOT_ACQUIRED proof must be retained, never unknownized");
        }
        for (VillagerPurchaseJournal.MaterialReturnState material :
                VillagerPurchaseJournal.MaterialReturnState.values()) {
            if (material != VillagerPurchaseJournal.MaterialReturnState.NOT_ACQUIRED) {
                assertFalse(
                        VillagerPurchaseService.shouldRetainNotAcquiredProof(
                                barterRecordForHold(
                                        VillagerPurchaseJournal.State.PREPARED, material)),
                        material.name() + " keeps the existing acquisition-unknown hold path");
            }
        }
        assertFalse(
                VillagerPurchaseService.shouldRetainNotAcquiredProof(null),
                "no readable row keeps the existing hold path");
    }

    private static VillagerPurchaseJournal.OrderRecord barterRecordForHold(
            VillagerPurchaseJournal.State state,
            VillagerPurchaseJournal.MaterialReturnState material) {
        return new VillagerPurchaseJournal.OrderRecord(
                "order-hold",
                UUID.randomUUID().toString(),
                "barter",
                "villager:v1:0",
                300L,
                "charge-hold",
                "charge-hold-refund-0",
                null,
                state,
                "materials_not_acquired",
                1_000L,
                1_000L,
                null,
                "[\"cGxhbm5lZA==\"]",
                material);
    }

    @Test
    void refundPendingSequenceReleasesAndPostsOnlyAfterDurableRecord() {
        // P2-2: REFUND_PENDING record -> reservation release/material return -> refund posting.
        // A failed (or throwing) record step runs neither follow-up: nothing is released,
        // returned, or posted, and the caller delivers UNKNOWN with the order held.
        List<String> events = new ArrayList<>();
        assertTrue(
                VillagerPurchaseService.runRefundPendingSequence(
                        () -> {
                            events.add("record");
                            return true;
                        },
                        () -> events.add("release"),
                        () -> events.add("post")));
        assertEquals(List.of("record", "release", "post"), events);

        events.clear();
        assertFalse(
                VillagerPurchaseService.runRefundPendingSequence(
                        () -> {
                            events.add("record");
                            return false;
                        },
                        () -> events.add("release"),
                        () -> events.add("post")));
        assertEquals(List.of("record"), events, "failed record: no release, no posting");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runRefundPendingSequence(
                        () -> {
                            events.add("record");
                            throw new IllegalStateException("journal boom");
                        },
                        () -> events.add("release"),
                        () -> events.add("post")));
        assertEquals(List.of("record"), events, "throwing record: no release, no posting");

        events.clear();
        assertThrows(
                IllegalStateException.class,
                () ->
                        VillagerPurchaseService.runRefundPendingSequence(
                                () -> {
                                    events.add("record");
                                    return true;
                                },
                                () -> {
                                    events.add("release");
                                    throw new IllegalStateException("release boom");
                                },
                                () -> events.add("post")));
        assertEquals(
                List.of("record", "release"),
                events,
                "release failure after the durable record: posting is never sent");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runRefundPendingSequence(
                        null, () -> events.add("release"), () -> events.add("post")));
        assertTrue(events.isEmpty(), "no record step: nothing runs");
    }

    @Test
    void chargeSendGateRejectsNullOrUnavailableJournal() {
        // P2-3: the gate behind PREPARED recording/transitions refuses a null journal and the
        // fail-closed unavailable state (restore failure), so no charge is ever sent then.
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, true));
        VillagerPurchaseJournal journal =
                initializeAt(tempDir.resolve("purchase-orders.db"));
        assertTrue(VillagerPurchaseService.isChargeSendAllowed(journal, false));
        assertFalse(
                VillagerPurchaseService.isChargeSendAllowed(journal, true),
                "unavailable (unrestorable) journal refuses even when present");
        journal.close();
    }

    @Test
    void companionPartialRefundUsesPreparedFixedKeyAndRemainingAmount() {
        // P2-1: a companion partial refund (some units already delivered) refunds only the
        // undelivered remainder, under the PREPARED fixed derived key (index 0) — the same
        // key the journal row was created with — never a per-index rebind like -refund-<i>.
        String chargeKey = "trader-companion-buy-t1-00000000-0000-0000-0000-000000000000-0-123-abc";
        String preparedRefundKey = VillagerPurchaseService.refundIdempotencyKey(chargeKey, 0);
        assertEquals(chargeKey + "-refund-0", preparedRefundKey);
        assertEquals(1000L, VillagerPurchaseService.companionRemainingRefundMinor(200L, 5, 0));
        assertEquals(600L, VillagerPurchaseService.companionRemainingRefundMinor(200L, 5, 2));
        assertEquals(200L, VillagerPurchaseService.companionRemainingRefundMinor(200L, 5, 4));
        assertFalse(
                preparedRefundKey.equals(VillagerPurchaseService.refundIdempotencyKey(chargeKey, 2)),
                "the partial posting key must stay the PREPARED index-0 key, not -refund-2");
    }

    private static VillagerPurchaseJournal.OrderRecord journalRecord(
            String orderId, String playerUuid, String chargeKey, long createdAtMs) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                playerUuid,
                "companion",
                "trader-a:item-1:qty=5",
                1000L,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                createdAtMs,
                createdAtMs,
                null,
                "",
                VillagerPurchaseJournal.MaterialReturnState.NONE);
    }

    @Test
    void restoredPendingOrdersBlockOnlyTheirPlayer() {
        // P2-3 (startup restore wiring, via the production pending predicate): non-terminal
        // orders restored from listPending() after a restart block exactly their player and
        // keep the in-flight slot; terminal orders clear. A closed journal fails closed.
        String blockedPlayer = UUID.randomUUID().toString();
        String completedPlayer = UUID.randomUUID().toString();
        VillagerPurchaseJournal journal =
                initializeAt(tempDir.resolve("purchase-orders.db"));
        journal.createPrepared(journalRecord("order-blocked", blockedPlayer, "charge-blocked", 1_000L));
        assertTrue(journal.markChargeConfirmed("order-blocked", "charge_confirmed", 1_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-blocked", "charge-blocked-refund-0", 600L,
                        "trader_buy_refund", 1_200L));
        journal.createPrepared(journalRecord("order-done", completedPlayer, "charge-done", 2_000L));
        assertTrue(journal.markChargeConfirmed("order-done", "charge_confirmed", 2_100L));
        assertTrue(journal.markCompleted("order-done", "delivered", 2_200L));
        journal.close();

        VillagerPurchaseJournal reopened =
                new VillagerPurchaseJournal(tempDir.resolve("purchase-orders.db"));
        List<VillagerPurchaseJournal.OrderRecord> restored = reopened.listPending();
        assertEquals(1, restored.size());
        UUID blockedUuid = UUID.fromString(blockedPlayer);
        assertTrue(VillagerPurchaseService.hasPendingOrderForPlayer(restored, blockedUuid));
        assertFalse(
                VillagerPurchaseService.shouldReleaseInFlight(
                        VillagerPurchaseService.hasPendingOrderForPlayer(restored, blockedUuid)),
                "a restored pending order keeps the slot blocked");
        assertFalse(
                VillagerPurchaseService.hasPendingOrderForPlayer(
                        restored, UUID.fromString(completedPlayer)));
        assertFalse(
                VillagerPurchaseService.hasPendingOrderForPlayer(restored, UUID.randomUUID()));
        assertFalse(VillagerPurchaseService.hasPendingOrderForPlayer(restored, null));
        assertFalse(VillagerPurchaseService.hasPendingOrderForPlayer(null, blockedUuid));
        reopened.close();
        assertThrows(
                IllegalStateException.class,
                () ->
                        reopened.transitionToRefundPending(
                                "order-blocked", "charge-blocked-refund-0", 600L,
                                "trader_buy_refund", 1_300L),
                "a closed/unusable journal fails closed instead of trading against the database");
    }

    // 受付8ecaa77c conditional P1-2: after delivery, the delivered-pending record and then
    // the COMPLETED record must both commit durably before any success side effect (trade
    // log / reputation / daily progress / uses adjustment / success notice+sound+refresh /
    // companion ok response) runs. Any failed record shows only the fixed delivered-pending
    // notice, keeps in-flight, and neither re-delivers nor refunds.
    @Test
    void deliveredCompletionSequenceRunsEffectsOnlyAfterBothDurableRecords() {
        List<String> events = new ArrayList<>();
        assertTrue(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> {
                            events.add("delivered");
                            return true;
                        },
                        () -> {
                            events.add("completed");
                            return true;
                        },
                        () -> events.add("effects")));
        assertEquals(
                List.of("delivered", "completed", "effects"),
                events,
                "success side effects run exactly once, only after both records");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> {
                            events.add("delivered");
                            return false;
                        },
                        () -> {
                            events.add("completed");
                            return true;
                        },
                        () -> events.add("effects")));
        assertEquals(List.of("delivered"), events, "failed delivered record: nothing else runs");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> {
                            events.add("delivered");
                            return true;
                        },
                        () -> {
                            events.add("completed");
                            return false;
                        },
                        () -> events.add("effects")));
        assertEquals(
                List.of("delivered", "completed"),
                events,
                "failed COMPLETED record: delivered-pending stands, no success effects");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> {
                            events.add("delivered");
                            throw new IllegalStateException("journal boom");
                        },
                        () -> {
                            events.add("completed");
                            return true;
                        },
                        () -> events.add("effects")));
        assertEquals(List.of("delivered"), events, "throwing delivered record: held, no effects");

        events.clear();
        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> {
                            events.add("delivered");
                            return true;
                        },
                        () -> {
                            events.add("completed");
                            throw new IllegalStateException("journal boom");
                        },
                        () -> events.add("effects")));
        assertEquals(List.of("delivered", "completed"), events, "throwing COMPLETED: no effects");

        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(null, () -> true, () -> {}),
                "missing delivered record step never completes");
        assertFalse(
                VillagerPurchaseService.runDeliveredCompletionSequence(() -> true, null, () -> {}),
                "missing COMPLETED record step never completes");

        String held = VillagerPurchaseService.DELIVERED_PENDING_MESSAGE;
        assertTrue(held.contains("配布済み・記録照合待ち"), held);
        assertFalse(held.contains("購入完了"), held);
        assertFalse(held.contains("返金"), held);
    }

    @Test
    void completedSaveFailureWithRealJournalHoldsDeliveredPendingWithoutSideEffects() {
        // Fault injection on the real SQLite journal: the delivered-pending record commits,
        // then the journal is closed so the COMPLETED save fails. Success effects (counted
        // here; in production the trade log/reputation/daily/uses/message/sound/refresh and
        // the companion ok response) must not run, and the order must restore as
        // delivered-pending/blocking with no auto completion, re-delivery, or refund.
        Path db = tempDir.resolve("purchase-orders.db");
        String playerUuid = UUID.randomUUID().toString();
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(journalRecord("order-dp", playerUuid, "charge-dp", 1_000L));
        assertTrue(journal.markChargeConfirmed("order-dp", "charge_confirmed", 1_100L));

        AtomicInteger effects = new AtomicInteger();
        boolean completed = VillagerPurchaseService.runDeliveredCompletionSequence(
                () -> journal.markDeliveredPending("order-dp", "delivered_pending", 2_000L),
                () -> {
                    journal.close(); // fault seam: COMPLETED save now fails closed
                    return journal.markCompleted("order-dp", "delivered", 2_100L);
                },
                effects::incrementAndGet);
        assertFalse(completed, "failed COMPLETED record must not report completion");
        assertEquals(0, effects.get(), "no success side effect ran");

        VillagerPurchaseJournal reopened = new VillagerPurchaseJournal(db);
        VillagerPurchaseJournal.OrderRecord held = reopened.findById("order-dp").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, held.state());
        assertEquals(2_000L, held.deliveredAtMsOrNull());
        assertTrue(held.isDeliveredPending(), "restored as delivered, awaiting reconciliation");
        assertFalse(held.isTerminal());
        List<VillagerPurchaseJournal.OrderRecord> pending = reopened.listPending();
        assertEquals(List.of("order-dp"), pending.stream()
                .map(VillagerPurchaseJournal.OrderRecord::orderId)
                .toList());
        UUID playerId = UUID.fromString(playerUuid);
        assertTrue(
                VillagerPurchaseService.hasPendingOrderForPlayer(pending, playerId),
                "delivered-pending still blocks re-acceptance after restart");
        assertFalse(
                VillagerPurchaseService.shouldReleaseInFlight(
                        VillagerPurchaseService.hasPendingOrderForPlayer(pending, playerId)),
                "in-flight stays set while the delivered-pending order is held");
        // Reopening alone auto-completes/re-delivers/refunds nothing.
        assertEquals(
                held,
                reopened.findById("order-dp").orElseThrow(),
                "no automatic completion on restore");
        reopened.close();
    }

    @Test
    void deliveredPendingSaveFailureWithRealJournalStaysUndeliveredConfirmed() {
        // Fault injection before the delivered record: journal closed, so neither record can
        // commit. The restored order stays an undelivered CHARGE_CONFIRMED (distinct from
        // delivered-pending), COMPLETED is never attempted, and no effects run.
        Path db = tempDir.resolve("purchase-orders.db");
        String playerUuid = UUID.randomUUID().toString();
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(journalRecord("order-dpf", playerUuid, "charge-dpf", 1_000L));
        assertTrue(journal.markChargeConfirmed("order-dpf", "charge_confirmed", 1_100L));
        journal.close();

        AtomicInteger effects = new AtomicInteger();
        AtomicBoolean completedAttempted = new AtomicBoolean();
        boolean completed = VillagerPurchaseService.runDeliveredCompletionSequence(
                () -> journal.markDeliveredPending("order-dpf", "delivered_pending", 2_000L),
                () -> {
                    completedAttempted.set(true);
                    return journal.markCompleted("order-dpf", "delivered", 2_100L);
                },
                effects::incrementAndGet);
        assertFalse(completed);
        assertFalse(completedAttempted.get(), "COMPLETED is not attempted after a failed stamp");
        assertEquals(0, effects.get());

        VillagerPurchaseJournal reopened = new VillagerPurchaseJournal(db);
        VillagerPurchaseJournal.OrderRecord held = reopened.findById("order-dpf").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, held.state());
        assertEquals(null, held.deliveredAtMsOrNull(), "no delivered stamp was recorded");
        assertFalse(held.isDeliveredPending());
        assertEquals(1, reopened.listPending().size(), "undelivered confirmed still blocks");
        reopened.close();
    }

    @Test
    void deliveredCompletionSuccessWithRealJournalRunsEffectsOnceAndClearsPending() {
        Path db = tempDir.resolve("purchase-orders.db");
        String playerUuid = UUID.randomUUID().toString();
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(journalRecord("order-ok", playerUuid, "charge-ok", 1_000L));
        assertTrue(journal.markChargeConfirmed("order-ok", "charge_confirmed", 1_100L));

        AtomicInteger effects = new AtomicInteger();
        assertTrue(
                VillagerPurchaseService.runDeliveredCompletionSequence(
                        () -> journal.markDeliveredPending("order-ok", "delivered_pending", 2_000L),
                        () -> journal.markCompleted("order-ok", "delivered", 2_100L),
                        effects::incrementAndGet),
                "both durable records commit");
        assertEquals(1, effects.get(), "dependent records/effects ran exactly once");
        VillagerPurchaseJournal.OrderRecord done = journal.findById("order-ok").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, done.state());
        assertEquals(2_000L, done.deliveredAtMsOrNull());
        assertTrue(journal.listPending().isEmpty());
        assertFalse(journal.hasPendingForPlayer(playerUuid));
        journal.close();

        VillagerPurchaseJournal reopened = new VillagerPurchaseJournal(db);
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                reopened.findById("order-ok").orElseThrow().state());
        assertTrue(reopened.listPending().isEmpty(), "nothing pending to replay after restart");
        reopened.close();
    }

    @Test
    void deletedJournalFileNeverRecreatesAndChargeGateStaysClosed() throws Exception {
        // 受付8ecaa77c P1-1 (service side): with the DB deleted after a PREPARED order,
        // normal opening fails instead of recreating an empty journal, and the charge-send
        // gate refuses — no re-charge or re-acceptance is possible on the lost order.
        Path db = tempDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(
                journalRecord("order-lost", UUID.randomUUID().toString(), "charge-lost", 1_000L));
        journal.close();
        Files.move(db, tempDir.resolve("purchase-orders.db.moved"));

        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(db));
        assertFalse(Files.exists(db), "openExisting created no replacement DB");
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, true));
        assertFalse(VillagerPurchaseJournal.isUninitialized(db), "marker remains: not a first run");
    }

    @Test
    void allAbsentWithoutApprovalNeverCreatesJournalAndChargeGateStaysClosed() throws Exception {
        // 受付bf019c00 P1-1 (service side): all four journal files absent is indistinguishable
        // from an operated folder wiped clean, so the default/service startup path
        // (openExisting only; initializeNew only via the plugin's approval-gated startup) must
        // fail closed with a null journal: no empty DB is created and no charge can be sent.
        Path db = tempDir.resolve("all-absent/purchase-orders.db");
        assertTrue(VillagerPurchaseJournal.isUninitialized(db), "precondition: all absent");
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(db));
        assertFalse(Files.exists(db), "no empty DB created");
        assertFalse(Files.exists(VillagerPurchaseJournal.markerFileFor(db)));
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)));
        assertFalse(Files.exists(VillagerPurchaseJournal.shmFileFor(db)));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, true));

        // With an explicit valid approval the same all-absent folder initializes (and consumes
        // the approval), after which the charge gate opens only for that proven journal.
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        Files.createDirectories(approval.getParent());
        Files.writeString(
                approval,
                VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        VillagerPurchaseJournal journal = VillagerPurchaseJournal.initializeNew(db, approval);
        assertFalse(Files.exists(approval), "approval consumed on initializeNew success");
        assertTrue(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "independent consumption ledger recorded on initializeNew");
        assertTrue(VillagerPurchaseService.isChargeSendAllowed(journal, false));
        journal.close();
    }

    // 受付25e9f50a conditional P1-2 (service side): a journal failure at/after COMMIT
    // (JournalCommitUnknownException, committed=true) must be held for reconciliation on the same
    // order — never collapsed into the provably-pre-send release/return paths. The six charge
    // catches route it through chargeDispatchDecision(dispatchReached || isJournalCommitUnknown)
    // == HOLD_UNKNOWN; the pre-commit/rolled-back failures keep the unchanged-originals meaning.
    // (The Bukkit-bound barter return itself cannot run in this harnessless module; the durable
    // journal side — snapshot + ACQUIRED_PENDING_RETURN + confirm-before-terminal — is covered against
    // real SQLite in VillagerPurchaseJournalTest.)
    @Test
    void journalCommitUnknownIsHeldNeverPreSendReleased() {
        VillagerPurchaseJournal.JournalCommitUnknownException unknown =
                new VillagerPurchaseJournal.JournalCommitUnknownException("post-commit", null);
        assertTrue(unknown.isCommitted());
        assertTrue(VillagerPurchaseService.isJournalCommitUnknown(unknown));
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.HOLD_UNKNOWN,
                VillagerPurchaseService.chargeDispatchDecision(
                        false || VillagerPurchaseService.isJournalCommitUnknown(unknown), true),
                "even before dispatch, a commit-unknown PREPARED/record failure holds");
        assertFalse(
                VillagerPurchaseService.isJournalCommitUnknown(
                        new IllegalStateException("pre-commit")));
        assertFalse(VillagerPurchaseService.isJournalCommitUnknown(null));
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.RELEASE_BEFORE_SEND,
                VillagerPurchaseService.chargeDispatchDecision(
                        false
                                || VillagerPurchaseService.isJournalCommitUnknown(
                                        new IllegalStateException("rolled back")),
                        true),
                "provably pre-commit failures still release as before");
    }

    @Test
    void barterMaterialSnapshotEncodingIsFailClosed() {
        // Empty/blank snapshots (non-barter orders) encode and decode to nothing.
        assertEquals("", VillagerPurchaseService.encodeConsumedMaterials(List.of()));
        assertEquals("", VillagerPurchaseService.encodeConsumedMaterials(null));
        assertTrue(VillagerPurchaseService.decodeConsumedMaterials("").isEmpty());
        assertTrue(VillagerPurchaseService.decodeConsumedMaterials(null).isEmpty());
        assertTrue(VillagerPurchaseService.decodeConsumedMaterials("[]").isEmpty());
        // Malformed snapshots never decode into guessed materials.
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseService.decodeConsumedMaterials("not-a-snapshot"));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseService.decodeConsumedMaterials("[\"!!!not-base64!!!\"]"));

        // Real ItemStack round-trip when a Bukkit registry is available (this module's tests run
        // without a live server, so serialization may be unavailable — abort rather than guess).
        try {
            String encoded =
                    VillagerPurchaseService.encodeConsumedMaterials(
                            List.of(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 3)));
            var decoded = VillagerPurchaseService.decodeConsumedMaterials(encoded);
            assertEquals(1, decoded.size());
            assertEquals(org.bukkit.Material.DIAMOND, decoded.get(0).getType());
            assertEquals(3, decoded.get(0).getAmount());
        } catch (LinkageError | RuntimeException ex) {
            org.junit.jupiter.api.Assumptions.abort(
                    "ItemStack serialization unavailable without a Bukkit server: " + ex);
        }
    }

    // 受付318939f2 conditional P1: production has no inventory-touching material-return path
    // any more. An addItem full success never proves durable owner receipt (the owner's
    // inventory may revert to its pre-return state before any save/read-back), so every
    // return-needed barter path holds the FULL actual-consumed snapshot as
    // ACQUIRED_PENDING_RETURN + material_return_unconfirmed: no inventory add, no ground
    // drop, no RETURN_CONFIRMED writer, no partial-remainder narrowing, no terminal record,
    // and no restart auto-return/double grant.
    //
    // This module has no Bukkit/MockBukkit harness and VillagerPurchaseService cannot be
    // constructed without a live plugin (see the class doc), so the production Bukkit
    // callbacks cannot run here and real-server inventory behaviour stays unverified in this
    // module. The durable side is verified against real SQLite through the journal with the
    // same calls the service hold makes (markAcquiredPendingReturn ->
    // beginMaterialReturn(material_return_unconfirmed)), using string snapshots in place of
    // ItemStacks. The pure fit simulation below still needs real ItemStacks; without a
    // Bukkit registry it aborts via Assumptions, exactly like the encode round-trip test
    // above, instead of guessing.
    @Test
    void materialReturnHoldRetainsFullSnapshotAndGrantsNothing() throws Exception {
        String playerUuid = UUID.randomUUID().toString();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        Path db = tempDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(
                new VillagerPurchaseJournal.OrderRecord(
                        "order-return-hold",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-return-hold",
                        "charge-return-hold-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        1_000L,
                        1_000L,
                        null,
                        planned,
                        VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-return-hold", actual, "materials_acquired_pending_return", 1_100L));
        assertTrue(
                journal.beginMaterialReturn(
                        "order-return-hold",
                        VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON,
                        1_200L),
                "the service hold re-asserts the obligation durably without granting anything");
        VillagerPurchaseJournal.OrderRecord held =
                journal.findById("order-return-hold").orElseThrow();
        assertEquals(
                actual,
                held.consumedMaterialsSnapshot(),
                "full snapshot retained: no stack is excluded as landed, nothing is narrowed");
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                held.materialReturnState());
        assertEquals(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON, held.reason());
        assertTrue(held.hasMaterialReturnObligation());
        assertFalse(
                held.isMaterialReturnConfirmed(),
                "a held unreceived claim is never a confirmed receipt");
        assertTrue(held.blocksTerminalTransition());
        assertFalse(
                journal.markRejected("order-return-hold", "rejected_uncharged", 1_300L),
                "no terminal record while the return is unconfirmed");
        assertFalse(
                journal.markRefunded("order-return-hold", "refund_confirmed", 1_310L));
        assertTrue(held.isPending());
        journal.close();

        VillagerPurchaseJournal reopened = new VillagerPurchaseJournal(db);
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-return-hold").orElseThrow();
        assertEquals(
                held,
                restored,
                "hold + full snapshot survive restart exactly (no auto-return on restore)");
        assertTrue(
                VillagerPurchaseService.hasPendingOrderForPlayer(
                        reopened.listPending(), UUID.fromString(playerUuid)),
                "restored hold keeps blocking re-acceptance");
        assertFalse(
                VillagerPurchaseService.shouldReleaseInFlight(
                        VillagerPurchaseService.hasPendingOrderForPlayer(
                                reopened.listPending(), UUID.fromString(playerUuid))));
        reopened.close();

        // Pure cumulative fit helper (no Bukkit inventory): slots fill cumulatively. It is a
        // simulation only — production never calls it to confirm a return any more.
        ItemStack stack;
        try {
            stack = new ItemStack(org.bukkit.Material.DIAMOND, 1);
            stack.clone();
        } catch (LinkageError | RuntimeException ex) {
            org.junit.jupiter.api.Assumptions.abort(
                    "ItemStack unavailable without a Bukkit server: " + ex);
            return;
        }
        assertTrue(VillagerPurchaseService.canFitAllMaterials(List.of(), List.of()));
        assertTrue(
                VillagerPurchaseService.canFitAllMaterials(
                        java.util.Arrays.asList(null, null),
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 64),
                                new ItemStack(org.bukkit.Material.DIAMOND, 64))));
        assertFalse(
                VillagerPurchaseService.canFitAllMaterials(
                        java.util.Arrays.asList(null, null),
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 64),
                                new ItemStack(org.bukkit.Material.DIAMOND, 64),
                                new ItemStack(org.bukkit.Material.DIAMOND, 64))),
                "cumulative fit: a third full stack does not fit two empty slots");
        assertTrue(
                VillagerPurchaseService.canFitAllMaterials(
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 60)),
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 4))));
        assertFalse(
                VillagerPurchaseService.canFitAllMaterials(
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 60)),
                        List.of(new ItemStack(org.bukkit.Material.DIAMOND, 10))),
                "similar-stack room alone is insufficient");
        assertFalse(
                VillagerPurchaseService.canFitAllMaterials(List.of(), null),
                "a null item list never fits");
    }

}
