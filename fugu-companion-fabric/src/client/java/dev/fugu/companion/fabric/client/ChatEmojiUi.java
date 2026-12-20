package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Entry;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState.InsertResult;
import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.client.emoji.EmojiPickerLayout.AnchoredPickerGeometry;
import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;
import dev.fugu.companion.client.emoji.EmojiResolution;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.DiscordEmojiTextureCache.TextureSample;
import dev.fugu.companion.fabric.client.mixin.ChatScreenAccessor;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

/**
 * Vanilla-stone Emoji Picker popup and {@code :name:} autocomplete overlay inside {@link ChatScreen}.
 * Strictly follows {@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md} v2.
 *
 * <p>B-296: every input entry (init / after-initial-focus / edited / key / scroll / click)
 * re-resolves the pure {@link EmojiResolution} and applies its auxiliary there (close for
 * NO_FIT, suppress for vanilla conflict). {@code render} only reads a fresh pure resolution:
 * it never applies auxiliaries, never recomputes autocomplete and never clamps scroll state.
 * Vanilla visibility comes from {@code CommandSuggestions.isVisible()} via
 * {@link ChatScreenAccessor}; undeterminable visibility is conservative (key priority,
 * FRAME_ONLY picker, no autocomplete).
 */
public final class ChatEmojiUi {
    private static boolean pickerOpen;
    private static int scrollRow;
    private static EditBox searchBox;
    private static String searchQuery = "";
    private static ChatScreen activeScreen;
    private static EditBox activeChatInput;
    private static Integer hoverOverrideX;
    private static Integer hoverOverrideY;
    private static final java.util.Random FACE_RANDOM = new java.util.Random();
    private static int chatButtonFaceIndex;

    private static String activeQuery;
    private static String dismissedQuerySpan;
    private static List<Entry> autocompleteMatches = List.of();
    private static int autocompleteIndex;

    /** Last entry-applied resolution (render never overwrites it). */
    private static EmojiResolution lastResolution;
    /** True while a suppress auxiliary is in effect; cleared on key/click recovery refocus. */
    private static boolean suppressedApplied;

    private enum EntryKind {
        INIT,
        AFTER_FOCUS,
        EDITED,
        KEY,
        SCROLL,
        CLICK,
        TEST
    }

    private ChatEmojiUi() {}

    public static void onChatInit(ChatScreen screen, EditBox chatInput) {
        if (screen == null || chatInput == null) {
            return;
        }
        chatButtonFaceIndex = ChatInputIcons.pickFaceIndex(FACE_RANDOM);
        activeScreen = screen;
        activeChatInput = chatInput;
        chatInput.setWidth(VoiceUiLayout.chatInputWidth(screen.width, screen.height));
        Font font = Minecraft.getInstance().font;
        int inputTopY = computeInputTopY(screen, chatInput);
        AnchoredPickerGeometry anchored =
                EmojiPickerLayout.pickerLayoutAnchored(screen.width, screen.height, inputTopY);
        Rect sb =
                anchored.valid()
                        ? anchored.searchBox()
                        : EmojiPickerLayout.pickerLayout(screen.width, screen.height).searchBox();
        searchBox =
                new EditBox(
                        font,
                        sb.x() + 3,
                        sb.y() + 3,
                        Math.max(20, sb.width() - 6),
                        Math.max(8, sb.height() - 4),
                        Component.literal("絵文字検索"));
        searchBox.setBordered(false);
        searchBox.setMaxLength(32);
        searchBox.setTextColor(McUiPalette.DARK_TEXT_PRIMARY);
        searchBox.setTextShadow(true);
        searchBox.setHint(Component.literal("検索...").withStyle(ChatFormatting.GRAY));
        searchBox.setValue(searchQuery);
        searchBox.setResponder(
                q -> {
                    searchQuery = q == null ? "" : q;
                    scrollRow = 0;
                });
        searchBox.setVisible(pickerOpen);
        searchBox.setEditable(pickerOpen);
        updateAutocomplete(chatInput.getValue(), chatInput.getCursorPosition());
        // Entry apply point: searchBox exists, focus not yet given. Suppressed/NO_FIT
        // auxiliaries run here so an unfocusable search box is never focused below.
        EmojiResolution resolution = applyEntry(screen, chatInput, EntryKind.INIT);
        if (resolution.shouldRefocusSearch()) {
            focusSearchBox(screen, chatInput);
        }
    }

    public static void onAfterSetInitialFocus(ChatScreen screen, EditBox chatInput) {
        if (screen == null || chatInput == null) {
            return;
        }
        EmojiResolution resolution = applyEntry(screen, chatInput, EntryKind.AFTER_FOCUS);
        if (resolution.shouldRefocusSearch() && searchBox != null) {
            focusSearchBox(screen, chatInput);
        }
    }

    public static void onChatRemoved() {
        pickerOpen = false;
        scrollRow = 0;
        searchQuery = "";
        searchBox = null;
        activeScreen = null;
        activeChatInput = null;
        hoverOverrideX = null;
        hoverOverrideY = null;
        activeQuery = null;
        dismissedQuerySpan = null;
        autocompleteMatches = List.of();
        autocompleteIndex = 0;
        lastResolution = null;
        suppressedApplied = false;
    }

