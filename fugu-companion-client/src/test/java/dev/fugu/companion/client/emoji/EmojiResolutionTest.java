package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.emoji.EmojiResolution.AutocompleteState;
import dev.fugu.companion.client.emoji.EmojiResolution.Auxiliary;
import dev.fugu.companion.client.emoji.EmojiResolution.ButtonAction;
import dev.fugu.companion.client.emoji.EmojiResolution.DrawMode;
import dev.fugu.companion.client.emoji.EmojiResolution.PickerState;
import dev.fugu.companion.client.emoji.EmojiResolution.SearchBoxClick;
import org.junit.jupiter.api.Test;

/**
 * B-296 r9 §2.5 condition table for {@link EmojiResolution}: NO_FIT boundary (119/120),
 * visibility unavailable open/closed, Escape×NO_FIT pre-apply exception, the four button
 * cases, row-3 search-box click, autocomplete vanilla priority, and the row invariants.
 */
class EmojiResolutionTest {

    private static final int SW = 640;
    private static final int SH = 400;

    /** inputTopY giving availableHeight 125 at SH=400 (anchorBottom=127 < sh-40=360). */
    private static int inputTopForAvailable(int availableHeight) {
        // availableHeight = anchorBottom - 4, anchorBottom = inputTopY - 2 (below the HUD line).
        return availableHeight + 4 + ChatOverlayAnchor.INPUT_GAP;
    }

    private static EmojiResolution resolve(
            int inputTopY, boolean pickerOpen, boolean vanillaKeyPriority, boolean unavailable, int matches) {
        return EmojiResolution.resolve(SW, SH, inputTopY, pickerOpen, vanillaKeyPriority, unavailable, matches);
    }

    @Test
    void noFitBoundary119And120() {
        EmojiResolution at119 = resolve(inputTopForAvailable(119), true, false, false, 0);
        assertEquals(119, at119.availableHeight());
        assertEquals(PickerState.NO_FIT, at119.pickerState());
        assertEquals(0, at119.pickerVisibleRows());
        assertFalse(at119.fits());
        assertEquals(DrawMode.NONE, at119.drawMode());
        assertEquals(Auxiliary.CLOSE, at119.auxiliary());

        EmojiResolution at120 = resolve(inputTopForAvailable(120), true, false, false, 0);
        assertEquals(120, at120.availableHeight());
        assertEquals(PickerState.VALID, at120.pickerState());
        assertEquals(1, at120.pickerVisibleRows());
        assertTrue(at120.fits());
        assertEquals(DrawMode.NORMAL, at120.drawMode());
        assertEquals(Auxiliary.NONE, at120.auxiliary());
        assertEquals(at120.anchorBottom(), at120.pickerGeometry().panel().bottom());
    }

    @Test
    void visibilityUnavailableClosedNeverOpensAndPassesToVanilla() {
        EmojiResolution closed = resolve(300, false, false, true, 4);
        assertTrue(closed.visibilityUnavailable());
        // Unavailable forces key priority even when the caller passed false.
        assertTrue(closed.vanillaKeyPriority());
        assertEquals(PickerState.VANILLA_SUPPRESSED, closed.pickerState());
        assertEquals(0, closed.pickerVisibleRows());
        assertEquals(DrawMode.NONE, closed.drawMode());
        assertEquals(Auxiliary.NONE, closed.auxiliary());
        assertFalse(closed.canOpenFromClosed());
        assertEquals(ButtonAction.PASS_TO_VANILLA, closed.buttonClickAction());
        assertFalse(closed.escapeShouldCloseNormally());
        assertEquals(AutocompleteState.VANILLA_PRIORITY, closed.autocompleteState());
        assertEquals(0, closed.autocompleteRows());
        assertFalse(closed.consumesAutocompleteKeys());
    }

