package dev.fugu.lounge.cointoss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.cointoss.CoinTossTargetFinder.Candidate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CoinTossTargetFinderTest {
    @Test
    void selectsClosestCenteredPlayerInFront() {
        UUID frontNear = UUID.randomUUID();
        UUID frontFar = UUID.randomUUID();
        UUID behind = UUID.randomUUID();
        UUID outOfRange = UUID.randomUUID();

        // Challenger at (0, 64, 0) looking +Z (0, 0, 1)
        List<Candidate> candidates = List.of(
                new Candidate(behind, 0.0, 64.0, -2.0, true),
                new Candidate(frontFar, 0.0, 64.0, 6.5, true),
                new Candidate(frontNear, 0.3, 64.0, 2.5, true),
                new Candidate(outOfRange, 0.0, 64.0, 12.0, true));

        Optional<UUID> picked = CoinTossTargetFinder.findBestCandidate(
                0.0, 64.0, 0.0,
                0.0, 0.0, 1.0,
                candidates,
                CoinTossTargetFinder.DEFAULT_MAX_DISTANCE,
                CoinTossTargetFinder.DEFAULT_MIN_DOT);
        assertEquals(Optional.of(frontNear), picked);
    }

    @Test
    void ignoresBehindAndInvalidCandidates() {
        UUID behind = UUID.randomUUID();
        UUID invalid = UUID.randomUUID();
        List<Candidate> candidates = List.of(
                new Candidate(behind, 0.0, 64.0, -3.0, true),
                new Candidate(invalid, 0.0, 64.0, 2.0, false));

        Optional<UUID> picked = CoinTossTargetFinder.findBestCandidate(
                0.0, 64.0, 0.0,
                0.0, 0.0, 1.0,
                candidates,
                CoinTossTargetFinder.DEFAULT_MAX_DISTANCE,
                CoinTossTargetFinder.DEFAULT_MIN_DOT);
        assertTrue(picked.isEmpty());
    }
}
