package dev.fugu.companion.fabric.client.craft;

import dev.fugu.companion.client.craft.WorkbenchPanelLayout;
import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Mode;
import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Plan;
import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Rect;
import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot;
import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot.RarityOdds;
import dev.fugu.companion.client.craft.WorkbenchPanelState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.AbstractRecipeBookScreenAccessor;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Minecraft UI v2 right-hand side panel for the vanilla Crafting Table ({@link CraftingScreen}).
 *
 * <p>Displays live crafting level, progress bar, rarity odds with next-level deltas, collapse
 * toggle, and a one-click jump directly into {@code /menu}'s {@code craftlevel} inline reroll
 * panel.
 */
public final class WorkbenchOverlay {
    public static final String CRAFTLEVEL_ENTRY_ID = "craftlevel";
    private static final int DEFAULT_WB_WIDTH = 176;
    private static final int DEFAULT_WB_HEIGHT = 166;
    private static final Component CTA_FULL = Component.literal("付け直し・詳細");
    private static final Component CTA_COMPACT = Component.literal("付け直し");
    private static final Tooltip CTA_TOOLTIP =
            Tooltip.create(Component.literal("ふぐメニュー (/menu) の作業台・付け直し画面を開く"));
    private static final Tooltip COLLAPSE_TOOLTIP =
            Tooltip.create(Component.literal("作業台パネルを折りたたむ"));
    private static final Tooltip EXPAND_TOOLTIP =
            Tooltip.create(Component.literal("作業台パネルを展開する"));
    private static final Tooltip AUTO_COLLAPSE_TOOLTIP =
            Tooltip.create(Component.literal("幅不足のため折りたたみ中（クリックで /menu 作業台・付け直しを開く）"));

    private WorkbenchOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    if (!isCraftingScreen(screen)) {
                        return;
                    }
                    if (client != null && client.gameDirectory != null) {
                        WorkbenchPanelState.get().ensureLoaded(client.gameDirectory.toPath());
                    }

                    PanelStateHolder holder = new PanelStateHolder();
                    PanelBackdropWidget backdrop = new PanelBackdropWidget(holder);
                    ToggleChipButton toggleBtn =
                            new ToggleChipButton(
                                    holder,
                                    pressed -> {
                                        Plan current = holder.plan;
                                        clearButtonFocus(screen, pressed);
                                        if (current.mode() == Mode.COLLAPSED_AUTO) {
                                            openCraftingHub(client);
                                        } else if (current.mode() == Mode.EXPANDED) {
                                            WorkbenchPanelState.get().setCollapsed(true);
                                        } else if (current.mode() == Mode.COLLAPSED_MANUAL) {
                                            WorkbenchPanelState.get().setCollapsed(false);
                                        }
                                    });
                    Button ctaBtn =
                            Button.builder(
                                            CTA_FULL,
                                            pressed -> {
                                                clearButtonFocus(screen, pressed);
                                                openCraftingHub(client);
                                            })
                                    .bounds(0, 0, 100, WorkbenchPanelLayout.CTA_BTN_HEIGHT)
                                    .tooltip(CTA_TOOLTIP)
                                    .build();

                    // Insertion order guarantees: stone panel backdrop -> buttons -> vanilla slots & tooltips.
                    Screens.getWidgets(screen).add(backdrop);
                    Screens.getWidgets(screen).add(toggleBtn);
                    Screens.getWidgets(screen).add(ctaBtn);

