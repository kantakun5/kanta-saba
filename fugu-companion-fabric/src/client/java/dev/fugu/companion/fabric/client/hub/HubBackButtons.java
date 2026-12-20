package dev.fugu.companion.fabric.client.hub;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * Shared {@code ← メニュー} button for Companion screens (B-237).
 *
 * <p>Pressing the button only starts a display-success-confirmed return via
 * {@link HubClientMod#requestConfirmedMenuReturn}; the source screen is closed by the
 * confirmed-exit hook once the matching {@code OPEN_MENU} success arrives, never on click.
 * Disabled (locked) rendering draws the label from a plain {@link String} at {@code 1.0x} with
 * {@code shadow=false} to avoid the MC 26.2 {@code WithInactiveMessage} grey styling.
 */
public final class HubBackButtons {
    public static final String LABEL_FULL = BackToMenuButtonMath.LABEL_FULL;
    public static final String LABEL_COMPACT = BackToMenuButtonMath.LABEL_COMPACT;

    private HubBackButtons() {}

    public static HubBackButton create(
            Screen sourceScreen, BackToMenuButtonMath.Rect rect, String targetEntryId, Runnable onConfirmedExit) {
        if (rect == null) {
            return new HubBackButton(sourceScreen, 0, 0, 0, 0, targetEntryId, null, null, onConfirmedExit, false);
        }
        return create(sourceScreen, rect.x(), rect.y(), rect.width(), rect.height(), targetEntryId, null, null, onConfirmedExit);
    }

    public static HubBackButton create(
            Screen sourceScreen,
            int x,
            int y,
            int width,
            int height,
            String targetEntryId,
            BooleanSupplier canLeave,
            Supplier<String> lockReasonSupplier,
            Runnable onConfirmedExit) {
        return new HubBackButton(sourceScreen, x, y, width, height, targetEntryId, canLeave, lockReasonSupplier, onConfirmedExit, false);
    }

    /** Casino-palette variant used by the lounge/casino screens (B-237 Wave B, rear half). */
    public static HubBackButton createCasino(
            Screen sourceScreen,
            int x,
            int y,
            int width,
            int height,
            String targetEntryId,
            BooleanSupplier canLeave,
            Supplier<String> lockReasonSupplier,
            Runnable onConfirmedExit) {
        return new HubBackButton(sourceScreen, x, y, width, height, targetEntryId, canLeave, lockReasonSupplier, onConfirmedExit, true);
    }

    public static boolean triggerReturn(
            Screen sourceScreen, String targetEntryId, BooleanSupplier canLeave, Runnable onConfirmedExit) {
        Minecraft mc = Minecraft.getInstance();
        var outcome =
                HubClientMod.requestConfirmedMenuReturn(mc, sourceScreen, targetEntryId, canLeave, onConfirmedExit);
        if (outcome == dev.fugu.companion.client.navigation.MenuReturnCoordinator.BeginOutcome.SENT) {
            playClickSound(mc, 1.1f);
            return true;
        }
        return false;
    }

    private static void playClickSound(Minecraft mc, float pitch) {
        try {
            if (mc != null && mc.getSoundManager() != null) {
                mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
            }
        } catch (RuntimeException ignored) {
            // Sound is cosmetic; a return request must never fail because of it.
        }
    }

    public static Tooltip buildTooltip(Screen screen, String customLockReason) {
        String reason =
                customLockReason != null && !customLockReason.isBlank()
                        ? customLockReason
                        : HubMenuReturnGuard.lockReason(screen);
        if (reason != null && !reason.isBlank()) {
            return Tooltip.create(Component.literal(reason));
        }
        return Tooltip.create(
                Component.literal("ふぐメニュー (/menu・" + HubClientMod.hubMenuKeyLabel() + "キー) へ戻る"));
    }

    public static void drawStoneBackButton(
            GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, boolean hovered, boolean enabled) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (enabled) {
            McGuiChrome.drawStoneCard(g, x, y, w, h, hovered, false, McUiPalette.ACCENT_NONE);
        } else {
            g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
            }
        }
        if (font == null) {
            return;
        }
        String label = pickLabel(font, w);
        int tx = x + Math.max(1, (w - font.width(label)) / 2);
        int ty = y + Math.max(1, (h - 8) / 2);
        int color = enabled ? McUiPalette.TEXT_PRIMARY : McUiPalette.DISABLED_BTN_TEXT;
        g.text(font, label, tx, ty, color, false);
    }

    public static void drawCasinoBackButton(
            GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, boolean hovered, boolean enabled) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg = enabled ? (hovered ? 0xFF342638 : 0xFF221A24) : 0xFF1A171C;
        int border = enabled ? (hovered ? 0xFFE6C15A : 0xFF8E6F2E) : 0xFF4A433C;
        g.fill(x, y, x + w, y + h, bg);
        g.outline(x, y, w, h, border);
        if (font == null) {
            return;
        }
        String label = pickLabel(font, w);
        int tx = x + Math.max(1, (w - font.width(label)) / 2);
        int ty = y + Math.max(1, (h - 8) / 2);
        int color = enabled ? 0xFFF5E6C8 : 0xFF7A7068;
        g.text(font, label, tx, ty, color, false);
    }

    private static String pickLabel(Font font, int width) {
        int maxW = Math.max(4, width - 4);
        if (font.width(LABEL_FULL) <= maxW) {
            return LABEL_FULL;
        }
        if (font.width(LABEL_COMPACT) <= maxW) {
            return LABEL_COMPACT;
        }
        return trimLabel(font, LABEL_COMPACT, maxW);
    }

    private static String trimLabel(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int ellW = font.width(ellipsis);
        if (maxWidth <= ellW) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, maxWidth - ellW) + ellipsis;
    }

    /** Stone {@code ← メニュー} button whose active state and tooltip track the live lock state. */
    public static final class HubBackButton extends Button {
        private final Screen sourceScreen;
        private final String targetEntryId;
        private final BooleanSupplier canLeave;
        private final Supplier<String> lockReasonSupplier;
        private final Runnable onConfirmedExit;
        private final boolean casino;
        private String lastTooltipText;

        public HubBackButton(
                Screen sourceScreen,
                int x,
                int y,
                int width,
                int height,
                String targetEntryId,
                BooleanSupplier canLeave,
                Supplier<String> lockReasonSupplier,
                Runnable onConfirmedExit) {
            this(sourceScreen, x, y, width, height, targetEntryId, canLeave, lockReasonSupplier, onConfirmedExit, false);
        }

        public HubBackButton(
                Screen sourceScreen,
                int x,
                int y,
                int width,
                int height,
                String targetEntryId,
                BooleanSupplier canLeave,
                Supplier<String> lockReasonSupplier,
                Runnable onConfirmedExit,
                boolean casino) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.literal(LABEL_FULL),
                    b -> triggerReturn(sourceScreen, targetEntryId, canLeave, onConfirmedExit),
                    DEFAULT_NARRATION);
            this.sourceScreen = sourceScreen;
            this.targetEntryId = targetEntryId;
            this.canLeave = canLeave;
            this.lockReasonSupplier = lockReasonSupplier;
            this.onConfirmedExit = onConfirmedExit;
            this.casino = casino;
        }

        private boolean canLeaveNow() {
            boolean supplierOk;
            try {
                supplierOk = canLeave == null || canLeave.getAsBoolean();
            } catch (RuntimeException ex) {
                supplierOk = false;
            }
            return HubMenuReturnGuard.canLeaveForMenu(sourceScreen) && supplierOk;
        }

        private String lockReasonNow(boolean canLeave) {
            if (canLeave) {
                return "";
            }
            String custom = "";
            if (lockReasonSupplier != null) {
                try {
                    String supplied = lockReasonSupplier.get();
                    custom = supplied == null ? "" : supplied;
                } catch (RuntimeException ignored) {
                    custom = "";
                }
            }
            if (!custom.isBlank()) {
                return custom;
            }
            String guardReason = HubMenuReturnGuard.lockReason(sourceScreen);
            if (guardReason != null && !guardReason.isBlank()) {
                return guardReason;
            }
            return HubMenuReturnGuard.raidLockReason();
        }

        private void syncLockState() {
            boolean ok = canLeaveNow();
            this.active = ok;
            String reason = lockReasonNow(ok);
            String text =
                    !reason.isBlank()
                            ? reason
                            : "ふぐメニュー (/menu・" + HubClientMod.hubMenuKeyLabel() + "キー) へ戻る";
            if (!text.equals(lastTooltipText)) {
                lastTooltipText = text;
                setTooltip(Tooltip.create(Component.literal(text)));
            }
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            // Fully overridden rendering (no super call): the widget message stays LABEL_FULL so
            // clientBot searches via getMessage().getString() still find this button, while the
            // drawn label below is a plain string (WithInactiveMessage avoidance).
            boolean ok = canLeaveNow();
            this.active = ok;
            syncLockState();
            Minecraft mc = Minecraft.getInstance();
            Font font = mc == null ? null : mc.font;
            boolean hovered = ok && isHoveredOrFocused();
            if (casino) {
                drawCasinoBackButton(g, font, getX(), getY(), getWidth(), getHeight(), hovered, ok);
            } else {
                drawStoneBackButton(g, font, getX(), getY(), getWidth(), getHeight(), hovered, ok);
            }
        }
    }
}