    @Test
    void visibilityUnavailableOpenIsFrameOnlyWithExplicitCloseExceptions() {
        EmojiResolution open = resolve(300, true, false, true, 4);
        assertEquals(PickerState.VANILLA_SUPPRESSED, open.pickerState());
        assertTrue(open.frameOnly());
        assertEquals(DrawMode.FRAME_ONLY, open.drawMode());
        assertEquals(0, open.pickerVisibleRows());
        // Anchored geometry still describes the frame to draw.
        assertTrue(open.pickerGeometry().valid());
        assertEquals(Auxiliary.SUPPRESS, open.auxiliary());
        assertFalse(open.consumesPickerKeys());
        assertFalse(open.consumesAutocompleteKeys());
        assertTrue(open.vanillaPriorityBlocksFuguKeys());
        assertTrue(open.escapeShouldCloseNormally());
        assertEquals(ButtonAction.CLOSE_NORMALLY, open.buttonClickAction());
        assertEquals(SearchBoxClick.CONSUME_ONLY, open.searchBoxClick());
        assertFalse(open.shouldRefocusSearch());
    }

    @Test
    void noFitBeatsVisibilityUnavailable() {
        EmojiResolution open = resolve(inputTopForAvailable(119), true, true, true, 4);
        assertEquals(PickerState.NO_FIT, open.pickerState());
        assertEquals(Auxiliary.CLOSE, open.auxiliary());
        assertEquals(DrawMode.NONE, open.drawMode());
        assertFalse(open.frameOnly());
    }

    @Test
    void escapeTimesNoFitIsPreApplyException() {
        EmojiResolution openNoFit = resolve(inputTopForAvailable(100), true, false, false, 0);
        assertEquals(PickerState.NO_FIT, openNoFit.pickerState());
        // Judged before the close auxiliary applies: normal close, query/scroll kept by caller.
        assertTrue(openNoFit.escapeShouldCloseNormally());
        assertEquals(ButtonAction.CLOSE_NORMALLY, openNoFit.buttonClickAction());
        // Non_escape events still get the close auxiliary + false.
        assertEquals(Auxiliary.CLOSE, openNoFit.auxiliary());
        assertFalse(openNoFit.consumesPickerKeys());
        assertEquals(SearchBoxClick.PASS_TO_VANILLA, openNoFit.searchBoxClick());
    }

    @Test
    void buttonFourCases() {
        // Closed, fit, no vanilla priority -> open (true).
        EmojiResolution closedValid = resolve(300, false, false, false, 0);
        assertEquals(ButtonAction.OPEN, closedValid.buttonClickAction());
        assertTrue(closedValid.canOpenFromClosed());

        // Closed, vanilla priority -> open refused (false to vanilla).
        EmojiResolution closedPriority = resolve(300, false, true, false, 0);
        assertEquals(ButtonAction.PASS_TO_VANILLA, closedPriority.buttonClickAction());
        assertFalse(closedPriority.canOpenFromClosed());

        // Closed, NO_FIT -> open refused.
        EmojiResolution closedNoFit = resolve(inputTopForAvailable(119), false, false, false, 0);
        assertEquals(PickerState.NO_FIT, closedNoFit.pickerState());
        assertEquals(ButtonAction.PASS_TO_VANILLA, closedNoFit.buttonClickAction());

        // Open -> normal close in every state (VALID / SUPPRESSED / NO_FIT).
        assertEquals(ButtonAction.CLOSE_NORMALLY, resolve(300, true, false, false, 0).buttonClickAction());
        assertEquals(ButtonAction.CLOSE_NORMALLY, resolve(300, true, true, false, 0).buttonClickAction());
        assertEquals(
                ButtonAction.CLOSE_NORMALLY,
                resolve(inputTopForAvailable(119), true, false, false, 0).buttonClickAction());
        assertEquals(ButtonAction.CLOSE_NORMALLY, resolve(300, true, false, true, 0).buttonClickAction());
    }

    @Test
    void row3SearchBoxClickConsumeOnlyWithoutFocus() {
        // Open + vanillaKeyPriority (visibility determinable) -> suppressed frame, consume-only click.
        EmojiResolution suppressed = resolve(300, true, true, false, 0);
        assertEquals(PickerState.VANILLA_SUPPRESSED, suppressed.pickerState());
        assertEquals(SearchBoxClick.CONSUME_ONLY, suppressed.searchBoxClick());
        assertEquals(Auxiliary.SUPPRESS, suppressed.auxiliary());

        // Open VALID -> focus + forward as before.
        EmojiResolution valid = resolve(300, true, false, false, 0);
        assertEquals(SearchBoxClick.FOCUS_AND_CLICK, valid.searchBoxClick());
        assertTrue(valid.shouldRefocusSearch());
        assertTrue(valid.consumesPickerKeys());

        // Closed -> search box is not interactive at all.
        assertEquals(SearchBoxClick.PASS_TO_VANILLA, resolve(300, false, false, false, 0).searchBoxClick());
    }

