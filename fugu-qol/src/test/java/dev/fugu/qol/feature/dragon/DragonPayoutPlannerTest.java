package dev.fugu.qol.feature.dragon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DragonPayoutPlannerTest {

    private static UUID uuid(String prefix) {
        return UUID.fromString(prefix.length() == 36 ? prefix : prefix + "-0000-0000-0000-000000000000");
    }

    private static DragonPayoutPlanner.Participant participant(UUID player, double damage, int crystals) {
        return new DragonPayoutPlanner.Participant(player, damage, crystals);
    }

    @Test
    void qualificationThresholdsAndAmounts() {
        UUID a = uuid("11111111-1111-1111-1111-111111111111");
        assertFalse(DragonPayoutPlanner.eligible(participant(a, 0.9999, 0)));
        assertTrue(DragonPayoutPlanner.eligible(participant(a, 1.0, 0)));
        assertTrue(DragonPayoutPlanner.eligible(participant(a, 0.0, 1)));
        assertEquals(300_000L, DragonPayoutPlanner.amountForRank(1));
        assertEquals(150_000L, DragonPayoutPlanner.amountForRank(2));
        assertEquals(50_000L, DragonPayoutPlanner.amountForRank(3));
        assertEquals(0L, DragonPayoutPlanner.amountForRank(4));
    }

    @Test
    void tieBreakUsesUuidStringOrderNotSignedMsb() {
        UUID negativeMsb = UUID.fromString("80000000-0000-0000-0000-000000000000");
        UUID positiveSmall = UUID.fromString("10000000-0000-0000-0000-000000000000");
        // UUID#compareTo (signed MSB) would order negativeMsb first; string order must not.
        assertTrue(negativeMsb.compareTo(positiveSmall) < 0, "precondition: signed compare differs from string order");

        List<DragonPayoutPlanner.Ranked> ranked = DragonPayoutPlanner.rankPayments(List.of(
                participant(negativeMsb, 50.0, 0),
                participant(positiveSmall, 50.0, 0)));
        assertEquals(positiveSmall, ranked.get(0).playerUuid(), "'1000...' < '8000...' lexicographically");
        assertEquals(1, ranked.get(0).rank());
        assertEquals(300_000L, ranked.get(0).amountMinor());
        assertEquals(negativeMsb, ranked.get(1).playerUuid());
        assertEquals(150_000L, ranked.get(1).amountMinor());
    }

    @Test
    void phantomUuidIsStringMinimumForTies() {
        UUID nearPhantom = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID negativeMsb = UUID.fromString("80000000-0000-0000-0000-000000000000");
        List<DragonPayoutPlanner.Participant> top = DragonPayoutPlanner.top5(List.of(
                participant(negativeMsb, 10.0, 2),
                participant(nearPhantom, 10.0, 2)));
        assertEquals(nearPhantom, top.get(0).playerUuid());
        assertEquals(DragonPayoutPlanner.PHANTOM_UUID.toString(), "00000000-0000-0000-0000-000000000000");
        assertTrue(DragonPayoutPlanner.PHANTOM_UUID.toString().compareTo(negativeMsb.toString()) < 0);
    }

    @Test
    void specExample1SinglePlayer190Unattributed10Freezes() {
        UUID a = uuid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(a, 190.0, 0)), 10.0, 0);
        assertTrue(result.frozenEligible(), result.detail());
        assertEquals(300_000L, result.baselineVector().get(a));
    }

    @Test
    void specExample1Variant90Unattributed110DoesNotFreeze() {
        UUID a = uuid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(a, 90.0, 0)), 110.0, 0);
        assertFalse(result.frozenEligible());
        assertTrue(result.trackingGapRequired());
        assertEquals(DragonPayoutPlanner.PHANTOM_UUID, result.worstCasePlayer());
        assertEquals(300_000L, result.baselineVector().get(a));
        assertEquals(150_000L, result.perturbedVector().get(a));
    }

    @Test
    void specExample2UnqualifiedPromotionIsCaught() {
        UUID a = uuid("11111111-1111-1111-1111-111111111111");
        UUID b = uuid("22222222-2222-2222-2222-222222222222");
        UUID x = uuid("33333333-3333-3333-3333-333333333333");
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(a, 150.0, 0), participant(b, 49.0, 0), participant(x, 0.6, 0)), 0.5, 0);
        assertFalse(result.frozenEligible(), "X 0.6+0.5+eps >= 1.0 promotes 0 -> 50k (rank 3)");
        assertEquals(x, result.worstCasePlayer());
        assertEquals(0L, result.baselineVector().get(x));
        assertEquals(50_000L, result.perturbedVector().get(x));
    }

    @Test
    void specExample3TwoPlayersUnattributed15Freezes() {
        UUID a = uuid("11111111-1111-1111-1111-111111111111");
        UUID b = uuid("22222222-2222-2222-2222-222222222222");
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(a, 120.0, 0), participant(b, 65.0, 0)), 15.0, 0);
        assertTrue(result.frozenEligible(), result.detail());
        assertEquals(300_000L, result.baselineVector().get(a));
        assertEquals(150_000L, result.baselineVector().get(b));
    }

    @Test
    void phantomWorstCaseBeatsNegativeMsbPlayer() {
        UUID negativeMsb = UUID.fromString("80000000-0000-0000-0000-000000000000");
        // Phantom at 9.9999+eps outranks Z=10; with signed-MSB ordering Z would wrongly stay paid.
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(negativeMsb, 90.0, 0)), 110.0, 0);
        assertFalse(result.frozenEligible());
        assertEquals(DragonPayoutPlanner.PHANTOM_UUID, result.worstCasePlayer());
    }

    @Test
    void unknownCrystalsPerturbationCanChangeVector() {
        UUID a = uuid("11111111-1111-1111-1111-111111111111");
        UUID b = uuid("22222222-2222-2222-2222-222222222222");
        // Boosting B by 3 unknown crystals at equal damage outranks A on the crystal tie-break.
        DragonPayoutPlanner.PerturbationResult result = DragonPayoutPlanner.inspect(
                List.of(participant(a, 100.0, 0), participant(b, 100.0, 0)), 0.0, 3);
        assertFalse(result.frozenEligible());
        assertEquals(b, result.worstCasePlayer());
    }

    @Test
    void paymentVectorIncludesUnqualifiedAsZeroAndEmptyFreezes() {
        UUID a = uuid("11111111-1111-1111-1111-111111111111");
        UUID x = uuid("99999999-9999-9999-9999-999999999999");
        Map<UUID, Long> vector = DragonPayoutPlanner.paymentVector(List.of(
                participant(a, 5.0, 0), participant(x, 0.5, 0)));
        assertEquals(300_000L, vector.get(a));
        assertEquals(0L, vector.get(x));

        DragonPayoutPlanner.PerturbationResult empty = DragonPayoutPlanner.inspect(List.of(), 10.0, 2);
        assertTrue(empty.frozenEligible());
        assertTrue(empty.baselineVector().isEmpty());
    }

    @Test
    void deterministicPayoutIdentityFields() {
        String encounterId = "enc-xyz";
        UUID player = uuid("11111111-1111-1111-1111-111111111111");
        String key = DragonPayoutPlanner.idempotencyKey(encounterId, 1, player);
        assertEquals("fuguqol:dragon_payout:enc-xyz:rank1:" + player, key);
        assertEquals("fuguqol.dragon_dmg.rank_1", DragonPayoutPlanner.reasonForRank(1));
        assertEquals("player:" + player + ":fugu_coin", DragonPayoutPlanner.sinkAccountId(player));
        String hash = DragonPayoutPlanner.payloadHash(key, player, 300_000L, "fuguqol.dragon_dmg.rank_1");
        assertEquals(64, hash.length());
        assertEquals(hash, DragonPayoutPlanner.sha256HexUtf8(key + "|" + player + "|fugu_coin|300000|fuguqol.dragon_dmg.rank_1"));
        assertFalse(hash.equals(DragonPayoutPlanner.payloadHash(key, player, 150_000L, "fuguqol.dragon_dmg.rank_1")));
    }
}
