package dev.fugu.chatai.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiConfig;
import dev.fugu.chatai.ChatAiTestFakes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConsentServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-19T00:00:00Z");

    private ChatAiConfig config;
    private ConsentPolicy factory;
    private ChatAiTestFakes.FakeConsentStore store;
    private ConsentService service;
    private UUID player;
    private long loginGeneration = 7L;

    @BeforeEach
    void setUp() {
        config = ChatAiConfig.defaults();
        factory = new ConsentPolicy(config);
        store = new ChatAiTestFakes.FakeConsentStore();
        service = new ConsentService(config, factory, store);
        player = UUID.randomUUID();
    }

    private ConsentService.Challenge issueLocal(UUID playerId, long generation, Instant now) {
        return issueFor(service, playerId, generation, now);
    }

    private ConsentService.Challenge issueFor(
            ConsentService target, UUID playerId, long generation, Instant now) {
        ConsentPolicy.Policy policy = factory.currentPolicy();
        return target.issueChallenge(playerId, generation, policy, policy.approvedCategories(), now);
    }

    @Test
    void grantHappyPathCachesValidConsentForNinetyDays() throws Exception {
        ConsentService.Challenge challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        ConsentPolicy.Policy policy = factory.currentPolicy();
        assertTrue(service.hasValidConsent(player, policy, T0.plus(89, ChronoUnit.DAYS)));
        assertTrue(service.hasValidConsentFor(player, ConsentPolicy.Scope.LOCAL_VERIFIED, T0.plus(89, ChronoUnit.DAYS)));
        var status = service.currentStatus(player, policy);
        assertTrue(status.isPresent());
        assertFalse(status.get().revoked());
        assertEquals(T0.plus(90, ChronoUnit.DAYS), status.get().expiresAt());
        assertTrue(store.rowFor(player, policy.policyHash()).isPresent());
        // A fresh service (restart) reloads the same durable row instead of asking again.
        ConsentService restarted = new ConsentService(config, factory, store);
        assertTrue(restarted.refreshAsync(player, policy).get().isPresent());
        assertTrue(restarted.hasValidConsent(player, policy, T0.plus(1, ChronoUnit.DAYS)));
    }

    @Test
    void consentExpiresAtNinetyDays() {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0.plus(90, ChronoUnit.DAYS)));
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0.plus(91, ChronoUnit.DAYS)));
    }

    @Test
    void nonceIsSingleUse() {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        assertFalse(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
    }

    @Test
    void otherPlayersNonceIsRejectedAndNotConsumed() {
        UUID other = UUID.randomUUID();
        var challenge = issueLocal(player, loginGeneration, T0);
        assertFalse(service.grantIssued(other, loginGeneration, challenge.nonce(), T0));
        // The owner's single use survives a foreign attempt.
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
    }

    @Test
    void expiredNonceIsRejected() {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertFalse(
                service.grantIssued(
                        player, loginGeneration, challenge.nonce(), T0.plusSeconds(301)));
        assertTrue(store.rows.isEmpty());
    }

    @Test
    void wrongLoginGenerationIsRejected() {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertFalse(service.grantIssued(player, loginGeneration + 1, challenge.nonce(), T0));
        assertTrue(store.rows.isEmpty());
    }

    @Test
    void policyChangeBetweenIssueAndGrantIsRejected() {
        ConsentPolicy.Policy issued = factory.currentPolicy();
        var challenge =
                service.issueChallenge(player, loginGeneration, issued, issued.approvedCategories(), T0);
        ChatAiConfig changedBase = ChatAiConfig.defaults();
        ChatAiConfig changed =
                new ChatAiConfig(
                        changedBase.enabled(),
                        changedBase.provider(),
                        new ChatAiConfig.Local(
                                changedBase.local().baseUrl(), "other-model", "", true),
                        changedBase.sarashina(),
                        changedBase.request(),
                        changedBase.limits(),
                        changedBase.answer(),
                        changedBase.history(),
                        changedBase.persona(),
                        changedBase.knowledge(),
                        changedBase.consent(),
                        changedBase.budget());
        ConsentPolicy.Policy current = new ConsentPolicy(changed).currentPolicy();
        assertFalse(service.grant(player, loginGeneration, challenge.nonce(), current, T0));
        assertTrue(store.rows.isEmpty());
    }

    @Test
    void categorySelectionMismatchIsRejected() {
        ChatAiConfig base = ChatAiConfig.defaults();
        ChatAiConfig externalPersonal =
                new ChatAiConfig(
                        true,
                        ChatAiConfig.Provider.SARASHINA,
                        base.local(),
                        new ChatAiConfig.Sarashina(
                                base.sarashina().baseUrl(),
                                base.sarashina().model(),
                                "",
                                true,
                                true),
                        base.request(),
                        base.limits(),
                        base.answer(),
                        base.history(),
                        base.persona(),
                        base.knowledge(),
                        base.consent(),
                        base.budget());
        ConsentPolicy externalFactory = new ConsentPolicy(externalPersonal);
        ConsentService externalService = new ConsentService(externalPersonal, externalFactory, store);
        ConsentPolicy.Policy balancePolicy =
                externalFactory.policyFor(
                        ConsentPolicy.Scope.EXTERNAL, Set.of(ConsentPolicy.Category.BALANCE));
        var challenge =
                externalService.issueChallenge(
                        player, loginGeneration, balancePolicy, Set.of(ConsentPolicy.Category.BALANCE), T0);
        ConsentPolicy.Policy rpgPolicy =
                externalFactory.policyFor(
                        ConsentPolicy.Scope.EXTERNAL, Set.of(ConsentPolicy.Category.RPG));
        assertFalse(externalService.grant(player, loginGeneration, challenge.nonce(), rpgPolicy, T0));
        assertTrue(store.rows.isEmpty());
        // The issued selection itself grants cleanly through the issued-nonce path.
        var second =
                externalService.issueChallenge(
                        player, loginGeneration, balancePolicy, Set.of(ConsentPolicy.Category.BALANCE), T0);
        assertTrue(externalService.grantIssued(player, loginGeneration, second.nonce(), T0));
        assertTrue(
                externalService.hasValidConsentFor(player, ConsentPolicy.Scope.EXTERNAL, T0.plus(1, ChronoUnit.DAYS)));
    }

    @Test
    void denyInvalidatesGuidanceNonce() {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.deny(player, loginGeneration, challenge.nonce(), T0));
        assertFalse(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0));
    }

    @Test
    void reissueInvalidatesPreviousNonce() {
        var first = issueLocal(player, loginGeneration, T0);
        var second = issueLocal(player, loginGeneration, T0);
        assertFalse(service.grantIssued(player, loginGeneration, first.nonce(), T0));
        assertTrue(service.grantIssued(player, loginGeneration, second.nonce(), T0));
    }

    @Test
    void invalidateChallengesBlocksGrant() {
        var challenge = issueLocal(player, loginGeneration, T0);
        service.invalidateChallenges(player);
        assertFalse(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
    }

    @Test
    void durableRevokeClosesConsentAcrossRestart() throws Exception {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        assertTrue(service.revokeAll(player, T0.plusSeconds(60)));
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        var status = service.currentStatus(player, factory.currentPolicy());
        assertTrue(status.isPresent() && status.get().revoked());
        ConsentService restarted = new ConsentService(config, factory, store);
        restarted.refreshAsync(player, factory.currentPolicy()).get();
        assertFalse(restarted.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
    }

    @Test
    void failedRevokeKeepsRuntimeClosedAndReportsFailure() throws Exception {
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        store.failRevoke = true;
        assertFalse(service.revokeAll(player, T0.plusSeconds(60)));
        // No success was reported and the runtime stays closed (tombstone), even after a
        // refresh that still finds the not-yet-revoked durable row.
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        store.failRevoke = false;
        var refreshed = service.refreshAsync(player, factory.currentPolicy()).get();
        assertTrue(refreshed.isPresent() && refreshed.get().revoked());
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        // A successful retry persists the revocation.
        assertTrue(service.revokeAll(player, T0.plusSeconds(120)));
    }

    @Test
    void revokeWithoutExistingConsentIsIdentityOnly() {
        // No permission/route concept exists in this API: identity alone drives revocation.
        assertTrue(service.revokeAll(UUID.randomUUID(), T0));
    }

    @Test
    void grantPersistenceFailureIsClosed() {
        store.failSave = true;
        var challenge = issueLocal(player, loginGeneration, T0);
        assertFalse(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        assertFalse(service.hasValidConsent(player, factory.currentPolicy(), T0));
    }

    @Test
    void blankAndUnknownNoncesAreRejected() {
        assertFalse(service.grantIssued(player, loginGeneration, "", T0));
        assertFalse(service.grantIssued(player, loginGeneration, "not-a-real-nonce", T0));
        assertFalse(service.deny(player, loginGeneration, "not-a-real-nonce", T0));
    }

    @Test
    void durableTombstoneSurvivesRestartWhenDbRevokeFails(@TempDir Path dir) throws Exception {
        Path tombstone = dir.resolve("consent-tombstones.dat");
        ConsentService first = new ConsentService(config, factory, store, tombstone);
        var challenge = issueFor(first, player, loginGeneration, T0);
        assertTrue(first.grantIssued(player, loginGeneration, challenge.nonce(), T0));

        store.failRevoke = true;
        assertFalse(first.revokeAll(player, T0.plusSeconds(60)));
        assertTrue(Files.exists(tombstone));
        // The DB revoke never committed: the fake store still holds the valid old row. A new
        // service over the same tombstone file (restart equivalent) must stay closed.
        store.failRevoke = false;
        ConsentService restarted = new ConsentService(config, factory, store, tombstone);
        var refreshed = restarted.refreshAsync(player, factory.currentPolicy()).get();
        assertTrue(refreshed.isPresent() && refreshed.get().revoked());
        assertFalse(restarted.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        assertFalse(
                restarted.hasValidConsentFor(
                        player, ConsentPolicy.Scope.LOCAL_VERIFIED, T0.plusSeconds(61)));

        // A fresh grant after the revocation clears the tombstone and survives another restart.
        var second = issueFor(restarted, player, loginGeneration, T0.plusSeconds(120));
        assertTrue(restarted.grantIssued(player, loginGeneration, second.nonce(), T0.plusSeconds(120)));
        assertTrue(restarted.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(180)));
        ConsentService restartedAgain = new ConsentService(config, factory, store, tombstone);
        restartedAgain.refreshAsync(player, factory.currentPolicy()).get();
        assertTrue(
                restartedAgain.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(180)));
    }

    @Test
    void tombstoneNewerThanOldGrantInvalidatesLoadedRow(@TempDir Path dir) throws Exception {
        // Old valid row granted at T0 in the (in-memory) first service.
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));
        // Durable tombstone from a later revocation attempt whose DB write never committed.
        Path tombstone = dir.resolve("consent-tombstones.dat");
        Files.writeString(
                tombstone, player + " " + (T0.toEpochMilli() + 3_600_000L) + "\n");
        ConsentService restarted = new ConsentService(config, factory, store, tombstone);
        var refreshed = restarted.refreshAsync(player, factory.currentPolicy()).get();
        assertTrue(refreshed.isPresent() && refreshed.get().revoked());
        assertFalse(restarted.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
    }

    @Test
    void closeLocallyClosesImmediatelyAndPersistsTombstone(@TempDir Path dir) throws Exception {
        Path tombstone = dir.resolve("consent-tombstones.dat");
        ConsentService target = new ConsentService(config, factory, store, tombstone);
        var granted = issueFor(target, player, loginGeneration, T0);
        assertTrue(target.grantIssued(player, loginGeneration, granted.nonce(), T0));
        var pending = issueFor(target, player, loginGeneration, T0.plusSeconds(30));

        assertTrue(target.closeLocally(player, T0.plusSeconds(60)));
        assertFalse(target.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        assertTrue(Files.exists(tombstone));
        // Outstanding guidance was invalidated by the local closure.
        assertFalse(target.grantIssued(player, loginGeneration, pending.nonce(), T0.plusSeconds(61)));
    }

    @Test
    void revokeFallsBackToDatabaseWhenTombstoneWriteFails(@TempDir Path dir) throws Exception {
        // Unwritable tombstone path: a regular file blocks the would-be directory.
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "x");
        Path unwritable = blocker.resolve("consent-tombstones.dat");
        ConsentService first = new ConsentService(config, factory, store, unwritable);
        var challenge = issueFor(first, player, loginGeneration, T0);
        assertTrue(first.grantIssued(player, loginGeneration, challenge.nonce(), T0));

        // File write fails, but the DB fallback revoke succeeds durably.
        assertTrue(first.revokeAll(player, T0.plusSeconds(60)));
        assertFalse(first.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        ConsentPolicy.Policy policy = factory.currentPolicy();
        assertTrue(store.rowFor(player, policy.policyHash()).orElseThrow().revokedAtMs() != null);

        // Restart equivalent over the same store (and same unwritable path): the revoked DB
        // row keeps the player closed; the old consent does not resurrect.
        ConsentService restarted = new ConsentService(config, factory, store, unwritable);
        var refreshed = restarted.refreshAsync(player, policy).get();
        assertTrue(refreshed.isPresent() && refreshed.get().revoked());
        assertFalse(restarted.hasValidConsent(player, policy, T0.plusSeconds(61)));
    }

    @Test
    void revokeWithBothDurablePathsFailingStaysClosedWithoutSuccess(@TempDir Path dir) throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "x");
        Path unwritable = blocker.resolve("consent-tombstones.dat");
        ConsentService target = new ConsentService(config, factory, store, unwritable);
        var challenge = issueFor(target, player, loginGeneration, T0);
        assertTrue(target.grantIssued(player, loginGeneration, challenge.nonce(), T0));

        store.failRevoke = true;
        // Tombstone write fails and DB revoke fails: no success claim, runtime stays closed.
        assertFalse(target.revokeAll(player, T0.plusSeconds(60)));
        assertFalse(target.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        assertTrue(
                store.rowFor(player, factory.currentPolicy().policyHash()).orElseThrow().revokedAtMs()
                        == null);
        var status = target.currentStatus(player, factory.currentPolicy());
        assertTrue(status.isPresent() && status.get().revoked());
    }

    @Test
    void malformedTombstoneLineFailsClosedForEveryone(@TempDir Path dir) throws Exception {
        // Valid consent row for `player` in the store (granted via the in-memory service).
        var challenge = issueLocal(player, loginGeneration, T0);
        assertTrue(service.grantIssued(player, loginGeneration, challenge.nonce(), T0));

        // A well-formed entry for a *different* player plus one malformed line: the load must
        // fail closed overall instead of skipping the bad line and trusting the rest.
        Path tombstone = dir.resolve("consent-tombstones.dat");
        UUID other = UUID.randomUUID();
        Files.writeString(
                tombstone, other + " " + (T0.toEpochMilli() + 3_600_000L) + "\nGARBAGE\n");

        ConsentService restarted = new ConsentService(config, factory, store, tombstone);
        restarted.refreshAsync(player, factory.currentPolicy()).get();
        assertFalse(restarted.hasValidConsent(player, factory.currentPolicy(), T0.plusSeconds(61)));
        var status = restarted.currentStatus(player, factory.currentPolicy());
        assertTrue(status.isPresent() && status.get().revoked());
    }
}