    @Test
    void autocompleteVanillaPriorityBlocksAllKeysIncludingEscape() {
        EmojiResolution priority = resolve(300, false, true, false, 5);
        assertEquals(AutocompleteState.VANILLA_PRIORITY, priority.autocompleteState());
        assertEquals(0, priority.autocompleteRows());
        assertFalse(priority.consumesAutocompleteKeys());
        // Closed with VANILLA_PRIORITY: Escape is not a picker close, it goes to vanilla.
        assertFalse(priority.escapeShouldCloseNormally());
        assertTrue(priority.vanillaPriorityBlocksFuguKeys());
        // Anchored autocomplete geometry is still returned as a diagnostic.
        assertEquals(5, priority.autocompleteGeometry().rowCount());
    }

    @Test
    void autocompleteValidRowsAreTruncatedByHeight() {
        EmojiResolution valid = resolve(300, false, false, false, 10);
        assertEquals(AutocompleteState.VALID, valid.autocompleteState());
        assertEquals(6, valid.autocompleteRows());
        assertTrue(valid.consumesAutocompleteKeys());
        assertFalse(valid.vanillaKeyPriority());

        EmojiResolution none = resolve(300, false, false, false, 0);
        assertEquals(AutocompleteState.NONE, none.autocompleteState());
        assertEquals(0, none.autocompleteRows());

        // Tiny available height: no autocomplete row fits even with matches.
        EmojiResolution cramped = resolve(inputTopForAvailable(10), false, false, false, 5);
        assertEquals(AutocompleteState.NONE, cramped.autocompleteState());
        assertEquals(0, cramped.autocompleteRows());
    }

    @Test
    void rowInvariantsHoldInEveryBranch() {
        EmojiResolution[] cases = {
            resolve(300, true, false, false, 5),
            resolve(300, true, true, false, 5),
            resolve(300, true, false, true, 5),
            resolve(inputTopForAvailable(119), true, false, false, 5),
            resolve(300, false, false, false, 5),
            resolve(300, false, true, false, 5),
            resolve(300, false, false, true, 5),
            resolve(inputTopForAvailable(119), false, false, false, 5),
            resolve(inputTopForAvailable(10), false, false, false, 5),
        };
        for (EmojiResolution r : cases) {
            if (r.pickerState() != PickerState.VALID) {
                assertEquals(0, r.pickerVisibleRows(), "picker rows invariant: " + r);
            }
            if (r.autocompleteState() != AutocompleteState.VALID) {
                assertEquals(0, r.autocompleteRows(), "autocomplete rows invariant: " + r);
            }
            if (!r.pickerOpen()) {
                assertEquals(DrawMode.NONE, r.drawMode(), "closed picker draws nothing: " + r);
                assertEquals(Auxiliary.NONE, r.auxiliary(), "closed picker applies nothing: " + r);
            }
            if (r.visibilityUnavailable()) {
                assertTrue(r.vanillaKeyPriority(), "unavailable forces priority: " + r);
                if (r.fits()) {
                    assertEquals(PickerState.VANILLA_SUPPRESSED, r.pickerState(), "unavailable suppressed: " + r);
                }
            }
        }
    }

    @Test
    void openValidDrawsNormalRowsAndPanelEndsOnAnchor() {
        EmojiResolution open = resolve(340, true, false, false, 0);
        assertEquals(PickerState.VALID, open.pickerState());
        assertTrue(open.pickerVisibleRows() >= 1 && open.pickerVisibleRows() <= 4);
        assertEquals(DrawMode.NORMAL, open.drawMode());
        assertEquals(open.pickerGeometry().visibleRows(), open.pickerVisibleRows());
        assertTrue(open.escapeShouldCloseNormally());
        // While open the autocomplete axis is owned by the picker.
        assertEquals(AutocompleteState.NONE, open.autocompleteState());
        assertEquals(0, open.autocompleteRows());
    }
}
