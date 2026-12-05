package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class DeathKeepPaymentLockTest {
    private static DeathEscrowSelection sampleSelection() {
        return new DeathEscrowSelection(new boolean[] {true, false, true, true}, false);
    }

    @Test
    void payingFlagBlocksSelectAllClearAndToggleSelected() {
        DeathEscrowSelection selection = sampleSelection();
        assertTrue(selection.toggleSelected(0, true));
        assertTrue(selection.isSelected(0));
        assertFalse(selection.toggleSelected(1, true));

        assertTrue(selection.tryStartPaying(true));
        assertTrue(selection.isPaying());
        assertFalse(selection.tryStartPaying(true));

        // All selection mutators must be ignored while paying is true.
        assertFalse(selection.toggleSelected(0, true));
        assertFalse(selection.toggleSelected(2, true));
        selection.selectAll(true);
        selection.clearSelection(true);
        assertTrue(selection.isSelected(0));
        assertFalse(selection.isSelected(2));
        assertFalse(selection.isSelected(3));

        selection.finishPaying();
        assertFalse(selection.isPaying());

        assertTrue(selection.toggleSelected(2, true));
        assertTrue(selection.isSelected(2));
        selection.selectAll(true);
        assertTrue(selection.isSelected(3));
        selection.clearSelection(true);
        assertFalse(selection.isSelected(0));

        // Escrow-level lock flags also work without Bukkit ItemStack initialization.
        long now = System.currentTimeMillis();
        DeathEscrow escrow =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0.0,
                        64.0,
                        0.0,
                        now,
                        now + 60_000L,
                        List.of(),
                        DeathEscrow.Status.OPEN);
        assertTrue(escrow.tryStartPaying());
        assertTrue(escrow.isPaying());
        assertFalse(escrow.tryStartPaying());
        escrow.finishPaying();
        assertFalse(escrow.isPaying());
    }

    @Test
    void snapshotSelectionPartitionsItemsWithoutDuplicationOrLoss() {
        DeathEscrowSelection selection = sampleSelection();
        List<String> items = Arrays.asList("a", null, "b", "c");
        assertTrue(selection.toggleSelected(0, true));
        assertTrue(selection.toggleSelected(3, true));
        assertTrue(selection.tryStartPaying(true));

        DeathEscrowSelection.Partition<String> snapshot =
                selection.snapshot(items, UnaryOperator.identity());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.selected().add("x"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.unselected().add("y"));

        assertEquals(List.of("a", "c"), snapshot.selected());
        assertEquals(List.of("b"), snapshot.unselected());

        Set<String> union = new HashSet<>(snapshot.selected());
        union.addAll(snapshot.unselected());
        assertEquals(Set.of("a", "b", "c"), union);
        assertEquals(3, snapshot.selected().size() + snapshot.unselected().size());

        // Verify partition invariance across none / partial / all selections.
        selection.finishPaying();
        selection.clearSelection(true);
        DeathEscrowSelection.Partition<String> none =
                selection.snapshot(items, UnaryOperator.identity());
        assertTrue(none.selected().isEmpty());
        assertEquals(List.of("a", "b", "c"), none.unselected());

        selection.selectAll(true);
        DeathEscrowSelection.Partition<String> all =
                selection.snapshot(items, UnaryOperator.identity());
        assertEquals(List.of("a", "b", "c"), all.selected());
        assertTrue(all.unselected().isEmpty());

        // Earlier snapshot remains unchanged.
        assertEquals(List.of("a", "c"), snapshot.selected());
        assertEquals(List.of("b"), snapshot.unselected());
    }

    @Test
    void guiListenerRejectsAllActionsWhilePaying() {
        for (String action : List.of("pay", "select_all", "clear", "later", "close", "noop", "info")) {
            assertEquals(
                    DeathKeepGuiListener.ClickDecision.REJECT_PAYING,
                    DeathKeepGuiListener.decideTopClick(true, true, true, action, 49),
                    action);
        }
        assertEquals(
                DeathKeepGuiListener.ClickDecision.REJECT_PAYING,
                DeathKeepGuiListener.decideTopClick(true, true, true, null, 0));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.REJECT_PAYING,
                DeathKeepGuiListener.decideTopClick(true, true, false, null, 10));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.CLOSE_VIEW,
                DeathKeepGuiListener.decideTopClick(false, true, true, "pay", 49));

        assertEquals(
                DeathKeepGuiListener.ClickDecision.PAY,
                DeathKeepGuiListener.decideTopClick(true, false, true, "pay", 49));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.SELECT_ALL,
                DeathKeepGuiListener.decideTopClick(true, false, true, "select_all", 47));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.CLEAR,
                DeathKeepGuiListener.decideTopClick(true, false, true, "clear", 48));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.LATER,
                DeathKeepGuiListener.decideTopClick(true, false, true, "later", 51));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.CLOSE_DROP,
                DeathKeepGuiListener.decideTopClick(true, false, true, "close", 53));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.TOGGLE_SLOT,
                DeathKeepGuiListener.decideTopClick(true, false, true, null, 0));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.IGNORE,
                DeathKeepGuiListener.decideTopClick(true, false, true, "noop", 50));
    }
}
