package dev.fugu.companion.fabric.client.navigation;

import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.navigation.ContainerSideChipInputGuard;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.ChipCopy;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.CookingAvailability;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Mode;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Plan;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Rect;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.StationKind;
import dev.fugu.companion.client.navigation.VanillaStationChipState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.alchemy.AlchemyNetworking;
import dev.fugu.companion.fabric.client.cooking.CookingNetworking;
import dev.fugu.companion.client.forge.ForgeAction;
import dev.fugu.companion.fabric.client.forge.ForgeNetworking;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.AbstractRecipeBookScreenAccessor;
import java.util.ArrayList;
import java.util.List;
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
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.BrewingStandScreen;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.client.gui.screens.inventory.SmokerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Stone side chip shown next to the vanilla anvil / brewing stand / furnace-or-smoker screens
 * (B-237). Clicking the CTA never closes the vanilla container on the client: the destination
 * screen replaces it only after the server confirms the transition.
 */
public final class VanillaStationOverlay {
    private static final int DEFAULT_CONTAINER_W = 176;
    private static final int DEFAULT_CONTAINER_H = 166;
    private static final Tooltip COLLAPSE_TOOLTIP = Tooltip.create(Component.literal("チップを折りたたむ"));
    private static final Tooltip EXPAND_TOOLTIP = Tooltip.create(Component.literal("チップを展開する"));

    private VanillaStationOverlay() {}

    /** Classifies a vanilla station screen; {@code BlastFurnaceScreen} is strictly excluded. */
    public static StationKind classifyScreen(Screen screen) {
        if (screen == null) {
            return null;
        }
        return classifyScreenClass(screen.getClass());
    }

    /** Headless-friendly classification by class (used by unit tests without instantiating screens). */
    public static StationKind classifyScreenClass(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        String simple = cls.getSimpleName();
        if ("BlastFurnaceScreen".equals(simple) || BlastFurnaceScreen.class.isAssignableFrom(cls)) {
            return null;
        }
        if (AnvilScreen.class.isAssignableFrom(cls) || "AnvilScreen".equals(simple)) {
            return StationKind.ANVIL;
        }
        if (BrewingStandScreen.class.isAssignableFrom(cls) || "BrewingStandScreen".equals(simple)) {
            return StationKind.BREWING_STAND;
        }
        if (FurnaceScreen.class.isAssignableFrom(cls)
                || SmokerScreen.class.isAssignableFrom(cls)
                || "FurnaceScreen".equals(simple)
                || "SmokerScreen".equals(simple)) {
            return StationKind.FURNACE_OR_SMOKER;
        }
        return null;
    }

    /**
     * Cooking availability in three states: Companion UI sendable, classic-only command present,
     * or unavailable (chip hidden without consuming any onboarding flag).
     */
    public static CookingAvailability resolveCookingAvailability(Minecraft client) {
        try {
            if (CookingNetworking.canSend()) {
                return CookingAvailability.COMPANION_UI;
            }
        } catch (Throwable ignored) {
            // Fall through to the command/hub checks below.
        }
        Minecraft mc = client != null ? client : Minecraft.getInstance();
        try {
            if (mc != null
                    && mc.getConnection() != null
                    && mc.getConnection().getCommands() != null
                    && mc.getConnection().getCommands().getRoot() != null
                    && mc.getConnection().getCommands().getRoot().getChild("cook") != null) {
                return CookingAvailability.CLASSIC_ONLY;
            }
        } catch (Throwable ignored) {
            // Fall through to the hub entry check below.
        }
        try {
            if (HubClientMod.state() != null && HubClientMod.state().findEntry("cooking").isPresent()) {
                return CookingAvailability.CLASSIC_ONLY;
            }
        } catch (Throwable ignored) {
            // No hub snapshot yet: unavailable.
        }
        return CookingAvailability.UNAVAILABLE;
    }

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    StationKind kind = classifyScreen(screen);
                    if (kind == null) {
                        return;
                    }
                    if (client != null && client.gameDirectory != null) {
                        VanillaStationChipState.get().ensureLoaded(client.gameDirectory.toPath());
                    }

                    StationHolder holder = new StationHolder(kind);
                    PanelBackdropWidget backdrop = new PanelBackdropWidget(holder);
                    ToggleChipButton toggleBtn =
                            new ToggleChipButton(
                                    pressed -> {
                                        clearButtonFocus(screen, pressed);
                                        handleToggle(client, holder);
                                    });
                    Button ctaBtn =
                            Button.builder(
                                            Component.literal("開く"),
                                            pressed -> {
                                                clearButtonFocus(screen, pressed);
                                                handleCta(client, holder);
                                            })
                                    .bounds(0, 0, 100, VanillaStationChipLayout.CTA_BTN_HEIGHT)
                                    .build();