    public static void onChatEdited(EditBox chatInput) {
        if (chatInput == null) {
            return;
        }
        updateAutocomplete(chatInput.getValue(), chatInput.getCursorPosition());
        if (activeScreen != null) {
            // Edited entry: auxiliaries apply, but refocus is deferred to the next key/click.
            applyEntry(activeScreen, chatInput, EntryKind.EDITED);
        }
    }

    public static boolean onKeyPressed(ChatScreen screen, EditBox chatInput, KeyEvent event) {
        if (screen == null || chatInput == null || event == null) {
            return false;
        }
        if (pickerOpen) {
            EmojiResolution resolution = pureResolve(screen, chatInput, true);
            if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
                // Pre-apply exception (also covers Escape×NO_FIT): normal close, query kept.
                if (resolution.escapeShouldCloseNormally()) {
                    setPickerOpen(screen, chatInput, false);
                    return true;
                }
                return false;
            }
            applyResolution(resolution, screen, chatInput, EntryKind.KEY);
            if (resolution.auxiliary() == EmojiResolution.Auxiliary.CLOSE) {
                return false;
            }
            if (resolution.pickerState() == EmojiResolution.PickerState.VANILLA_SUPPRESSED
                    || resolution.vanillaKeyPriority()) {
                // FRAME_ONLY / suppressed: no key consumption (Escape handled above).
                return false;
            }
            if (searchBox != null && searchBox.isFocused()) {
                if (!event.isConfirmation() && event.key() != GLFW.GLFW_KEY_TAB) {
                    searchBox.keyPressed(event);
                }
                return true;
            }
            return true;
        }
        updateAutocomplete(chatInput.getValue(), chatInput.getCursorPosition());
        EmojiResolution resolution = pureResolve(screen, chatInput, true);
        applyResolution(resolution, screen, chatInput, EntryKind.KEY);
        if (resolution.autocompleteState() == EmojiResolution.AutocompleteState.VANILLA_PRIORITY) {
            // Vanilla priority: Fugu candidate keys (incl. Escape) pass through to vanilla.
            return false;
        }
        if (resolution.autocompleteState() != EmojiResolution.AutocompleteState.VALID
                || autocompleteMatches.isEmpty()) {
            return false;
        }
        int bound = Math.min(autocompleteMatches.size(), resolution.autocompleteRows());
        if (bound <= 0) {
            return false;
        }
        int key = event.key();
        if (key == GLFW.GLFW_KEY_UP) {
            autocompleteIndex = (autocompleteIndex - 1 + bound) % bound;
            return true;
        }
        if (key == GLFW.GLFW_KEY_DOWN) {
            autocompleteIndex = (autocompleteIndex + 1) % bound;
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            dismissedQuerySpan = activeQueryKey(chatInput.getValue(), chatInput.getCursorPosition());
            autocompleteMatches = List.of();
            return true;
        }
        // B-288: Shift+Enter is a newline in the main input, never an autocomplete confirm.
        if (key == GLFW.GLFW_KEY_TAB || (event.isConfirmation() && !event.hasShiftDown())) {
            Entry chosen =
                    autocompleteMatches.get(Math.min(autocompleteIndex, bound - 1));
            applyEmojiSelection(chatInput, chosen);
            return true;
        }
        return false;
    }

    /** MixIn guard: true when vanilla candidate visibility blocks Fugu/multiline Up-Down handling. */
    public static boolean vanillaPriorityBlocksFuguKeys(ChatScreen screen) {
        if (screen == null) {
            return true;
        }
        return probeVanilla(screen).keyPriority();
    }

    public static boolean onMouseScrolled(
            ChatScreen screen, double mouseX, double mouseY, double scrollY) {
        if (screen == null) {
            return false;
        }
        EmojiResolution resolution = pureResolve(screen, activeChatInput, true);
        if (!pickerOpen) {
            return false;
        }
        applyResolution(resolution, screen, activeChatInput, EntryKind.SCROLL);
        if (resolution.auxiliary() != EmojiResolution.Auxiliary.NONE
                || resolution.pickerState() != EmojiResolution.PickerState.VALID) {
            return false;
        }
        AnchoredPickerGeometry geom = resolution.pickerGeometry();
        if (!geom.panel().contains(mouseX, mouseY)) {
            return false;
        }
        List<Entry> filtered = DiscordEmojiClientState.get().searchUsable(searchQuery, 512);
        int delta = scrollY > 0 ? -1 : (scrollY < 0 ? 1 : 0);
        scrollRow =
                EmojiPickerLayout.clampScrollRow(
                        scrollRow + delta, filtered.size(), resolution.pickerVisibleRows());
        return true;
    }

    public static boolean onMouseClicked(
            ChatScreen screen, EditBox chatInput, MouseButtonEvent event, boolean doubleClick) {
        if (screen == null || chatInput == null || event == null || event.button() != 0) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        // Button is judged after pure resolve but before any auxiliary applies (r9 §2.5).
        EmojiResolution resolution = pureResolve(screen, chatInput, true);
        Rect btn = EmojiPickerLayout.chatEmojiButtonRect(screen.width, screen.height);
        if (btn.contains(mx, my)) {
            return switch (resolution.buttonClickAction()) {
                case OPEN -> {
                    setPickerOpen(screen, chatInput, true);
                    yield true;
                }
                case CLOSE_NORMALLY -> {
                    setPickerOpen(screen, chatInput, false);
                    yield true;
                }
                case PASS_TO_VANILLA -> false;
            };
        }
        if (pickerOpen) {
            AnchoredPickerGeometry geom = resolution.pickerGeometry();
            applyResolution(resolution, screen, chatInput, EntryKind.CLICK);
            if (resolution.auxiliary() == EmojiResolution.Auxiliary.CLOSE) {
                return false;
            }
            if (resolution.pickerState() == EmojiResolution.PickerState.VANILLA_SUPPRESSED) {
                // Row 3 (§17.1): consume search-box clicks without focusing or forwarding.
                if (resolution.searchBoxClick() == EmojiResolution.SearchBoxClick.CONSUME_ONLY
                        && geom.valid()
                        && geom.searchBox().contains(mx, my)) {
                    return true;
                }
                return false;
            }
            if (geom.animToggle().contains(mx, my)) {
                DiscordEmojiClientState.get().toggleUserAnimated();
                ChatEmojiRenderer.requestRefresh();
                return true;
            }
            if (geom.searchBox().contains(mx, my) && searchBox != null) {
                focusSearchBox(screen, chatInput);
                searchBox.mouseClicked(event, doubleClick);
                return true;
            }
            List<Entry> recents = DiscordEmojiClientState.get().recentEntries();
            int recentIdx = geom.recentIndexAt(mx, my, recents.size());
            if (recentIdx >= 0) {
                applyEmojiSelection(chatInput, recents.get(recentIdx));
                setPickerOpen(screen, chatInput, false);
                return true;
            }
            List<Entry> filtered = DiscordEmojiClientState.get().searchUsable(searchQuery, 512);
            int gridIdx = geom.gridIndexAt(mx, my, scrollRow, filtered.size());
            if (gridIdx >= 0) {
                applyEmojiSelection(chatInput, filtered.get(gridIdx));
                setPickerOpen(screen, chatInput, false);
                return true;
            }
            if (geom.panel().contains(mx, my)) {
                return true;
            }
            // VALID panel-outside click: normal close (false above the input itself).
            setPickerOpen(screen, chatInput, false);
            return !chatInput.isMouseOver(mx, my);
        }
        updateAutocomplete(chatInput.getValue(), chatInput.getCursorPosition());
        EmojiResolution closed = pureResolve(screen, chatInput, true);
        applyResolution(closed, screen, chatInput, EntryKind.CLICK);
        if (closed.autocompleteState() == EmojiResolution.AutocompleteState.VALID
                && !autocompleteMatches.isEmpty()) {
            int rowIdx = closed.autocompleteGeometry().rowIndexAt(mx, my);
            if (rowIdx >= 0 && rowIdx < closed.autocompleteRows() && rowIdx < autocompleteMatches.size()) {
                applyEmojiSelection(chatInput, autocompleteMatches.get(rowIdx));
                return true;
            }
        }
        return false;
    }

    public static void render(
            ChatScreen screen,
            EditBox chatInput,
            GuiGraphicsExtractor g,
            Font font,
            int mouseX,
            int mouseY,
            float partialTick) {
        if (screen == null || chatInput == null || g == null || font == null) {
            return;
        }
        renderChatButton(screen, g, font, mouseX, mouseY);
        // Pure read-only resolution: no auxiliary applies, no autocomplete recompute,
        // no scroll clamp mutation (clamping happens at input entries).
        EmojiResolution resolution = pureResolve(screen, chatInput, false);
        if (pickerOpen) {
            switch (resolution.drawMode()) {
                case NORMAL -> renderPicker(screen, g, font, mouseX, mouseY, partialTick, resolution);
                case FRAME_ONLY -> renderPickerFrameOnly(g, font, resolution);
                case NONE -> {
                    // NO_FIT (or closed geometry): draw nothing.
                }
            }
            return;
        }
        if (resolution.autocompleteState() == EmojiResolution.AutocompleteState.VALID
                && !autocompleteMatches.isEmpty()) {
            renderAutocomplete(screen, g, font, mouseX, mouseY, resolution);
        }
    }

    private static void renderChatButton(
            ChatScreen screen, GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        Rect btn = EmojiPickerLayout.chatEmojiButtonRect(screen.width, screen.height);
        boolean hovered = btn.contains(mouseX, mouseY);
        int bg = (pickerOpen || hovered) ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG;
        int outline =
                (pickerOpen || hovered)
                        ? McUiPalette.CARD_OUTLINE_HOVER
                        : McUiPalette.CARD_OUTLINE;
        g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), bg);
        g.outline(btn.x(), btn.y(), btn.width(), btn.height(), outline);
        ChatInputIcons.drawFace(
                g, chatButtonFaceIndex, btn.x(), btn.y(), btn.width(), btn.height(), McUiPalette.TEXT_PRIMARY);
        if (hovered && !pickerOpen) {
            g.setComponentTooltipForNextFrame(
                    font, List.of(Component.literal("サーバー絵文字ピッカー")), mouseX, mouseY);
        }
    }

    private static void renderPicker(
            ChatScreen screen,
            GuiGraphicsExtractor g,
            Font font,
            int mouseX,
            int mouseY,
            float partialTick,
            EmojiResolution resolution) {
        AnchoredPickerGeometry geom = resolution.pickerGeometry();
        Rect panel = geom.panel();
        McGuiChrome.drawTexturedContainerPanel(
                g, panel.x(), panel.y(), panel.width(), panel.height());
        if (panel.width() > 6 && panel.height() > 6) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.STONE_BLOCK_TEX,
                    panel.x() + 3,
                    panel.y() + 3,
                    panel.width() - 6,
                    panel.height() - 6,
                    16,
                    0x22FFFFFF);
        }

        // Title + anim toggle pill
        Rect hdr = geom.header();
        g.text(font, "絵文字", hdr.x(), hdr.y() + 2, McUiPalette.TEXT_TITLE, false);
        Rect animRect = geom.animToggle();
        boolean animHovered = animRect.contains(mouseX, mouseY);
        boolean userAnim = DiscordEmojiClientState.get().userAnimated();
        boolean serverAnim = DiscordEmojiClientState.get().catalog().animatedEnabled();
        boolean animActive = userAnim && serverAnim;
        g.fill(
                animRect.x(),
                animRect.y(),
                animRect.right(),
                animRect.bottom(),
                animHovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
        g.outline(
                animRect.x(),
                animRect.y(),
                animRect.width(),
                animRect.height(),
                animHovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
        String animLabel = animActive ? "アニメ:ON" : "アニメ:OFF";
        int animTextColor =
                !serverAnim
                        ? McUiPalette.DISABLED_BTN_TEXT
                        : (animActive ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY);
        int alx = animRect.x() + Math.max(2, (animRect.width() - font.width(animLabel)) / 2);
        int aly = animRect.y() + Math.max(1, (animRect.height() - 8) / 2);
        g.text(font, animLabel, alx, aly, animTextColor, false);

        // Search well + single-pass EditBox render
        Rect sb = geom.searchBox();
        McGuiChrome.drawDarkCounter(g, sb.x(), sb.y(), sb.width(), sb.height());
        if (searchBox != null) {
            syncSearchBoxRect(sb);
            searchBox.extractRenderState(g, mouseX, mouseY, partialTick);
        }

        // Recent row
        g.text(font, "最近", geom.header().x(), geom.recentLabelY(), McUiPalette.TEXT_SECONDARY, false);
        List<Entry> recents = DiscordEmojiClientState.get().recentEntries();
        int recentCols = EmojiPickerLayout.PICKER_MAX_RECENT;
        Rect rw = geom.recentWell();
        McGuiChrome.drawInsetWell(g, rw.x(), rw.y(), rw.width(), rw.height(), McUiPalette.WELL_BG);
        Entry hoveredEntry = null;
        long nowMs = System.currentTimeMillis();
        for (int i = 0; i < recentCols; i++) {
            Rect cell = geom.recentCellRect(i);
            Entry e = i < recents.size() ? recents.get(i) : null;
            boolean hovered = e != null && cell.contains(mouseX, mouseY);
            if (hovered) {
                hoveredEntry = e;
            }
            drawEmojiCell(g, font, cell, e, hovered, nowMs);
        }

        // Main 6-col scrollable grid (dynamically sized and scissored inside panel)
        g.text(font, "一覧", geom.header().x(), geom.gridLabelY(), McUiPalette.TEXT_SECONDARY, false);
        Rect gw = geom.gridWell();
        McGuiChrome.drawInsetWell(g, gw.x(), gw.y(), gw.width(), gw.height(), McUiPalette.WELL_BG);
        List<Entry> filtered = DiscordEmojiClientState.get().searchUsable(searchQuery, 512);
        int visRows = resolution.pickerVisibleRows();
        int effectiveScrollRow =
                EmojiPickerLayout.clampScrollRow(scrollRow, filtered.size(), visRows);
        int startIdx = effectiveScrollRow * EmojiPickerLayout.PICKER_COLS;
        int visibleCount = EmojiPickerLayout.PICKER_COLS * visRows;
        Rect gr = geom.grid();
        // Visual QA (B-296): with no matches, skip the empty slot cells entirely so the
        // centered empty message sits on the plain well background instead of grid lines.
        if (!filtered.isEmpty()) {
            g.enableScissor(gr.x(), gr.y(), gr.right(), gr.bottom());
            try {
                for (int slot = 0; slot < visibleCount; slot++) {
                    Rect cell = geom.gridCellRect(slot);
                    int idx = startIdx + slot;
                    Entry e = idx < filtered.size() ? filtered.get(idx) : null;
                    boolean hovered = e != null && cell.contains(mouseX, mouseY);
                    if (hovered) {
                        hoveredEntry = e;
                    }
                    drawEmojiCell(g, font, cell, e, hovered, nowMs);
                }
            } finally {
                g.disableScissor();
            }
        }

        // Scrollbar track & raised stone thumb
        Rect sbar = geom.scrollbar();
        McGuiChrome.drawInsetWell(
                g, sbar.x(), sbar.y(), sbar.width(), sbar.height(), McUiPalette.WELL_BG);
        if (sbar.width() > 2 && sbar.height() > 2) {
            g.fill(sbar.x() + 1, sbar.y() + 1, sbar.right() - 1, sbar.bottom() - 1, 0xFF4F4F4F);
        }
        int maxScroll = EmojiPickerLayout.maxScrollRow(filtered.size(), visRows);
        int trackH = Math.max(4, sbar.height() - 2);
        int totalRows = EmojiPickerLayout.totalRows(filtered.size());
        int thumbH =
                (maxScroll <= 0 || totalRows <= 0)
                        ? trackH
                        : Math.max(10, trackH * visRows / totalRows);
        int thumbY =
                maxScroll <= 0
                        ? sbar.y() + 1
                        : sbar.y() + 1 + (trackH - thumbH) * effectiveScrollRow / maxScroll;
        int tx0 = sbar.x() + 1;
        int tx1 = sbar.right() - 1;
        int ty1 = thumbY + thumbH;
        if (tx1 > tx0 && thumbH >= 3) {
            g.fill(tx0, thumbY, tx1, ty1, McUiPalette.PANEL_BG);
            g.fill(tx0, thumbY, tx1 - 1, thumbY + 1, McUiPalette.PANEL_BEVEL_LIGHT);
            g.fill(tx0, thumbY + 1, tx0 + 1, ty1 - 1, McUiPalette.PANEL_BEVEL_LIGHT);
            g.fill(tx0 + 1, ty1 - 1, tx1, ty1, McUiPalette.SLOT_SHADOW);
            g.fill(tx1 - 1, thumbY + 1, tx1, ty1 - 1, McUiPalette.SLOT_SHADOW);
        }

        if (filtered.isEmpty()) {
            String emptyMsg =
                    DiscordEmojiClientState.get().catalog().emojis().isEmpty()
                            ? "絵文字なし"
                            : "一致なし";
            int ew = font.width(emptyMsg);
            int msgX = gr.x() + Math.max(2, (gr.width() - ew) / 2);
            int msgY = gr.y() + gr.height() / 2 - 4;
            // Small dark band behind the message keeps the near-white text readable
            // on the mid-gray well background now that no slot cells are drawn.
            int bandX = Math.max(gr.x(), msgX - 4);
            int bandW = Math.min(gr.right() - bandX, ew + 8);
            if (bandW > 0) {
                g.fill(bandX, msgY - 2, bandX + bandW, msgY + 11, 0xFF3A3A3A);
            }
            g.text(font, emptyMsg, msgX, msgY, McUiPalette.DARK_TEXT_PRIMARY, true);
        }

        if (hoveredEntry != null) {
            String kind = hoveredEntry.animated() ? "アニメ" : "静止画";
            g.setComponentTooltipForNextFrame(
                    font,
                    List.of(
                            Component.literal(":" + hoveredEntry.alias() + ":"),
                            Component.literal(kind).withStyle(ChatFormatting.GRAY)),
                    mouseX,
                    mouseY);
        }
    }

    /**
     * FRAME_ONLY (VANILLA_SUPPRESSED / visibility unavailable): panel frame, headings,
     * search well with plain text (no editable/focused/cursor affordance), and empty
     * recent/grid wells. No entries, no texture requests, no tooltips.
     */
    private static void renderPickerFrameOnly(
            GuiGraphicsExtractor g, Font font, EmojiResolution resolution) {
        AnchoredPickerGeometry geom = resolution.pickerGeometry();
        Rect panel = geom.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        McGuiChrome.drawTexturedContainerPanel(
                g, panel.x(), panel.y(), panel.width(), panel.height());
        if (panel.width() > 6 && panel.height() > 6) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.STONE_BLOCK_TEX,
                    panel.x() + 3,
                    panel.y() + 3,
                    panel.width() - 6,
                    panel.height() - 6,
                    16,
                    0x22FFFFFF);
        }
        Rect hdr = geom.header();
        g.text(font, "絵文字", hdr.x(), hdr.y() + 2, McUiPalette.TEXT_TITLE, false);
        // Anim pill drawn statically (input is fully suppressed while framed).
        Rect animRect = geom.animToggle();
        boolean userAnim = DiscordEmojiClientState.get().userAnimated();
        boolean serverAnim = DiscordEmojiClientState.get().catalog().animatedEnabled();
        boolean animActive = userAnim && serverAnim;
        g.fill(
                animRect.x(),
                animRect.y(),
                animRect.right(),
                animRect.bottom(),
                McUiPalette.SLOT_TILE_BG);
        g.outline(
                animRect.x(),
                animRect.y(),
                animRect.width(),
                animRect.height(),
                McUiPalette.SLOT_TILE_OUTLINE);
        String animLabel = animActive ? "アニメ:ON" : "アニメ:OFF";
        int animTextColor =
                !serverAnim
                        ? McUiPalette.DISABLED_BTN_TEXT
                        : (animActive ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY);
        int alx = animRect.x() + Math.max(2, (animRect.width() - font.width(animLabel)) / 2);
        int aly = animRect.y() + Math.max(1, (animRect.height() - 8) / 2);
        g.text(font, animLabel, alx, aly, animTextColor, false);

        Rect sb = geom.searchBox();
        McGuiChrome.drawDarkCounter(g, sb.x(), sb.y(), sb.width(), sb.height());
        String shown = searchBox != null ? searchBox.getValue() : searchQuery;
        if (shown == null || shown.isEmpty()) {
            g.text(font, "検索...", sb.x() + 3, sb.y() + 3, McUiPalette.TEXT_SECONDARY, false);
        } else {
            g.text(font, shown, sb.x() + 3, sb.y() + 3, McUiPalette.DARK_TEXT_PRIMARY, false);
        }

        g.text(font, "最近", geom.header().x(), geom.recentLabelY(), McUiPalette.TEXT_SECONDARY, false);
        Rect rw = geom.recentWell();
        McGuiChrome.drawInsetWell(g, rw.x(), rw.y(), rw.width(), rw.height(), McUiPalette.WELL_BG);
        g.text(font, "一覧", geom.header().x(), geom.gridLabelY(), McUiPalette.TEXT_SECONDARY, false);
        Rect gw = geom.gridWell();
        McGuiChrome.drawInsetWell(g, gw.x(), gw.y(), gw.width(), gw.height(), McUiPalette.WELL_BG);
    }

    private static void drawEmojiCell(
            GuiGraphicsExtractor g, Font font, Rect cell, Entry entry, boolean hovered, long nowMs) {
        int tint = entry == null ? 0xFFC8C8C8 : 0xFFFFFFFF;
        g.blitSprite(
                RenderPipelines.GUI_TEXTURED,
                McGuiChrome.SLOT_SPRITE,
                cell.x(),
                cell.y(),
                cell.width(),
                cell.height(),
                tint);
        if (hovered && entry != null) {
            g.fill(
                    cell.x() + 1,
                    cell.y() + 1,
                    cell.right() - 1,
                    cell.bottom() - 1,
                    McUiPalette.SLOT_HOVER_OVERLAY);
        }
        if (entry == null) {
            return;
        }
        DiscordEmojiTextureCache.get().request(entry.id(), entry.animated());
        TextureSample sample =
                DiscordEmojiTextureCache.get().currentTexture(entry.id(), entry.animated(), nowMs);
        if (sample != null) {
            int iconSize = 16;
            int ix = cell.x() + (cell.width() - iconSize) / 2;
            int iy = cell.y() + (cell.height() - iconSize) / 2;
            g.blit(
                    RenderPipelines.GUI_TEXTURED,
                    sample.texId(),
                    ix,
                    iy,
                    0.0f,
                    0.0f,
                    iconSize,
                    iconSize,
                    sample.width(),
                    sample.height(),
                    sample.width(),
                    sample.height(),
                    0xFFFFFFFF);
        } else {
            String shortName =
                    entry.alias().length() > 3 ? entry.alias().substring(0, 3) : entry.alias();
            int tw = font.width(shortName);
            g.text(
                    font,
                    shortName,
                    cell.x() + Math.max(1, (cell.width() - tw) / 2),
                    cell.y() + (cell.height() - 8) / 2,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        }
    }

    private static void renderAutocomplete(
            ChatScreen screen,
            GuiGraphicsExtractor g,
            Font font,
            int mouseX,
            int mouseY,
            EmojiResolution resolution) {
        EmojiPickerLayout.AnchoredAutocompleteGeometry ac = resolution.autocompleteGeometry();
        Rect panel = ac.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        McGuiChrome.drawTexturedContainerPanel(
                g, panel.x(), panel.y(), panel.width(), panel.height());
        if (panel.width() > 6 && panel.height() > 6) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.STONE_BLOCK_TEX,
                    panel.x() + 3,
                    panel.y() + 3,
                    panel.width() - 6,
                    panel.height() - 6,
                    16,
                    0x22FFFFFF);
        }
        long nowMs = System.currentTimeMillis();
        int rows = Math.min(resolution.autocompleteRows(), autocompleteMatches.size());
        int clampedSel = Mth.clamp(autocompleteIndex, 0, Math.max(0, rows - 1));
        for (int i = 0; i < rows; i++) {
            Entry e = autocompleteMatches.get(i);
            Rect row = ac.rowRect(i);
            boolean hovered = row.contains(mouseX, mouseY);
            boolean selected = (i == clampedSel) || hovered;
            int rowBg = selected ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG;
            int rowOutline = selected ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE;
            g.fill(row.x(), row.y(), row.right(), row.bottom(), rowBg);
            g.outline(row.x(), row.y(), row.width(), row.height(), rowOutline);

            DiscordEmojiTextureCache.get().request(e.id(), e.animated());
            TextureSample sample =
                    DiscordEmojiTextureCache.get().currentTexture(e.id(), e.animated(), nowMs);
            int iconX = row.x() + 3;
            int iconY = row.y() + (row.height() - 12) / 2;
            if (sample != null) {
                g.blit(
                        RenderPipelines.GUI_TEXTURED,
                        sample.texId(),
                        iconX,
                        iconY,
                        0.0f,
                        0.0f,
                        12,
                        12,
                        sample.width(),
                        sample.height(),
                        sample.width(),
                        sample.height(),
                        0xFFFFFFFF);
            } else {
                g.text(font, ":", iconX + 4, row.y() + 4, McUiPalette.TEXT_SECONDARY, false);
            }
            String label = ":" + e.alias() + ":";
            int maxLabelW = Math.max(20, row.width() - 22);
            String trimmed =
                    font.width(label) <= maxLabelW
                            ? label
                            : font.plainSubstrByWidth(label, maxLabelW - font.width("…"), false)
                                    + "…";
            g.text(font, trimmed, iconX + 16, row.y() + 4, McUiPalette.TEXT_PRIMARY, false);
        }
    }

    // --- pure resolution + entry application --------------------------------

    private record VanillaProbe(boolean keyPriority, boolean unavailable) {}

    /** Vanilla visibility probe: any accessor/null/exception failure is unavailable (conservative). */
    private static VanillaProbe probeVanilla(ChatScreen screen) {
        try {
            if (!(screen instanceof ChatScreenAccessor accessor)) {
                return new VanillaProbe(true, true);
            }
            CommandSuggestions suggestions = accessor.fugu$commandSuggestions();
            if (suggestions == null) {
                return new VanillaProbe(true, true);
            }
            return new VanillaProbe(suggestions.isVisible(), false);
        } catch (Throwable t) {
            return new VanillaProbe(true, true);
        }
    }

    /** Pure {@code inputTopY} from ChatMultilineText rules + screen font (fallback 9); never stale getY(). */
    private static int computeInputTopY(ChatScreen screen, EditBox chatInput) {
        int lineHeight = ChatMultilineText.DEFAULT_LINE_HEIGHT_PX;
        Font font = screen.getFont();
        if (font != null && font.lineHeight > 0) {
            lineHeight = font.lineHeight;
        }
        String value = chatInput != null ? chatInput.getValue() : "";
        int totalLines = ChatMultilineText.lineCount(value);
        int visible = ChatMultilineText.visibleRows(totalLines, screen.height, lineHeight);
        return ChatMultilineText.widgetY(screen.height, visible, lineHeight);
    }

    private static EmojiResolution pureResolve(ChatScreen screen, EditBox chatInput, boolean record) {
        int inputTopY = computeInputTopY(screen, chatInput);
        VanillaProbe probe = probeVanilla(screen);
        EmojiResolution resolution =
                EmojiResolution.resolve(
                        screen.width,
                        screen.height,
                        inputTopY,
                        pickerOpen,
                        probe.keyPriority(),
                        probe.unavailable(),
                        autocompleteMatches.size());
        if (record) {
            lastResolution = resolution;
        }
        return resolution;
    }

    /** Entry-side resolve + apply (init / focus / edited / key / scroll / click / test). */
    private static EmojiResolution applyEntry(ChatScreen screen, EditBox chatInput, EntryKind kind) {
        if (chatInput != null) {
            ChatInputEnhancements.syncLayout(screen, chatInput);
        }
        EmojiResolution resolution = pureResolve(screen, chatInput, true);
        applyResolution(resolution, screen, chatInput, kind);
        return resolution;
    }

    /**
     * Applies auxiliaries/refocus/clamps for an already-resolved state. Runs only at input
     * entries. Closed pickers never transition; edited entries never refocus.
     */
    private static void applyResolution(
            EmojiResolution resolution, ChatScreen screen, EditBox chatInput, EntryKind kind) {
        if (screen == null || chatInput == null || resolution == null) {
            return;
        }
        if (resolution.autocompleteState() == EmojiResolution.AutocompleteState.VALID
                && !autocompleteMatches.isEmpty()) {
            int bound = Math.min(autocompleteMatches.size(), resolution.autocompleteRows());
            autocompleteIndex = Mth.clamp(autocompleteIndex, 0, Math.max(0, bound - 1));
        }
        if (!pickerOpen) {
            return;
        }
        if (resolution.pickerGeometry().valid()) {
            syncSearchBoxRect(resolution.pickerGeometry().searchBox());
        }
        switch (resolution.auxiliary()) {
            case CLOSE -> {
                applyCloseAuxiliary(screen, chatInput);
                suppressedApplied = false;
            }
            case SUPPRESS -> applySuppressAuxiliary(screen, chatInput);
            case NONE -> {
                boolean recoverable =
                        kind == EntryKind.KEY || kind == EntryKind.CLICK || kind == EntryKind.TEST;
                if (suppressedApplied && recoverable) {
                    focusSearchBox(screen, chatInput);
                }
                if (recoverable) {
                    suppressedApplied = false;
                }
                if (resolution.pickerState() == EmojiResolution.PickerState.VALID) {
                    clampScrollAtEntry(resolution);
                }
            }
        }
    }

    /** NO_FIT close auxiliary: close + clear query/scroll + hide search box + refocus main input. */
    private static void applyCloseAuxiliary(ChatScreen screen, EditBox chatInput) {
        setPickerOpen(screen, chatInput, false);
        searchQuery = "";
        if (searchBox != null && !searchBox.getValue().isEmpty()) {
            searchBox.setValue("");
        }
        scrollRow = 0;
    }

    /** Vanilla-conflict suppress auxiliary: pickerOpen kept, search box visible but unfocused/uneditable. */
    private static void applySuppressAuxiliary(ChatScreen screen, EditBox chatInput) {
        if (searchBox != null) {
            searchBox.setVisible(true);
            searchBox.setEditable(false);
            searchBox.setFocused(false);
        }
        chatInput.setCanLoseFocus(false);
        chatInput.setFocused(true);
        screen.setFocused(chatInput);
        suppressedApplied = true;
    }

    private static void clampScrollAtEntry(EmojiResolution resolution) {
        List<Entry> filtered = DiscordEmojiClientState.get().searchUsable(searchQuery, 512);
        scrollRow =
                EmojiPickerLayout.clampScrollRow(
                        scrollRow, filtered.size(), resolution.pickerVisibleRows());
    }

    private static void syncSearchBoxRect(Rect sb) {
        if (searchBox == null || sb == null) {
            return;
        }
        searchBox.setRectangle(
                Math.max(20, sb.width() - 6),
                Math.max(8, sb.height() - 4),
                sb.x() + 3,
                sb.y() + 3);
    }

    private static void focusSearchBox(ChatScreen screen, EditBox chatInput) {
        chatInput.setCanLoseFocus(true);
        chatInput.setFocused(false);
        if (searchBox != null) {
            searchBox.setVisible(true);
            searchBox.setEditable(true);
            searchBox.setFocused(true);
            screen.setFocused(searchBox);
        }
    }

    private static void setPickerOpen(ChatScreen screen, EditBox chatInput, boolean open) {
        pickerOpen = open;
        if (open) {
            dismissedQuerySpan = null;
            autocompleteMatches = List.of();
            focusSearchBox(screen, chatInput);
        } else {
            if (searchBox != null) {
                searchBox.setVisible(false);
                searchBox.setEditable(false);
                searchBox.setFocused(false);
            }
            chatInput.setCanLoseFocus(false);
            chatInput.setFocused(true);
            screen.setFocused(chatInput);
        }
    }

    private static void applyEmojiSelection(EditBox chatInput, Entry entry) {
        if (chatInput == null || entry == null) {
            return;
        }
        InsertResult inserted =
                DiscordEmojiClientState.insertShortcode(
                        chatInput.getValue(), chatInput.getCursorPosition(), entry.alias());
        chatInput.setValue(inserted.text());
        chatInput.setCursorPosition(inserted.cursorPos());
        chatInput.setHighlightPos(inserted.cursorPos());
        DiscordEmojiClientState.get().recordRecent(entry.id());
        activeQuery = null;
        dismissedQuerySpan = null;
        autocompleteMatches = List.of();
        autocompleteIndex = 0;
    }

    private static void updateAutocomplete(String value, int cursorPos) {
        if (pickerOpen) {
            autocompleteMatches = List.of();
            return;
        }
        String spanKey = activeQueryKey(value, cursorPos);
        if (spanKey == null) {
            activeQuery = null;
            dismissedQuerySpan = null;
            autocompleteMatches = List.of();
            autocompleteIndex = 0;
            return;
        }
        if (Objects.equals(spanKey, dismissedQuerySpan)) {
            autocompleteMatches = List.of();
            return;
        }
        dismissedQuerySpan = null;
        String q = DiscordEmojiClientState.extractShortcodeQuery(value, cursorPos);
        if (Objects.equals(q, activeQuery) && !autocompleteMatches.isEmpty()) {
            return;
        }
        activeQuery = q;
        autocompleteMatches =
                DiscordEmojiClientState.get()
                        .searchUsable(q, EmojiPickerLayout.AUTOCOMPLETE_MAX_ROWS);
        autocompleteIndex = 0;
    }

    private static String activeQueryKey(String value, int cursorPos) {
        var span = DiscordEmojiClientState.findShortcodeSpan(value, cursorPos);
        if (span == null) {
            return null;
        }
        return span.colonIndex() + ":" + span.query().toLowerCase(Locale.ROOT);
    }

    // --- Test hooks for clientBot ---

    public static boolean isPickerOpenForTest() {
        return pickerOpen;
    }

    public static int chatButtonFaceIndexForTest() {
        return chatButtonFaceIndex;
    }

    public static void setPickerOpenForTest(boolean open) {
        if (activeScreen != null && activeChatInput != null) {
            setPickerOpen(activeScreen, activeChatInput, open);
            if (open) {
                // Setup still passes through resolution (close/suppress auxiliaries apply).
                applyEntry(activeScreen, activeChatInput, EntryKind.TEST);
            }
        }
    }

    public static void setPickerOpenForTest(ChatScreen screen, EditBox chatInput, boolean open) {
        if (screen == null || chatInput == null) {
            return;
        }
        setPickerOpen(screen, chatInput, open);
        if (open) {
            applyEntry(screen, chatInput, EntryKind.TEST);
        }
    }

    public static void setChatInputForTest(String value) {
        if (activeChatInput != null) {
            String v = value == null ? "" : value;
            activeChatInput.setValue(v);
            activeChatInput.setCursorPosition(v.length());
            activeChatInput.setHighlightPos(v.length());
            updateAutocomplete(v, v.length());
            if (activeScreen != null) {
                // Edited-equivalent: auxiliaries apply, no refocus.
                applyEntry(activeScreen, activeChatInput, EntryKind.EDITED);
            }
        }
    }

    public static int autocompleteMatchCountForTest() {
        if (activeScreen != null && activeChatInput != null) {
            return pureResolve(activeScreen, activeChatInput, false).autocompleteRows();
        }
        return autocompleteMatches.size();
    }

    /** Last resolution recorded at an input entry (render does not overwrite it). */
    public static EmojiResolution lastResolutionForTest() {
        return lastResolution;
    }

    public static void setSearchQueryForTest(String query) {
        searchQuery = query == null ? "" : query;
        scrollRow = 0;
        if (searchBox != null) {
            searchBox.setValue(searchQuery);
        }
    }

    public static void setHoverOverrideForTest(int guiX, int guiY) {
        hoverOverrideX = guiX;
        hoverOverrideY = guiY;
    }

    public static void clearHoverOverrideForTest() {
        hoverOverrideX = null;
        hoverOverrideY = null;
    }

    public static boolean hasHoverOverrideForTest() {
        return hoverOverrideX != null && hoverOverrideY != null;
    }

    public static int effectiveMouseXForTest(int mouseX) {
        return hoverOverrideX != null ? hoverOverrideX : mouseX;
    }

    public static int effectiveMouseYForTest(int mouseY) {
        return hoverOverrideY != null ? hoverOverrideY : mouseY;
    }
}
