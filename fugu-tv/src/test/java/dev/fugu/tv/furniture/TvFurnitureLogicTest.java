package dev.fugu.tv.furniture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.TvPluginConfig;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvFurnitureLogicTest {

    @TempDir
    Path temp;

    @Test
    void tvItemsIdentityBasics() {
        assertFalse(TvItems.isAnyTvItem(null));
        assertFalse(TvItems.hasAnyTvItem(null));
        assertFalse(TvItems.hasAnyTvItem(new org.bukkit.inventory.ItemStack[] {null, null}));
        assertEquals("fugu_tv", TvItems.KEY_PLACE_ITEM.getNamespace());
        assertEquals("place_item", TvItems.KEY_PLACE_ITEM.getKey());
        assertEquals("placement_token", TvItems.KEY_PLACEMENT_TOKEN.getKey());
        assertEquals("equipment_tag", TvItems.KEY_EQUIPMENT_TAG.getKey());
        assertEquals("air", TvItems.fingerprint(null));
    }

    @Test
    void pendingBarrierConflictRollbackPromoteRelease() {
        PendingCellBarrier barrier = new PendingCellBarrier();
        UUID world = UUID.randomUUID();
        var a = TvSpatialLockIndex.CellKey.occupied(world, 1, 64, 1);
        var b = TvSpatialLockIndex.CellKey.occupied(world, 2, 64, 1);
        var c = TvSpatialLockIndex.CellKey.support(world, 1, 63, 1);
        assertTrue(barrier.tryRegister("op1", List.of(a, b)));
        assertFalse(barrier.tryRegister("op2", List.of(c, a)));
        assertFalse(barrier.isBlocked(c));
        assertTrue(barrier.isBlocked(a));
        assertEquals("op1", barrier.opFor(a));
        barrier.promote("op1");
        assertFalse(barrier.isBlocked(a));
        assertTrue(barrier.tryRegister("op3", List.of(a)));
        barrier.release("op3");
        assertFalse(barrier.isBlocked(a));
    }

    @Test
    void spatialIndexSupportRefCount() {
        TvSpatialLockIndex index = new TvSpatialLockIndex();
        UUID world = UUID.randomUUID();
        var occ1 = TvSpatialLockIndex.CellKey.occupied(world, 0, 64, 0);
        var occ2 = TvSpatialLockIndex.CellKey.occupied(world, 5, 64, 0);
        var sup = TvSpatialLockIndex.CellKey.support(world, 0, 63, 0);
        assertTrue(index.tryRegister("tv1", "op1", List.of(occ1), List.of(sup)));
        assertTrue(index.tryRegister("tv2", "op2", List.of(occ2), List.of(sup)));
        assertEquals(2, index.supportRefCount(sup));
        assertFalse(index.tryRegister("tv3", "op3", List.of(occ1), List.of()));
        index.unregister("tv1");
        assertFalse(index.isOccupied(occ1));
        assertTrue(index.isSupport(sup));
        assertEquals(1, index.supportRefCount(sup));
        index.unregister("tv2");
        assertFalse(index.isSupport(sup));
    }

    @Test
    void barrierPolicyTruthTable() {
        assertEquals(6, TvBarrierPolicy.BUNDLE_ACTIONS.size());
        assertTrue(TvBarrierPolicy.clickShouldCancel(true, false, false, false, false, false));
        assertTrue(TvBarrierPolicy.clickShouldCancel(false, true, true, false, false, false));
        assertFalse(TvBarrierPolicy.clickShouldCancel(false, true, false, false, false, false));
        assertTrue(TvBarrierPolicy.clickShouldCancel(false, false, false, true, false, false));
        assertTrue(TvBarrierPolicy.clickShouldCancel(false, false, true, false, true, false));
        assertTrue(TvBarrierPolicy.clickShouldCancel(false, false, true, false, false, true));
        assertFalse(TvBarrierPolicy.clickShouldCancel(false, false, true, false, false, false));
        assertTrue(TvBarrierPolicy.dragShouldCancel(false, false, true, false, true));
        assertFalse(TvBarrierPolicy.dragShouldCancel(false, false, true, false, false));
        assertTrue(TvBarrierPolicy.recipeBookShouldCancel(false, true));
        assertFalse(TvBarrierPolicy.recipeBookShouldCancel(false, false));
        assertTrue(TvBarrierPolicy.entityHandoffShouldCancel(false, false, true, false));
        assertTrue(TvBarrierPolicy.groundPickupShouldCancel(true, false));
        assertFalse(TvBarrierPolicy.groundPickupShouldCancel(true, true));
        assertTrue(TvBarrierPolicy.shelfInteractionShouldDeny(true, true, false));
        assertTrue(TvBarrierPolicy.shelfInteractionShouldDeny(true, false, true));
        assertFalse(TvBarrierPolicy.shelfInteractionShouldDeny(true, false, false));
        assertFalse(TvBarrierPolicy.shelfInteractionShouldDeny(false, true, true));
        assertTrue(TvBarrierPolicy.inputBlockShouldDeny("CAMPFIRE"));
        assertTrue(TvBarrierPolicy.inputBlockShouldDeny("DECORATED_POT"));
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("STONE"));
        // Input-block DENY is scoped to TV holders / fence-B players only.
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("CAMPFIRE", false, false));
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("DECORATED_POT", false, false));
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("CHISELED_BOOKSHELF", false, false));
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("JUKEBOX", false, false));
        assertTrue(TvBarrierPolicy.inputBlockShouldDeny("CAMPFIRE", true, false));
        assertTrue(TvBarrierPolicy.inputBlockShouldDeny("CAMPFIRE", false, true));
        assertFalse(TvBarrierPolicy.inputBlockShouldDeny("STONE", true, true));
    }

    private TvProtectionAuthSnapshot.RegionQuery provider(String name, int contract, boolean nonBlocking,
            int declaredMicros, boolean noIo, boolean blocked, boolean[] called, long sleepMs) {
        return new TvProtectionAuthSnapshot.RegionQuery() {
            @Override public String providerName() { return name; }
            @Override public String providerVersion() { return "1.0"; }
            @Override public String jarSha256() { return "abc123"; }
            @Override public int contractVersion() { return contract; }
            @Override public boolean nonBlockingContract() { return nonBlocking; }
            @Override public int maxDeclaredMainThreadMicros() { return declaredMicros; }
            @Override public boolean noIoNoLockNoNetworkDeclared() { return noIo; }
            @Override public long registrationGeneration() { return 3L; }
            @Override public boolean queryBlocked(UUID w, int x, int y, int z, UUID a) {
                if (called != null) {
                    called[0] = true;
                }
                if (sleepMs > 0) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return blocked;
            }
        };
    }

    @Test
    void protectionSnapshotContractAndDigest() {
        UUID world = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        TvPluginConfig cfg = TvPluginConfig.builder()
                .worldProtectionPolicies(Map.of("world",
                        new TvPluginConfig.WorldProtectionPolicy(List.of("GuardA"), false, "")))
                .build();
        boolean[] called = {false};
        var good = provider("GuardA", 1, true, 4000, true, false, called, 0);
        var ok = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor, List.of(good), Map.of(), 1000L);
        assertTrue(ok.allowed());
        assertTrue(called[0]);
        var ok2 = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor, List.of(good), Map.of(), 9999L);
        assertEquals(ok.snapshot().authDigest(), ok2.snapshot().authDigest());

        boolean[] called2 = {false};
        var badContract = provider("GuardA", 1, true, 6000, true, false, called2, 0);
        var denied = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(badContract), Map.of(), 1000L);
        assertEquals(TvProtectionAuthSnapshot.DenyReason.PROVIDER_CONTRACT, denied.reason());
        assertFalse(called2[0]);

        var blocked = provider("GuardA", 1, true, 1000, true, true, null, 0);
        var blockedResult = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(blocked), Map.of(), 1000L);
        assertEquals(TvProtectionAuthSnapshot.DenyReason.BLOCKED, blockedResult.reason());
        assertFalse(blockedResult.allowed());

        var unapproved = TvProtectionAuthSnapshot.capture(cfg, "other", world, 1, 64, 1, actor,
                List.of(good), Map.of(), 1000L);
        assertEquals(TvProtectionAuthSnapshot.DenyReason.WORLD_NOT_APPROVED, unapproved.reason());

        var slow = provider("GuardA", 1, true, 1000, true, false, null, 7);
        var slowResult = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(slow), Map.of(), 1000L);
        assertEquals(TvProtectionAuthSnapshot.DenyReason.ADAPTER_TIMEOUT, slowResult.reason());
    }

    // --- minimal NBT writer for .dat fixtures ---
    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeI32(ByteArrayOutputStream out, int v) {
        writeU16(out, (v >>> 16) & 0xffff);
        writeU16(out, v & 0xffff);
    }

    private static void writeNbtString(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeU16(out, b.length);
        out.write(b, 0, b.length);
    }

    private static void writeStringEntry(ByteArrayOutputStream out, String name, String value) {
        out.write(8);
        writeNbtString(out, name);
        writeNbtString(out, value);
    }

    private static byte[] buildDat(String marker, int tokenEntries, String token) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(10);
        writeNbtString(out, "");
        // BukkitValues compound
        out.write(10);
        writeNbtString(out, "BukkitValues");
        if (marker != null) {
            writeStringEntry(out, TvPlayerdataSaveVerifier.MARKER_KEY, marker);
        }
        out.write(0);
        // inventory list of compounds each with placement_token
        out.write(9);
        writeNbtString(out, "Inventory");
        out.write(10);
        writeI32(out, tokenEntries);
        for (int i = 0; i < tokenEntries; i++) {
            // List<Compound> element payload: entries directly, TAG_End terminator.
            writeStringEntry(out, "fugu_tv:placement_token", token);
            out.write(0);
        }
        out.write(0);
        return out.toByteArray();
    }

    private static Path writeGzippedDat(Path dir, String name, byte[] nbt) throws Exception {
        Path file = dir.resolve(name);
        try (var g = new GZIPOutputStream(Files.newOutputStream(file))) {
            g.write(nbt);
        }
        return file;
    }

    @Test
    void playerdataMarkerAndCriteria() throws Exception {
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        String token = "token-0";
        String marker = TvPlayerdataSaveVerifier.formatMarker("op-1", token, 1, 1, "nonce-1");
        byte[] beforeNbt = buildDat(null, 1, token);
        Path before = writeGzippedDat(temp, "before.dat", beforeNbt);
        var beforeSnap = verifier.readDat(before, token);
        assertTrue(beforeSnap.readable(), beforeSnap.error());
        assertEquals(1, beforeSnap.targetTokenCount());
        assertEquals(null, beforeSnap.markerValue());
        assertEquals(TvPlayerdataSaveVerifier.MarkerState.INITIAL_ABSENT,
                verifier.evaluateBefore(beforeSnap, null, false));

        byte[] afterNbt = buildDat(marker, 0, token);
        Path after = writeGzippedDat(temp, "after.dat", afterNbt);
        var afterSnap = verifier.readDat(after, token);
        assertTrue(afterSnap.readable(), afterSnap.error());
        assertEquals(marker, afterSnap.markerValue());
        assertEquals(0, afterSnap.targetTokenCount());
        var evidence = verifier.verifyAfter(UUID.randomUUID(), "op-1", token, 1, 1, "nonce-1", 3,
                beforeSnap, afterSnap, TvPlayerdataSaveVerifier.MarkerState.INITIAL_ABSENT);
        assertTrue(evidence.verified());

        // Known match: before marker equals latest confirmed marker.
        byte[] knownNbt = buildDat(marker, 1, token);
        Path known = writeGzippedDat(temp, "known.dat", knownNbt);
        var knownSnap = verifier.readDat(known, token);
        assertEquals(TvPlayerdataSaveVerifier.MarkerState.KNOWN_MATCH,
                verifier.evaluateBefore(knownSnap, marker, true));
        assertEquals(TvPlayerdataSaveVerifier.MarkerState.UNKNOWN_OR_MISMATCH,
                verifier.evaluateBefore(knownSnap, "other", true));

        assertTrue(TvPlayerdataSaveVerifier.criterionA(Set.of()));
        assertFalse(TvPlayerdataSaveVerifier.criterionA(Set.of("token-0")));
        assertTrue(TvPlayerdataSaveVerifier.criterionB(marker, marker, false));
        assertFalse(TvPlayerdataSaveVerifier.criterionB(marker, "stale", false));
        assertTrue(TvPlayerdataSaveVerifier.criterionB(marker, "stale", true));
        assertTrue(TvPlayerdataSaveVerifier.criterionC(false));
        assertFalse(TvPlayerdataGameHelperC());
    }

    private static boolean TvPlayerdataGameHelperC() {
        return TvPlayerdataSaveVerifier.criterionC(true);
    }

    @Test
    void protectionFreshnessAndDigestMatch() {
        UUID world = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        TvPluginConfig cfg = TvPluginConfig.builder()
                .worldProtectionPolicies(Map.of("world",
                        new TvPluginConfig.WorldProtectionPolicy(List.of(), true, "flat verified")))
                .build();
        var captured = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(), Map.of(), 1_000L);
        assertTrue(captured.allowed());
        var snap = captured.snapshot();
        assertTrue(snap.isFresh(1_000L));
        assertTrue(snap.isFresh(6_000L));
        assertFalse(snap.isFresh(6_001L));
        assertFalse(snap.isFresh(999L));
        var recaptured = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(), Map.of(), 5_000L);
        assertTrue(snap.digestMatches(recaptured.snapshot()));
        var moved = TvProtectionAuthSnapshot.capture(cfg, "world", world, 2, 64, 1, actor,
                List.of(), Map.of(), 5_000L);
        assertFalse(snap.digestMatches(moved.snapshot()));
    }

    @Test
    void datTypeMismatchedTokenFailsAndBeforeMarkerExact() throws Exception {
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        // Build a .dat whose placement_token entry is an INT (type 3), not a string.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(10);
        writeNbtString(out, "");
        out.write(10);
        writeNbtString(out, "BukkitValues");
        out.write(0);
        out.write(9);
        writeNbtString(out, "Inventory");
        out.write(10);
        writeI32(out, 1);
        out.write(3);
        writeNbtString(out, "fugu_tv:placement_token");
        writeI32(out, 42);
        out.write(0);
        out.write(0);
        Path bad = writeGzippedDat(temp, "badtype.dat", out.toByteArray());
        var snap = verifier.readDat(bad, "token-0");
        assertFalse(snap.readable(), "type-mismatched placement_token must fail immediately");

        // beforeMarkerValue must be the OLD marker read from the before snapshot.
        String token = "token-9";
        String oldMarker = TvPlayerdataSaveVerifier.formatMarker("op-old", token, 1, 3, "nonce-old");
        Path before = writeGzippedDat(temp, "before2.dat", buildDat(oldMarker, 1, token));
        Path after = writeGzippedDat(temp, "after2.dat",
                buildDat(TvPlayerdataSaveVerifier.formatMarker("op-new", token, 1, 4, "nonce-new"), 0, token));
        var beforeSnap = verifier.readDat(before, token);
        var afterSnap = verifier.readDat(after, token);
        var evidence = verifier.verifyAfter(UUID.randomUUID(), "op-new", token, 1, 4, "nonce-new", 0,
                beforeSnap, afterSnap, TvPlayerdataSaveVerifier.MarkerState.KNOWN_MATCH);
        assertTrue(evidence.verified());
        assertEquals(oldMarker, evidence.beforeMarkerValue());
    }

    @Test
    void activeInstallationRegistryLifecycle() {
        TvFurnitureManager manager = new TvFurnitureManager(null, new TvItems(), new TvSpatialLockIndex(),
                new PendingCellBarrier(), () -> null, null, null, null, new dev.fugu.tv.config.DispatchGate("boot-1"),
                () -> dev.fugu.tv.config.StartupRecoveryPhase.READY_NORMAL, () -> null, "boot-1", null);
        UUID world = UUID.randomUUID();
        var entry = new TvFurnitureManager.ActiveTv("tv-1", "owner-1", world,
                new dev.fugu.tv.core.furniture.TvFurnitureGeometry.BlockPos(0, 64, 0),
                dev.fugu.tv.core.furniture.TvSizeType.SMALL_1X1, dev.fugu.tv.core.furniture.TvMountType.STAND,
                dev.fugu.tv.core.furniture.TvFacing.SOUTH, 1L, "tok-1", "ACTIVE");
        manager.setActiveInstallations(List.of(entry));
        assertEquals(1, manager.activeInstallations().size());
        manager.markActiveInstallationState("tv-1", "REMOVING");
        assertEquals("REMOVING", manager.activeInstallations().get(0).state());
        var replacement = new TvFurnitureManager.ActiveTv("tv-1", "owner-1", world,
                new dev.fugu.tv.core.furniture.TvFurnitureGeometry.BlockPos(0, 64, 0),
                dev.fugu.tv.core.furniture.TvSizeType.SMALL_1X1, dev.fugu.tv.core.furniture.TvMountType.STAND,
                dev.fugu.tv.core.furniture.TvFacing.SOUTH, 1L, "tok-1", "ISOLATED");
        manager.upsertActiveInstallation(replacement);
        assertEquals(1, manager.activeInstallations().size());
        assertEquals("ISOLATED", manager.activeInstallations().get(0).state());
        manager.removeActiveInstallation("tv-1");
        assertEquals(0, manager.activeInstallations().size());
        // Console no-return admin remove is physically sealed: refused without any DB access.
        assertFalse(manager.tryAdminRemoveByConsole("tv-1", true));
    }

    @Test
    void originBlockCaptureDigestMatchesFinalReauthWhenClickedDiffers() {
        UUID world = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        TvPluginConfig cfg = TvPluginConfig.builder()
                .worldProtectionPolicies(Map.of("world",
                        new TvPluginConfig.WorldProtectionPolicy(List.of(), true, "flat verified")))
                .build();
        // Clicked block (1,64,1), face UP => origin block (1,65,1).
        var initialAtOrigin = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 65, 1, actor,
                List.of(), Map.of(), 1_000L);
        var initialAtClicked = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 64, 1, actor,
                List.of(), Map.of(), 1_000L);
        assertTrue(initialAtOrigin.allowed());
        assertTrue(initialAtClicked.allowed());
        // Final re-authorization captures the origin block again (fresh timestamp).
        var finalFresh = TvProtectionAuthSnapshot.capture(cfg, "world", world, 1, 65, 1, actor,
                List.of(), Map.of(), 2_000L);
        assertTrue(finalFresh.allowed());
        // Origin-based initial capture digest-matches the final capture...
        assertTrue(initialAtOrigin.snapshot().digestMatches(finalFresh.snapshot()));
        // ...while a clicked-block capture would fail that final check.
        assertFalse(initialAtClicked.snapshot().digestMatches(finalFresh.snapshot()));
    }

    @Test
    void markerNonStringValueIsUnreadable() throws Exception {
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        // BukkitValues marker entry stored as INT (type 3), not a string: present but
        // non-string must be unreadable, never a silent absent-marker null.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(10);
        writeNbtString(out, "");
        out.write(10);
        writeNbtString(out, "BukkitValues");
        out.write(3);
        writeNbtString(out, TvPlayerdataSaveVerifier.MARKER_KEY);
        writeI32(out, 42);
        out.write(0);
        out.write(0);
        Path bad = writeGzippedDat(temp, "badmarker.dat", out.toByteArray());
        var snap = verifier.readDat(bad, "token-0");
        assertFalse(snap.readable(), "non-string marker value must fail (unreadable)");
        assertEquals(null, snap.markerValue());
    }

    @Test
    void bukkitValuesNonMapValueIsUnreadable() throws Exception {
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        // Root holds a BukkitValues key, but its value is a STRING (type 8), not a
        // compound: present-but-non-Map must be unreadable (exception path), never
        // a silent absent-marker null that could take the INITIAL_ABSENT path.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(10);
        writeNbtString(out, "");
        writeStringEntry(out, "BukkitValues", "not-a-compound");
        out.write(0);
        Path bad = writeGzippedDat(temp, "badbukkitvalues.dat", out.toByteArray());
        var snap = verifier.readDat(bad, "token-0");
        assertFalse(snap.readable(), "non-Map BukkitValues must fail (unreadable)");
        assertEquals(TvPlayerdataSaveVerifier.MarkerState.UNKNOWN_OR_MISMATCH,
                verifier.evaluateBefore(snap, null, false));
    }

    @Test
    void gateActiveOpRegisteredAtLiveStartAndRemovedAtClear() throws Exception {
        var gate = new dev.fugu.tv.config.DispatchGate("boot-gate-test");
        TvFurnitureManager manager = new TvFurnitureManager(null, new TvItems(), new TvSpatialLockIndex(),
                new PendingCellBarrier(), () -> null, null, null, null, gate,
                () -> dev.fugu.tv.config.StartupRecoveryPhase.READY_NORMAL, () -> null, "boot-gate-test", null);
        UUID actor = UUID.randomUUID();
        var registerLive = TvFurnitureManager.class.getDeclaredMethod("registerLive", UUID.class, String.class);
        registerLive.setAccessible(true);
        var clearLive = TvFurnitureManager.class.getDeclaredMethod("clearLive", UUID.class, String.class);
        clearLive.setAccessible(true);
        assertEquals(0, gate.activeOpsRemaining());
        registerLive.invoke(manager, actor, "op-gate-1");
        assertEquals(1, gate.activeOpsRemaining());
        assertTrue(manager.isFenceB(actor));
        clearLive.invoke(manager, actor, "op-gate-1");
        assertEquals(0, gate.activeOpsRemaining());
        assertFalse(manager.isFenceB(actor));
        // Console (null actor) registration is still tracked and released.
        registerLive.invoke(manager, null, "op-gate-2");
        assertEquals(1, gate.activeOpsRemaining());
        clearLive.invoke(manager, null, "op-gate-2");
        assertEquals(0, gate.activeOpsRemaining());
    }

    @Test
    void b238TvGeneralSignature() {
        String token = "123e4567-e89b-12d3-a456-426614174000";
        // All three B-238 TV stable keys with their matching SKUs pass.
        assertTrue(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1, token, token));
        assertTrue(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_wide_3x2", "fugu_tv:tv_wide_3x2", (byte) 1, token, token));
        assertTrue(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_theater_4x3", "fugu_tv:tv_theater_4x3", (byte) 1, token, token));
        // Unknown stable key.
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_unknown", "fugu_tv:tv_small_1x1", (byte) 1, token, token));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                null, "fugu_tv:tv_small_1x1", (byte) 1, token, token));
        // SKU inconsistent with the stable key.
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_wide_3x2", (byte) 1, token, token));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", null, (byte) 1, token, token));
        // place_item must be BYTE 1.
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 0, token, token));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", null, token, token));
        // Token must equal the expected token, be non-empty and parse as UUID.
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1,
                UUID.randomUUID().toString(), token));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1, "", ""));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1, null, token));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1, token, null));
        assertFalse(TvFurnitureManager.matchesB238TvGeneralSignature(
                "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", (byte) 1, "not-a-uuid", "not-a-uuid"));
    }

    @Test
    void sourcePdcFourTuple() {
        assertTrue(TvFurnitureManager.matchesSourcePdcValues("tv1", 2, "tok", "boot1", "tv1", 2L, "tok", "boot1"));
        assertFalse(TvFurnitureManager.matchesSourcePdcValues("tv1", 2, "tok", "boot1", "tv1", 2L, "tok", "boot-old"));
        assertFalse(TvFurnitureManager.matchesSourcePdcValues("tv1", 2, "tok", "boot1", "tv1", 3L, "tok", "boot1"));
        assertFalse(TvFurnitureManager.matchesSourcePdcValues("tv1", 2, "tok", "boot1", null, null, null, null));
    }
}
