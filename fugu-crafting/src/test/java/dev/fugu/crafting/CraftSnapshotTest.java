package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.crafting.CraftSnapshotGuard.SlotSnap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class CraftSnapshotTest {
    private record FakeItem(
            String material, int amount, Map<String, Integer> enchants, boolean gachaPrize) {
        boolean isEmpty() {
            return material == null || material.isBlank() || "AIR".equals(material) || amount <= 0;
        }

        boolean isSimilar(FakeItem other) {
            if (other == null) {
                return false;
            }
            return Objects.equals(material, other.material)
                    && Objects.equals(enchants, other.enchants)
                    && gachaPrize == other.gachaPrize;
        }
    }

    private static SlotSnap<FakeItem> snap(FakeItem item) {
        if (item == null || item.isEmpty()) {
            return new SlotSnap<>(null, 0);
        }
        return new SlotSnap<>(item, item.amount());
    }

    private static boolean same(FakeItem[] live, List<SlotSnap<FakeItem>> expected) {
        return CraftSnapshotGuard.matchesMatrix(
                live, expected, FakeItem::isEmpty, FakeItem::amount, FakeItem::isSimilar);
    }

    @Test
    void detectsMetaAndPdcSwapWithinOneTick() {
        FakeItem enchanted2048 =
                new FakeItem("DIAMOND", 1, Map.of("sharpness", 2048), true);
        FakeItem plainDiamond = new FakeItem("DIAMOND", 1, Map.of(), false);
        FakeItem stick = new FakeItem("STICK", 1, Map.of(), false);

        FakeItem[] initial = {enchanted2048, stick, null, null};
        List<SlotSnap<FakeItem>> snapshot =
                List.of(snap(enchanted2048), snap(stick), snap(null), snap(null));

        assertTrue(same(initial, snapshot));

        FakeItem[] swappedToPlain = {plainDiamond, stick, null, null};
        assertFalse(same(swappedToPlain, snapshot));

        FakeItem differentLevel =
                new FakeItem("DIAMOND", 1, Map.of("sharpness", 1), true);
        FakeItem[] swappedLevel = {differentLevel, stick, null, null};
        assertFalse(same(swappedLevel, snapshot));
    }

    @Test
    void detectsAmountSlotAndSizeChanges() {
        FakeItem diamondOne = new FakeItem("DIAMOND", 1, Map.of(), false);
        FakeItem diamondTwo = new FakeItem("DIAMOND", 2, Map.of(), false);
        List<SlotSnap<FakeItem>> snapshot =
                List.of(snap(diamondOne), snap(null));

        assertFalse(same(new FakeItem[] {diamondTwo, null}, snapshot));
        assertFalse(same(new FakeItem[] {null, null}, snapshot));
        assertFalse(same(new FakeItem[] {diamondOne, diamondOne}, snapshot));
        assertFalse(same(new FakeItem[] {diamondOne}, snapshot));
        assertFalse(same(null, snapshot));
    }

    @Test
    void rejectsNullOrMismatchedTemplatesWithoutFallback() {
        FakeItem validSword = new FakeItem("DIAMOND_SWORD", 1, Map.of("sharpness", 2048), true);
        FakeItem zeroSword = new FakeItem("DIAMOND_SWORD", 0, Map.of(), false);
        FakeItem wrongType = new FakeItem("IRON_SWORD", 1, Map.of(), false);

        assertTrue(
                CraftSnapshotGuard.isUsableTemplate(
                        validSword, item -> "DIAMOND_SWORD".equals(item.material()), FakeItem::amount));
        assertFalse(
                CraftSnapshotGuard.isUsableTemplate(
                        null, item -> "DIAMOND_SWORD".equals(item.material()), FakeItem::amount));
        assertFalse(
                CraftSnapshotGuard.isUsableTemplate(
                        zeroSword, item -> "DIAMOND_SWORD".equals(item.material()), FakeItem::amount));
        assertFalse(
                CraftSnapshotGuard.isUsableTemplate(
                        wrongType, item -> "DIAMOND_SWORD".equals(item.material()), FakeItem::amount));
    }
}
