package dev.fugu.core.operation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * P2 regressions for {@link CoreOperationControlRegistry}: (1) no ABBA lock order between the
 * principal maps — one {@code principalLock} guards every composite register/revoke, so a
 * concurrent register/revoke stress must complete (deadlock = timeout failure) and leave both
 * maps consistent; (2) expired entries are swept from the operation-token / reservation /
 * claim-proof-seal stores on issue/reserve/consume paths, while in-TTL consumed entries (the
 * replay-prevention window) are always retained.
 */
class CoreOperationControlRegistryP2RegressionTest {

    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000a2");
    private static final EntitlementId ENTITLEMENT = new EntitlementId("ent-p2-test");

    /** Fake plugin whose simple name carries the owner fragment (no Bukkit {@code getName}). */
    public static final class P2StressPlugin {}

    // -----------------------------------------------------------------------------------------
    // 1. ABBA lock order
    // -----------------------------------------------------------------------------------------

    @Test
    void principalRegisterRevokeStressCompletesWithoutDeadlockAndStaysConsistent() throws Exception {
        var registry = new CoreOperationControlRegistry();
        int threads = 8;
        int cyclesPerThread = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    for (int cycle = 0; cycle < cyclesPerThread; cycle++) {
                        var plugin = new P2StressPlugin();
                        var handle = registry.registerPrincipalVerified(plugin, P2StressPlugin.class);
                        assertTrue(registry.isPrincipalValid(handle));
                        assertTrue(registry.hasRegisteredPrincipalOwner("P2Stress"));
                        // Alternate the revoke entry point so both lock paths race each other;
                        // whichever loses must still see a fully consistent pair of maps.
                        if ((cycle & 1) == 0) {
                            registry.revokePrincipal(handle);
                        } else {
                            registry.revokePrincipalByInstance(plugin);
                        }
                        assertFalse(registry.isPrincipalValid(handle));
                        // Both maps were cleaned: the same instance can register again.
                        var handle2 = registry.registerPrincipalVerified(plugin, P2StressPlugin.class);
                        assertTrue(registry.isPrincipalValid(handle2));
                        if ((cycle & 1) == 0) {
                            registry.revokePrincipalByInstance(plugin);
                        } else {
                            registry.revokePrincipal(handle2);
                        }
                        assertFalse(registry.isPrincipalValid(handle2));
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                // A deadlock (ABBA) surfaces here as a timeout instead of silent completion.
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertFalse(registry.hasRegisteredPrincipalOwner("P2Stress"));
    }

    @Test
    void revokePathsCleanBothPrincipalMapsSoSameInstanceCanReregister() {
        var registry = new CoreOperationControlRegistry();
        var plugin = new P2StressPlugin();

        var first = registry.registerPrincipalVerified(plugin, P2StressPlugin.class);
        registry.revokePrincipal(first);
        assertFalse(registry.isPrincipalValid(first));

        // Revocation by handle must also drop the instance entry.
        var second = registry.registerPrincipalVerified(plugin, P2StressPlugin.class);
        registry.revokePrincipalByInstance(plugin);
        assertFalse(registry.isPrincipalValid(second));

        // Revocation by instance must also drop the handle entry.
        var third = registry.registerPrincipalVerified(plugin, P2StressPlugin.class);
        assertTrue(registry.isPrincipalValid(third));
        registry.revokePrincipal(third);
        assertFalse(registry.isPrincipalValid(third));
    }

    // -----------------------------------------------------------------------------------------
    // 2. Expiry sweeps (bounded growth; in-TTL consumed entries retained)
    // -----------------------------------------------------------------------------------------

    @Test
    void expiredIssuedOperationTokenIsSweptOnNextIssueLiveTokenRetained() throws Exception {
        var registry = new CoreOperationControlRegistry();
        var contractA = equipmentContract(1_000L);
        AuthorizedOperationToken tokenA = registry.issueAuthorizedOperationToken(
                OperationAuthScope.CHARGE_NEW_PURCHASE, contractA, null, 0L, 0L, 1L);
        waitUntilExpired(tokenA.expiresAtMs());

        // Issuing tokenB runs the sweep first; tokenA (already expired) must be gone, tokenB kept.
        // Checked via the snapshot before any single-token lookup of A (which is also lazy-expired).
        var contractB = equipmentContract(2_000L);
        AuthorizedOperationToken tokenB = registry.issueAuthorizedOperationToken(
                OperationAuthScope.CHARGE_NEW_PURCHASE, contractB, null, 0L, 0L, 60_000L);
        List<String> seals = registry.issuedOperationSealsSnapshot();
        assertFalse(seals.contains(tokenA.sealHex()), "expired issued operation token must be swept");
        assertTrue(seals.contains(tokenB.sealHex()), "live issued operation token must be retained");

        assertTrue(registry.issuedOperationToken(tokenB).isPresent());
        assertTrue(registry.issuedOperationToken(tokenA).isEmpty());
        assertFalse(registry.verifyAuthorizedOperationToken(tokenA, contractA));
        assertTrue(registry.verifyAuthorizedOperationToken(tokenB, contractB));
    }

    @Test
    void expiredReservationRecordsSweptOnNextIssueConsumedLiveRecordRetained() throws Exception {
        var registry = new CoreOperationControlRegistry();
        Map<String, Object> records = reservationRecords(registry);
        long now = System.currentTimeMillis();
        // Reservation TTL is a fixed 60s, so expired/live records are injected directly and the
        // next issue (the sweep trigger) must drop only the expired one.
        records.put("p2-expired-reservation",
                newReservationRecord(PLAYER, ENTITLEMENT, now - 1_000L, false));
        records.put("p2-live-consumed-reservation",
                newReservationRecord(PLAYER, ENTITLEMENT, now + 60_000L, true));

        var issued = registry.issueClaimReservationToken(PLAYER, ENTITLEMENT, 1L);
        assertFalse(records.containsKey("p2-expired-reservation"), "expired reservation must be swept");
        assertTrue(records.containsKey("p2-live-consumed-reservation"),
                "consumed record inside its TTL must be retained (single-use window)");
        assertTrue(records.containsKey(issued.tokenId()));

        // Behavioral: a really consumed reservation stays consumed (and stored) within its TTL
        // even after further issues run the sweep.
        var consumed = registry.issueClaimReservationToken(PLAYER, ENTITLEMENT, 1L);
        registry.consumeClaimReservation(consumed);
        assertFalse(registry.isClaimReservationUsable(consumed, true));
        registry.issueClaimReservationToken(PLAYER, ENTITLEMENT, 1L);
        assertTrue(records.containsKey(consumed.tokenId()),
                "just-consumed reservation must survive sweeps until its own expiry");
        assertFalse(registry.isClaimReservationUsable(consumed, true));
    }

    @Test
    void expiredClaimProofSealsSweptOnNextSealConsumedLiveSealRetained() throws Exception {
        var registry = new CoreOperationControlRegistry();
        Map<String, Long> issuedSeals = claimProofSealMap(registry, "issuedClaimProofSeals");
        Map<String, Long> consumedSeals = claimProofSealMap(registry, "consumedClaimProofSeals");
        long now = System.currentTimeMillis();
        // Proof TTL is a fixed 120s, so expired/live seals are injected directly; the next seal
        // (the sweep trigger) must drop only the expired ones.
        issuedSeals.put("p2-expired-issued-seal", now - 1_000L);
        consumedSeals.put("p2-expired-consumed-seal", now - 1_000L);
        consumedSeals.put("p2-live-consumed-seal", now + 120_000L);

        ClaimProofToken first = registry.sealClaimProofToken(proofRequest("first"));
        assertFalse(issuedSeals.containsKey("p2-expired-issued-seal"), "expired issued seal must be swept");
        assertFalse(consumedSeals.containsKey("p2-expired-consumed-seal"), "expired consumed seal must be swept");
        assertTrue(consumedSeals.containsKey("p2-live-consumed-seal"),
                "consumed seal inside its TTL must be retained (replay window)");
        assertTrue(issuedSeals.containsKey(first.sealHex()));

        // Behavioral replay window: consumed within TTL, still consumed after another seal's sweep.
        ClaimProofToken used = registry.sealClaimProofToken(proofRequest("used"));
        registry.consumeClaimProofToken(used);
        assertTrue(registry.isClaimProofConsumed(used));
        assertTrue(registry.verifyClaimProofSeal(used));
        registry.sealClaimProofToken(proofRequest("fresh"));
        assertTrue(registry.isClaimProofConsumed(used),
                "consumed proof seal must survive sweeps until its own expiry");
        assertTrue(consumedSeals.containsKey(used.sealHex()));
    }

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    private static void waitUntilExpired(long expiresAtMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() <= expiresAtMs) {
            if (System.currentTimeMillis() > deadline) {
                fail("token did not expire within deadline");
            }
            Thread.sleep(1L);
        }
    }

