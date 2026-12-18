package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * B-239 Stage 1 welcome guide: MC UI v2 stone panel with a parchment card.
 * {@code init()} reaching the screen is the actual display success point — for an auto
 * offer it sends the {@code WELCOME_SHOWN} ack exactly once (replay offers never ack).
 * No animated motion is used, so the screen is inherently {@code reduceMotion}-safe.
 */
public final class WelcomeGuideScreen extends Screen {

    private static final String TITLE = "ようこそ！ふぐサーバーへ";
    private static final String UNBOUND_HINT = "設定 → 操作設定で割り当て";

    private final boolean autoOffer;
    private final boolean tradersAvailable;
    private final boolean leftAltAvailable;

    private OnboardingLayoutBridge.Rect panel = new OnboardingLayoutBridge.Rect(0, 0, 0, 0);
    private boolean welcomeAckSent;

    public WelcomeGuideScreen(boolean autoOffer, boolean tradersAvailable, boolean leftAltAvailable) {
        super(Component.literal(TITLE));
        this.autoOffer = autoOffer;
        this.tradersAvailable = tradersAvailable;
        this.leftAltAvailable = leftAltAvailable;
    }

    public boolean isAutoOffer() {
        return autoOffer;
    }

    public boolean hasSentWelcomeAck() {
        return welcomeAckSent;
    }

    @Override
    protected void init() {
        super.init();
        panel = OnboardingLayoutBridge.computeWelcomePanel(width, height);
        int buttonW = 110;
        int buttonH = 20;
        int buttonX = panel.x() + Math.max(0, (panel.width() - buttonW) / 2);
        int buttonY = panel.bottom() - buttonH - 10;
        addRenderableWidget(
                Button.builder(Component.literal("はじめる"), b -> onClose())
                        .bounds(buttonX, buttonY, buttonW, buttonH)
                        .build());
        // Display success = init reached. Auto offers ack here (once); replay never acks.
        if (autoOffer && !welcomeAckSent) {
            welcomeAckSent = OnboardingNetworking.sendWelcomeShown();
        }
    }

    @Override
    public void tick() {
        super.tick();
        // Retry only until the ack is actually encoded/sent once; never re-ack after success.
        if (autoOffer && !welcomeAckSent) {
            welcomeAckSent = OnboardingNetworking.sendWelcomeShown();
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (panel.isEmpty()) {
            panel = OnboardingLayoutBridge.computeWelcomePanel(width, height);
        }
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());

        int innerX = panel.x() + 8;
        int innerW = Math.max(40, panel.width() - 16);
        McGuiChrome.drawWoodHeaderBar(
                g, innerX, panel.y() + 8, innerW, 18, McUiPalette.DEFAULT_TRADER_ACCENT);
        g.centeredText(
                font,
                trim(TITLE, Math.max(40, innerW - 12)),
                panel.x() + panel.width() / 2,
                panel.y() + 13,
                McUiPalette.WOOD_HEADER_TEXT);

        int cardY = panel.y() + 32;
        int cardH = Math.max(40, panel.bottom() - cardY - 42);
        McGuiChrome.drawParchmentSpeechBox(
                g, innerX, cardY, innerW, cardH, innerX + 12, false, false);
        renderKeyLines(g, innerX + 8, cardY + 6, innerW - 16);

        String footer = "ミニ目標は /onboarding hide で非表示にできます";
        g.text(
                font,
                trim(footer, Math.max(40, innerW - 4)),
                innerX,
                panel.bottom() - 41,
                McUiPalette.TEXT_SECONDARY,
                false);
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void renderKeyLines(GuiGraphicsExtractor g, int x, int y, int maxW) {
        int lineH = 13;
        int ty = y;
        ty = renderKeyLine(g, x, ty, maxW, HubClientMod.hubMenuKey(), "ふぐメニュー");
        ty += lineH;
        ty = renderKeyLine(g, x, ty, maxW, CombatKeyBindings.combatModeKey(), "戦闘モード");
        ty += lineH;
        if (leftAltAvailable) {
            String leftAlt = "左Alt長押し：遠隔メニュー";
            g.text(font, trim(leftAlt, maxW), x, ty, McUiPalette.PARCHMENT_TEXT, false);
            ty += lineH;
        }
        if (tradersAvailable) {
            String traderLine = "初期スポーンの街で商人たちに話しかけよう！";
            g.text(
                    font,
                    trim(traderLine, maxW),
                    x,
                    ty,
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            ty += lineH;
        }
    }

    /**
     * Renders one {@code [key] action} line. An unbound (or not yet registered) key shows
     * the controls-screen guidance instead of a stale default glyph.
     */
    private int renderKeyLine(
            GuiGraphicsExtractor g, int x, int y, int maxW, KeyMapping mapping, String action) {
        String keyLabel;
        if (mapping == null || mapping.isUnbound()) {
            keyLabel = UNBOUND_HINT;
        } else {
            String translated = mapping.getTranslatedKeyMessage().getString();
            keyLabel =
                    translated == null || translated.isBlank()
                            ? UNBOUND_HINT
                            : "[" + translated.trim() + "]";
        }
        String line = keyLabel + "：" + action;
        g.text(font, trim(line, maxW), x, y, McUiPalette.PARCHMENT_TEXT, false);
        return y;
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
        if (minecraft != null) {
            minecraft.gui.setScreen(null);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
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
}
