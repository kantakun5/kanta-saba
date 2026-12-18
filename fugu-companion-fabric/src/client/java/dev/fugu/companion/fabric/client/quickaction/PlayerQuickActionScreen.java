package dev.fugu.companion.fabric.client.quickaction;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.quickaction.QuickActionClientState;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;

/**
 * B-239 face-to-face quick-action panel: compact MC UI v2 stone floating panel with the
 * target's face + name header and five actions. Capabilities gate the buttons; PAY is
 * always disabled ("送金システム準備中") until the B-215 pay entry exists. Pressing a
 * button sends only the fixed action enum — outcomes (accept/prompts) stay in the
 * existing server command flows. Closes on RESULT, 30s TTL, target loss/distance,
 * combat-mode entry, disconnect, ESC or the close button.
 */
public final class PlayerQuickActionScreen extends Screen {

    private static final long SESSION_TTL_MS = 30_000L;
    private static final double MAX_TARGET_DISTANCE_SQR = 25.0;

    private static final String[] ACTION_LABELS = {
        "🎲 チンチロ対戦を申し込む",
        "🪙 コイントス対戦を申し込む",
        "🤝 直接トレード",
        "💰 コインを送る",
        "⚔ レイド / ハントに招待"
    };

    private final long sessionId;
    private final UUID targetUuid;
    private final String targetName;
    private final int capabilities;
    private final long openedAtMs;

    private QuickActionLayoutMath.Layout layout;
    private final McGuiChrome.McLightDisabledButton[] buttons =
            new McGuiChrome.McLightDisabledButton[QuickActionLayoutMath.BUTTON_COUNT];
    private boolean actionSent;

    public PlayerQuickActionScreen(long sessionId, UUID targetUuid, String targetName, int capabilities) {
        super(Component.literal("対面メニュー"));
        this.sessionId = sessionId;
        this.targetUuid = targetUuid;
        this.targetName = targetName == null ? "" : targetName;
        this.capabilities = capabilities;
        this.openedAtMs = System.currentTimeMillis();
    }

    public long sessionId() {
        return sessionId;
    }

    public UUID targetUuid() {
        return targetUuid;
    }