    private static ExpectedOperationContract equipmentContract(long amountMinor) {
        String orderId = UUID.randomUUID().toString();
        String canonical = "{\"id\":\"minecraft:stone\"}";
        return ExpectedOperationContract.equipmentSinkEntitlement(
                "eq-ord-" + orderId,
                PLAYER.value(),
                "fugu_coin",
                amountMinor,
                "item",
                canonical,
                Sha256.hexOfUtf8(canonical),
                "EQ:fugu-lounge:billiards",
                "",
                orderId,
                UUID.randomUUID().toString());
    }

    private static ClaimProofToken.ProofRequest proofRequest(String suffix) {
        return new ClaimProofToken.ProofRequest(
                PLAYER.value(),
                new EntitlementId("ent-p2-" + suffix),
                new ClaimAttemptId("attempt-p2-" + suffix),
                "op-p2-" + suffix,
                "a".repeat(64),
                1L,
                "b".repeat(64),
                "checkpoint-p2",
                "c".repeat(64),
                new ControlContext(new DeploymentId("dep-p2-test"), 1L));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reservationRecords(CoreOperationControlRegistry registry)
            throws Exception {
        Field field = CoreOperationControlRegistry.class.getDeclaredField("reservationRecords");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(registry);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> claimProofSealMap(CoreOperationControlRegistry registry, String name)
            throws Exception {
        Field field = CoreOperationControlRegistry.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<String, Long>) field.get(registry);
    }

    private static Object newReservationRecord(
            PlayerId playerId, EntitlementId entitlementId, long expiresAtMs, boolean consumed)
            throws Exception {
        Class<?> recordClass = null;
        for (Class<?> declared : CoreOperationControlRegistry.class.getDeclaredClasses()) {
            if (declared.getSimpleName().equals("ReservationRecord")) {
                recordClass = declared;
                break;
            }
        }
        assertTrue(recordClass != null, "ReservationRecord nested class not found");
        Constructor<?> constructor =
                recordClass.getDeclaredConstructor(PlayerId.class, EntitlementId.class, long.class);
        constructor.setAccessible(true);
        Object record = constructor.newInstance(playerId, entitlementId, expiresAtMs);
        if (consumed) {
            Field consumedField = recordClass.getDeclaredField("consumed");
            consumedField.setAccessible(true);
            consumedField.setBoolean(record, true);
        }
        return record;
    }
}
