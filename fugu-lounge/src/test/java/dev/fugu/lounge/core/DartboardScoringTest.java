package dev.fugu.lounge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.DartboardScoring.CheckoutGuide;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight;
import dev.fugu.lounge.core.DartboardScoring.Ring;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DartboardScoringTest {

    @Test
    void allTwentySectorsMatchOfficialClockwiseOrder() {
        int[] expected = {20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5};
        double r = 0.60; // triple ring
        for (int i = 0; i < 20; i++) {
            double angleRad = Math.toRadians(i * 18.0);
            double u = r * Math.sin(angleRad);
            double v = r * Math.cos(angleRad);
            HitResult hit = DartboardScoring.score(u, v);
            assertEquals(Ring.TRIPLE, hit.ring());
            assertEquals(expected[i], hit.sector(), "Mismatch at sector index " + i);
            assertEquals(expected[i] * 3, hit.points());
            assertEquals("T" + expected[i], hit.shortLabel());
        }
    }

    @Test
    void ringRadiiBoundariesScoreAccurately() {
        assertEquals(Ring.INNER_BULL, DartboardScoring.score(0.0, 0.0).ring());
        assertEquals(50, DartboardScoring.score(0.0, 0.074).points());
        assertEquals("DBULL", DartboardScoring.score(0.0, 0.075).shortLabel());

        assertEquals(Ring.OUTER_BULL, DartboardScoring.score(0.0, 0.076).ring());
        assertEquals(25, DartboardScoring.score(0.0, 0.165).points());
        assertEquals("BULL", DartboardScoring.score(0.0, 0.165).shortLabel());

        assertEquals(Ring.INNER_SINGLE, DartboardScoring.score(0.0, 0.560).ring());
        assertEquals(Ring.TRIPLE, DartboardScoring.score(0.0, 0.561).ring());
        assertEquals(Ring.TRIPLE, DartboardScoring.score(0.0, 0.650).ring());
        assertEquals(Ring.OUTER_SINGLE, DartboardScoring.score(0.0, 0.651).ring());
        assertEquals(Ring.OUTER_SINGLE, DartboardScoring.score(0.0, 0.910).ring());
        assertEquals(Ring.DOUBLE, DartboardScoring.score(0.0, 0.911).ring());
        assertEquals(Ring.DOUBLE, DartboardScoring.score(0.0, 1.000).ring());
        assertEquals(Ring.MISS, DartboardScoring.score(0.0, 1.001).ring());
        assertEquals(0, DartboardScoring.score(Double.NaN, 0.0).points());
    }

    @Test
    void checkoutGuideCoversAllValidTwoTo170AndRejectsBogeyNumbers() {
        Set<Integer> bogeys = Set.of(159, 162, 163, 165, 166, 168, 169);
        for (int n = 2; n <= 170; n++) {
            List<String> guide = CheckoutGuide.suggest(n);
            if (bogeys.contains(n)) {
                assertNull(guide, "Bogey " + n + " must have null checkout");
                continue;
            }
            assertNotNull(guide, "Missing checkout for " + n);
            assertTrue(!guide.isEmpty() && guide.size() <= 3);
            int sum = 0;
            for (int i = 0; i < guide.size(); i++) {
                String label = guide.get(i);
                sum += parseLabelPoints(label);
                if (i == guide.size() - 1) {
                    assertTrue(label.startsWith("D") || "DBULL".equals(label), "Must finish on double: " + guide);
                }
            }
            assertEquals(n, sum, "Checkout sum mismatch for " + n + ": " + guide);
        }
        assertNull(CheckoutGuide.suggest(1));
        assertNull(CheckoutGuide.suggest(171));
        assertEquals(List.of("T20", "T20", "DBULL"), CheckoutGuide.suggest(170));
    }

    @Test
    void parabolicFlightProducesSmoothEightTickArc() {
        Vec3 start = new Vec3(0.0, 1.6, 3.0);
        Vec3 end = new Vec3(0.0, 1.5, 0.0);
        List<ParabolicFlight.FlightSample> samples = ParabolicFlight.computeDefault(start, end);
        assertEquals(8, samples.size());
        assertTrue(samples.get(3).position().y() > 1.58, "mid-flight should arc upward");
        Vec3 last = samples.get(7).position();
        assertEquals(end.x(), last.x(), 1e-6);
        assertEquals(end.y(), last.y(), 1e-6);
        assertEquals(end.z(), last.z(), 1e-6);
    }

    private static int parseLabelPoints(String label) {
        if ("DBULL".equals(label)) {
            return 50;
        }
        if ("BULL".equals(label)) {
            return 25;
        }
        char prefix = label.charAt(0);
        int val = Integer.parseInt(label.substring(1));
        return switch (prefix) {
            case 'S' -> val;
            case 'D' -> val * 2;
            case 'T' -> val * 3;
            default -> throw new IllegalArgumentException(label);
        };
    }
}
