package dev.fugu.companion.fabric.client.tv;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame.PlayState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fugu TV control screen (B-280): shows the subscribed TV state and accepts a
 * YouTube / NicoNico URL that is forwarded as {@code /tv play <url>}.
 *
 * <p>Drawn with the Minecraft UI design system (stone container panel + wood
 * header, {@link McUiPalette} / {@link McGuiChrome}). Exactly one {@link EditBox}
 * and standard {@code addRenderableWidget} buttons labelled 「再生」/「閉じる」 are
 * exposed so the clientBot scenario can drive the screen via
 * {@code Screens.getWidgets}.
 */
public final class TvControlScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    static final int MAX_URL_LENGTH = 512;
    private static final int HINT_GRAY = 0xFFA8A8A8;

    private final String tvId;
    private volatile TvStateAnchorFrame frame;
    private EditBox urlBox;
    private Button playButton;
    private Button closeButton;
    private String statusMessage = "";
    private boolean statusError;
    private boolean renderWarned;

    // Panel geometry, recomputed in init().
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int innerX;
    private int innerW;
    private int urlY;
    private int buttonsY;
    private int statusY;
    private BackToMenuButtonMath.Rect backToMenuRect = BackToMenuButtonMath.Rect.EMPTY;

    public TvControlScreen(String tvId, TvStateAnchorFrame frame) {
        super(Component.literal("Fugu TV"));
        this.tvId = tvId == null ? "" : tvId;
        this.frame = frame;
    }

    public void onTvFrame(TvStateAnchorFrame updated) {
        if (updated != null) {
            this.frame = updated;
        }
    }

    public String tvId() {
        return tvId;
    }

    @Override
    protected void init() {
        super.init();
        String previousValue = urlBox == null ? "" : urlBox.getValue();
        panelW = Math.min(380, Math.max(200, width - 40));
        panelH = 178;
        if (panelH > height - 20) {
            panelH = Math.max(120, height - 20);
        }
        panelX = Math.max(4, (width - panelW) / 2);
        panelY = Math.max(4, (height - panelH) / 2);
        innerX = panelX + 12;
        innerW = Math.max(60, panelW - 24);
        urlY = panelY + 96;
        buttonsY = urlY + 26;
        statusY = panelY + panelH - 24;

        backToMenuRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width, height, panelX, panelY, panelW, 18, panelX + 8, panelY + 8, panelW - 16, 20, 0);
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(HubBackButtons.create(this, backToMenuRect, "fugu_tv", () -> {}));
        }

        urlBox = new EditBox(font, innerX, urlY, innerW, 20, Component.literal("URL"));
        urlBox.setMaxLength(MAX_URL_LENGTH);
        urlBox.setHint(
                Component.literal("https://www.youtube.com/watch?v=...")
                        .withStyle(s -> s.withColor(HINT_GRAY)));
        if (!previousValue.isEmpty()) {
            urlBox.setValue(previousValue);
        }
        urlBox.setResponder(
                value -> {
                    if (statusError) {
                        statusMessage = "";
                        statusError = false;
                    }
                });
        addRenderableWidget(urlBox);
        urlBox.setFocused(true);

        int buttonGap = 6;
        int playW = (innerW - buttonGap) * 55 / 100;
        int closeW = innerW - buttonGap - playW;
        playButton =
                addRenderableWidget(
                        new McLightDisabledButton(
                                innerX,
                                buttonsY,
                                playW,
                                20,
                                Component.literal("再生"),
                                b -> submitPlay()));
        closeButton =
                addRenderableWidget(
                        new McLightDisabledButton(
                                innerX + playW + buttonGap,
                                buttonsY,
                                closeW,
                                20,
                                Component.literal("閉じる"),
                                b -> onClose()));
    }

    private void submitPlay() {
        String raw = urlBox == null ? "" : urlBox.getValue();
        UrlValidation validation = validatePlayUrl(raw);
        if (!validation.ok()) {
            statusMessage = validation.message();
            statusError = true;
            return;
        }
        Minecraft client = minecraft != null ? minecraft : Minecraft.getInstance();
        if (client == null || client.getConnection() == null) {
            statusMessage = "サーバーに接続していません";
            statusError = true;
            return;
        }
        try {
            client.getConnection().sendCommand("tv play " + validation.url());
        } catch (Exception ex) {
            LOG.warn("tv play command send failed: {}", ex.getMessage());
            statusMessage = "送信に失敗しました";
            statusError = true;
            return;
        }
        statusMessage = "";
        statusError = false;
        if (client.gui != null) {
            client.gui.setScreen(null);
        }
    }

    /**
     * Validates a pasted play URL before it is interpolated into the
     * {@code tv play} command. Only whitespace-free {@code https://} URLs are
     * accepted, which also blocks command-argument injection via spaces,
     * newlines or a leading slash.
     */
    static UrlValidation validatePlayUrl(String raw) {
        String url = raw == null ? "" : raw.strip();
        if (url.isEmpty()) {
            return new UrlValidation(false, "", "URLを貼り付けてください");
        }
        if (url.length() > MAX_URL_LENGTH) {
            return new UrlValidation(false, "", "URLが長すぎます（512文字まで）");
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return new UrlValidation(false, "", "URLに空白・改行は含められません");
            }
            if (c == '\\') {
                return new UrlValidation(false, "", "URLの形式が不正です");
            }
        }
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            return new UrlValidation(false, "", "https:// で始まる URL を貼り付けてください");
        }
        String rest = url.substring(8);
        if (rest.isEmpty() || rest.charAt(0) == '/' || rest.charAt(0) == '?' || rest.charAt(0) == '#') {
            return new UrlValidation(false, "", "URLの形式が不正です");
        }
        return new UrlValidation(true, url, "");
    }

    record UrlValidation(boolean ok, String url, String message) {}

    static String sizeLabel(TvSizeType sizeType) {
        if (sizeType == null) {
            return "-";
        }
        return switch (sizeType) {
            case SMALL_1X1 -> "スモール (1×1)";
            case WIDE_3X2 -> "ワイド (3×2)";
            case THEATER_4X3 -> "シアター (4×3)";
        };
    }

    static String playStateLabel(PlayState playState) {
        if (playState == null) {
            return "-";
        }
        return switch (playState) {
            case IDLE -> "待機中";
            case PLAYING -> "再生中";
            case PAUSED -> "一時停止中";
            case BUFFERING -> "読み込み中";
            case ERROR -> "エラー";
        };
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            McGuiChrome.drawTexturedContainerPanel(g, panelX, panelY, panelW, panelH);
            int headerX = panelX + 8;
            int headerY = panelY + 8;
            int headerW = panelW - 16;
            McGuiChrome.drawWoodHeaderBar(
                    g, headerX, headerY, headerW, 20, McUiPalette.CREATIVE_TAB_GOLD);
            int titleMaxW = headerW - 16;
            if (backToMenuRect != null
                    && !backToMenuRect.isEmpty()
                    && backToMenuRect.y() < headerY + 20
                    && backToMenuRect.bottom() > headerY) {
                titleMaxW = Math.min(titleMaxW, Math.max(0, backToMenuRect.x() - (headerX + 9) - 2));
            }
            g.text(font, trim("Fugu TV", titleMaxW), headerX + 9, headerY + 6,
                    McUiPalette.WOOD_HEADER_TEXT, true);

            int textMaxW = Math.max(40, innerW);
            int y = panelY + 36;
            TvStateAnchorFrame current = frame;
            String owner = "-";
            String state = "-";
            String media = "なし";
            String size = "-";
            if (current != null) {
                size = sizeLabel(current.sizeType());
                owner = current.ownerName() != null && !current.ownerName().isBlank()
                        ? current.ownerName()
                        : current.ownerUuid();
                state = playStateLabel(current.playState());
                if (current.currentMedia() != null) {
                    String title = current.currentMedia().title();
                    media = title != null && !title.isBlank() ? title : "（タイトルなし）";
                }
            }
            g.text(font, trim("サイズ: " + size + " / オーナー: " + owner, textMaxW), innerX, y,
                    McUiPalette.TEXT_PRIMARY, false);
            y += 12;
            g.text(font, trim("状態: " + state + " / 現在: " + media, textMaxW), innerX, y,
                    McUiPalette.TEXT_PRIMARY, false);
            y += 12;
            g.text(font, trim("YouTube の URL を貼り付けて再生できます", textMaxW), innerX, y,
                    McUiPalette.TEXT_SECONDARY, false);

            // Status strip at the bottom of the stone panel.
            McGuiChrome.drawDarkCounter(g, innerX, statusY, innerW, 18);
            String status = statusMessage;
            boolean error = statusError;
            if (status.isBlank()) {
                status = "「再生」でサーバーへ送信します";
                error = false;
            }
            int statusColor = error ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_TEXT_PRIMARY;
            g.text(font, trim(status, innerW - 6), innerX + 3, statusY + 5, statusColor, true);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("TvControlScreen render failed", t);
            }
        }
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && urlBox != null
                && urlBox.isFocused()) {
            submitPlay();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        if (minecraft != null && minecraft.gui != null) {
            minecraft.gui.setScreen(null);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 0 || font == null) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}
