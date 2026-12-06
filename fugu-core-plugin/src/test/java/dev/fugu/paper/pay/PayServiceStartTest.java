package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-136 start rules: UUID targeting, self rejection, exact amount, index-only recipients, lock. */
class PayServiceStartTest {
    private PayHarness harness;

    @BeforeEach
    void setUp() {
        harness = new PayHarness();
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void createsPendingIntentWithFixedKeyCurrencyAndThreeSecondWindow() {
        PayResult result = harness.service.start(PayHarness.ALICE, "Bob", "12.34");

        assertEquals(PayResultCode.CREATED, result.code());
        PayIntent intent = result.intent();
        assertEquals(PayIntentState.PENDING, intent.state());
        assertEquals(PayHarness.BOB, intent.to());
        assertEquals(1_234L, intent.amountMinor());
        assertEquals("fugu_coin", intent.currencyId());
        assertEquals("player-pay-" + intent.intentId(), intent.operationKey());
        assertEquals(harness.now.get() + 3_000L, intent.executeAfterUtc());
        assertEquals(1L, harness.core.payIntents().count());
    }

    @Test
    void uuidAndCurrentNameResolveToTheStoredUuid() {
        PayIntent byName = harness.start(PayHarness.ALICE, "Bob", "1");
        assertEquals(PayHarness.BOB, byName.to());

        harness.core.payIntents().cancel(byName.intentId(), harness.now.get());
        PayIntent byUuid =
                harness.start(PayHarness.ALICE, PayHarness.BOB.toString(), "2");
        assertEquals(PayHarness.BOB, byUuid.to());
    }

    @Test
    void selfPaymentIsRejectedFirstAndCreatesNoIntent() {
        assertEquals(
                PayResultCode.REJECTED_SELF,
                harness.service.start(PayHarness.ALICE, PayHarness.ALICE.toString(), "1").code());
        assertEquals(
                PayResultCode.REJECTED_SELF,
                harness.service.start(PayHarness.ALICE, "Alice", "1").code());
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void amountIsExactAndBoundedToTheMillionCeiling() {
        assertEquals(
                PayResultCode.REJECTED_LIMIT,
                harness.service.start(PayHarness.ALICE, "Bob", "1000000.01").code());
        assertEquals(
                PayResultCode.REJECTED_AMOUNT,
                harness.service.start(PayHarness.ALICE, "Bob", "1.001").code());
        assertEquals(
                PayResultCode.REJECTED_AMOUNT,
                harness.service.start(PayHarness.ALICE, "Bob", "0").code());
        assertEquals(
                PayResultCode.REJECTED_AMOUNT,
                harness.service.start(PayHarness.ALICE, "Bob", "-1").code());
        assertEquals(
                PayResultCode.REJECTED_AMOUNT,
                harness.service.start(PayHarness.ALICE, "Bob", "1,000").code());
        assertEquals(
                PayResultCode.REJECTED_AMOUNT,
                harness.service.start(PayHarness.ALICE, "Bob", "1e3").code());
        assertEquals(0L, harness.core.payIntents().count());

        PayIntent boundary = harness.start(PayHarness.ALICE, "Bob", "1000000.00");
        assertEquals(100_000_000L, boundary.amountMinor());
    }

    @Test
    void onlineButUnindexedRecipientIsRejectedAndGetsNoAccount() {
        harness.online.put("Ghost", PayHarness.GHOST);

        PayResult result = harness.service.start(PayHarness.ALICE, "Ghost", "1");

        assertEquals(PayResultCode.REJECTED_NOT_FOUND, result.code());
        assertEquals(0L, harness.accountCount(PayHarness.GHOST), "no guessed account");
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void unknownUuidRecipientIsRejectedAndGetsNoAccount() {
        PayResult result =
                harness.service.start(PayHarness.ALICE, PayHarness.GHOST.toString(), "1");

        assertEquals(PayResultCode.REJECTED_NOT_FOUND, result.code());
        assertEquals(0L, harness.accountCount(PayHarness.GHOST));
        assertFalse(harness.history(PayHarness.ALICE).stream()
                .anyMatch(i -> i.to().equals(PayHarness.GHOST)));
    }

    @Test
    void multiplePrefixMatchesAreRejectedInsteadOfPickingSomeone() {
        harness.seen(PayHarness.CAROL, "bobby");

        PayResult result = harness.service.start(PayHarness.ALICE, "bo", "1");

        assertEquals(PayResultCode.REJECTED_NOT_FOUND, result.code());
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void directoryFailureFailsClosedEvenForAnOnlineName() {
        TabDirectory broken =
                new TabDirectory() {
                    @Override
                    public TabDirectoryLookup lookup(UUID playerId) {
                        return TabDirectoryLookup.unavailable();
                    }

                    @Override
                    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
                        return List.of();
                    }

                    @Override
                    public TabDirectoryResolution resolve(String nameOrUuid) {
                        return TabDirectoryResolution.unavailable();
                    }
                };
        PayHarness failing = new PayHarness(null, broken);
        try {
            failing.online.put("Bob", PayHarness.BOB);
            PayResult result = failing.service.start(PayHarness.ALICE, "Bob", "1");
            assertEquals(PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE, result.code());
            assertEquals(0L, failing.core.payIntents().count());
            assertEquals(0L, failing.accountCount(PayHarness.BOB));
        } finally {
            failing.close();
        }
    }

    @Test
    void onlineNameThatDisagreesWithTheDirectoryIsRejected() {
        // Directory says Bob is BOB, but the live server has a different UUID under that name.
        harness.online.put("Bob", PayHarness.CAROL);

        PayResult result = harness.service.start(PayHarness.ALICE, "Bob", "1");

        assertEquals(PayResultCode.REJECTED_TARGET_MISMATCH, result.code());
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void repeatedClickReusesOneIntentAndOtherParametersAreLocked() {
        PayIntent first = harness.start(PayHarness.ALICE, "Bob", "5");
        PayResult again = harness.service.start(PayHarness.ALICE, "Bob", "5");
        PayResult different = harness.service.start(PayHarness.ALICE, "Bob", "6");
        PayResult other = harness.service.start(PayHarness.ALICE, "Alice", "5");

        assertEquals(PayResultCode.REUSED, again.code());
        assertEquals(first.intentId(), again.intent().intentId());
        assertEquals(PayResultCode.REJECTED_IN_FLIGHT, different.code());
        assertEquals(PayResultCode.REJECTED_SELF, other.code());
        assertEquals(1L, harness.core.payIntents().count());
    }

    @Test
    void historyIsOnlyForTheTwoParticipantsAndKeepsTheSendersDrafts() {
        PayIntent first = harness.start(PayHarness.ALICE, "Bob", "1");
        harness.service.cancel(PayHarness.ALICE, first.intentId());
        PayIntent second = harness.start(PayHarness.ALICE, "Bob", "2");
        harness.service.cancel(PayHarness.ALICE, second.intentId());

        assertEquals(2, harness.history(PayHarness.ALICE).size());
        assertTrue(
                harness.history(PayHarness.BOB).isEmpty(),
                "cancelled drafts must not be shown to the recipient");
        assertTrue(harness.history(PayHarness.CAROL).isEmpty());
        assertEquals(2, harness.service.history(PayHarness.ALICE, 1, 10).size());
        assertEquals(1, harness.service.history(PayHarness.ALICE, 2, 1).size());
    }

    @Test
    void prefixAloneIsNotANameMatch() {
        // "Bo" is a unique prefix of "Bob", but /pay must not guess the recipient.
        PayResult singlePrefix = harness.service.start(PayHarness.ALICE, "Bo", "1");
        assertEquals(PayResultCode.REJECTED_NOT_FOUND, singlePrefix.code());
        assertEquals(0L, harness.core.payIntents().count());

        harness.seen(PayHarness.CAROL, "Bobby");
        PayResult ambiguousPrefix = harness.service.start(PayHarness.ALICE, "Bo", "1");
        assertEquals(
                PayResultCode.REJECTED_NOT_FOUND,
                ambiguousPrefix.code(),
                "several prefixes are still not an exact name");
        assertEquals(0L, harness.core.payIntents().count());
        assertEquals(0L, harness.accountCount(PayHarness.BOB));
        assertEquals(0L, harness.accountCount(PayHarness.CAROL));
    }

    @Test
    void moreThanFiftyPrefixMatchesNeverPickOne() {
        for (int i = 0; i < 51; i++) {
            harness.seen(UUID.randomUUID(), String.format(java.util.Locale.ROOT, "bulk%02d", i));
        }

        PayResult result = harness.service.start(PayHarness.ALICE, "bulk", "1");

        assertTrue(
                result.code() == PayResultCode.REJECTED_NOT_FOUND
                        || result.code() == PayResultCode.REJECTED_AMBIGUOUS,
                "prefix with 51 matches must be rejected, got " + result.code());
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void selfNamePrefixIsNotTreatedAsSelfOrAsARecipient() {
        PayResult result = harness.service.start(PayHarness.ALICE, "Ali", "1");
        assertEquals(PayResultCode.REJECTED_NOT_FOUND, result.code());
        assertEquals(0L, harness.core.payIntents().count());
    }

    @Test
    void namesThatMatchSubcommandsCanBePaidByUuid() {
        // "/pay confirm ..." is a subcommand, so these names must be sent by UUID.
        for (String reserved : java.util.List.of("confirm", "cancel", "status", "history")) {
            UUID id = UUID.randomUUID();
            harness.seen(id, reserved);
            PayIntent intent = harness.start(PayHarness.ALICE, id.toString(), "1");
            assertEquals(id, intent.to());
            assertEquals(
                    PayResultCode.CANCELLED,
                    harness.service.cancel(PayHarness.ALICE, intent.intentId()).code());
        }
    }
}
