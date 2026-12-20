package dev.fugu.companion.client.emoji;

import java.util.Objects;

/**
 * Pure two-axis resolution for the chat emoji picker and {@code :name:} autocomplete
 * (B-296 contract §14.3 / §15.3 / §16.1 / §17.1 / §18.1, Dot 補記 4「絵文字の読替え」and
 * the r9 §2.5 condition table).
 *
 * <p>{@link #resolve(int, int, int, boolean, boolean, boolean, int)} is a pure function
 * (no side effects, no Minecraft types): the fabric side computes {@code inputTopY} from
 * {@code ChatMultilineText} + font line height and the vanilla key priority from
 * {@code CommandSuggestions.isVisible()} (conservative: visibility unavailable counts as
 * priority), then applies the returned auxiliary only at input entries. Rendering reads a
 * fresh resolution without applying anything.
 *
 * <p>Priority chain: <b>NO_FIT &gt; visibility unavailable &gt; VANILLA_SUPPRESSED</b>.
 * {@code availableHeight < 120} is NO_FIT. When visibility is unavailable the picker is
 * always {@code VANILLA_SUPPRESSED} (FRAME_ONLY: frame drawn, no entries, no input) except
 * under NO_FIT, and {@code vanillaKeyPriority} is forced true.
 *
 * <p>Invariants (enforced by the compact constructor): {@code pickerState != VALID} implies
 * {@code pickerVisibleRows == 0}; {@code autocompleteState != VALID} implies
 * {@code autocompleteRows == 0}. When {@code pickerOpen == false} the picker is never drawn,
 * whatever {@code pickerState} says (it remains a fit diagnostic for the open button).
 */