    public boolean hasCapability(int action) {
        if (action < 0 || action >= ACTION_LABELS.length) {
            return false;
        }
        if (action == QuickActionProtocolCodec.ACTION_PAY) {
            return false;
        }
        return (capabilities & QuickActionProtocolCodec.capabilityForAction(action)) != 0;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void init() {
        super.init();
        layout = QuickActionLayoutMath.compute(width, height);
        for (int i = 0; i < buttons.length; i++) {
            final int action = i;
            QuickActionLayoutMath.Rect rect = layout.button(i);
            buttons[i] =
                    addRenderableWidget(
                            new McGuiChrome.McLightDisabledButton(
                                    rect.x(),
                                    rect.y(),
                                    rect.width(),
                                    rect.height(),
                                    Component.literal(ACTION_LABELS[i]),
                                    b -> onAction(action)));
        }
        syncButtons();
    }

    private void syncButtons() {
        boolean locked = actionSent;
        for (int i = 0; i < buttons.length; i++) {
            if (buttons[i] != null) {
                buttons[i].active = !locked && hasCapability(i);
            }
        }
    }

    private void onAction(int action) {
        if (actionSent || !hasCapability(action)) {
            return;
        }
        if (!QuickActionNetworking.sendAction(sessionId, action)) {
            failWithMessage("送信できませんでした");
            return;
        }
        actionSent = true;
        syncButtons();
    }

    /**
     * Server RESULT for this session closes the panel immediately. Failures are
     * reported after closing via a short action-bar message (the panel never lingers).
     */
    public void onResult(int code) {
        if (QuickActionFeedback.isSuccess(code)) {
            closeScreen();
            return;
        }
        failWithMessage(QuickActionFeedback.messageFor(code));
    }

    private void failWithMessage(String message) {
        closeScreen();
        showShortMessage(message);
    }

    private void showShortMessage(String message) {
        Minecraft client = minecraft != null ? minecraft : Minecraft.getInstance();
        if (client == null || client.player == null || message == null || message.isBlank()) {
            return;
        }
        try {
            client.player.sendOverlayMessage(Component.literal(message));
        } catch (Throwable t) {
            client.player.sendSystemMessage(Component.literal(message));
        }
    }

    public void markClosedByServer() {
        closeScreen();
    }

    private void closeScreen() {
        Minecraft client = minecraft != null ? minecraft : Minecraft.getInstance();
        if (client != null && client.gui != null) {
            client.gui.setScreen(null);
        }
    }

    @Override
    public void tick() {
        super.tick();
        long nowMs = System.currentTimeMillis();
        if (nowMs - openedAtMs >= SESSION_TTL_MS) {
            closeScreen();
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || client.level == null) {
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            closeScreen();
            return;
        }
        Player target = findTarget(client);
        if (target == null || target.distanceToSqr(client.player) > MAX_TARGET_DISTANCE_SQR) {
            closeScreen();
        }
    }

    private Player findTarget(Minecraft client) {
        if (client.level == null || targetUuid == null) {
            return null;
        }
        for (var player : client.level.players()) {
            if (targetUuid.equals(player.getUUID())) {
                return player;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (layout == null) {
            layout = QuickActionLayoutMath.compute(width, height);
        }
        QuickActionLayoutMath.Rect panel = layout.panel();
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());

        McGuiChrome.drawWoodHeaderBar(
                g,
                layout.header().x(),
                layout.header().y(),
                layout.header().width(),
                layout.header().height(),
                McUiPalette.DEFAULT_TRADER_ACCENT);
        drawFace(g, layout.face());
        int nameX = layout.face().right() + 5;
        int nameMaxW = Math.max(24, layout.header().right() - nameX - 4);
        String shownName = targetName.isBlank() ? "プレイヤー" : targetName;
        g.text(
                font,
                trim(shownName, nameMaxW),
                nameX,
                layout.header().y() + Math.max(2, (layout.header().height() - font.lineHeight) / 2),
                McUiPalette.WOOD_HEADER_TEXT,
                true);

        QuickActionLayoutMath.Rect description = QuickActionLayoutMath.descriptionRect(layout);
        g.text(
                font,
                trim("目の前のプレイヤーへの操作です", Math.max(24, description.width())),
                description.x(),
                description.y() + 2,
                McUiPalette.TEXT_SECONDARY,
                false);

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        // PAY is always unavailable in B-239: explain on hover instead of silently disabling.
        QuickActionLayoutMath.Rect payRect = layout.button(QuickActionProtocolCodec.ACTION_PAY);
        if (payRect.contains(mouseX, mouseY) && !hasCapability(QuickActionProtocolCodec.ACTION_PAY)) {
            g.setTooltipForNextFrame(
                    font, Component.literal("送金システム準備中"), mouseX, mouseY);
        }
    }

    private void drawFace(GuiGraphicsExtractor g, QuickActionLayoutMath.Rect face) {
        McGuiChrome.drawItemSlot(g, face.x() - 2, face.y() - 2, false);
        ClientPacketListener connection = minecraft != null ? minecraft.getConnection() : null;
        PlayerInfo info =
                connection != null && targetUuid != null ? connection.getPlayerInfo(targetUuid) : null;
        if (info != null) {
            PlayerFaceExtractor.extractRenderState(g, info.getSkin(), face.x(), face.y(), face.width());
            return;
        }
        g.fill(face.x(), face.y(), face.right(), face.bottom(), McUiPalette.SLOT_TILE_BG);
        String initial =
                targetName.isBlank()
                        ? "?"
                        : targetName.substring(0, 1).toUpperCase(Locale.ROOT);
        g.text(
                font,
                initial,
                face.x() + Math.max(1, (face.width() - font.width(initial)) / 2),
                face.y() + Math.max(1, (face.height() - font.lineHeight) / 2),
                McUiPalette.TEXT_PRIMARY,
                false);
    }

    // ------------------------------------------------------------------ input / close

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
        QuickActionClientState.get().closeIfSession(sessionId);
        closeScreen();
    }

    @Override
    public void removed() {
        QuickActionClientState.get().closeIfSession(sessionId);
        super.removed();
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
