package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * B-281 microphone input picker: stone-panel list of the system default plus
 * every recordable input device. Clicking a row saves immediately via
 * {@link VoiceInputSettings#selectDevice(String)} and refreshes the marker;
 * Esc / Back returns to the sound options screen.
 */
public final class VoiceInputSettingsScreen extends Screen {
    static final int ROW_H = 20;
    static final int ROW_GAP = 2;
    static final int ROW_STEP = ROW_H + ROW_GAP;
    private static final int PANEL_MAX_W = 400;
    private static final int PANEL_MAX_H = 320;
    private static final long SAVED_FEEDBACK_MS = 3_000L;

    /** Pure layout values for one screen size; see {@link #computeLayout(int, int)}. */
    public record Layout(
            int panelX,
            int panelY,
            int panelW,
            int panelH,
            int headerX,
            int headerY,
            int headerW,
            int headerH,
            int subtitleX,
            int subtitleY,
            int subtitleW,
            int listX,
            int listY,
            int listW,
            int listH,
            int footerY,
            int backX,
            int backY,
            int backW,
            int backH) {}

    private final Screen lastScreen;
    private List<VoiceInputDevices.Device> devices = List.of(VoiceInputDevices.SYSTEM_DEFAULT);
    private int scrollOffset;
    private long savedAtMs;
    private Button backButton;

    public VoiceInputSettingsScreen(Screen lastScreen) {
        super(Component.translatable("screen.fugu-companion.voice_input.title"));
        this.lastScreen = lastScreen;
    }

    /**
     * Label for the sound-options microphone button: the system default, the
     * matching device name, or {@code "%s (unavailable)"} for a saved device
     * that is not currently present.
     */
    public static Component selectedDeviceLabel() {
        String saved = VoiceInputSettings.selectedDevice();
        if (saved == null || saved.isEmpty()) {
            return Component.translatable("options.fugu-companion.microphone.system_default");
        }
        List<VoiceInputDevices.Device> available;
        try {
            available = VoiceInputDevices.listInputDevices();
        } catch (Throwable ignored) {
            available = List.of();
        }
        for (VoiceInputDevices.Device device : available) {
            if (saved.equals(device.key())) {
                if (device.key().isEmpty()) {
                    return Component.translatable("options.fugu-companion.microphone.system_default");
                }
                return Component.literal(
                        device.label().isBlank()
                                ? VoiceInputDevices.deviceNameFromKey(saved)
                                : device.label());
            }
        }
        return Component.translatable(
                "options.fugu-companion.microphone.unavailable",
                VoiceInputDevices.deviceNameFromKey(saved));
    }

    // --- Pure layout / hit-test helpers (unit-testable, no Minecraft bootstrap) ---

    public static Layout computeLayout(int screenW, int screenH) {
        int availW = Math.max(60, screenW - 16);
        int availH = Math.max(80, screenH - 16);
        int panelW = Math.min(PANEL_MAX_W, availW);
        int panelH = Math.min(PANEL_MAX_H, availH);
        int panelX = Math.max(0, (screenW - panelW) / 2);
        int panelY = Math.max(0, (screenH - panelH) / 2);
        int innerX = panelX + 8;
        int innerW = Math.max(40, panelW - 16);
        int headerX = innerX;
        int headerY = panelY + 8;
        int headerW = innerW;
        int headerH = 18;
        int subtitleX = innerX;
        int subtitleY = headerY + headerH + 6;
        int subtitleW = innerW;
        int listX = innerX;
        int listY = subtitleY + 10 + 6;
        int backW = Math.min(140, innerW);
        int backH = 20;
        int backX = panelX + Math.max(0, (panelW - backW) / 2);
        int backY = panelY + panelH - 8 - backH;
        int footerY = backY - 6 - 10;
        int listH = Math.max(0, footerY - 4 - listY);
        return new Layout(
                panelX,
                panelY,
                panelW,
                panelH,
                headerX,
                headerY,
                headerW,
                headerH,
                subtitleX,
                subtitleY,
                subtitleW,
                listX,
                listY,
                innerW,
                listH,
                footerY,
                backX,
                backY,
                backW,
                backH);
    }

    public static int visibleRowCount(int viewportHeight) {
        return viewportHeight <= 0 ? 0 : viewportHeight / ROW_STEP;
    }

    public static int maxScrollOffset(int totalRows, int viewportHeight) {
        return Math.max(0, totalRows - visibleRowCount(viewportHeight));
    }

    public static int clampedScroll(int scroll, int totalRows, int viewportHeight) {
        return Math.max(0, Math.min(scroll, maxScrollOffset(totalRows, viewportHeight)));
    }

    /** Row index at a point, or {@code -1} outside the list / on a gap / past the last row. */
    public static int rowIndexAt(
            double mouseX, double mouseY, Layout layout, int scrollOffset, int totalRows) {
        if (layout == null || totalRows <= 0) {
            return -1;
        }
        if (mouseX < layout.listX()
                || mouseX >= layout.listX() + layout.listW()
                || mouseY < layout.listY()
                || mouseY >= layout.listY() + layout.listH()) {
            return -1;
        }
        int relY = (int) Math.floor(mouseY - layout.listY());
        if (relY % ROW_STEP >= ROW_H) {
            return -1;
        }
        int index = scrollOffset + relY / ROW_STEP;
        if (index < 0 || index >= totalRows) {
            return -1;
        }
        // Partial row band at the viewport bottom is not rendered (rowRect returns null there),
        // so it must not be clickable either.
        return rowRect(layout, index, scrollOffset) != null ? index : -1;
    }

    /** {@code {x, y, w, h}} of a row, or {@code null} when the row is not currently visible. */
    public static int[] rowRect(Layout layout, int rowIndex, int scrollOffset) {
        if (layout == null || rowIndex < 0) {
            return null;
        }
        int visible = rowIndex - scrollOffset;
        if (visible < 0 || visible >= visibleRowCount(layout.listH())) {
            return null;
        }
        int y = layout.listY() + visible * ROW_STEP;
        if (y + ROW_H > layout.listY() + layout.listH()) {
            return null;
        }
        return new int[] {layout.listX(), y, layout.listW(), ROW_H};
    }

    /** Current row rect for tests / clientBot clicks, or {@code null} when not visible. */
    public int[] rowRectForTest(int rowIndex) {
        Layout layout = computeLayout(width, height);
        int clamped = clampedScroll(scrollOffset, devices.size(), layout.listH());
        return rowRect(layout, rowIndex, clamped);
    }

    public int scrollOffsetForTest() {
        return scrollOffset;
    }

    // --- Screen lifecycle ---

    @Override
    protected void init() {
        super.init();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameDirectory != null) {
            VoiceInputSettings.ensureLoaded(mc.gameDirectory.toPath());
        }
        devices = VoiceInputDevices.listInputDevices();
        Layout layout = computeLayout(width, height);
        scrollOffset = clampedScroll(scrollOffset, devices.size(), layout.listH());
        backButton =
                addRenderableWidget(
                        Button.builder(
                                        Component.translatable(
                                                "screen.fugu-companion.voice_input.back"),
                                        b -> onClose())
                                .bounds(layout.backX(), layout.backY(), layout.backW(), layout.backH())
                                .build());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Layout layout = computeLayout(width, height);
        if (backButton != null) {
            backButton.setX(layout.backX());
            backButton.setY(layout.backY());
        }
        scrollOffset = clampedScroll(scrollOffset, devices.size(), layout.listH());

        McGuiChrome.drawTexturedContainerPanel(
                g, layout.panelX(), layout.panelY(), layout.panelW(), layout.panelH());

        McGuiChrome.drawWoodHeaderBar(
                g,
                layout.headerX(),
                layout.headerY(),
                layout.headerW(),
                layout.headerH(),
                McUiPalette.DEFAULT_TRADER_ACCENT);
        String title =
                Component.translatable("screen.fugu-companion.voice_input.title").getString();
        g.centeredText(
                font,
                trim(title, Math.max(40, layout.headerW() - 12)),
                layout.panelX() + layout.panelW() / 2,
                layout.headerY() + 5,
                McUiPalette.WOOD_HEADER_TEXT);

        String subtitle =
                Component.translatable("screen.fugu-companion.voice_input.subtitle").getString();
        g.text(
                font,
                trim(subtitle, layout.subtitleW()),
                layout.subtitleX(),
                layout.subtitleY(),
                McUiPalette.TEXT_SECONDARY,
                false);

        McGuiChrome.drawInsetWell(
                g,
                layout.listX() - 2,
                layout.listY() - 2,
                layout.listW() + 4,
                layout.listH() + 4,
                McUiPalette.WELL_BG);

        String selectedKey = VoiceInputSettings.selectedDevice();
        String systemDefault =
                Component.translatable("options.fugu-companion.microphone.system_default").getString();
        Component hoverTooltip = null;
        int visible = visibleRowCount(layout.listH());
        int maxScroll = maxScrollOffset(devices.size(), layout.listH());
        int textMaxW = Math.max(20, layout.listW() - 16 - (maxScroll > 0 ? 8 : 0));
        for (int vis = 0; vis < visible; vis++) {
            int index = scrollOffset + vis;
            if (index >= devices.size()) {
                break;
            }
            VoiceInputDevices.Device device = devices.get(index);
            int[] rect = rowRect(layout, index, scrollOffset);
            if (rect == null) {
                continue;
            }
            boolean selected = selectedKey.equals(device.key());
            boolean hovered =
                    mouseX >= rect[0]
                            && mouseX < rect[0] + rect[2]
                            && mouseY >= rect[1]
                            && mouseY < rect[1] + rect[3];
            McGuiChrome.drawStoneCard(
                    g,
                    rect[0],
                    rect[1],
                    rect[2],
                    rect[3],
                    hovered || selected,
                    false,
                    selected ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
            String label = device.key().isEmpty() ? systemDefault : device.label();
            String full = (selected ? "● " : "○ ") + label;
            String shown = trim(full, textMaxW);
            g.text(
                    font,
                    shown,
                    rect[0] + 6,
                    rect[1] + 6,
                    selected ? McUiPalette.TEXT_TITLE : McUiPalette.TEXT_PRIMARY,
                    false);
            if (hovered && font.width(full) > textMaxW) {
                hoverTooltip = Component.literal(full);
            }
        }

        if (maxScroll > 0 && layout.listH() > 0) {
            int trackX = layout.listX() + layout.listW() - 5;
            int thumbH =
                    Math.min(
                            Math.max(1, layout.listH()),
                            Math.max(8, layout.listH() * visible / Math.max(1, devices.size())));
            int thumbY =
                    layout.listY()
                            + (layout.listH() - thumbH) * scrollOffset / Math.max(1, maxScroll);
            g.fill(trackX, layout.listY(), trackX + 3, layout.listY() + layout.listH(), McUiPalette.BAR_TRACK);
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, McUiPalette.CREATIVE_TAB_GOLD);
        }

        if (devices.size() <= 1) {
            String none =
                    Component.translatable("screen.fugu-companion.voice_input.none").getString();
            g.text(
                    font,
                    trim(none, Math.max(40, layout.listW() - 12)),
                    layout.listX() + 6,
                    layout.listY() + ROW_STEP + 4,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        }

        boolean savedRecent =
                savedAtMs > 0 && System.currentTimeMillis() - savedAtMs < SAVED_FEEDBACK_MS;
        String footer =
                Component.translatable(
                                savedRecent
                                        ? "screen.fugu-companion.voice_input.saved"
                                        : "screen.fugu-companion.voice_input.hint")
                        .getString();
        g.text(
                font,
                trim(footer, layout.listW()),
                layout.listX(),
                layout.footerY(),
                savedRecent ? McUiPalette.INK_GREEN : McUiPalette.TEXT_SECONDARY,
                false);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
        if (hoverTooltip != null) {
            g.setComponentTooltipForNextFrame(font, List.of(hoverTooltip), mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 0) {
            Layout layout = computeLayout(width, height);
            scrollOffset = clampedScroll(scrollOffset, devices.size(), layout.listH());
            int index =
                    rowIndexAt(event.x(), event.y(), layout, scrollOffset, devices.size());
            if (index >= 0) {
                VoiceInputSettings.selectDevice(devices.get(index).key());
                savedAtMs = System.currentTimeMillis();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        Layout layout = computeLayout(width, height);
        boolean insideList =
                mouseX >= layout.listX()
                        && mouseX < layout.listX() + layout.listW()
                        && mouseY >= layout.listY()
                        && mouseY < layout.listY() + layout.listH();
        if (!insideList) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int step = Math.max(1, (int) Math.round(Math.abs(scrollY)));
        int delta = scrollY > 0.0 ? -step : step;
        scrollOffset =
                clampedScroll(scrollOffset + delta, devices.size(), layout.listH());
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui != null) {
            mc.gui.setScreen(lastScreen);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 4 || font == null || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}