                    // Prevent AbstractContainerScreen from interpreting clicks on the side panel
                    // (or its buttons) as outside-container (-999) item drops.
                    ScreenMouseEvents.allowMouseClick(screen)
                            .register(
                                    (s, event) -> {
                                        Plan plan = holder.plan;
                                        if (plan.mode() != Mode.HIDDEN) {
                                            boolean onToggle = plan.toggleRect().contains(event.x(), event.y());
                                            boolean onCta =
                                                    plan.mode() == Mode.EXPANDED
                                                            && plan.ctaRect().contains(event.x(), event.y());
                                            boolean onPanelBody =
                                                    plan.mode() == Mode.EXPANDED
                                                            && plan.panelRect().contains(event.x(), event.y())
                                                            && !onToggle
                                                            && !onCta;
                                            if (onPanelBody || ((onToggle || onCta) && event.button() != 0)) {
                                                holder.suppressNextRelease = true;
                                                return false;
                                            }
                                        }
                                        return true;
                                    });
                    ScreenMouseEvents.beforeMouseClick(screen)
                            .register(
                                    (s, event) -> {
                                        Plan plan = holder.plan;
                                        boolean onToggle =
                                                plan.mode() != Mode.HIDDEN
                                                        && plan.toggleRect().contains(event.x(), event.y());
                                        boolean onCta =
                                                plan.mode() == Mode.EXPANDED
                                                        && plan.ctaRect().contains(event.x(), event.y());
                                        holder.suppressNextRelease = (onToggle || onCta) && event.button() == 0;
                                    });
                    ScreenMouseEvents.allowMouseRelease(screen)
                            .register(
                                    (s, event) -> {
                                        if (holder.suppressNextRelease) {
                                            holder.suppressNextRelease = false;
                                            s.setDragging(false);
                                            return false;
                                        }
                                        return true;
                                    });

