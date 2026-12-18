package dev.fugu.paper.claim;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.FuguCore;
import dev.fugu.core.migration.MigrationRunner;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Assertions;

/** Shared B-238 fake claim session + Core/journal fixture for {@code MailboxClaimRunner} tests. */
public final class FakeClaimTestSupport {
    private FakeClaimTestSupport() {}

    static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000f1");
    static final DeploymentId DEPLOYMENT = new DeploymentId("dep-runner-test");

    /** Fake plugin whose simple name carries the Core-internal owner fragment. */
    public static final class FuguCorePlugin {}

    public record FakeItem(String key, int amount, int maxStack, String claimAttemptId) {
        FakeItem(String key, int amount, int maxStack) {
            this(key, amount, maxStack, null);
        }

        FakeItem withAmount(int next) {
            return new FakeItem(key, next, maxStack, claimAttemptId);
        }

        FakeItem stamped(String attemptId) {
            return new FakeItem(key, amount, maxStack, attemptId);
        }
    }

    public static final class FakeSession implements MailboxClaimRunner.Session<FakeItem> {
        public final PlayerId playerId;
        public final FakeItem[] storage;
        public final List<PlayerdataNbtInspector.ClaimReceipt> receipts = new ArrayList<>();
        public final Map<String, String> operationByEntitlement = new HashMap<>();
        long claimGen;
        boolean active = true;
        long epoch;
        int activeChecksUntilDisconnect = -1;
        /** Invoked once when the active-check budget exhausts (test hook to mutate Core state mid-claim). */
        Runnable onDisconnect;
        private boolean disconnectHookFired;
        boolean failPlaceAfterPartial;
        int saveCalls;
        int placeCalls;

        public FakeSession(PlayerId playerId, FakeItem[] storage, long epoch) {
            this.playerId = playerId;
            this.storage = storage;
            this.epoch = epoch;
        }

        @Override
        public PlayerId playerId() {
            return playerId;
        }

        @Override
        public boolean isSessionActive() {
            if (activeChecksUntilDisconnect == 0) {
                if (onDisconnect != null && !disconnectHookFired) {
                    disconnectHookFired = true;
                    onDisconnect.run();
                }
                return false;
            }
            if (activeChecksUntilDisconnect > 0) {
                activeChecksUntilDisconnect--;
            }
            return active;
        }

        @Override
        public long connectionEpoch() {
            return epoch;
        }

        @Override
        public MailboxClaimRunner.LiveEvidence liveEvidence() {
            Set<String> receiptEntitlements = new LinkedHashSet<>();
            Set<String> receiptAttempts = new LinkedHashSet<>();
            for (var receipt : receipts) {
                receiptEntitlements.add(receipt.e());
                receiptAttempts.add(receipt.a());
            }
            Set<String> inventoryAttempts = new LinkedHashSet<>();
            for (FakeItem item : storage) {
                if (item != null && item.claimAttemptId() != null) {
                    inventoryAttempts.add(item.claimAttemptId());
                }
            }
            return new MailboxClaimRunner.LiveEvidence(receiptEntitlements, receiptAttempts, inventoryAttempts);
        }

        @Override
        public long claimSaveGen() {
            return claimGen;
        }

        @Override
        public Optional<List<FakeItem>> resolveGifts(String payloadJson, Consumer<String> errorSink) {
            var parsed = EntitlementItemPayload.parse(payloadJson);
            if (parsed.isEmpty()) {
                errorSink.accept("unparseable payload");
                return Optional.empty();
            }
            String material = parsed.get().materialKey();
            String key = material.contains(":") ? material.substring(material.indexOf(':') + 1) : material;
            List<FakeItem> gifts = new ArrayList<>();
            int remaining = parsed.get().count();
            while (remaining > 0) {
                int amount = Math.min(remaining, 64);
                gifts.add(new FakeItem(key, amount, 64));
                remaining -= amount;
            }
            return Optional.of(gifts);
        }

        @Override
        public boolean canFitAll(List<FakeItem> gifts) {
            return ClaimStorageFit.canFitAll(
                    storage, gifts,
                    slot -> slot == null || slot.amount() <= 0,
                    (a, b) -> a.key().equals(b.key()) && Objects.equals(a.claimAttemptId(), b.claimAttemptId()),
                    FakeItem::amount, FakeItem::maxStack);
        }

        @Override
        public FakeItem[] snapshotStorage() {
            return storage.clone();
        }

        @Override
        public Map<Integer, String> slotFingerprints(FakeItem[] snapshot) {
            Map<Integer, String> out = new LinkedHashMap<>();
            for (int i = 0; i < snapshot.length; i++) {
                out.put(i, CanonicalSlotFingerprint.fingerprintHex(tupleOf(i, snapshot[i])));
            }
            return out;
        }

