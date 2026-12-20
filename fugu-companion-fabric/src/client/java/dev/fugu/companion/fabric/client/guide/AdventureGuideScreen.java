package dev.fugu.companion.fabric.client.guide;

import dev.fugu.companion.client.guide.GuideChapter;
import dev.fugu.companion.client.guide.GuideSnapshot;
import dev.fugu.companion.client.guide.GuideStep;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-287 Companion-only "冒険ガイド" screen (MC UI v2: stone panel + wood header + parchment
 * detail, non-neon). Shows overall progress, a 7-chapter list/switcher and the selected chapter's
 * 3 steps plus goal. The detail area scrolls on small screens; no animation is used, so the
 * screen is inherently {@code reduceMotion}-safe. Opened only from a validated
 * {@code fugu:guide_s2c} snapshot (see {@link GuideNetworking}).
 */
public final class AdventureGuideScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final String TITLE = "冒険ガイド";
    private static final int LINE_H = 10;
    private static final int SMALL_LINE_H = 9;

    private record ClickBox(GuideUiLayout.Rect rect, Runnable action) {}

    private final Screen parent;
    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final Map<String, ItemStack> iconCache = new HashMap<>();

    private GuideSnapshot snapshot;
    private GuideUiLayout.Layout layout;
    private int selectedChapter;
    private int scrollOffset;
    private int lastContentHeight;
    private boolean renderWarned;

    private McLightDisabledButton prevButton;
    private McLightDisabledButton nextButton;
    private Button hubButtonWidget;

    public AdventureGuideScreen(Screen parent, GuideSnapshot snapshot) {
        super(Component.literal(TITLE));
        this.parent = parent;
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.selectedChapter = GuideUiLayout.clampChapter(
                snapshot.chapterIndexOf(snapshot.nextStepId()), snapshot.chapters().size());
        if (selectedChapter < 0) {
            selectedChapter = 0;
        }
    }

    /**
     * B-304: サーバーが {@code plaza} ルートを公開している場合のみ true（広場実効可用性のシグナル）。
     * {@code PlayerCommandSendEvent} が無効時はこのルートを除去するため、OFF 環境では常に false。
     */
    public static boolean isPlazaCommandAvailable(Minecraft mc) {
        try {
            return mc != null
                    && mc.getConnection() != null
                    && mc.getConnection().getCommands() != null
                    && mc.getConnection().getCommands().getRoot() != null
                    && mc.getConnection().getCommands().getRoot().getChild("plaza") != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 広場へ移動ボタンが現在のレイアウトに配置されているか（clientBot 検証用）。 */
    public boolean isHubButtonVisible() {
        return layout != null && !layout.hubButton().isEmpty();
    }

    /**
     * 広場へ移動する（ボタン有効時のみ {@code hub} を送信）。Dot R3: 画面は閉じないため、
     * サーバーが CD 中・交戦中などで拒否しても章・スクロール状態が失われない。
     */
    public boolean triggerHubMove() {
        if (!isHubButtonVisible()) {
            return false;
        }
        try {
            if (minecraft == null || minecraft.getConnection() == null) {
                return false;
            }
            minecraft.getConnection().sendCommand("hub");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public GuideSnapshot guideSnapshot() {
        return snapshot;
    }

    public int selectedChapterIndex() {
        return selectedChapter;
    }

    public int detailScrollOffset() {
        return scrollOffset;
    }

    /** Selects a chapter (clamped) and resets detail scroll; used by clicks, keys and clientBot. */
    public void selectChapter(int index) {
        int clamped = GuideUiLayout.clampChapter(index, snapshot.chapters().size());
        if (clamped != selectedChapter) {
            selectedChapter = clamped;
            scrollOffset = 0;
        }
        syncButtons();
    }

    /** Scrolls the detail area by {@code delta} px (clamped); used by the wheel, keys, clientBot. */
    public void scrollDetailBy(int delta) {
        int viewport = layout != null ? layout.detail().height() : 0;
        scrollOffset = GuideUiLayout.clampScroll(
                scrollOffset + delta, lastContentHeight, viewport);
    }

    /** Replaces the displayed snapshot (redelivery while open) keeping the clamped selection. */
    public void applySnapshot(GuideSnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        this.selectedChapter = GuideUiLayout.clampChapter(selectedChapter, updated.chapters().size());
        syncButtons();
    }

    @Override
    protected void init() {
        super.init();
        boolean showHub = isPlazaCommandAvailable(this.minecraft);
        layout = GuideUiLayout.compute(width, height, showHub);
        selectedChapter = GuideUiLayout.clampChapter(selectedChapter, snapshot.chapters().size());
        scrollOffset = GuideUiLayout.clampScroll(
                scrollOffset, lastContentHeight, layout.detail().height());

        GuideUiLayout.Rect prev = layout.prevButton();
        GuideUiLayout.Rect next = layout.nextButton();
        GuideUiLayout.Rect back = layout.backButton();
        // Page buttons follow the UI canon (MINECRAFT-UI-DESIGN-SYSTEM): McLightDisabledButton
        // renders the active state as a vanilla button and the inactive state as gentle
        // light stone (#A8A8A8) instead of the heavy near-black disabled slab.
        prevButton = addRenderableWidget(
                new McLightDisabledButton(
                        prev.x(), prev.y(), prev.width(), prev.height(),
                        Component.literal("‹ 前章"), b -> selectChapter(selectedChapter - 1)));
        nextButton = addRenderableWidget(
                new McLightDisabledButton(
                        next.x(), next.y(), next.width(), next.height(),
                        Component.literal("次章 ›"), b -> selectChapter(selectedChapter + 1)));
        if (!layout.hubButton().isEmpty()) {
            GuideUiLayout.Rect hub = layout.hubButton();
            hubButtonWidget = addRenderableWidget(
                    Button.builder(Component.literal("広場へ移動"), b -> triggerHubMove())
                            .bounds(hub.x(), hub.y(), hub.width(), hub.height())
                            .build());
        } else {
            hubButtonWidget = null;
        }
        addRenderableWidget(
                Button.builder(Component.literal("戻る"), b -> onClose())
                        .bounds(back.x(), back.y(), back.width(), back.height())
                        .build());
        syncButtons();
    }

    private void syncButtons() {
        if (prevButton != null) {
            prevButton.active = selectedChapter > 0;
        }
        if (nextButton != null) {
            nextButton.active = selectedChapter < snapshot.chapters().size() - 1;
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (layout == null) {
                layout = GuideUiLayout.compute(width, height, isPlazaCommandAvailable(this.minecraft));
            }
            clickBoxes.clear();
            GuideUiLayout.Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());
            renderHeader(g);
            renderProgressRow(g);
            renderChapterList(g, mouseX, mouseY);
            renderDetail(g);
            renderFooterHint(g);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("AdventureGuideScreen render failed", t);
            }
        }
    }

    private void renderHeader(GuiGraphicsExtractor g) {
        GuideUiLayout.Rect header = layout.header();
        if (header.isEmpty()) {
            return;
        }
        McGuiChrome.drawWoodHeaderBar(
                g, header.x(), header.y(), header.width(), header.height(),
                McUiPalette.DEFAULT_TRADER_ACCENT);
        drawScaledItem(g, new ItemStack(Items.COMPASS), header.x() + 5,
                header.y() + Math.max(1, (header.height() - 12) / 2), 0.75f);
        g.text(font, TITLE, header.x() + 22,
                header.y() + Math.max(2, (header.height() - 8) / 2),
                McUiPalette.WOOD_HEADER_TEXT, true);
        String progress = snapshot.completedSteps() + " / " + snapshot.totalSteps();
        int progressW = font.width(progress);
        g.text(font, progress, header.right() - 8 - progressW,
                header.y() + Math.max(2, (header.height() - 8) / 2),
                McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderProgressRow(GuiGraphicsExtractor g) {
        GuideUiLayout.Rect bar = layout.progressBar();
        if (bar.isEmpty()) {
            return;
        }
        float fraction = GuideUiLayout.progressFraction(
                snapshot.completedSteps(), snapshot.totalSteps());
        g.fill(bar.x(), bar.y(), bar.right(), bar.bottom(), McUiPalette.BAR_TRACK);
        int filled = Math.round(bar.width() * fraction);
        if (filled > 0) {
            g.fill(bar.x(), bar.y(), bar.x() + filled, bar.bottom(), McUiPalette.BAR_GOOD);
            g.fill(bar.x(), bar.y(), bar.x() + filled, bar.y() + 1, McUiPalette.BAR_HIGHLIGHT);
        }
        g.outline(bar.x(), bar.y(), bar.width(), bar.height(), McUiPalette.DIVIDER_DARK);

        int pct = Math.round(fraction * 100.0f);
        String label = "全体進捗 " + snapshot.completedSteps() + "/" + snapshot.totalSteps()
                + " (" + pct + "%)";
        int labelX = bar.right() + 6;
        g.text(font, trim(label, Math.max(20, layout.panel().right() - 16 - labelX)),
                labelX, bar.y() - 2, McUiPalette.TEXT_PRIMARY, false);

        int rightLimit = layout.panel().right() - 16;
        int avail = rightLimit - (labelX + font.width(label) + 10);
        if (avail >= 48) {
            if (snapshot.isComplete()) {
                String done = "全章達成！";
                g.text(font, done, rightLimit - font.width(done), bar.y() - 2,
                        McUiPalette.TEXT_SELL_GREEN, false);
            } else {
                snapshot.nextStep().ifPresent(next -> {
                    String text = "次のステップ: " + next.title();
                    String shown = trim(text, avail);
                    g.text(font, shown, rightLimit - font.width(shown), bar.y() - 2,
                            McUiPalette.TEXT_ACCENT_BLUE, false);
                });
            }
        }
    }

    private void renderChapterList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<GuideUiLayout.Rect> rows = layout.chapterRows();
        for (int i = 0; i < rows.size() && i < snapshot.chapters().size(); i++) {
            GuideUiLayout.Rect row = rows.get(i);
            if (row.isEmpty()) {
                continue;
            }
            GuideChapter chapter = snapshot.chapters().get(i);
            boolean selected = i == selectedChapter;
            boolean hovered = row.contains(mouseX, mouseY);
            int accent = selected
                    ? McUiPalette.CREATIVE_TAB_GOLD
                    : (chapter.goalDone() ? McUiPalette.BAR_GOOD : McUiPalette.ACCENT_NONE);
            McGuiChrome.drawStoneCard(
                    g, row.x(), row.y(), row.width(), row.height(), hovered || selected, false, accent);
            if (selected) {
                g.outline(row.x(), row.y(), row.width(), row.height(), McUiPalette.CREATIVE_TAB_GOLD);
            }
            int idx = i;
            clickBoxes.add(new ClickBox(row, () -> selectChapter(idx)));
            renderChapterRow(g, row, chapter, i, selected);
        }
    }

    private void renderChapterRow(
            GuiGraphicsExtractor g, GuideUiLayout.Rect row, GuideChapter chapter, int index, boolean selected) {
        int textY = row.y() + Math.max(1, (row.height() - 8) / 2);
        int ink = selected ? McUiPalette.INK_PRIMARY : McUiPalette.INK_SECONDARY;
        if (layout.narrow()) {
            String label = (index + 1) + (chapter.goalDone() ? " ✓" : "");
            String shown = trim(label, Math.max(8, row.width() - 4));
            g.text(font, shown, row.x() + Math.max(1, (row.width() - font.width(shown)) / 2),
                    textY, ink, false);
            return;
        }
        drawScaledItem(g, iconStack(chapter.icon()), row.x() + 3,
                row.y() + Math.max(1, (row.height() - 12) / 2), 0.75f);
        String right = (chapter.goalDone() ? "✓ " : "") + chapter.doneCount() + "/3";
        int rightW = font.width(right);
        int titleX = row.x() + 18;
        int titleMax = Math.max(12, row.right() - 4 - rightW - titleX);
        String title = "第" + (index + 1) + "章 " + chapter.title();
        g.text(font, trim(title, titleMax), titleX, textY, ink, false);
        int rightColor = chapter.goalDone() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY;
        g.text(font, right, row.right() - 4 - rightW, textY, rightColor, false);
    }

    private void renderDetail(GuiGraphicsExtractor g) {
        GuideUiLayout.Rect detail = layout.detail();
        if (detail.isEmpty() || snapshot.chapters().isEmpty()) {
            return;
        }
        McGuiChrome.drawParchmentSpeechBox(
                g, detail.x(), detail.y(), detail.width(), detail.height(), detail.x() + 12, false, false);
        GuideChapter chapter = snapshot.chapters().get(
                GuideUiLayout.clampChapter(selectedChapter, snapshot.chapters().size()));
        int viewportH = detail.height();
        scrollOffset = GuideUiLayout.clampScroll(scrollOffset, lastContentHeight, viewportH);
        int maxScroll = GuideUiLayout.maxScroll(lastContentHeight, viewportH);
        int textX = detail.x() + 8;
        int textW = Math.max(20, detail.width() - 8 - (maxScroll > 0 ? 12 : 8));

        clipDraw(g, detail, () -> {
            int y = detail.y() + 7 - scrollOffset;
            String heading = "第" + (selectedChapter + 1) + "章 " + chapter.title();
            g.text(font, trim(heading, textW - 24), textX, y, McUiPalette.PARCHMENT_TEXT, false);
            String count = chapter.doneCount() + "/3";
            g.text(font, count, textX + textW - font.width(count), y,
                    McUiPalette.PARCHMENT_THINKING, false);
            y += LINE_H + 2;
            for (String line : GuideUiLayout.wrap(chapter.subtitle(), textW, font::width)) {
                g.text(font, line, textX, y, McUiPalette.INK_SECONDARY, false);
                y += SMALL_LINE_H;
            }
            y += 4;

            String nextId = snapshot.nextStepId();
            for (GuideStep step : chapter.steps()) {
                List<String> hintLines = GuideUiLayout.wrap(step.hint(), Math.max(16, textW - 14), font::width);
                int blockH = LINE_H + hintLines.size() * SMALL_LINE_H + SMALL_LINE_H + 4;
                if (step.id().equals(nextId)) {
                    int hx = detail.x() + 3;
                    int hw = Math.max(8, detail.width() - 6);
                    g.fill(hx, y - 2, hx + hw, y + blockH - 4, McUiPalette.TAB_ACTIVE_LIGHT);
                    g.outline(hx, y - 2, hw, blockH - 2, McUiPalette.CREATIVE_TAB_GOLD);
                }
                String marker = step.done() ? "✓" : "○";
                int markerColor = step.done() ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY;
                g.text(font, marker, textX, y, markerColor, false);
                g.text(font, trim(step.title(), textW - 14), textX + 14, y,
                        McUiPalette.PARCHMENT_TEXT, false);
                y += LINE_H;
                for (String line : hintLines) {
                    g.text(font, line, textX + 14, y, McUiPalette.INK_SECONDARY, false);
                    y += SMALL_LINE_H;
                }
                String cmdLabel = "コマンド: ";
                int cmdW = Math.max(16, textW - 14 - font.width(cmdLabel));
                g.text(font, cmdLabel, textX + 14, y, McUiPalette.INK_SECONDARY, false);
                g.text(font, trim(step.command(), cmdW), textX + 14 + font.width(cmdLabel), y,
                        McUiPalette.TEXT_ACCENT_BLUE, false);
                y += SMALL_LINE_H + 4;
            }

            String goal = chapter.goalDone() ? "章ゴール ✓ 達成" : "章ゴール ○ 未達成";
            int goalColor = chapter.goalDone() ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY;
            g.text(font, goal, textX, y, goalColor, false);
            y += LINE_H + 2;
            if (!nextId.isEmpty() && nextId.startsWith(chapter.id() + "/")) {
                // y is reassigned below, so snapshot it into an effectively-final local first.
                final int nextLineY = y;
                snapshot.nextStep().ifPresent(next -> {
                    String line = "次のステップ: 「" + next.title() + "」";
                    g.text(font, trim(line, textW), textX, nextLineY,
                            McUiPalette.PARCHMENT_THINKING, false);
                });
                y += LINE_H;
            }
            lastContentHeight = (y - detail.y()) + scrollOffset + 4;
        });

        if (maxScroll > 0) {
            int trackX = detail.right() - 8;
            int trackY = detail.y() + 3;
            int trackH = Math.max(8, detail.height() - 6);
            g.fill(trackX, trackY, trackX + 4, trackY + trackH, McUiPalette.WELL_BG);
            int thumbH = Math.max(10, (int) ((long) viewportH * viewportH / Math.max(1, lastContentHeight)));
            thumbH = Math.min(thumbH, trackH);
            int thumbY = trackY + (int) ((long) (trackH - thumbH) * scrollOffset
                    / Math.max(1, maxScroll));
            g.fill(trackX, thumbY, trackX + 4, thumbY + thumbH, McUiPalette.SLOT_TILE_BG);
            g.outline(trackX, thumbY, 4, thumbH, McUiPalette.SLOT_TILE_OUTLINE);
        }
    }

    private void renderFooterHint(GuiGraphicsExtractor g) {
        if (layout.narrow()) {
            return;
        }
        int x1 = layout.nextButton().right() + 8;
        int x2 = (!layout.hubButton().isEmpty() ? layout.hubButton().x() : layout.backButton().x()) - 8;
        if (x2 - x1 < 90) {
            return;
        }
        String hint = "←/→ 章切替 ・ ↑/↓ スクロール";
        String shown = trim(hint, x2 - x1);
        g.text(font, shown, x1 + Math.max(0, (x2 - x1 - font.width(shown)) / 2),
                layout.backButton().y() + 6, McUiPalette.TEXT_SECONDARY, false);
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            for (int i = clickBoxes.size() - 1; i >= 0; i--) {
                ClickBox box = clickBoxes.get(i);
                if (box.rect().contains(event.x(), event.y())) {
                    box.action().run();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && layout.detail().contains(mouseX, mouseY)) {
            scrollOffset = GuideUiLayout.scrollByWheel(
                    scrollOffset, scrollY, lastContentHeight, layout.detail().height());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT) {
            selectChapter(selectedChapter - 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_RIGHT) {
            selectChapter(selectedChapter + 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_UP) {
            scrollDetailBy(-GuideUiLayout.SCROLL_STEP);
            return true;
        }
        if (key == GLFW.GLFW_KEY_DOWN) {
            scrollDetailBy(GuideUiLayout.SCROLL_STEP);
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_UP) {
            scrollDetailBy(-60);
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_DOWN) {
            scrollDetailBy(60);
            return true;
        }
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_7) {
            selectChapter(key - GLFW.GLFW_KEY_1);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        if (minecraft != null && minecraft.gui != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ helpers

    private ItemStack iconStack(String iconId) {
        return iconCache.computeIfAbsent(iconId, id -> {
            Identifier parsed = Identifier.tryParse(id);
            Item item = parsed == null ? null : BuiltInRegistries.ITEM.getValue(parsed);
            return new ItemStack(item == null ? Items.BOOK : item);
        });
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 4 || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private static void clipDraw(GuiGraphicsExtractor g, GuideUiLayout.Rect bounds, Runnable drawAction) {
        if (bounds.isEmpty()) {
            return;
        }
        g.enableScissor(bounds.x() + 1, bounds.y() + 1, bounds.right() - 1, bounds.bottom() - 1);
        try {
            drawAction.run();
        } finally {
            g.disableScissor();
        }
    }

    private static void drawScaledItem(
            GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.item(stack, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }
}