                    syncLayout(screen, holder, backdrop, toggleBtn, ctaBtn);
                    ScreenEvents.beforeExtract(screen)
                            .register(
                                    (s, g, mouseX, mouseY, tickProgress) ->
                                            syncLayout(s, holder, backdrop, toggleBtn, ctaBtn));
                });
    }

    public static void openCraftingHub(Minecraft client) {
        if (client == null || client.player == null || client.player.connection == null) {
            return;
        }
        // Close the Crafting Table cleanly server-side only after debounce/connection validation passes.
        HubClientMod.requestOpenMenuEntry(
                client,
                CRAFTLEVEL_ENTRY_ID,
                () -> {
                    if (client.player != null) {
                        client.player.closeContainer();
                    }
                });
    }

    private static boolean isCraftingScreen(Screen screen) {
        return screen instanceof CraftingScreen
                || (screen != null && "CraftingScreen".equals(screen.getClass().getSimpleName()));
    }

    private static boolean isNarrowFullscreenRecipeBook(Screen screen) {
        if (screen instanceof AbstractRecipeBookScreenAccessor rba) {
            return rba.fugu$widthTooNarrow()
                    && rba.fugu$recipeBookComponent() != null
                    && rba.fugu$recipeBookComponent().isVisible();
        }
        return false;
    }

    private static void clearButtonFocus(Screen screen, AbstractWidget widget) {
        if (widget != null) {
            widget.setFocused(false);
            if (screen != null && screen.getFocused() == widget) {
                screen.setFocused(null);
            }
        }
    }

    private static void syncLayout(
            Screen screen,
            PanelStateHolder holder,
            PanelBackdropWidget backdrop,
            ToggleChipButton toggleBtn,
            Button ctaBtn) {
        WorkbenchPanelSnapshot snap = WorkbenchPanelState.get().snapshot();
        boolean collapsed = WorkbenchPanelState.get().isCollapsed();
        int sw = screen.width;
        int sh = screen.height;
        int wbLeft;
        int wbTop;
        int wbW;
        int wbH;
        if (screen instanceof AbstractContainerScreenAccessor acc) {
            wbLeft = acc.fugu$leftPos();
            wbTop = acc.fugu$topPos();
            wbW = acc.fugu$imageWidth();
            wbH = acc.fugu$imageHeight();
        } else {
            wbW = DEFAULT_WB_WIDTH;
            wbH = DEFAULT_WB_HEIGHT;
            wbLeft = (sw - wbW) / 2;
            wbTop = (sh - wbH) / 2;
        }

        Plan plan =
                isNarrowFullscreenRecipeBook(screen)
                        ? Plan.hidden()
                        : WorkbenchPanelLayout.solve(
                                sw, sh, wbLeft, wbTop, wbW, wbH, collapsed, snap != null);
        Mode prevMode = holder.plan.mode();
        holder.snapshot = snap;
        holder.plan = plan;
        if (plan.mode() == Mode.HIDDEN) {
            holder.suppressNextRelease = false;
        }
        if (prevMode != plan.mode()) {
            clearButtonFocus(screen, toggleBtn);
            clearButtonFocus(screen, ctaBtn);
        }

        boolean expanded = plan.mode() == Mode.EXPANDED && snap != null;
        backdrop.visible = expanded;
        if (expanded) {
            Rect pr = plan.panelRect();
            backdrop.setPosition(pr.x(), pr.y());
            backdrop.setSize(pr.w(), pr.h());
        }

        boolean showToggle = plan.mode() != Mode.HIDDEN && snap != null && !plan.toggleRect().isEmpty();
        toggleBtn.visible = showToggle;
        toggleBtn.active = showToggle;
        if (!showToggle) {
            clearButtonFocus(screen, toggleBtn);
        } else {
            Rect tr = plan.toggleRect();
            toggleBtn.setPosition(tr.x(), tr.y());
            toggleBtn.setSize(tr.w(), tr.h());
            String label = toggleLabel(plan, snap);
            if (!label.equals(holder.lastToggleLabel)) {
                holder.lastToggleLabel = label;
                toggleBtn.setMessage(Component.literal(label));
            }
            Mode mode = plan.mode();
            if (mode != holder.lastTooltipMode) {
                holder.lastTooltipMode = mode;
                toggleBtn.setTooltip(
                        switch (mode) {
                            case EXPANDED -> COLLAPSE_TOOLTIP;
                            case COLLAPSED_MANUAL -> EXPAND_TOOLTIP;
                            case COLLAPSED_AUTO -> AUTO_COLLAPSE_TOOLTIP;
                            case HIDDEN -> null;
                        });
            }
        }

        ctaBtn.visible = expanded;
        ctaBtn.active = expanded;
        if (!expanded) {
            clearButtonFocus(screen, ctaBtn);
        } else {
            Rect cr = plan.ctaRect();
            ctaBtn.setPosition(cr.x(), cr.y());
            ctaBtn.setSize(cr.w(), cr.h());
            Component expected = plan.compactCtaLabel() ? CTA_COMPACT : CTA_FULL;
            if (ctaBtn.getMessage() != expected) {
                ctaBtn.setMessage(expected);
            }
        }
    }

    private static String toggleLabel(Plan plan, WorkbenchPanelSnapshot snap) {
        return switch (plan.mode()) {
            case EXPANDED -> "◀";
            case COLLAPSED_MANUAL -> plan.chipCompactLabel() ? "▶" : "Lv." + snap.level() + " ▶";
            case COLLAPSED_AUTO -> plan.chipCompactLabel() ? "↗" : "Lv." + snap.level() + " ↗";
            case HIDDEN -> "";
        };
    }

    private static final class PanelStateHolder {
        WorkbenchPanelSnapshot snapshot;
        Plan plan = Plan.hidden();
        String lastToggleLabel;
        Mode lastTooltipMode;
        boolean suppressNextRelease;
    }

    /**
     * Strictly non-interactive stone backdrop & data renderer inserted before interactive widgets.
     * Extends {@link AbstractWidget} (not {@code Button}) so it never displays a NOT_ALLOWED cursor
     * or steals focus/narration.
     */
    private static final class PanelBackdropWidget extends AbstractWidget {
        private final PanelStateHolder holder;

        PanelBackdropWidget(PanelStateHolder holder) {
            super(0, 0, 0, 0, Component.empty());
            this.holder = holder;
            this.active = false;
        }

        @Override
        public boolean isMouseOver(double mouseX, double mouseY) {
            return false;
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            return false;
        }

        @Override
        public boolean mouseReleased(MouseButtonEvent event) {
            return false;
        }

        @Override
        public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
            return false;
        }

        @Override
        public ComponentPath nextFocusPath(FocusNavigationEvent event) {
            return null;
        }

        @Override
        public void setFocused(boolean focused) {}

        @Override
        public NarratableEntry.NarrationPriority narrationPriority() {
            return NarratableEntry.NarrationPriority.NONE;
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {}

        @Override
        protected void extractWidgetRenderState(
                GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            WorkbenchPanelSnapshot snap = holder.snapshot;
            Plan plan = holder.plan;
            if (snap == null || plan.mode() != Mode.EXPANDED) {
                return;
            }
            Font font = Minecraft.getInstance().font;
            if (font == null) {
                return;
            }
            Rect pr = plan.panelRect();
            int x = pr.x();
            int y = pr.y();
            int w = pr.w();
            int h = pr.h();

            // 1. Stone container panel matching vanilla Crafting Table frame
            McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);

            // 2. Spruce wood header bar with subtle level dye accent (3px clearance after 2px ribbon)
            int headerX = x + 4;
            int headerY = y + 4;
            int headerW = w - 8;
            int headerH = 18;
            McGuiChrome.drawWoodHeaderBar(
                    g, headerX, headerY, headerW, headerH, WorkbenchPanelSnapshot.headerAccentArgb(snap.level()));
            String titleFull = "作業台 Lv." + snap.level();
            int titleMaxW = Math.max(24, headerW - WorkbenchPanelLayout.COLLAPSE_BTN_SIZE - 17);
            String headerTitle =
                    font.width(titleFull) <= titleMaxW
                            ? titleFull
                            : trim(font, "Lv." + snap.level(), titleMaxW);
            g.text(font, headerTitle, headerX + 9, headerY + 5, McUiPalette.WOOD_HEADER_TEXT, true);

            // 3. Progress line & progress bar
            int innerLeft = x + 7;
            int innerRight = x + w - 7;
            int innerW = Math.max(16, innerRight - innerLeft);
            int progressY = y + 26;
            if (snap.isMaxLevel()) {
                String rightText = "最大";
                int rightW = font.width(rightText);
                String leftText = trim(font, "累計 " + snap.craftCount() + "個", Math.max(16, innerW - rightW - 4));
                g.text(font, leftText, innerLeft, progressY, McUiPalette.INK_PRIMARY, false);
                g.text(font, rightText, innerRight - rightW, progressY, McUiPalette.INK_AMBER, false);
            } else {
                String rightText = "あと" + snap.toNext() + "個";
                int rightW = font.width(rightText);
                String countText = snap.craftCount() + " / " + snap.nextThreshold();
                if (font.width(countText) + rightW + 4 > innerW) {
                    countText = snap.craftCount() + "/" + snap.nextThreshold();
                }
                String leftText = trim(font, countText, Math.max(16, innerW - rightW - 4));
                g.text(font, leftText, innerLeft, progressY, McUiPalette.INK_PRIMARY, false);
                g.text(font, rightText, innerRight - rightW, progressY, McUiPalette.INK_SECONDARY, false);
            }
            McGuiChrome.drawProgressBar(
                    g,
                    innerLeft,
                    y + 37,
                    innerW,
                    7,
                    snap.progressRatio(),
                    WorkbenchPanelSnapshot.levelBarColorArgb(snap.level()));

            // 4. Divider & odds header
            McGuiChrome.drawDividerHorizontal(g, x + 6, y + 48, w - 12);
            int oddsHeaderY = y + 54;
            String oddsRight = snap.isMaxLevel() ? "最大Lv" : "次Lv比";
            int oddsRightW = font.width(oddsRight);
            g.text(font, "排出確率", innerLeft, oddsHeaderY, McUiPalette.TEXT_TITLE, false);
            g.text(font, oddsRight, innerRight - oddsRightW, oddsHeaderY, McUiPalette.INK_SECONDARY, false);

            // 5. Five rarity odds rows with light zebra striping (preserves >= 4.8:1 contrast on stone grain)
            boolean showDelta = !snap.isMaxLevel();
            int deltaColW = 0;
            if (showDelta) {
                for (int i = 0; i < WorkbenchPanelSnapshot.RARITY_COUNT; i++) {
                    String d = WorkbenchPanelSnapshot.formatSignedDeltaTenths(snap.odds().get(i).deltaTenths());
                    deltaColW = Math.max(deltaColW, font.width(d));
                }
            }
            int pctColW = 0;
            for (int i = 0; i < WorkbenchPanelSnapshot.RARITY_COUNT; i++) {
                String p = WorkbenchPanelSnapshot.formatTenths(snap.odds().get(i).currentTenths());
                pctColW = Math.max(pctColW, font.width(p));
            }
            int pctRightEdge = showDelta ? (innerRight - deltaColW - 5) : innerRight;
            int labelMaxW = Math.max(0, (pctRightEdge - pctColW - 4) - (x + 8));

            for (int i = 0; i < WorkbenchPanelSnapshot.RARITY_COUNT; i++) {
                RarityOdds entry = snap.odds().get(i);
                int rowY = y + 65 + i * 13;
                if (i % 2 == 1) {
                    g.fill(x + 6, rowY, x + w - 6, rowY + 12, 0x18FFFFFF);
                }

                if (labelMaxW > 0) {
                    String rarityName =
                            trim(font, WorkbenchPanelSnapshot.rarityLabel(i, plan.compactLabels()), labelMaxW);
                    g.text(
                            font,
                            rarityName,
                            x + 8,
                            rowY + 2,
                            WorkbenchPanelSnapshot.rarityColorArgb(i),
                            false);
                }

                String pctText = WorkbenchPanelSnapshot.formatTenths(entry.currentTenths());
                int pw = font.width(pctText);
                g.text(
                        font,
                        pctText,
                        pctRightEdge - pw,
                        rowY + 2,
                        McUiPalette.INK_PRIMARY,
                        false);

                if (showDelta) {
                    int delta = entry.deltaTenths();
                    String deltaText = WorkbenchPanelSnapshot.formatSignedDeltaTenths(delta);
                    int dw = font.width(deltaText);
                    int deltaColor =
                            delta > 0 ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY;
                    g.text(font, deltaText, innerRight - dw, rowY + 2, deltaColor, false);
                }
            }

            // 6. Bottom divider above CTA button
            McGuiChrome.drawDividerHorizontal(g, x + 6, y + 133, w - 12);
        }
    }

    /** Compact MC stone button used for both the header collapse toggle and the collapsed chip. */
    private static final class ToggleChipButton extends Button {
        private final PanelStateHolder holder;

        ToggleChipButton(PanelStateHolder holder, OnPress onPress) {
            super(0, 0, 14, 14, Component.literal("◀"), onPress, DEFAULT_NARRATION);
            this.holder = holder;
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            boolean hovered = this.active && this.isHovered();
            int accent =
                    holder.plan.mode() == Mode.EXPANDED || holder.snapshot == null
                            ? McUiPalette.ACCENT_NONE
                            : WorkbenchPanelSnapshot.headerAccentArgb(holder.snapshot.level());
            McGuiChrome.drawStoneCard(g, x, y, w, h, hovered, !this.active, accent);
            Font font = Minecraft.getInstance().font;
            if (font == null) {
                return;
            }
            String label = getMessage().getString();
            int leftPad = accent != McUiPalette.ACCENT_NONE ? 3 : 0;
            int tx = x + leftPad + Math.max(1, (w - leftPad - font.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, label, tx, ty, McUiPalette.INK_PRIMARY, false);
        }
    }

    private static String trim(Font font, String text, int maxW) {
        if (text == null || maxW <= 0) {
            return "";
        }
        if (font.width(text) <= maxW) {
            return text;
        }
        String ellipsis = "…";
        int budget = maxW - font.width(ellipsis);
        if (budget <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, budget, false) + ellipsis;
    }
}