        static CanonicalSlotFingerprint.SlotTuple tupleOf(int slot, FakeItem item) {
            if (item == null || item.amount() <= 0) {
                return CanonicalSlotFingerprint.SlotTuple.empty(slot);
            }
            String stamp = item.claimAttemptId() == null ? "" : item.claimAttemptId();
            return new CanonicalSlotFingerprint.SlotTuple(
                    slot, "minecraft:" + item.key(), item.amount(), stamp, "", "", "", "",
                    CanonicalSlotFingerprint.customPdcFingerprintSha256(
                            stamp.isEmpty() ? Map.of() : Map.of("fugu:claim_attempt_id", stamp)));
        }

        @Override
        public int totalItemCount(FakeItem[] snapshot) {
            int total = 0;
            for (FakeItem item : snapshot) {
                if (item != null) {
                    total += item.amount();
                }
            }
            return total;
        }

        @Override
        public int giftAmountTotal(List<FakeItem> gifts) {
            int total = 0;
            for (FakeItem gift : gifts) {
                total += gift.amount();
            }
            return total;
        }

        @Override
        public FakeItem[] simulatePlacement(FakeItem[] copy, List<FakeItem> gifts, String attemptId) {
            for (FakeItem original : gifts) {
                FakeItem gift = original.stamped(attemptId);
                int remaining = gift.amount();
                for (int i = 0; i < copy.length && remaining > 0; i++) {
                    FakeItem current = copy[i];
                    if (current != null && current.key().equals(gift.key())
                            && Objects.equals(current.claimAttemptId(), gift.claimAttemptId())
                            && current.amount() < current.maxStack()) {
                        int add = Math.min(remaining, current.maxStack() - current.amount());
                        copy[i] = current.withAmount(current.amount() + add);
                        remaining -= add;
                    }
                }
                for (int i = 0; i < copy.length && remaining > 0; i++) {
                    if (copy[i] == null) {
                        int amount = Math.min(remaining, gift.maxStack());
                        copy[i] = gift.withAmount(amount);
                        remaining -= amount;
                    }
                }
                if (remaining > 0) {
                    return null;
                }
            }
            return copy;
        }

        @Override
        public boolean placeItems(List<FakeItem> gifts, String attemptId) {
            placeCalls++;
            if (failPlaceAfterPartial) {
                for (int i = 0; i < storage.length; i++) {
                    if (storage[i] == null) {
                        storage[i] = gifts.get(0).stamped(attemptId);
                        break;
                    }
                }
                throw new IllegalStateException("simulated placement failure");
            }
            return simulatePlacement(storage, gifts, attemptId) != null;
        }

        @Override
        public void writeClaimReceipt(PlayerdataNbtInspector.ClaimReceipt receipt, long expectedSaveGen) {
            receipts.removeIf(existing -> existing.a().equals(receipt.a()));
            receipts.add(receipt);
            claimGen = expectedSaveGen;
        }

        @Override
        public boolean removeClaimReceipt(String attemptId, long pruneSaveGen) {
            boolean removed = receipts.removeIf(existing -> existing.a().equals(attemptId));
            claimGen = pruneSaveGen;
            return removed;
        }

        @Override
        public void saveData() {
            saveCalls++;
        }

        @Override
        public CompletableFuture<PlayerdataNbtInspector.Inspection> readAuthoritativeAsync() {
            Map<Integer, String> fingerprints = new LinkedHashMap<>();
            for (int i = 0; i < storage.length; i++) {
                var tuple = tupleOf(i, storage[i]);
                if (!tuple.isEmpty()) {
                    fingerprints.put(i, CanonicalSlotFingerprint.fingerprintHex(tuple));
                }
            }
            StringBuilder image = new StringBuilder("fake-dat|").append(claimGen).append('|');
            for (int i = 0; i < storage.length; i++) {
                FakeItem item = storage[i];
                image.append(i).append('=')
                        .append(item == null ? "-" : item.key() + ":" + item.amount() + ":" + item.claimAttemptId())
                        .append(';');
            }
            image.append(PlayerdataNbtInspector.encodeReceipts(receipts));
            String sha = Sha256.hexOfUtf8(image.toString());
            var inspection = new PlayerdataNbtInspector.Inspection(
                    PlayerdataNbtInspector.ReadStatus.READABLE,
                    UUID.fromString(playerId.value()),
                    sha,
                    claimGen,
                    0L,
                    fingerprints,
                    List.copyOf(receipts),
                    liveEvidence().inventoryAttemptIds(),
                    totalItemCount(storage),
                    Map.of());
            return CompletableFuture.completedFuture(inspection);
        }

        @Override
        public Optional<MailboxClaimRunner.EntitlementInfo> entitlementInfo(EntitlementId entitlementId) {
            String operationId = operationByEntitlement.get(entitlementId.value());
            return operationId == null
                    ? Optional.empty()
                    : Optional.of(new MailboxClaimRunner.EntitlementInfo(operationId));
        }
    }

