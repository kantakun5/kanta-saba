package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeQuestDrawerTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String DAY = "2026-12-13";

    private static LifeQuestDrawer.QuestCandidate candidate(int tier, int job, String template, int goal,
                                                             long rewardMinor, long rewardXp) {
        return new LifeQuestDrawer.QuestCandidate(
                LifeQuestDrawer.QuestTier.fromOrdinal(tier), LifeJobId.fromOrdinal(job), template,
                goal, rewardMinor, rewardXp);
    }

    /** Fixed fixture from spec 6.1(6), deliberately shuffled. */
    private static List<LifeQuestDrawer.QuestCandidate> fixtureCatalog() {
        List<LifeQuestDrawer.QuestCandidate> catalog = new ArrayList<>(List.of(
                candidate(2, 5, "e_arch_build", 3, 400_000L, 1_200L),
                candidate(0, 1, "b_chef_wheat", 10, 100_000L, 250L),
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L),
                candidate(0, 0, "b_miner_stone", 10, 100_000L, 250L),
                candidate(2, 0, "e_miner_diamond", 3, 400_000L, 1_200L),
                candidate(1, 3, "i_smith_anvil", 5, 250_000L, 600L),
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(1, 3, "i_smith_iron", 5, 250_000L, 600L),
                candidate(2, 4, "e_alch_brew", 3, 400_000L, 1_200L)));
        return catalog;
    }

    @Test
    void seedBytesGolden() {
        assertEquals("2026-12-13:00000000-0000-4000-8000-000000000001:1:0",
                LifeQuestDrawer.seedInput(DAY, PLAYER, 1, 0));
        assertEquals("71705407DC844AEAF2BA57D5FDCA297E7C235DE6FEBED50A0122032761860D46",
                HexFormat.of().withUpperCase().formatHex(LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 0)));
        assertEquals("04336DACEE1B6E5E41B2F5B60D2FB244749C503513AF22A0D9D8AE451C3153D5",
                HexFormat.of().withUpperCase().formatHex(LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 1)));
    }

    @Test
    void initialDrawGoldenSeedsDigestsIdx() {
        List<LifeQuestDrawer.QuestCandidate> normalized = LifeQuestDrawer.normalizeCatalog(fixtureCatalog());
        List<LifeQuestDrawer.QuestCandidate> frame = LifeQuestDrawer.drawInitial(
                DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, fixtureCatalog());
        assertEquals(List.of("b_miner_coal", "i_smith_repair", "e_alch_brew"),
                frame.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());

        byte[] seed = LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 0);
        List<LifeQuestDrawer.QuestCandidate> c0 = LifeQuestDrawer.filterCandidates(
                normalized, 0, LifeJobId.MINER, LifeJobId.BLACKSMITH, List.of());
        List<LifeQuestDrawer.QuestCandidate> c1 = LifeQuestDrawer.filterCandidates(
                normalized, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, List.of("b_miner_coal"));
        List<LifeQuestDrawer.QuestCandidate> c2 = LifeQuestDrawer.filterCandidates(
                normalized, 2, LifeJobId.MINER, LifeJobId.BLACKSMITH,
                List.of("b_miner_coal", "i_smith_repair"));
        assertEquals(List.of("b_miner_coal", "b_miner_stone"),
                c0.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());
        assertEquals(List.of("i_smith_anvil", "i_smith_iron", "i_smith_repair"),
                c1.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());
        assertEquals(List.of("e_miner_diamond", "e_alch_brew", "e_arch_build"),
                c2.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());

        LifeQuestDrawer.DrawResult d0 = LifeQuestDrawer.draw(seed, 0, 0, c0);
        assertEquals("3c8f625b61acd6fceee9a85bb2b97d69983a1a6c1596843c13b6a8f0ae409314", d0.digestSha256Hex());
        assertEquals(new BigInteger("4363814708565563132"), d0.u64());
        assertEquals(0, d0.idx());
        assertEquals("b_miner_coal", d0.candidate().templateId());

        LifeQuestDrawer.DrawResult d1 = LifeQuestDrawer.draw(seed, 1, 0, c1);
        assertEquals("d1c3cef0df6af85d2d348827f2f38e5d8966c6087419ef5f3e7fc6406f51c7b7", d1.digestSha256Hex());
        assertEquals(new BigInteger("15115152308321319005"), d1.u64());
        assertEquals(2, d1.idx());
        assertEquals("i_smith_repair", d1.candidate().templateId());

        LifeQuestDrawer.DrawResult d2 = LifeQuestDrawer.draw(seed, 2, 0, c2);
        assertEquals("c0e73de9bcc7d1bfc2ed462fac200a72d6f59497ffd04b6aa0b1fee1a40686c6", d2.digestSha256Hex());
        assertEquals(new BigInteger("13900146849006211519"), d2.u64());
        assertEquals(1, d2.idx());
        assertEquals("e_alch_brew", d2.candidate().templateId());
    }

    @Test
    void rerollGoldenUsesFrozenInitialMains() {
        List<LifeQuestDrawer.QuestCandidate> frame = LifeQuestDrawer.drawInitial(
                DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, fixtureCatalog());
        // Even after an in-day main switch to ALCHEMIST/ARCHITECT, reroll scopes by the
        // frozen generation-time mains (initialMain1 = BLACKSMITH), never current mains.
        LifeQuestDrawer.QuestCandidate rerolled = LifeQuestDrawer.drawReroll(
                DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, fixtureCatalog(), frame, 1);
        assertEquals("i_smith_iron", rerolled.templateId());

        byte[] seed = LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 1);
        List<LifeQuestDrawer.QuestCandidate> normalized = LifeQuestDrawer.normalizeCatalog(fixtureCatalog());
        List<LifeQuestDrawer.QuestCandidate> remaining = LifeQuestDrawer.filterCandidates(
                normalized, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH,
                frame.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());
        assertEquals(List.of("i_smith_anvil", "i_smith_iron"),
                remaining.stream().map(LifeQuestDrawer.QuestCandidate::templateId).toList());
        LifeQuestDrawer.DrawResult draw = LifeQuestDrawer.draw(seed, 1, 0, remaining);
        assertEquals("1e532769205b391312ed4830c805b945c5c568ec71b4769ac67c8e97ae9e752f", draw.digestSha256Hex());
        assertEquals(new BigInteger("2185133576672721171"), draw.u64());
        assertEquals(1, draw.idx());
        assertEquals("i_smith_iron", draw.candidate().templateId());
        // Index tuple across initial + reroll draws is (0, 2, 1, 1).
        List<LifeQuestDrawer.QuestCandidate> initialFrame = frame;
        byte[] initialSeed = LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 0);
        int idx0 = LifeQuestDrawer.draw(initialSeed, 0, 0, LifeQuestDrawer.filterCandidates(
                normalized, 0, LifeJobId.MINER, LifeJobId.BLACKSMITH, List.of())).idx();
        int idx1 = LifeQuestDrawer.draw(initialSeed, 1, 0, LifeQuestDrawer.filterCandidates(
                normalized, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, List.of("b_miner_coal"))).idx();
        int idx2 = LifeQuestDrawer.draw(initialSeed, 2, 0, LifeQuestDrawer.filterCandidates(
                normalized, 2, LifeJobId.MINER, LifeJobId.BLACKSMITH,
                List.of("b_miner_coal", "i_smith_repair"))).idx();
        assertEquals(List.of(0, 2, 1, 1), List.of(idx0, idx1, idx2, draw.idx()));
        assertEquals(3, initialFrame.size());
    }

    @Test
    void inputOrderIndependenceAndFingerprint() {
        List<LifeQuestDrawer.QuestCandidate> catalog = fixtureCatalog();
        List<LifeQuestDrawer.QuestCandidate> reversed = new ArrayList<>(catalog);
        java.util.Collections.reverse(reversed);
        String fingerprint = LifeQuestDrawer.catalogFingerprintSha256(1, catalog);
        assertEquals(fingerprint, LifeQuestDrawer.catalogFingerprintSha256(1, reversed));
        assertTrue(fingerprint.matches("[0-9a-f]{64}"));
        assertEquals(
                LifeQuestDrawer.drawInitial(DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, catalog),
                LifeQuestDrawer.drawInitial(DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, reversed));
        // Mutating one candidate field changes the canonical fingerprint.
        List<LifeQuestDrawer.QuestCandidate> mutated = new ArrayList<>(catalog);
        mutated.set(0, candidate(2, 5, "e_arch_build", 4, 400_000L, 1_200L));
        assertNotEquals(fingerprint, LifeQuestDrawer.catalogFingerprintSha256(1, mutated));
        assertNotEquals(fingerprint, LifeQuestDrawer.catalogFingerprintSha256(2, catalog));
    }

    @Test
    void insufficientCandidatesAreNonDestructive() {
        List<LifeQuestDrawer.QuestCandidate> catalog = fixtureCatalog();
        List<LifeQuestDrawer.QuestCandidate> onlyMinerBeginner = List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L));
        assertThrows(LifeQuestDrawer.InsufficientCandidatesException.class,
                () -> LifeQuestDrawer.drawInitial(DAY, PLAYER, 1, LifeJobId.MINER, null, onlyMinerBeginner));
        assertEquals(9, catalog.size());

        List<LifeQuestDrawer.QuestCandidate> frame = LifeQuestDrawer.drawInitial(
                DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, catalog);
        // Remove both remaining intermediate candidates after excluding the current frame.
        List<LifeQuestDrawer.QuestCandidate> tiny = List.of(
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L));
        assertThrows(LifeQuestDrawer.InsufficientCandidatesException.class,
                () -> LifeQuestDrawer.drawReroll(DAY, PLAYER, 1, LifeJobId.MINER, LifeJobId.BLACKSMITH, tiny, frame, 1));
    }

    @Test
    void bonusTargetJobFrozenRule() {
        assertEquals(LifeJobId.BLACKSMITH,
                LifeQuestDrawer.bonusTargetJob(LifeJobId.BLACKSMITH, LifeJobId.MINER));
        assertEquals(LifeJobId.MINER, LifeQuestDrawer.bonusTargetJob(null, LifeJobId.MINER));
        assertEquals(List.of(LifeJobId.MINER, LifeJobId.BLACKSMITH),
                LifeQuestDrawer.normalizeMainJobs(List.of(LifeJobId.BLACKSMITH, LifeJobId.MINER)));
        assertThrows(IllegalArgumentException.class,
                () -> LifeQuestDrawer.normalizeMainJobs(List.of(LifeJobId.MINER, LifeJobId.MINER)));
    }

    @Test
    void catalogValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> candidate(0, 0, "Bad_Template", 10, 100_000L, 250L));
        assertThrows(IllegalArgumentException.class, () -> candidate(0, 0, "b_ok", 0, 100_000L, 250L));
        List<LifeQuestDrawer.QuestCandidate> duplicates = List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(0, 1, "b_miner_coal", 10, 100_000L, 250L));
        assertThrows(IllegalArgumentException.class, () -> LifeQuestDrawer.normalizeCatalog(duplicates));
        assertThrows(IllegalArgumentException.class,
                () -> LifeQuestDrawer.seedBytes("2026-02-30", PLAYER, 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> LifeQuestDrawer.seedBytes(DAY, PLAYER, 1, 2));
    }
}
