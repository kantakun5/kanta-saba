package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementDeliveryLookupRequest;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupResult;
import dev.fugu.api.entitlement.RewardKeyLookupRequest;
import dev.fugu.api.entitlement.RewardKeyLookupResult;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MilestoneServiceTest {

    @TempDir java.nio.file.Path tempDir;

    private static final UUID OWNER = UUID.fromString("33333333-3333-3333-3333-333333333333");

    static final class FakeCore {
        record Stored(String payload, String entitlementId, String operationId) {}

        final Map<String, Stored> byKey = new HashMap<>();
        final Map<String, EntitlementDeliveryLookupResult> deliveries = new HashMap<>();
        int executeCalls;
        int sequence;

        RewardKeyLookupResult lookup(RewardKeyLookupRequest request) {
            Stored stored = byKey.get(request.idempotencyKey().value());
            if (stored == null) {
                return RewardKeyLookupResult.absent("none");
            }
            return RewardKeyLookupResult.found(
                    stored.operationId(),
                    stored.entitlementId(),
                    "minion_reward",
                    stored.payload(),
                    EntitlementStatus.AVAILABLE);
        }

        OperationService.OperationResult execute(OperationService.RewardOperationRequest request) {
            executeCalls++;
            String key = request.idempotencyKey().value();
            Stored existing = byKey.get(key);
            if (existing != null) {
                return OperationService.OperationResult.ok(
                        new OperationId(existing.operationId()),
                        OperationStatus.COMMITTED,
                        existing.entitlementId(),
                        true);
            }
            sequence++;
            Stored stored =
                    new Stored(
                            request.entitlementPayloadJson(),
                            "ent-" + sequence,
                            "op-" + sequence);
            byKey.put(key, stored);
            return OperationService.OperationResult.ok(
                    new OperationId(stored.operationId()),
                    OperationStatus.COMMITTED,
                    stored.entitlementId(),
                    false);
        }

        EntitlementDeliveryLookupResult delivery(EntitlementDeliveryLookupRequest request) {
            return deliveries.getOrDefault(
                    request.entitlementId().value(),
                    new EntitlementDeliveryLookupResult(
                            OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                            OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE,
                            FuguErrorCode.OK,
                            EntitlementStatus.AVAILABLE,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
        }

        void markProven(String entitlementId, String operationId) {
            deliveries.put(
                    entitlementId,
                    new EntitlementDeliveryLookupResult(
                            OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                            OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN,
                            FuguErrorCode.OK,
                            EntitlementStatus.FULFILLED,
                            "claim-1",
                            operationId,
                            "b".repeat(64),
                            "c".repeat(64),
                            9L,
                            EntitlementDeliveryLookupResult.ProofStage.CORE_CONFIRMED,
                            null));
        }
    }

    static final class FakePorts implements MilestoneService.Ports {
        final FakeCore core = new FakeCore();
        int minLevel = 10;
        boolean online = true;
        boolean permission = true;
        boolean companion = true;
        MilestoneService.GeneratedItem generated;
        RestoreCoordinator.Gate gate;

        @Override
        public Logger logger() {
            return Logger.getLogger("test-milestone");
        }

        @Override
        public Executor executor() {
            return Runnable::run;
        }

        @Override
        public boolean featureEnabled() {
            return true;
        }

        @Override
        public boolean playerOnline(UUID owner) {
            return online;
        }

        @Override
        public boolean hasSellPermission(UUID owner) {
            return permission;
        }

        @Override
        public boolean companionVerified(UUID owner) {
            return companion;
        }

        @Override
        public Optional<LifeSkillService.LifeProfileSnapshot> profile(UUID owner) {
            EnumMap<LifeSkillService.LifeJobKey, Integer> levels = new EnumMap<>(LifeSkillService.LifeJobKey.class);
            EnumMap<LifeSkillService.LifeJobKey, Long> xp = new EnumMap<>(LifeSkillService.LifeJobKey.class);
            for (LifeSkillService.LifeJobKey job : LifeSkillService.LifeJobKey.values()) {
                levels.put(job, minLevel);
                xp.put(job, 0L);
            }
            return Optional.of(new LifeSkillService.LifeProfileSnapshot(owner, java.util.List.of(), levels, xp));
        }

        @Override
        public ControlContext controlContext() {
            return new ControlContext(new DeploymentId("dep-test"), 1L);
        }

        @Override
        public String currencyId() {
            return "fugu_coin";
        }

        @Override
        public RewardKeyLookupResult lookupRewardByKey(RewardKeyLookupRequest request) {
            return core.lookup(request);
        }

        @Override
        public OperationService.OperationResult executeReward(
                OperationService.RewardOperationRequest request) {
            return core.execute(request);
        }

        @Override
        public EntitlementDeliveryLookupResult lookupDelivery(EntitlementDeliveryLookupRequest request) {
            return core.delivery(request);
        }

        @Override
        public Optional<MilestoneService.GeneratedItem> generateItem(String typeId) {
            return Optional.ofNullable(generated);
        }

        @Override
        public RestoreCoordinator.Gate restoreGate() {
            return gate;
        }
    }

    private record Fixture(MilestoneService service, FakePorts ports, RestoreCoordinator coordinator) {}

    private Fixture newFixture(String name) {
        java.nio.file.Path dir = tempDir.resolve(name);
        RestoreCoordinator coordinator = new RestoreCoordinator(dir, dir.resolve("anchor/restore-anchor.jsonl"));
        coordinator.init();
        FakePorts ports = new FakePorts();
        ports.gate = coordinator.gate();
        byte[] bytes = "fake-item-bytes".getBytes(StandardCharsets.UTF_8);
        ports.generated = new MilestoneService.GeneratedItem(bytes, "miner", 1, 0L, 0L);
        MilestoneStore store = new MilestoneStore(dir.resolve("milestones"), coordinator.generationId());
        MilestoneService service = new MilestoneService(ports, store, coordinator.generationId());
        service.loadAll();
        return new Fixture(service, ports, coordinator);
    }

    @Test
    void issueHappyPathWritesPermanentKeyPayload() throws Exception {
        Fixture f = newFixture("happy");
        String notice = f.service().issue(OWNER, "Miner").get();
        assertTrue(notice.contains("郵便"), notice);
        assertEquals(1, f.ports().core.executeCalls);
        String key = MilestoneSupport.rewardKey(OWNER, 1);
        var stored = f.ports().core.byKey.get(key);
        assertTrue(stored != null);
        assertEquals("miner", MilestoneSupport.payloadField(stored.payload(), "minion_type"));
        assertEquals(
                Hashes.sha256Hex("fake-item-bytes".getBytes(StandardCharsets.UTF_8)),
                MilestoneSupport.payloadField(stored.payload(), "item_sha256"));
        var summary = f.service().summary(OWNER);
        assertEquals(1, summary.achievement());
        assertEquals(1, summary.awaitingCount());
        // Second issue while ISSUED: no new execute.
        String again = f.service().issue(OWNER, "Farmer").get();
        assertTrue(again.contains("郵便"), again);
        assertEquals(1, f.ports().core.executeCalls);
    }

    @Test
    void insufficientAchievementIssuesNothing() throws Exception {
        Fixture f = newFixture("low");
        f.ports().minLevel = 9;
        String notice = f.service().issue(OWNER, "Miner").get();
        assertTrue(notice.contains("ありません"), notice);
        assertEquals(0, f.ports().core.executeCalls);
    }

    @Test
    void pdcMismatchGenerationIssuesNothing() throws Exception {
        Fixture f = newFixture("pdc");
        f.ports().generated =
                new MilestoneService.GeneratedItem(
                        "fake-item-bytes".getBytes(StandardCharsets.UTF_8), "farmer", 1, 0L, 0L);
        String notice = f.service().issue(OWNER, "Miner").get();
        assertTrue(notice.contains("確認に失敗"), notice);
        assertEquals(0, f.ports().core.executeCalls);
    }

    @Test
    void foundIsAdoptedWithoutExecuteAndRebuiltAfterLocalLoss() throws Exception {
        Fixture first = newFixture("rebuild");
        first.service().issue(OWNER, "Lumberjack").get();
        // Lumberjack request with miner-generated fake is PDC-mismatched; use Miner-named generation:
        // (issue above used ports.generated type miner; request Miner instead for a clean seed.)
        assertEquals(0, first.ports().core.executeCalls); // lumber request rejected by PDC check.
        first.service().issue(OWNER, "Miner").get();
        assertEquals(1, first.ports().core.executeCalls);
        // Simulate lost local files: fresh store/service over the same fake Core.
        java.nio.file.Path dir2 = tempDir.resolve("rebuild2");
        MilestoneStore emptyStore = new MilestoneStore(dir2.resolve("milestones"), first.coordinator().generationId());
        MilestoneService rebuilt = new MilestoneService(first.ports(), emptyStore, first.coordinator().generationId());
        rebuilt.loadAll();
        assertTrue(rebuilt.refreshFromCore(OWNER));
        var summary = rebuilt.summary(OWNER);
        assertEquals(1, summary.awaitingCount());
        String notice = rebuilt.issue(OWNER, "Farmer").get();
        assertTrue(notice.contains("郵便"), notice);
        assertEquals(1, first.ports().core.executeCalls, "FOUND must be adopted, never re-executed");
    }

    @Test
    void fulfilledProvenConfirmsConsumption() throws Exception {
        Fixture f = newFixture("proven");
        f.service().issue(OWNER, "Miner").get();
        var stored = f.ports().core.byKey.get(MilestoneSupport.rewardKey(OWNER, 1));
        f.ports().core.markProven(stored.entitlementId(), stored.operationId());
        f.service().confirmDeliveredAsync(OWNER).get();
        var summary = f.service().summary(OWNER);
        assertEquals(1, summary.deliveredCount());
        assertEquals(0, summary.awaitingCount());
    }

    @Test
    void unclaimedDeliveryHoldsIssued() throws Exception {
        Fixture f = newFixture("unclaimed");
        f.service().issue(OWNER, "Miner").get();
        f.service().confirmDeliveredAsync(OWNER).get();
        var summary = f.service().summary(OWNER);
        assertEquals(0, summary.deliveredCount());
        assertEquals(1, summary.awaitingCount());
    }
}
