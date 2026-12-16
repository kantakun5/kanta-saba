package dev.fugu.core.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.trader.TraderStateService.CoreNpcAuthority;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** CoreOperationControlRegistry + OperationAuthorizationCore: principals, epochs, scopes, tokens. */
class OperationAuthorizationCoreTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000a1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-auth-test");

    @Test
    void principalRegistrationIdentityAndRevocation() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var auth = core.operationAuthorizationCore();
            Object plugin = new B238ClaimTestSupport.FuguVillagerBridgePlugin();
            PrincipalHandle handle = auth.registerPrincipal(plugin);
            assertTrue(auth.registry().isPrincipalValid(handle));
            // Same instance again: rejected (no re-issuance).
            assertThrows(SecurityException.class, () -> auth.registerPrincipal(plugin));
            // Bootstrap-loaded instance (Object) can never match an application caller loader.
            assertThrows(SecurityException.class, () -> auth.registerPrincipal(new Object()));
            // Disable revokes immediately.
            auth.revokePrincipal(handle);
            assertFalse(auth.registry().isPrincipalValid(handle));
            // A hand-made handle is not a principal.
            PrincipalHandle fake = new PrincipalHandle() {};
            assertFalse(auth.registry().isPrincipalValid(fake));
            assertThrows(SecurityException.class, () -> auth.registry().requirePrincipal(fake));
        }
    }

    @Test
    void connectionEpochsAreMonotonicFromTimeBaseAndQuitDisconnectsReservations() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            var registry = core.controlRegistry();

            long first = B238ClaimTestSupport.joinPlayer(core, PLAYER);
            assertEquals(1L, first & ((1L << 20) - 1L));
            long second = registry.recordPlayerJoin(PLAYER.value());
            assertEquals(first + 1L, second);
            assertEquals(second, registry.currentConnectionEpoch(PLAYER.value()).orElseThrow());
            assertEquals(
                    second,
                    core.operationAuthorization().currentConnectionEpoch(
                                    UUID.fromString("00000000-0000-0000-0000-0000000000a1"))
                            .orElseThrow());

            var entitlement = new EntitlementId("ent-auth-1");
            var token = core.operationAuthorizationCore()
                    .issueClaimReservationToken(principals.villager(), PLAYER, entitlement, second, ctx);
            long now = System.currentTimeMillis();
            assertTrue(token.expiresAtMs() > now && token.expiresAtMs() <= now + 60_000L + 5_000L);
            assertTrue(token.binds(PLAYER, entitlement));
            assertTrue(registry.isClaimReservationUsable(token, false));

            // Wrong epoch at issuance is refused.
            assertThrows(SecurityException.class, () -> core.operationAuthorizationCore()
                    .issueClaimReservationToken(principals.villager(), PLAYER, entitlement, second + 99L, ctx));

            registry.recordPlayerQuit(PLAYER.value());
            assertTrue(registry.currentConnectionEpoch(PLAYER.value()).isEmpty());
            assertTrue(registry.isClaimReservationDisconnected(token));
            assertFalse(registry.isClaimReservationUsable(token, false));
            assertTrue(registry.isClaimReservationUsable(token, true));

            registry.consumeClaimReservation(token);
            assertFalse(registry.isClaimReservationUsable(token, true));
        }
    }

    @Test
    void globalSwitchBumpsCoreEpochOnlyOnChangeAndProviderEpochsAreMonotonic() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var registry = core.controlRegistry();
            assertFalse(registry.isGlobalEquipmentPurchasesEnabled());
            assertEquals(0L, registry.coreControlEpoch());
            registry.setGlobalEquipmentPurchasesEnabled(true);
            assertEquals(1L, registry.coreControlEpoch());
            registry.setGlobalEquipmentPurchasesEnabled(true);
            assertEquals(1L, registry.coreControlEpoch());
            registry.setGlobalEquipmentPurchasesEnabled(false);
            assertEquals(2L, registry.coreControlEpoch());

            var s1 = registry.setProviderActive("fugu-lounge", true);
            assertEquals(1L, s1.providerEpoch());
            assertTrue(s1.active());
            var s2 = registry.invalidateProvider("fugu-lounge");
            assertEquals(2L, s2.providerEpoch());
            assertFalse(s2.active());
            var s3 = registry.setProviderActive("fugu-lounge", true);
            assertEquals(3L, s3.providerEpoch());
            assertTrue(registry.isProviderActive("fugu-lounge", 3L));
            assertFalse(registry.isProviderActive("fugu-lounge", 2L));
        }
    }

    @Test
    void authorizedTokenScopesAreSeparatedByOwnerAndState() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            var registry = core.controlRegistry();
            var auth = core.operationAuthorizationCore();
            registry.setGlobalEquipmentPurchasesEnabled(true);
            var provider = registry.setProviderActive("fugu-lounge", true);

            ExpectedOperationContract equipment = equipmentContract(50_000L);
            AuthorizedOperationToken charge = auth.issueAuthorizedOperationToken(
                    principals.villager(), OperationAuthScope.CHARGE_NEW_PURCHASE, equipment,
                    "fugu-lounge", provider.providerEpoch(), registry.coreControlEpoch(), 60_000L);
            assertTrue(registry.verifyAuthorizedOperationToken(charge, equipment));
            assertTrue(registry.verifyAuthorizedSeal(charge));

            // Tampered seal / substituted fields never verify.
            AuthorizedOperationToken tampered = new AuthorizedOperationToken(
                    charge.scope(), charge.contractKind(), charge.idempotencyKey(), charge.playerId(),
                    charge.expectedPayloadHash(), charge.providerIdOrNull(), charge.expectedProviderEpoch(),
                    charge.expectedCoreControlEpoch(), charge.expiresAtMs(), "0".repeat(64));
            assertFalse(registry.verifyAuthorizedOperationToken(tampered, equipment));

            // Lounge cannot mint a villager purchase charge; villager cannot mint lounge migration.
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    principals.lounge(), OperationAuthScope.CHARGE_NEW_PURCHASE, equipment,
                    "fugu-lounge", provider.providerEpoch(), registry.coreControlEpoch(), 60_000L));

            ExpectedOperationContract migration = ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                    "lng-mig-" + UUID.randomUUID(), PLAYER.value(), "item", "{}",
                    Sha256.hexOfUtf8("{}"), UUID.randomUUID().toString());
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    principals.villager(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration,
                    null, 0L, registry.coreControlEpoch(), 60_000L));
            var migrationToken = auth.issueAuthorizedOperationToken(
                    principals.lounge(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration,
                    null, 0L, registry.coreControlEpoch(), 60_000L);
            assertTrue(registry.verifyAuthorizedOperationToken(migrationToken, migration));
            // Migration scope cannot be used for an equipment contract.
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    principals.lounge(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, equipment,
                    null, 0L, registry.coreControlEpoch(), 60_000L));

            // Abort stays issuable while purchases are stopped, but only by the contract owner.
            registry.setGlobalEquipmentPurchasesEnabled(false);
            var abort = auth.issueAuthorizedOperationToken(
                    principals.villager(), OperationAuthScope.ABORT_EXISTING_CONTRACT, equipment,
                    "fugu-lounge", provider.providerEpoch(), registry.coreControlEpoch(), 60_000L);
            assertTrue(registry.verifyAuthorizedOperationToken(abort, equipment));
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    principals.lounge(), OperationAuthScope.ABORT_EXISTING_CONTRACT, equipment,
                    null, 0L, 0L, 60_000L));

            // Minion sell abort belongs to the minion bridge only.
            ExpectedOperationContract minion = ExpectedOperationContract.minionSellSource(
                    "minion-sell-" + UUID.randomUUID(), PLAYER.value(), "fugu_coin", 100L);
            var minionAbort = auth.issueAuthorizedOperationToken(
                    principals.minion(), OperationAuthScope.ABORT_EXISTING_CONTRACT, minion,
                    null, 0L, 0L, 60_000L);
            assertTrue(registry.verifyAuthorizedOperationToken(minionAbort, minion));
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    principals.villager(), OperationAuthScope.ABORT_EXISTING_CONTRACT, minion,
                    null, 0L, 0L, 60_000L));
        }
    }

    @Test
    void npcSyncAndProviderInvalidationRequireVillagerPrincipal() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            var auth = core.operationAuthorizationCore();
            var registry = core.controlRegistry();
            var npc = new CoreNpcAuthority("blocks", UUID.randomUUID().toString(), 7L, true);

            auth.syncNpcAuthority(principals.villager(), npc);
            assertEquals(npc, registry.npcAuthority("blocks").orElseThrow());
            assertThrows(SecurityException.class, () -> auth.syncNpcAuthority(principals.lounge(), npc));

            registry.setProviderActive("fugu-lounge", true);
            assertThrows(SecurityException.class, () -> auth.invalidateProvider(principals.lounge(), "fugu-lounge"));
            auth.invalidateProvider(principals.villager(), "fugu-lounge");
            assertFalse(registry.providerState("fugu-lounge").active());

            // Deregistration sync removes the mirror (fail-closed for unlock).
            auth.syncNpcAuthority(principals.villager(),
                    new CoreNpcAuthority("blocks", npc.npcEntityUuid(), 8L, false));
            assertTrue(registry.npcAuthority("blocks").isEmpty());
        }
    }

    /** Simple name merely contains the owner fragment; strict exact matching must reject it. */
    public static final class FuguVillagerBridgePluginImposter {}

    @Test
    void coreAndProviderEpochGettersReflectRegistry() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var auth = core.operationAuthorizationCore();
            var registry = core.controlRegistry();
            assertEquals(0L, auth.currentCoreControlEpoch());
            assertEquals(0L, auth.currentProviderEpoch("fugu-lounge"));
            assertEquals(0L, auth.currentProviderEpoch(null));
            registry.setGlobalEquipmentPurchasesEnabled(true);
            var provider = registry.setProviderActive("fugu-lounge", true);
            assertEquals(1L, auth.currentCoreControlEpoch());
            assertEquals(provider.providerEpoch(), auth.currentProviderEpoch("fugu-lounge"));
            registry.invalidateProvider("fugu-lounge");
            assertEquals(2L, auth.currentProviderEpoch("fugu-lounge"));
        }
    }

    @Test
    void ownerCheckIsStrictExactMatchAndNullCallerRejected() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var auth = core.operationAuthorizationCore();
            var registry = core.controlRegistry();
            registry.setGlobalEquipmentPurchasesEnabled(true);
            var provider = registry.setProviderActive("fugu-lounge", true);
            var equipment = equipmentContract(10_000L);

            // A null direct caller can never mint a principal.
            assertThrows(SecurityException.class, () ->
                    auth.registerPrincipalVerified(new B238ClaimTestSupport.FuguVillagerBridgePlugin(), null));

            // The imposter simple name contains "FuguVillagerBridge" but is not an exact owner.
            PrincipalHandle imposter = auth.registerPrincipal(new FuguVillagerBridgePluginImposter());
            assertThrows(SecurityException.class, () -> auth.issueAuthorizedOperationToken(
                    imposter, OperationAuthScope.CHARGE_NEW_PURCHASE, equipment,
                    "fugu-lounge", provider.providerEpoch(), registry.coreControlEpoch(), 60_000L));
            assertThrows(SecurityException.class, () -> auth.syncNpcAuthority(
                    imposter, new CoreNpcAuthority("blocks", UUID.randomUUID().toString(), 1L, true)));
        }
    }

    static ExpectedOperationContract equipmentContract(long amountMinor) {
        return equipmentContract(PLAYER, amountMinor);
    }

    static ExpectedOperationContract equipmentContract(PlayerId player, long amountMinor) {
        String orderId = UUID.randomUUID().toString();
        String canonical = "{\"id\":\"minecraft:stone\"}";
        return ExpectedOperationContract.equipmentSinkEntitlement(
                "eq-ord-" + orderId,
                player.value(),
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
}
