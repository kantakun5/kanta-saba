package dev.fugu.qol.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChunkLoaderCommandTest {

    @TempDir Path tempDir;

    private QolDatabase db;
    private FuelChunkLoaderService service;
    private final UUID owner = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private final UUID other = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("qol-loader-cmd.db"));
        db.open();
        service =
                new FuelChunkLoaderService(
                        db, QolConfig.defaults(), new dev.fugu.qol.ChunkActivationGuard(), null);
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    // ---- pure claim gate ----

    @Test
    void claimGateRejectsOtherPlayersClaim() {
        assertEquals(
                ChunkLoaderCommand.ClaimVerdict.NOT_OWNER,
                ChunkLoaderCommand.evaluateClaim(owner, other, "PENDING_CLAIM", false));
        // Even an OP executor cannot proxy-claim: owner equality is the only pass.
        assertEquals(
                ChunkLoaderCommand.ClaimVerdict.NOT_OWNER,
                ChunkLoaderCommand.evaluateClaim(owner, UUID.randomUUID(), "PENDING_CLAIM", false));
    }

    @Test
    void claimGateRejectsFullInventory() {
        assertEquals(
                ChunkLoaderCommand.ClaimVerdict.INVENTORY_FULL,
                ChunkLoaderCommand.evaluateClaim(owner, owner, "PENDING_CLAIM", true));
    }

    @Test
    void claimGateRejectsNonReadyStatuses() {
        for (String status : new String[] {"LOCKED_PENDING_WORLD_SAVE", "CLAIMING", "CLAIMED", "REVIEW_REQUIRED", "VOIDED_MANUAL"}) {
            assertEquals(
                    ChunkLoaderCommand.ClaimVerdict.NOT_READY,
                    ChunkLoaderCommand.evaluateClaim(owner, owner, status, false),
                    status);
        }
    }

    @Test
    void claimGateAcceptsOwnerReadyWithSpace() {
        assertEquals(
                ChunkLoaderCommand.ClaimVerdict.OK,
                ChunkLoaderCommand.evaluateClaim(owner, owner, "PENDING_CLAIM", false));
    }

    @Test
    void claimIdMustBeUuid() {
        assertTrue(ChunkLoaderCommand.parseClaimId(UUID.randomUUID().toString()).isPresent());
        assertTrue(ChunkLoaderCommand.parseClaimId("not-a-uuid").isEmpty());
        assertTrue(ChunkLoaderCommand.parseClaimId("").isEmpty());
        assertTrue(ChunkLoaderCommand.parseClaimId(null).isEmpty());
    }

    // ---- command-level gates (service untouched on rejection paths) ----

    @Test
    void claimCommandRejectsFullInventoryBeforeService() {
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        fake.firstEmpty = -1;
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(null, null, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"claim", UUID.randomUUID().toString()});
        assertTrue(fake.joined().contains("インベントリが満杯"), fake.joined());
    }

    @Test
    void claimCommandRejectsMalformedClaimId() {
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(null, null, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"claim", "bogus"});
        assertTrue(fake.joined().contains("claim_id"), fake.joined());
    }

    @Test
    void resolveRejectsNonOp() {
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(
                fake.asPlayer(),
                null,
                "chunkloader",
                new String[] {"resolve", UUID.randomUUID().toString(), "approve"});
        assertTrue(fake.joined().contains("OP またはコンソール"), fake.joined());
    }

    @Test
    void claimOfOthersClaimFailsAtReservation() throws Exception {
        // Seed a real PENDING_CLAIM return owned by `owner` through the service break flow.
        String loaderId = UUID.randomUUID().toString();
        String claimId = UUID.randomUUID().toString();
        long now = 100_000L;
        var place =
                service.reservePlace(
                                loaderId, owner, "sess", UUID.fromString("00000000-0000-0000-0000-0000000000aa"),
                                "world", 0, 320, 16, 64, 16, now)
                        .get();
        assertTrue(place.reserved());
        assertTrue(service.confirmPlaceApplied(loaderId, place.opId(), 1L, now).get());
        assertTrue(service.verifyPlaceDatAndCommit(loaderId, place.opId(), now).get());
        var brk = service.reserveBreak(loaderId, owner, false, claimId, now).get();
        assertTrue(brk.reserved());
        var snapshot = service.getLoader(loaderId).get();
        assertTrue(
                service.applyBreakSavePoint1(
                                loaderId,
                                brk.opId(),
                                claimId,
                                snapshot.status(),
                                snapshot.runtimeGen(),
                                snapshot.checkpointSeq(),
                                123L,
                                now)
                        .get());
        assertTrue(
                service.stageAUnlock(
                                loaderId,
                                new FuelChunkLoaderService.StageAObservation(true, false, true, null, null),
                                now)
                        .get());

        var fake = new FakeSenders.FakePlayer(other, false, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"claim", claimId});
        assertTrue(fake.awaitMessage("他のプレイヤー", 5_000L), fake.joined());

        // The owner's return must still be claimable afterwards.
        var ret = service.getReturn(claimId).get();
        assertEquals("PENDING_CLAIM", ret.status());
    }

    @Test
    void resolveAndClaimHiddenForNonOpInTabCompletion() {
        var player = new FakeSenders.FakePlayer(owner, false, Set.of()).asPlayer();
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(null, null, null);
        var root = cmd.onTabComplete(player, null, "chunkloader", new String[] {""});
        assertTrue(root.contains("claim"), root.toString());
        assertFalse(root.contains("resolve"), root.toString());
        assertFalse(root.contains("give"), root.toString());
        var op = new FakeSenders.FakePlayer(owner, true, Set.of()).asPlayer();
        assertTrue(cmd.onTabComplete(op, null, "chunkloader", new String[] {""}).contains("resolve"));
        assertTrue(cmd.onTabComplete(op, null, "chunkloader", new String[] {""}).contains("give"));
        var amounts = cmd.onTabComplete(op, null, "chunkloader", new String[] {"give", "Somebody", ""});
        assertTrue(amounts.contains("1") && amounts.contains("64"), amounts.toString());
    }

    // ---- give ----

    @Test
    void giveAmountParsing() {
        assertEquals(java.util.Optional.of(1), ChunkLoaderCommand.parseGiveAmount(null));
        assertEquals(java.util.Optional.of(1), ChunkLoaderCommand.parseGiveAmount(""));
        assertEquals(java.util.Optional.of(4), ChunkLoaderCommand.parseGiveAmount("4"));
        assertEquals(java.util.Optional.of(64), ChunkLoaderCommand.parseGiveAmount("64"));
        assertTrue(ChunkLoaderCommand.parseGiveAmount("0").isEmpty());
        assertTrue(ChunkLoaderCommand.parseGiveAmount("65").isEmpty());
        assertTrue(ChunkLoaderCommand.parseGiveAmount("-1").isEmpty());
        assertTrue(ChunkLoaderCommand.parseGiveAmount("many").isEmpty());
    }

    @Test
    void giveRejectsNonOpBeforeAnyLookup() {
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"give", "Anyone", "1"});
        assertTrue(fake.joined().contains("OP またはコンソール"), fake.joined());
    }

    @Test
    void giveRejectsBadAmountForOp() {
        var fake = new FakeSenders.FakePlayer(owner, true, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"give", "Anyone", "999"});
        assertTrue(fake.joined().contains("1〜64"), fake.joined());
    }

    // ---- claim .dat verification failure rolls back ----

    private String seedClaimableReturn(UUID claimOwner, String loaderId, String claimId) throws Exception {
        long now = 100_000L;
        var place = service.reservePlace(loaderId, claimOwner, "sess",
                        UUID.fromString("00000000-0000-0000-0000-0000000000aa"), "world", 0, 320, 16, 64, 16, now)
                .get();
        assertTrue(place.reserved());
        assertTrue(service.confirmPlaceApplied(loaderId, place.opId(), 1L, now).get());
        assertTrue(service.verifyPlaceDatAndCommit(loaderId, place.opId(), now).get());
        var brk = service.reserveBreak(loaderId, claimOwner, false, claimId, now).get();
        assertTrue(brk.reserved());
        var snapshot = service.getLoader(loaderId).get();
        assertTrue(service.applyBreakSavePoint1(loaderId, brk.opId(), claimId, snapshot.status(),
                        snapshot.runtimeGen(), snapshot.checkpointSeq(), 123L, now)
                .get());
        assertTrue(service.stageAUnlock(loaderId,
                        new FuelChunkLoaderService.StageAObservation(true, false, true, null, null), now)
                .get());
        return claimId;
    }

    @Test
    void claimWithoutDatVerificationRollsBackToPendingClaim() throws Exception {
        String claimId = seedClaimableReturn(owner, "claim-datfail", UUID.randomUUID().toString());
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        // Legacy constructor (no datVerifier port): verification can never pass -> fail closed.
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"claim", claimId});
        assertTrue(fake.awaitMessage("検証に失敗", 5_000L), fake.joined());
        var ret = service.getReturn(claimId).get();
        assertEquals("PENDING_CLAIM", ret.status(), "grant rolled back before CLAIMED confirmation");
        assertEquals(3L, ret.claimGen(), "rollback advances gen so stale attempts die");
    }

    @Test
    void resolveApprovePhysicalGateRequiresCheckedAbsence() {
        // P2-2: unchecked chunk is UNKNOWN — never treated as physicalPresent=false.
        assertFalse(ChunkLoaderCommand.evaluateResolveApprovePhysical(false, false));
        assertFalse(ChunkLoaderCommand.evaluateResolveApprovePhysical(false, true));
        assertFalse(ChunkLoaderCommand.evaluateResolveApprovePhysical(true, true));
        assertTrue(ChunkLoaderCommand.evaluateResolveApprovePhysical(true, false));
    }

    @Test
    void sharedRegistryWiringReusesOneInstanceAcrossServiceCommandListener() throws Exception {
        var shared = new dev.fugu.qol.recovery.ApplyStartedRegistry();
        var sharedService = new FuelChunkLoaderService(
                db, QolConfig::defaults, new dev.fugu.qol.ChunkActivationGuard(), null,
                Runnable::run, shared);
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(sharedService, db, null, null, shared);
        assertTrue(sharedService.applyStartedRegistry() == shared);
        assertTrue(cmd.applyStartedRegistry() == shared);
        // Legacy constructors fall back to the service's registry instead of a private copy.
        assertTrue(new ChunkLoaderCommand(sharedService, db, null).applyStartedRegistry() == shared);
        var listener = new dev.fugu.qol.feature.loader.FuelChunkLoaderListener(
                null, sharedService, null, null, QolConfig::defaults, () -> true, () -> false, null,
                Runnable::run, () -> 0, shared);
        assertTrue(listener.applyStartedRegistry() == shared);
    }

    @Test
    void claimFailureKeepsApplyStartedMark() throws Exception {
        var registry = new dev.fugu.qol.recovery.ApplyStartedRegistry();
        String claimId = seedClaimableReturn(owner, "claim-markfail", UUID.randomUUID().toString());
        var fake = new FakeSenders.FakePlayer(owner, false, Set.of());
        // Explicit shared registry + no dat verifier: the grant attempt marks the claim op,
        // verification fails (item/dat unavailable in tests) and the mark must remain.
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null, null, registry);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"claim", claimId});
        assertTrue(fake.awaitMessage("検証に失敗", 5_000L), fake.joined());
        String claimOpId = awaitClaimOpId();
        assertNotNull(claimOpId, "claim op row exists");
        assertTrue(registry.hasApplyStarted(claimOpId),
                "failed claim confirmation must not clear the apply-started mark: " + claimOpId);
        assertEquals("PENDING_CLAIM", service.getReturn(claimId).get().status());
    }

    private String awaitClaimOpId() throws Exception {
        return db.call(conn -> {
                    try (var ps = conn.prepareStatement(
                                    "SELECT op_id FROM qol_ops WHERE op_type = 'LOADER_CLAIM' ORDER BY created_ms DESC LIMIT 1");
                            var rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                })
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    void resolveApproveWithoutPhysicalCheckIsRejectedAsUnknown() throws Exception {
        long now = 100_000L;
        String loaderId = "resolve-approve-cmd";
        String claimId = UUID.randomUUID().toString();
        var place = service.reservePlace(loaderId, owner, "sess",
                        UUID.fromString("00000000-0000-0000-0000-0000000000aa"), "world", 0, 320, 16, 64, 16, now)
                .get();
        assertTrue(place.reserved());
        assertTrue(service.confirmPlaceApplied(loaderId, place.opId(), 1L, now).get());
        assertTrue(service.verifyPlaceDatAndCommit(loaderId, place.opId(), now).get());
        var brk = service.reserveBreak(loaderId, owner, false, claimId, now).get();
        assertTrue(brk.reserved());
        var snapshot = service.getLoader(loaderId).get();
        assertTrue(service.applyBreakSavePoint1(loaderId, brk.opId(), claimId, snapshot.status(),
                        snapshot.runtimeGen(), snapshot.checkpointSeq(), 123L, now)
                .get());
        // Lodestone remnant: Stage A unlock fails -> REVIEW_REQUIRED pair.
        assertFalse(service.stageAUnlock(loaderId,
                        new FuelChunkLoaderService.StageAObservation(true, true, true, null, null), now)
                .get());

        var fake = new FakeSenders.FakePlayer(owner, true, Set.of());
        ChunkLoaderCommand cmd = new ChunkLoaderCommand(service, db, null);
        cmd.onCommand(fake.asPlayer(), null, "chunkloader", new String[] {"resolve", claimId, "approve"});
        // No Bukkit world/chunk can be checked in unit tests: physicallyChecked=false must be
        // rejected as UNKNOWN (P2-2), never recorded as physicalPresent=false + approved.
        assertTrue(fake.awaitMessage("チャンク未ロード", 5_000L), fake.joined());
        assertEquals("REVIEW_REQUIRED", service.getLoader(loaderId).get().status());
        assertEquals("REVIEW_REQUIRED", service.getReturn(claimId).get().status());
    }
}