    static MailboxClaimRunner.MainExecutor directMainExecutor() {
        return new MailboxClaimRunner.MainExecutor() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void executeOnMain(Runnable task) {
                task.run();
            }

            @Override
            public CompletableFuture<Void> afterNextTick() {
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    static long countOperations(FuguCore core) {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM operations")) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    public static final class Fixture implements AutoCloseable {
        public final FuguCore core;
        public final ControlContext ctx;
        public final ClaimReceiptJournal journal;
        public final PrincipalHandle corePrincipal;
        public final MailboxClaimOrchestrator mailbox;
        public final ExecutorService worker;
        public final long epoch;
        public final PlayerId playerId;

        private Fixture(
                FuguCore core, ControlContext ctx, ClaimReceiptJournal journal,
                PrincipalHandle corePrincipal, MailboxClaimOrchestrator mailbox,
                ExecutorService worker, long epoch, PlayerId playerId) {
            this.core = core;
            this.ctx = ctx;
            this.journal = journal;
            this.corePrincipal = corePrincipal;
            this.mailbox = mailbox;
            this.worker = worker;
            this.epoch = epoch;
            this.playerId = playerId;
        }

        public static Fixture open(Path tempDir, PlayerId player) throws Exception {
            FuguCore core = FuguCore.openInMemory();
            ControlPlaneService.AdoptResult adopted = core.controlPlane()
                    .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, 1L, true));
            Assertions.assertEquals(FuguErrorCode.OK, adopted.errorCode());
            Assertions.assertEquals(CoreLocalState.ACTIVE, adopted.localState());
            Path deployment = tempDir.resolve("deployment");
            Path dataFolder = deployment.resolve("data");
            var anchor = new ClaimProofAnchorStore(dataFolder.resolve("claim-proofs-anchor.json"));
            var ledger = new ExternalRestoreLedgerStore(tempDir.resolve("external").resolve("restore-ledger.jsonl"));
            var journal = new ClaimReceiptJournal(
                    dataFolder.resolve("claim-proofs.db"), anchor, ledger, dataFolder, deployment);
            core.setClaimProofJournalReader(journal);
            var verification = journal.verifyRestoreLedgerOnStartup(
                    DEPLOYMENT.value(), MigrationRunner.MAX_SCHEMA_VERSION, "0".repeat(64), countOperations(core));
            Assertions.assertTrue(verification.ok(), () -> "journal verify failed: " + verification.detailOrNull());
            PrincipalHandle principal = core.operationAuthorizationCore()
                    .registerPrincipalVerified(new FuguCorePlugin(), FuguCorePlugin.class);
            long epoch = core.controlRegistry().recordPlayerJoin(player.value());
            ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mailbox-claim-runner-test");
                thread.setDaemon(true);
                return thread;
            });
            return new Fixture(core, adopted.adoptedContext(), journal, principal,
                    new MailboxClaimOrchestrator(core.entitlements(), core.delivery()), worker, epoch, player);
        }

        public FakeSession session(FakeItem[] storage) {
            return new FakeSession(playerId, storage, epoch);
        }

        public MailboxClaimRunner.BatchOutcome claimBatch(FakeSession session) throws Exception {
            return runner().claimBatchAsync(session, msg -> {}).get(15, TimeUnit.SECONDS);
        }

        public MailboxClaimRunner<FakeItem> runner() {
            return new MailboxClaimRunner<>(
                    mailbox, core.delivery(), core.operationAuthorizationCore(), corePrincipal,
                    journal, ctx, directMainExecutor(), worker, null, Logger.getLogger("test"));
        }

        public EntitlementId grant(FakeSession session, String key, String payload) {
            OperationService.OperationResult reward = core.operations().executeReward(
                    new OperationService.RewardOperationRequest(
                            new dev.fugu.contracts.ids.IdempotencyKey(key),
                            session.playerId(),
                            Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId("fugu_coin"), 100L),
                            "item", payload, ctx));
            Assertions.assertEquals(FuguErrorCode.OK, reward.errorCode());
            EntitlementId entitlementId = new EntitlementId(reward.entitlementId().orElseThrow());
            session.operationByEntitlement.put(entitlementId.value(), reward.operationId().orElseThrow().value());
            return entitlementId;
        }

        EntitlementService.MailboxEntry entry(FakeSession session, EntitlementId entitlementId) {
            var result = core.entitlements().listMailbox(
                    new EntitlementService.MailboxRequest(session.playerId(), ctx));
            return result.entries().stream()
                    .filter(e -> e.entitlementId().equals(entitlementId))
                    .findFirst()
                    .orElseThrow();
        }

        @Override
        public void close() {
            worker.shutdownNow();
            journal.close();
            core.close();
        }
    }

    static MailboxClaimRunner.BatchOutcome claimBatchSync(
            MailboxClaimRunner<FakeItem> runner, FakeSession session) throws Exception {
        return runner.claimBatchAsync(session, msg -> {}).get(15, TimeUnit.SECONDS);
    }
}