public record EmojiResolution(
        int screenWidth,
        int screenHeight,
        int inputTopY,
        boolean pickerOpen,
        PickerState pickerState,
        int pickerVisibleRows,
        EmojiPickerLayout.AnchoredPickerGeometry pickerGeometry,
        AutocompleteState autocompleteState,
        int autocompleteRows,
        EmojiPickerLayout.AnchoredAutocompleteGeometry autocompleteGeometry,
        boolean vanillaKeyPriority,
        boolean visibilityUnavailable,
        int anchorBottom,
        int availableHeight,
        int panelHeight,
        int matchCount) {

    /** Picker axis (mouse/draw): VALID = panel operable, NO_FIT = too short, VANILLA_SUPPRESSED = frame only. */
    public enum PickerState {
        VALID,
        NO_FIT,
        VANILLA_SUPPRESSED
    }

    /** Autocomplete axis (keys): NONE = nothing to show, VALID = rows shown, VANILLA_PRIORITY = vanilla wins. */
    public enum AutocompleteState {
        NONE,
        VALID,
        VANILLA_PRIORITY
    }

    /** Entry auxiliary the fabric side must apply (only at input entries, only while open). */
    public enum Auxiliary {
        NONE,
        /** NO_FIT: close picker, clear query/scroll, hide search box, refocus main input. */
        CLOSE,
        /** Vanilla conflict: keep pickerOpen, unfocus/uneditable search box (stays visible), refocus main input. */
        SUPPRESS
    }

    /** What an emoji-button click should do (judged after pure resolve, before auxiliary applies). */
    public enum ButtonAction {
        OPEN,
        CLOSE_NORMALLY,
        PASS_TO_VANILLA
    }

    /** Picker draw mode for the current resolution. */
    public enum DrawMode {
        NONE,
        NORMAL,
        FRAME_ONLY
    }

    /** What a click on the picker search box should do. */
    public enum SearchBoxClick {
        FOCUS_AND_CLICK,
        /** Row 3 (§17.1): consume (true) without focusing or forwarding to searchBox.mouseClicked. */
        CONSUME_ONLY,
        PASS_TO_VANILLA
    }

    /** Minimum usable height; below this the picker is NO_FIT (§12.3). */
    public static final int MIN_AVAILABLE_HEIGHT = EmojiPickerLayout.PICKER_MIN_AVAILABLE_HEIGHT;

    public EmojiResolution {
        Objects.requireNonNull(pickerState, "pickerState");
        Objects.requireNonNull(pickerGeometry, "pickerGeometry");
        Objects.requireNonNull(autocompleteState, "autocompleteState");
        Objects.requireNonNull(autocompleteGeometry, "autocompleteGeometry");
        if (visibilityUnavailable) {
            vanillaKeyPriority = true;
        }
        if (pickerState != PickerState.VALID) {
            pickerVisibleRows = 0;
        }
        if (autocompleteState != AutocompleteState.VALID) {
            autocompleteRows = 0;
        }
    }

    /**
     * Pure resolution. {@code vanillaKeyPriority} is the key-axis input (vanilla visible or
     * undeterminable); {@code vanillaVisibilityUnavailable} is the stronger diagnostic that
     * forces key priority and the FRAME_ONLY picker state. Search query / scroll position
     * are caller state and intentionally not inputs here.
     */
    public static EmojiResolution resolve(
            int screenWidth,
            int screenHeight,
            int inputTopY,
            boolean pickerOpen,
            boolean vanillaKeyPriority,
            boolean vanillaVisibilityUnavailable,
            int matchCount) {
        int anchorBottom = ChatOverlayAnchor.anchorBottom(inputTopY, screenHeight);
        int availableHeight = ChatOverlayAnchor.availableHeight(inputTopY, screenHeight);
        EmojiPickerLayout.AnchoredPickerGeometry picker =
                EmojiPickerLayout.pickerLayoutAnchored(screenWidth, screenHeight, inputTopY);
        EmojiPickerLayout.AnchoredAutocompleteGeometry autocomplete =
                EmojiPickerLayout.autocompleteLayoutAnchored(
                        screenWidth, screenHeight, matchCount, inputTopY);
        boolean keyPriority = vanillaKeyPriority || vanillaVisibilityUnavailable;

        PickerState pickerState;
        int pickerVisibleRows;
        if (availableHeight < MIN_AVAILABLE_HEIGHT) {
            pickerState = PickerState.NO_FIT;
            pickerVisibleRows = 0;
        } else if (keyPriority) {
            // Covers both "vanilla visible (rect unavailable conservative)" and
            // "visibility unavailable": frame stays, entries/input suppressed.
            pickerState = PickerState.VANILLA_SUPPRESSED;
            pickerVisibleRows = 0;
        } else {
            pickerState = PickerState.VALID;
            pickerVisibleRows = picker.visibleRows();
        }

        AutocompleteState autocompleteState;
        int autocompleteRows;
        if (pickerOpen) {
            autocompleteState = AutocompleteState.NONE;
            autocompleteRows = 0;
        } else if (keyPriority) {
            autocompleteState = AutocompleteState.VANILLA_PRIORITY;
            autocompleteRows = 0;
        } else if (autocomplete.valid()) {
            autocompleteState = AutocompleteState.VALID;
            autocompleteRows = autocomplete.rowCount();
        } else {
            autocompleteState = AutocompleteState.NONE;
            autocompleteRows = 0;
        }

        return new EmojiResolution(
                screenWidth,
                screenHeight,
                inputTopY,
                pickerOpen,
                pickerState,
                pickerVisibleRows,
                picker,
                autocompleteState,
                autocompleteRows,
                autocomplete,
                keyPriority,
                vanillaVisibilityUnavailable,
                anchorBottom,
                availableHeight,
                picker.panelHeight(),
                Math.max(0, matchCount));
    }

    /** True when the anchored picker height fits ({@code availableHeight >= 120}). */
    public boolean fits() {
        return availableHeight >= MIN_AVAILABLE_HEIGHT;
    }

    /** True when the picker is open but suppressed: draw the frame only, no entries/input. */
    public boolean frameOnly() {
        return pickerOpen && pickerState == PickerState.VANILLA_SUPPRESSED;
    }

    /** Picker draw mode: closed or NO_FIT draws nothing; suppressed draws the frame only. */
    public DrawMode drawMode() {
        if (!pickerOpen || pickerState == PickerState.NO_FIT) {
            return DrawMode.NONE;
        }
        return pickerState == PickerState.VANILLA_SUPPRESSED ? DrawMode.FRAME_ONLY : DrawMode.NORMAL;
    }

    /** Auxiliary to apply at an input entry. Closed pickers never transition state. */
    public Auxiliary auxiliary() {
        if (!pickerOpen) {
            return Auxiliary.NONE;
        }
        return switch (pickerState) {
            case NO_FIT -> Auxiliary.CLOSE;
            case VANILLA_SUPPRESSED -> Auxiliary.SUPPRESS;
            case VALID -> Auxiliary.NONE;
        };
    }

    /** Closed-state open gate: fit + no vanilla key priority + visibility determinable (r9 §2.5). */
    public boolean canOpenFromClosed() {
        return !pickerOpen
                && pickerState == PickerState.VALID
                && !vanillaKeyPriority
                && !visibilityUnavailable;
    }

    /**
     * Emoji-button click outcome. While open the button is the explicit-close exception in
     * every state (normal close, query/scroll kept) and is judged before auxiliary applies,
     * so NO_FIT-open also closes normally instead of being cleared by the close auxiliary.
     */
    public ButtonAction buttonClickAction() {
        if (pickerOpen) {
            return ButtonAction.CLOSE_NORMALLY;
        }
        return canOpenFromClosed() ? ButtonAction.OPEN : ButtonAction.PASS_TO_VANILLA;
    }

    /**
     * Escape pre-apply exception: while the picker is open (VALID, VANILLA_SUPPRESSED /
     * FRAME_ONLY, or NO_FIT without applying the close auxiliary) Escape closes the picker
     * normally keeping chat open. When closed, Escape belongs to autocomplete/vanilla.
     */
    public boolean escapeShouldCloseNormally() {
        return pickerOpen;
    }

    /** True when Fugu autocomplete keys (Up/Down/Tab/confirm) may be consumed. */
    public boolean consumesAutocompleteKeys() {
        return !pickerOpen && autocompleteState == AutocompleteState.VALID;
    }

    /** True when picker keys/scroll/clicks may be consumed (open VALID without vanilla priority). */
    public boolean consumesPickerKeys() {
        return pickerOpen && pickerState == PickerState.VALID && !vanillaKeyPriority;
    }

    /**
     * Key-axis block for Fugu candidate keys and multiline Up/Down. The Escape exception
     * applies only while the picker is suppressed open ({@link #escapeShouldCloseNormally});
     * when the picker is closed and autocomplete is VANILLA_PRIORITY, Escape also passes
     * through to vanilla.
     */
    public boolean vanillaPriorityBlocksFuguKeys() {
        return vanillaKeyPriority;
    }

    /** §17.1 refocus predicate: open VALID with the search box available (entry-side use only). */
    public boolean shouldRefocusSearch() {
        return pickerOpen && pickerState == PickerState.VALID && !vanillaKeyPriority;
    }

    /** Search-box click behaviour: row-3 consume-only under vanilla priority, focus+forward when valid. */
    public SearchBoxClick searchBoxClick() {
        if (!pickerOpen) {
            return SearchBoxClick.PASS_TO_VANILLA;
        }
        return switch (pickerState) {
            case VALID -> SearchBoxClick.FOCUS_AND_CLICK;
            case VANILLA_SUPPRESSED -> SearchBoxClick.CONSUME_ONLY;
            case NO_FIT -> SearchBoxClick.PASS_TO_VANILLA;
        };
    }
}