                    Screens.getWidgets(screen).add(backdrop);
                    Screens.getWidgets(screen).add(toggleBtn);
                    Screens.getWidgets(screen).add(ctaBtn);

                    // Prevent AbstractContainerScreen from interpreting chip clicks/drags/releases
                    // as outside-container (-999) item drops, even after collapse/move/hide.
                    ScreenMouseEvents.allowMouseClick(screen)
                            .register(
                                    (s, event) -> {
                                        ContainerSideChipInputGuard.ClickDecision decision =
                                                holder.guard.onMouseDown(holder.plan, event.x(), event.y(), event.button());
                                        return decision
                                                != ContainerSideChipInputGuard.ClickDecision.CONSUME_AND_LATCH_RELEASE;
                                    });
                    ScreenMouseEvents.beforeMouseClick(screen)
                            .register(
                                    (s, event) -> {
                                        holder.guard.onMouseDown(holder.plan, event.x(), event.y(), event.button());
                                    });
                    ScreenMouseEvents.allowMouseDrag(screen)
                            .register(
                                    (s, event, dragX, dragY) ->
                                            !holder.guard.shouldConsumeMouseDrag(event.button()));
                    ScreenMouseEvents.allowMouseRelease(screen)
                            .register(
                                    (s, event) -> {
                                        if (holder.guard.shouldConsumeMouseRelease(event.button())) {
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

    private static void handleToggle(Minecraft client, StationHolder holder) {
        Plan current = holder.plan;
        if (current.mode() == Mode.EXPANDED) {
            VanillaStationChipState.get().setCollapsed(holder.kind, true);
        } else if (current.mode() == Mode.COLLAPSED_MANUAL) {
            VanillaStationChipState.get().setCollapsed(holder.kind, false);
        } else if (current.mode() == Mode.COLLAPSED_AUTO) {
            handleCta(client, holder);
        }
    }

    private static void handleCta(Minecraft client, StationHolder holder) {
        Minecraft mc = client != null ? client : Minecraft.getInstance();
        if (mc == null || mc.getConnection() == null) {
            return;
        }
        // Never close the vanilla container here: the server-confirmed snapshot replaces the vanilla screen.
        switch (holder.kind) {
            case ANVIL -> {
                if (!ForgeNetworking.sendAction(ForgeAction.openCurrentAnvil()) && mc.getConnection() != null) {
                    mc.getConnection().sendCommand("forge open-current");
                }
            }
            case BREWING_STAND -> AlchemyNetworking.open("DEX");
            case FURNACE_OR_SMOKER -> {
                if (holder.cookingAvail == CookingAvailability.COMPANION_UI) {
                    mc.getConnection().sendCommand("cook");
                } else if (holder.cookingAvail == CookingAvailability.CLASSIC_ONLY) {
                    mc.getConnection().sendCommand("cook dex");
                }
            }
        }
    }

    private static boolean canSendForge() {
        try {
            return ForgeNetworking.canSend();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean canSendAlchemy() {
        try {
            return AlchemyNetworking.canSend();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int syncedClassicDishCount() {
        try {
            CookingClientState state = CookingClientState.get();
            if (state != null && state.hasSnapshot()) {
                var snap = state.snapshot();
                if (snap != null && snap.classicDex() != null) {
                    return snap.classicDex().totalCount();
                }
            }
        } catch (Throwable ignored) {
            // Unsynced: generic copy only.
        }
        return 0;
    }

    private static boolean isNarrowFullscreenRecipeBook(Screen screen) {
        if (screen instanceof AbstractRecipeBookScreenAccessor accessor) {
            return accessor.fugu$widthTooNarrow()
                    && accessor.fugu$recipeBookComponent() != null
                    && accessor.fugu$recipeBookComponent().isVisible();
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
            StationHolder holder,
            PanelBackdropWidget backdrop,
            ToggleChipButton toggleBtn,
            Button ctaBtn) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        int contLeft;
        int contTop;
        int contW;
        int contH;
        if (screen instanceof AbstractContainerScreenAccessor accessor) {
            contLeft = accessor.fugu$leftPos();
            contTop = accessor.fugu$topPos();
            contW = accessor.fugu$imageWidth();
            contH = accessor.fugu$imageHeight();
        } else {
            contW = DEFAULT_CONTAINER_W;
            contH = DEFAULT_CONTAINER_H;
            contLeft = (screen.width - contW) / 2;
            contTop = (screen.height - contH) / 2;
        }

        CookingAvailability cookingAvail = resolveCookingAvailability(mc);
        boolean featureAvailable =
                VanillaStationChipLayout.isStationAvailable(
                        holder.kind, canSendForge(), canSendAlchemy(), cookingAvail);
        boolean narrow = isNarrowFullscreenRecipeBook(screen);
        Plan plan =
                narrow
                        ? Plan.hidden(holder.kind)
                        : VanillaStationChipLayout.solve(
                                holder.kind,
                                screen.width,
                                screen.height,
                                contLeft,
                                contTop,
                                contW,
                                contH,
                                VanillaStationChipState.get().isCollapsed(holder.kind),
                                featureAvailable,
                                narrow);
        Mode prevMode = holder.plan.mode();
        holder.plan = plan;
        holder.cookingAvail = cookingAvail;
        holder.copy =
                VanillaStationChipLayout.copyFor(
                        holder.kind,
                        cookingAvail,
                        cookingAvail == CookingAvailability.COMPANION_UI ? syncedClassicDishCount() : 0);
        if (plan.mode() != prevMode) {
            clearButtonFocus(screen, toggleBtn);
            clearButtonFocus(screen, ctaBtn);
        }

        boolean expanded = plan.mode() == Mode.EXPANDED;
        backdrop.visible = expanded;
        if (expanded) {
            Rect panel = plan.panelRect();
            backdrop.setPosition(panel.x(), panel.y());
            backdrop.setSize(panel.w(), panel.h());
        }

        boolean showToggle = plan.mode() != Mode.HIDDEN && !plan.toggleRect().isEmpty();
        toggleBtn.visible = showToggle;
        toggleBtn.active = showToggle;
        if (!showToggle) {
            clearButtonFocus(screen, toggleBtn);
        } else {
            Rect toggle = plan.toggleRect();
            toggleBtn.setPosition(toggle.x(), toggle.y());
            toggleBtn.setSize(toggle.w(), toggle.h());
            String label = toggleLabel(plan, holder.copy);
            if (!label.equals(holder.lastToggleLabel)) {
                holder.lastToggleLabel = label;
                toggleBtn.setMessage(Component.literal(label));
            }
            Tooltip tooltip = plan.mode() == Mode.EXPANDED ? COLLAPSE_TOOLTIP : EXPAND_TOOLTIP;
            if (tooltip != holder.lastToggleTooltip) {
                holder.lastToggleTooltip = tooltip;
                toggleBtn.setTooltip(tooltip);
            }
        }

        ctaBtn.visible = expanded;
        ctaBtn.active = expanded;
        if (!expanded) {
            clearButtonFocus(screen, ctaBtn);
        } else {
            Rect cta = plan.ctaRect();
            ctaBtn.setPosition(cta.x(), cta.y());
            ctaBtn.setSize(cta.w(), cta.h());
            String label = plan.compactCtaLabel() ? holder.copy.ctaCompact() : holder.copy.ctaFull();
            if (!label.equals(holder.lastCtaLabel)) {
                holder.lastCtaLabel = label;
                ctaBtn.setMessage(Component.literal(label));
            }
            String tooltipText = holder.copy.ctaTooltip();
            if (!tooltipText.equals(holder.lastCtaTooltipText)) {
                holder.lastCtaTooltipText = tooltipText;
                ctaBtn.setTooltip(Tooltip.create(Component.literal(tooltipText)));
            }
        }
    }

    private static String toggleLabel(Plan plan, ChipCopy copy) {
        return switch (plan.mode()) {
            case EXPANDED -> "◀";
            case COLLAPSED_MANUAL, COLLAPSED_AUTO -> plan.chipCompactLabel() ? "▶" : copy.chipLabel();
            case HIDDEN -> "";
        };
    }

    private static List<String> wrapText(Font font, String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (font == null || text == null || text.isEmpty() || maxWidth <= 0) {
            return lines;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            String candidate = current.toString() + text.charAt(i);
            if (font.width(candidate) > maxWidth && current.length() > 0) {
                lines.add(current.toString());
                current = new StringBuilder().append(text.charAt(i));
            } else {
                current.append(text.charAt(i));
            }
        }
        if (current.length() > 0) {
            lines.add(current.toString());
        }
        // Avoid a 1-2 character orphan on the second line (e.g. a lone "鑑" / "理" at ~122px):
        // prefer a natural delimiter break that fits both lines, else move a 3-4 char tail down.
        if (lines.size() == 2 && lines.get(1).codePointCount(0, lines.get(1).length()) <= 2) {
            String bestFirst = null;
            String bestSecond = null;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c != '・' && c != '＆' && c != '（') {
                    continue;
                }
                String first = text.substring(0, i + 1);
                String second = text.substring(i + 1);
                if (!second.isEmpty()
                        && font.width(first) <= maxWidth
                        && font.width(second) <= maxWidth) {
                    bestFirst = first;
                    bestSecond = second;
                }
            }
            if (bestFirst != null) {
                return List.of(bestFirst, bestSecond);
            }
            int totalCodePoints = text.codePointCount(0, text.length());
            for (int move = 4; move >= 3; move--) {
                if (totalCodePoints <= move) {
                    continue;
                }
                int split = text.offsetByCodePoints(0, totalCodePoints - move);
                String first = text.substring(0, split);
                String second = text.substring(split);
                if (font.width(first) <= maxWidth && font.width(second) <= maxWidth) {
                    return List.of(first, second);
                }
            }
        }
        return lines;
    }

    private static String trim(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int budget = maxWidth - font.width(ellipsis);
        if (budget <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, budget, false) + ellipsis;
    }

    private static final class StationHolder {
        final StationKind kind;
        final ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();
        Plan plan;
        CookingAvailability cookingAvail = CookingAvailability.UNAVAILABLE;
        ChipCopy copy;
        String lastToggleLabel;
        Tooltip lastToggleTooltip;
        String lastCtaLabel;
        String lastCtaTooltipText = "";

        StationHolder(StationKind kind) {
            this.kind = kind;
            this.plan = Plan.hidden(kind);
            this.copy = VanillaStationChipLayout.copyFor(kind, CookingAvailability.UNAVAILABLE, 0);
        }
    }

    /** Non-interactive stone backdrop inserted before the chip widgets (never steals input/focus). */
    private static final class PanelBackdropWidget extends AbstractWidget {
        private final StationHolder holder;

        PanelBackdropWidget(StationHolder holder) {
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
            Plan plan = holder.plan;
            if (plan.mode() != Mode.EXPANDED) {
                return;
            }
            Font font = Minecraft.getInstance() == null ? null : Minecraft.getInstance().font;
            if (font == null) {
                return;
            }
            Rect panel = plan.panelRect();
            int x = panel.x();
            int y = panel.y();
            int w = panel.w();
            int h = panel.h();

            McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);

            int headerX = x + 4;
            int headerY = y + 4;
            int headerW = w - 8;
            int headerH = 18;
            int accent =
                    switch (holder.kind) {
                        case ANVIL -> McUiPalette.traderAccent("weapons");
                        case BREWING_STAND -> McUiPalette.traderAccent("potion");
                        case FURNACE_OR_SMOKER -> McUiPalette.traderAccent("food");
                    };
            McGuiChrome.drawWoodHeaderBar(g, headerX, headerY, headerW, headerH, accent);
            String heading = holder.copy.heading();
            int headingMaxW = Math.max(24, headerW - VanillaStationChipLayout.COLLAPSE_BTN_SIZE - 17);
            g.text(font, trim(font, heading, headingMaxW), headerX + 9, headerY + 5, McUiPalette.WOOD_HEADER_TEXT, true);

            Rect cta = plan.ctaRect();
            int boxX = x + 7;
            int boxY = headerY + headerH + 4;
            int boxW = Math.max(16, w - 14);
            int boxH = Math.max(10, cta.y() - boxY - 4);
            McGuiChrome.drawParchmentSpeechBox(g, boxX, boxY, boxW, boxH, boxX + boxW / 2, false, false);
            List<String> lines = wrapText(font, holder.copy.summary(), Math.max(8, boxW - 8));
            int maxLines = Math.max(1, boxH / 10);
            for (int i = 0; i < Math.min(lines.size(), maxLines); i++) {
                g.text(font, lines.get(i), boxX + 4, boxY + 4 + i * 10, McUiPalette.PARCHMENT_TEXT, false);
            }
        }
    }

    /** Compact stone button used for both the header collapse toggle and the collapsed chip. */
    private static final class ToggleChipButton extends Button {
        ToggleChipButton(OnPress onPress) {
            super(0, 0, VanillaStationChipLayout.COLLAPSE_BTN_SIZE, VanillaStationChipLayout.COLLAPSE_BTN_SIZE,
                    Component.literal("◀"), onPress, DEFAULT_NARRATION);
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            boolean hovered = this.active && isHoveredOrFocused();
            McGuiChrome.drawStoneCard(g, x, y, w, h, hovered, !this.active, McUiPalette.ACCENT_NONE);
            Font font = Minecraft.getInstance() == null ? null : Minecraft.getInstance().font;
            if (font == null) {
                return;
            }
            String label = getMessage().getString();
            int tx = x + Math.max(1, (w - font.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, label, tx, ty, McUiPalette.INK_PRIMARY, false);
        }
    }
}
