package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DurabilityAlertFeatureTest {

    private static DurabilityAlertFeature.Fingerprint fp(String material) {
        return new DurabilityAlertFeature.Fingerprint(material, Map.of(), "", Map.of(), List.of());
    }

    @Test
    void bridgePdcKeysAreExcludedFromFingerprint() {
        var withBridge =
                new DurabilityAlertFeature.Fingerprint(
                        "DIAMOND_SWORD",
                        Map.of(),
                        "",
                        Map.of(
                                "fuguenchantbridge:unbreaking_base_max", "999",
                                "fuguenchantbridge:binding_deaths_left", "2",
                                "fuguenchantbridge:infinity_uses_used", "7",
                                "fuguenchantbridge:stat_lore_sig", "abc",
                                "otherplugin:tag", "keep"),
                        List.of());
        var withoutBridge =
                new DurabilityAlertFeature.Fingerprint(
                        "DIAMOND_SWORD", Map.of(), "", Map.of("otherplugin:tag", "keep"), List.of());
        assertEquals(withoutBridge, withBridge);
        assertFalse(withBridge.canonical().contains("unbreaking_base_max"));
        assertTrue(DurabilityAlertFeature.isBridgePdcKey("fuguenchantbridge:stat_lore_sig"));
        assertFalse(DurabilityAlertFeature.isBridgePdcKey("otherplugin:stat_lore_sig"));
    }

    @Test
    void bridgeLoreBlockIsExcludedButUserLoreSurvives() {
        var fp =
                new DurabilityAlertFeature.Fingerprint(
                        "DIAMOND_SWORD",
                        Map.of(),
                        "",
                        Map.of(),
                        List.of(
                                "my lore",
                                "✦ 実効ステータス",
                                "bridge-only line",
                                "※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算",
                                "kept too"));
        assertEquals(List.of("my lore", "kept too"), fp.lore());
    }

    @Test
    void fingerprintIdentityDistinguishesIndividuals() {
        assertNotEquals(fp("DIAMOND_SWORD"), fp("IRON_SWORD"));
        var renamed =
                new DurabilityAlertFeature.Fingerprint("DIAMOND_SWORD", Map.of(), "named", Map.of(), List.of());
        assertNotEquals(fp("DIAMOND_SWORD"), renamed);
        var enchanted =
                new DurabilityAlertFeature.Fingerprint(
                        "DIAMOND_SWORD", Map.of("minecraft:sharpness", 5), "", Map.of(), List.of());
        assertNotEquals(fp("DIAMOND_SWORD"), enchanted);
    }

    @Test
    void shouldRecordExcludesBreaksAndZeroDamage() {
        assertTrue(DurabilityAlertFeature.shouldRecord(1, 100, 1560));
        assertFalse(DurabilityAlertFeature.shouldRecord(1, 1559, 1560), "would break: 1559+1 == max");
        assertFalse(DurabilityAlertFeature.shouldRecord(0, 100, 1560));
        assertFalse(DurabilityAlertFeature.shouldRecord(1, 100, 0));
    }

    @Test
    void ratioAndAlertBoundary() {
        assertEquals(1.0, DurabilityAlertFeature.remainingRatio(0, 100));
        assertEquals(0.5, DurabilityAlertFeature.remainingRatio(50, 100));
        assertTrue(DurabilityAlertFeature.isAlertDue(DurabilityAlertFeature.remainingRatio(90, 100)));
        assertFalse(DurabilityAlertFeature.isAlertDue(DurabilityAlertFeature.remainingRatio(89, 100)));
        assertFalse(DurabilityAlertFeature.isAlertDue(Double.NaN));
        assertFalse(DurabilityAlertFeature.isAlertDue(-0.1));
    }

    @Test
    void uniqueMatchRequiresExactlyOneSlot() {
        var fingerprint = fp("DIAMOND_PICKAXE");
        var view = new DurabilityAlertFeature.SlotView(Optional.of(fingerprint), 101, true);
        OptionalInt unique =
                DurabilityAlertFeature.findUniqueMatch(
                        fingerprint, Map.of(0, 101), Map.of(0, view));
        assertEquals(0, unique.orElse(-1));

        // Two identical candidates: ambiguous -> no alert.
        assertTrue(
                DurabilityAlertFeature.findUniqueMatch(
                                fingerprint, Map.of(0, 101, 40, 101), Map.of(0, view, 40, view))
                        .isEmpty());
        // Raw damage moved on (item was replaced / further damaged): no match.
        var moved = new DurabilityAlertFeature.SlotView(Optional.of(fingerprint), 102, true);
        assertTrue(
                DurabilityAlertFeature.findUniqueMatch(fingerprint, Map.of(0, 101), Map.of(0, moved)).isEmpty());
        // Fingerprint changed (renamed/replaced): no match.
        var other = new DurabilityAlertFeature.SlotView(Optional.of(fp("IRON_PICKAXE")), 101, true);
        assertTrue(
                DurabilityAlertFeature.findUniqueMatch(fingerprint, Map.of(0, 101), Map.of(0, other)).isEmpty());
        // Slot emptied (broken/moved): no match.
        var gone = new DurabilityAlertFeature.SlotView(Optional.empty(), -1, false);
        assertTrue(
                DurabilityAlertFeature.findUniqueMatch(fingerprint, Map.of(0, 101), Map.of(0, gone)).isEmpty());
    }

    @Test
    void cooldownIsPerPlayerSlotFingerprintForFiveSeconds() {
        var cooldown = new DurabilityAlertFeature.CooldownTracker();
        UUID player = UUID.randomUUID();
        var fingerprint = fp("DIAMOND_SWORD");
        assertTrue(cooldown.tryAcquire(player, 0, fingerprint, 10_000L));
        assertFalse(cooldown.tryAcquire(player, 0, fingerprint, 12_000L));
        assertFalse(cooldown.tryAcquire(player, 0, fingerprint, 14_999L));
        assertTrue(cooldown.tryAcquire(player, 0, fingerprint, 15_000L));
        // Different slot or fingerprint is a different key.
        assertTrue(cooldown.tryAcquire(player, 40, fingerprint, 12_000L));
        assertTrue(cooldown.tryAcquire(player, 0, fp("IRON_SWORD"), 12_000L));
        assertTrue(cooldown.tryAcquire(UUID.randomUUID(), 0, fingerprint, 12_000L));
    }
}
