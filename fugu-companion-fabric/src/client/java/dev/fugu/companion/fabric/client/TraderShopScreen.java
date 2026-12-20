package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.shop.ShopClientState;
import dev.fugu.companion.client.shop.ShopLayoutMath;
import dev.fugu.companion.client.shop.ShopLayoutMath.Layout;
import dev.fugu.companion.client.shop.ShopLayoutMath.PaginationState;
import dev.fugu.companion.client.shop.ShopLayoutMath.Rect;
import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.DeliveryCard;
import dev.fugu.companion.client.shop.ShopSnapshot.SellEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.TraderCard;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.TraderBbModelLoader.LoadedTraderModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C {@code /menu}-faithful 2-container RPG Trader Shop screen: slim left 3D lantern-stall
 * trader dock + right authentic stone chest tray with top-attached Creative tabs and dense 5x4
 * slot grid.
 */
public final class TraderShopScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final float MODEL_FIT_HEIGHT = 2.75f;
    private static final float MODEL_PIVOT_Y = -1.35f;
    private static final float DEFAULT_PREVIEW_YAW = 22.0f;
    private static final float DEFAULT_PREVIEW_PITCH = -6.0f;
    private static final int PAGE_BTN_W = 30;
    private static final int PAGE_LABEL_W = 28;
    private static final int PAGE_GAP = 2;

    private final Screen returnScreen;
    private ShopSnapshot snapshot;
    private Layout layout;
    private Rect balancePillRect;
    private int searchCountReserve = 36;

    private EditBox talkInput;
    private Button sendBtn;
    private Button chipGreetBtn;
    private Button chipDiscountBtn;
    private Button chipRecommendBtn;

    private EditBox searchInput;
    private Button searchBtn;
    private Button closeBtn;
    private Button tabBuyBtn;
    private Button tabSellBtn;
    private Button tabDeliveryBtn;
    private Button tabHubBtn;
    private Button deliverBtn;
    private Button prevPageBtn;
    private Button nextPageBtn;

    private float previewYawDeg = DEFAULT_PREVIEW_YAW;
    private float previewPitchDeg = DEFAULT_PREVIEW_PITCH;
    private boolean draggingModel;
    private boolean closeNotified;
    private final long animEpochMs = System.currentTimeMillis();

    private String lastSpeechText = "";
    private long speechStartMs = System.currentTimeMillis();
    private boolean typewriterFinished;

    private int localScrollIndex;
    private Double testMouseX;
    private Double testMouseY;
    private boolean renderWarned;

    public TraderShopScreen(Screen returnScreen) {
        super(Component.literal("トレーダーショップ"));
        this.returnScreen = returnScreen;
        applySnapshot(ShopClientState.get().snapshot());
    }

    public void onSnapshotUpdated(ShopSnapshot updated) {
        if (updated == null) {
            return;
        }
        boolean viewOrTraderChanged =
                !updated.view().equals(snapshot.view())
                        || !updated.traderId().equals(snapshot.traderId())
                        || updated.page() != snapshot.page();
        applySnapshot(updated);
        if (viewOrTraderChanged) {
            localScrollIndex = 0;
        }
        syncWidgets();
    }

    private void applySnapshot(ShopSnapshot snap) {
        this.snapshot = snap == null ? ShopSnapshot.EMPTY : snap;
        String speech = effectiveSpeechText();
        if (!speech.equals(lastSpeechText)) {
            lastSpeechText = speech;
            speechStartMs = System.currentTimeMillis();
            typewriterFinished = false;
        }
    }

    @Override
    protected void init() {
        layout = ShopLayoutMath.compute(width, height);

        BackToMenuButtonMath.Rect backToMenuRect =
                BackToMenuButtonMath.aboveContainer(
                        width,
                        height,
                        layout.leftPane().x(),
                        layout.leftPane().y(),
                        layout.leftPane().width(),
                        layout.tabBar().height());
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(
                            this,
                            backToMenuRect,
                            "shop",
                            () -> {
                                draggingModel = false;
                                notifyServerCloseOnce();
                            }));
        }

        String prevTalk = talkInput != null ? talkInput.getValue() : "";
        String prevSearch =
                searchInput != null
                        ? searchInput.getValue()
                        : (snapshot.searchQuery() == null ? "" : snapshot.searchQuery());

        // Left slim dock quick chips (3 compact buttons: 挨拶 / 値切る / おすすめ)
        Rect chips = layout.quickChips();
        int chipGap = 2;
        int chipW = Math.max(20, (chips.width() - chipGap * 2) / 3);
        int chipWLast = Math.max(20, chips.width() - chipW * 2 - chipGap * 2);
        chipGreetBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                chips.x(),
                                chips.y(),
                                chipW,
                                chips.height(),
                                Component.literal("挨拶"),
                                b -> submitTalk("こんにちは！今日もいい品揃えだね。")));
        chipDiscountBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                chips.x() + chipW + chipGap,
                                chips.y(),
                                chipW,
                                chips.height(),
                                Component.literal("値切る"),
                                b -> submitTalk("もう少し安くしてもらえませんか？")));
        chipRecommendBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                chips.x() + (chipW + chipGap) * 2,
                                chips.y(),
                                chipWLast,
                                chips.height(),
                                Component.literal("おすすめ"),
                                b -> submitTalk("今日のおすすめ商品を教えてください！")));

        // Left slim dock free-text negotiation row
        Rect inRect = layout.inputBox();
        talkInput = new EditBox(font, inRect.x(), inRect.y(), inRect.width(), inRect.height(), Component.literal("会話入力"));
        talkInput.setMaxLength(120);
        talkInput.setHint(Component.literal("交渉メッセージ...").withStyle(ChatFormatting.GRAY));
        talkInput.setValue(prevTalk);
        addRenderableWidget(talkInput);

        Rect sendRect = layout.sendButton();
        sendBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                sendRect.x(),
                                sendRect.y(),
                                sendRect.width(),
                                sendRect.height(),
                                Component.literal("送信"),
                                b -> submitTalkInput()));

        // Top-attached Creative tabs above rightPane (購入 / 売却 / 納品 / 全商人)
        Rect tb = layout.tabBar();
        int tabGap = 3;
        int tabW = Math.min(62, Math.max(26, (tb.width() - tabGap * 3) / 4));
        tabBuyBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                tb.x(),
                                tb.y(),
                                tabW,
                                tb.height(),
                                Component.literal("購入"),
                                b -> switchTab("BUY"),
                                () -> "BUY".equals(snapshot.view())));
        tabSellBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                tb.x() + (tabW + tabGap),
                                tb.y(),
                                tabW,
                                tb.height(),
                                Component.literal("売却"),
                                b -> switchTab("SELL"),
                                () -> "SELL".equals(snapshot.view())));
        tabDeliveryBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                tb.x() + (tabW + tabGap) * 2,
                                tb.y(),
                                tabW,
                                tb.height(),
                                Component.literal("納品"),
                                b -> switchTab("DELIVERY"),
                                () -> "DELIVERY".equals(snapshot.view())));
        tabHubBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                tb.x() + (tabW + tabGap) * 3,
                                tb.y(),
                                tabW,
                                tb.height(),
                                Component.literal("全商人"),
                                b -> switchTab("HUB"),
                                () -> "HUB".equals(snapshot.view())));

        // Right chest tray header: shelf title (drawn) + emerald balance pill (drawn) + × close
        Rect rh = layout.rightHeader();
        int closeW = 16;
        int balW = Math.min(82, Math.max(54, rh.width() / 3));
        balancePillRect = new Rect(rh.right() - closeW - 3 - balW, rh.y(), balW, rh.height());
        closeBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("×"), b -> onClose())
                                .bounds(rh.right() - closeW, rh.y(), closeW, rh.height())
                                .build());

        // Right chest tray search row: EditBox + 検索 button + right-aligned slot/item count
        Rect sr = layout.searchRow();
        searchCountReserve = Math.min(46, Math.max(34, sr.width() / 6));
        int searchBtnW = 28;
        int searchBoxW = Math.max(40, sr.width() - searchCountReserve - searchBtnW - 6);
        searchInput = new EditBox(font, sr.x(), sr.y(), searchBoxW, sr.height(), Component.literal("アイテム検索"));
        searchInput.setMaxLength(80);
        searchInput.setHint(Component.literal("アイテム検索...").withStyle(ChatFormatting.GRAY));
        searchInput.setValue(prevSearch);
        addRenderableWidget(searchInput);

        searchBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("検索"), b -> submitSearchInput())
                                .bounds(sr.x() + searchBoxW + 3, sr.y(), searchBtnW, sr.height())
                                .build());

        // Delivery action button (visible only in DELIVERY view)
        Rect grid = layout.itemGrid();
        int delW = Math.min(110, Math.max(72, grid.width() / 2));
        deliverBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                grid.x() + (grid.width() - delW) / 2,
                                grid.bottom() - 28,
                                delW,
                                18,
                                Component.literal("納品する"),
                                b -> submitDelivery()));

        // Footer pagination using McLightDisabledButton
        Rect ft = layout.footer();
        int ftH = Math.min(15, ft.height());
        int ftY = ft.y() + Math.max(0, (ft.height() - ftH) / 2);
        int nextX = ft.right() - PAGE_BTN_W;
        int prevX = nextX - PAGE_LABEL_W - PAGE_GAP * 2 - PAGE_BTN_W;
        prevPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                prevX, ftY, PAGE_BTN_W, ftH, Component.literal("< 前"), b -> stepPage(-1)));
        nextPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                nextX, ftY, PAGE_BTN_W, ftH, Component.literal("次 >"), b -> stepPage(1)));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null) {
            return;
        }
        ShopSnapshot snap = snapshot;
        boolean thinking = ShopClientState.get().isAiThinking();
        boolean inHub = "HUB".equals(snap.view());
        boolean hasTrader = !snap.traderId().isEmpty();
        boolean talkEnabled = !inHub && hasTrader && !thinking && !snap.haggleLocked();

        if (talkInput != null) {
            talkInput.setEditable(talkEnabled);
            talkInput.active = talkEnabled;
            if (inHub || !hasTrader) {
                talkInput.setHint(Component.literal("商人を選択...").withStyle(ChatFormatting.GRAY));
            } else if (snap.haggleLocked()) {
                talkInput.setHint(Component.literal("交渉終了").withStyle(ChatFormatting.GRAY));
            } else {
                talkInput.setHint(Component.literal("交渉メッセージ...").withStyle(ChatFormatting.GRAY));
            }
        }
        if (sendBtn != null) {
            sendBtn.active = talkEnabled;
        }
        if (chipGreetBtn != null) {
            chipGreetBtn.active = talkEnabled;
        }
        if (chipDiscountBtn != null) {
            chipDiscountBtn.active = talkEnabled;
        }
        if (chipRecommendBtn != null) {
            chipRecommendBtn.active = talkEnabled;
        }
        if (tabBuyBtn != null) {
            tabBuyBtn.active = hasTrader;
        }
        if (tabSellBtn != null) {
            tabSellBtn.active = hasTrader;
        }
        if (tabDeliveryBtn != null) {
            tabDeliveryBtn.active = hasTrader;
        }
        if (tabHubBtn != null) {
            tabHubBtn.active = true;
        }

        boolean isDelivery = "DELIVERY".equals(snap.view());
        if (deliverBtn != null) {
            deliverBtn.visible = isDelivery && snap.delivery().available();
            DeliveryCard d = snap.delivery();
            boolean canDeliver =
                    d.available() && !d.completed() && d.heldAmount() >= Math.max(1, d.requiredAmount());
            deliverBtn.active = canDeliver;
            if (d.completed()) {
                deliverBtn.setMessage(Component.literal("本日完了済み"));
            } else if (canDeliver) {
                deliverBtn.setMessage(Component.literal("納品する"));
            } else {
                deliverBtn.setMessage(Component.literal("所持不足"));
            }
        }

        PaginationState paging = currentPagination();
        boolean showPaging = isPaginationVisible(paging);
        if (prevPageBtn != null) {
            prevPageBtn.visible = showPaging;
            prevPageBtn.active = showPaging && paging.hasPrev();
        }
        if (nextPageBtn != null) {
            nextPageBtn.visible = showPaging;
            nextPageBtn.active = showPaging && paging.hasNext();
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(graphics, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        try {
            if (layout == null) {
                layout = ShopLayoutMath.compute(width, height);
            }
            syncWidgets();

            double emx = testMouseX != null ? testMouseX : mouseX;
            double emy = testMouseY != null ? testMouseY : mouseY;

            // Two separate textured Minecraft stone containers (slim left dock + right chest tray)
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(graphics, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(graphics, rp.x(), rp.y(), rp.width(), rp.height());

            // Left slim dock
            renderLeftHeader(graphics);
            renderModelStage(graphics, emx, emy);
            renderMoodArea(graphics);
            renderSpeechBubble(graphics);

            // Right chest tray
            renderRightHeader(graphics);
            renderSearchMeta(graphics);
            renderFooterMeta(graphics);
            List<Component> hoveredTooltip = renderRightContent(graphics, emx, emy);

            // Draw widgets after panels so active McCreativeTabButton fuses seamlessly over rightPane top border
            super.extractRenderState(graphics, mouseX, mouseY, partialTick);

            if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
                graphics.setComponentTooltipForNextFrame(
                        font,
                        hoveredTooltip,
                        (int) Math.round(emx),
                        (int) Math.round(emy));
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("TraderShopScreen render failed", t);
            }
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.previewHeader();
        boolean hasTrader = !"HUB".equals(snapshot.view()) && !snapshot.traderId().isEmpty();
        int accent = hasTrader ? McUiPalette.traderAccent(activeModelId()) : McUiPalette.ACCENT_NONE;
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), accent);

        int textLeft = h.x() + (accent != McUiPalette.ACCENT_NONE ? 9 : 5);
        int maxW = Math.max(16, h.right() - 4 - textLeft);
        String title =
                hasTrader
                        ? (snapshot.traderGenre().isEmpty()
                                ? nonEmpty(snapshot.traderName(), snapshot.traderId())
                                : nonEmpty(snapshot.traderName(), snapshot.traderId()) + " · " + snapshot.traderGenre())
                        : "商人ハブ · 全9名";
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, trim(title, maxW), textLeft, ty, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderModelStage(GuiGraphicsExtractor g, double emx, double emy) {
        Rect stage = layout.modelPreview();
        McGuiChrome.drawLanternWoodStall(g, stage.x(), stage.y(), stage.width(), stage.height());

        int awningH = Math.min(10, Math.max(4, stage.height() / 6));
        int counterH = Math.min(15, Math.max(6, stage.height() / 5));
        int counterY = stage.bottom() - 1 - counterH;
        int x0 = stage.x() + 4;
        int y0 = stage.y() + 1 + awningH + 2;
        int x1 = stage.right() - 4;
        int y1 = Math.max(y0 + 1, counterY + 3);
        int cx = (stage.x() + stage.right()) / 2;

        LoadedTraderModel model = TraderBbModelLoader.loadOrGet(activeModelId());
        float timeSec = (System.currentTimeMillis() - animEpochMs) / 1000.0f;
        float normDx = (float) ((emx - cx) / Math.max(24.0, stage.width() * 0.5));
        float normDy = (float) ((emy - (stage.y() + stage.height() * 0.35)) / Math.max(24.0, stage.height() * 0.5));
        float cursorYawRad = Mth.clamp(-normDx * 0.35f, -0.35f, 0.35f);
        float cursorPitchRad = Mth.clamp(normDy * 0.25f, -0.35f, 0.35f);

        boolean aiThinking = ShopClientState.get().isAiThinking();
        String normEmotion = ShopSnapshot.normalizeEmotion(aiThinking ? "THINKING" : snapshot.emotion());
        TraderBbModelLoader.applyPose(model, normEmotion, timeSec, cursorYawRad, cursorPitchRad);

        if (model != null && x1 > x0 && y1 > y0) {
            float scale = 0.94f * (y1 - y0) / MODEL_FIT_HEIGHT;
            g.skin(
                    model.simpleModel(),
                    model.textureId(),
                    scale,
                    previewPitchDeg,
                    previewYawDeg,
                    MODEL_PIVOT_Y,
                    x0,
                    y0,
                    x1,
                    y1);
        }

        boolean hasTrader = !"HUB".equals(snapshot.view()) && !snapshot.traderId().isEmpty();
        if (hasTrader && (aiThinking || !"NEUTRAL".equals(normEmotion))) {
            String emoLabel = aiThinking ? "考え中..." : emotionLabel(normEmotion);
            int emoCol = McUiPalette.emotionBadgeColor(normEmotion);
            int pillW = font.width(emoLabel) + 6;
            int px = stage.right() - pillW - 4;
            int py = y0 + 1;
            g.fill(px, py, px + pillW, py + 11, McUiPalette.STAGE_BADGE_BG);
            g.outline(px, py, pillW, 11, McUiPalette.WOOD_BORDER_DARK);
            g.text(font, emoLabel, px + 3, py + 2, emoCol, true);
        }
    }

    private void renderMoodArea(GuiGraphicsExtractor g) {
        Rect ma = layout.moodArea();
        boolean hasTrader = !"HUB".equals(snapshot.view()) && !snapshot.traderId().isEmpty();
        if (!hasTrader) {
            g.text(
                    font,
                    trim("右のカードから商人を選択", ma.width()),
                    ma.x(),
                    ma.y() + Math.max(0, (ma.height() - 8) / 2),
                    McUiPalette.TEXT_SECONDARY,
                    false);
            return;
        }
        int mood = snapshot.mood();
        int haggleBps = snapshot.haggleDiscountBps();
        int remTurns = Math.max(0, snapshot.haggleTurnsMax() - snapshot.haggleTurnsUsed());
        String rightTxt =
                haggleBps != 0
                        ? formatHaggleCompact(haggleBps) + " 残" + remTurns + "/" + snapshot.haggleTurnsMax()
                        : "残" + remTurns + "/" + snapshot.haggleTurnsMax();
        int rightCol =
                haggleBps > 0
                        ? McUiPalette.TEXT_PRICE_GOLD
                        : (haggleBps < 0
                                ? McUiPalette.TEXT_DANGER
                                : (remTurns > 0 ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY));
        int rightW = font.width(rightTxt);
        String leftTxt = "機嫌" + mood + " · " + buildTierBadge();
        int maxLeftW = Math.max(16, ma.width() - rightW - 4);
        g.text(font, trim(leftTxt, maxLeftW), ma.x(), ma.y(), McUiPalette.TEXT_PRIMARY, false);
        g.text(font, rightTxt, ma.right() - rightW, ma.y(), rightCol, false);

        int barH = Math.min(5, Math.max(4, ma.height() - 10));
        McGuiChrome.drawVillagerMoodBar(
                g, ma.x(), ma.bottom() - barH, ma.width(), barH, mood / 100.0f, mood);
    }

    private String buildTierBadge() {
        String tName = snapshot.tierName().isEmpty() ? "Lv." + snapshot.tier() : snapshot.tierName();
        return snapshot.tierDiscountBps() > 0
                ? tName + "(-" + ShopLayoutMath.formatBpsPercent(snapshot.tierDiscountBps()) + ")"
                : tName;
    }

    private void renderSpeechBubble(GuiGraphicsExtractor g) {
        Rect box = layout.speechBox();
        boolean thinking = ShopClientState.get().isAiThinking();
        McGuiChrome.drawParchmentSpeechBox(g, box.x(), box.y(), box.width(), box.height(), 0, thinking, false);

        String display;
        int textCol = McUiPalette.PARCHMENT_TEXT;
        if (thinking) {
            int dots = (int) ((System.currentTimeMillis() / 320L) % 3L) + 1;
            display = "考え中" + ".".repeat(dots);
            textCol = McUiPalette.PARCHMENT_THINKING;
        } else {
            String full = effectiveSpeechText();
            if (typewriterFinished) {
                display = full;
            } else {
                long elapsed = Math.max(0L, System.currentTimeMillis() - speechStartMs);
                int shown = (int) Math.min(full.length(), Math.max(1L, elapsed / 22L));
                if (shown >= full.length()) {
                    typewriterFinished = true;
                    display = full;
                } else {
                    display = full.substring(0, shown);
                }
            }
        }

        int padX = 4;
        int padY = 3;
        float textScale = 0.84f;
        int scaledMaxW = Math.max(16, (int) Math.floor((box.width() - padX * 2) / textScale));
        List<FormattedCharSequence> lines = font.split(Component.literal(display), scaledMaxW);
        int lineH = 9;
        int maxLines = Math.max(1, (int) Math.floor((box.height() - padY * 2) / (9.0f * textScale)));
        if (box.width() > 4 && box.height() > 4) {
            g.enableScissor(box.x() + 2, box.y() + 2, box.right() - 2, box.bottom() - 2);
            try {
                var pose = g.pose();
                pose.pushMatrix();
                try {
                    pose.translate(box.x() + padX, box.y() + padY);
                    pose.scale(textScale, textScale);
                    if (lines.size() > maxLines) {
                        for (int i = 0; i < maxLines - 1; i++) {
                            g.text(font, lines.get(i), 0, i * lineH, textCol, false);
                        }
                        String lastLine = trimWithEllipsis(extractPlainText(lines.get(maxLines - 1)), scaledMaxW);
                        g.text(font, lastLine, 0, (maxLines - 1) * lineH, textCol, false);
                    } else {
                        for (int i = 0; i < lines.size(); i++) {
                            g.text(font, lines.get(i), 0, i * lineH, textCol, false);
                        }
                    }
                } finally {
                    pose.popMatrix();
                }
            } finally {
                g.disableScissor();
            }
        }
        if (!thinking && !typewriterFinished) {
            g.text(font, "▼", box.right() - 10, box.bottom() - 10, McUiPalette.PARCHMENT_THINKING, false);
        }
    }

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect rh = layout.rightHeader();
        PaginationState paging = currentPagination();
        String title = switch (snapshot.view()) {
            case "SELL" -> "売却（クリックで売却）";
            case "DELIVERY" -> "本日の納品依頼";
            case "HUB" -> "全" + Math.max(9, snapshot.traders().size()) + "名のトレーダー";
            case "SEARCH" -> "検索結果 (" + paging.label() + ")";
            default -> nonEmpty(snapshot.traderGenre(), "商品") + "棚 (" + paging.label() + ")";
        };
        int rightLimit = balancePillRect != null ? balancePillRect.x() - 4 : rh.right() - 20;
        int maxTitleW = Math.max(16, rightLimit - rh.x());
        int ty = rh.y() + Math.max(1, (rh.height() - 8) / 2);
        g.text(font, trim(title, maxTitleW), rh.x(), ty, McUiPalette.TEXT_TITLE, false);

        if (balancePillRect != null) {
            McGuiChrome.drawBalancePillWithEmerald(
                    g,
                    font,
                    balancePillRect.x(),
                    balancePillRect.y(),
                    balancePillRect.width(),
                    balancePillRect.height(),
                    formatBalanceWhole(snapshot.balanceMinor(), snapshot.currencyScale()));
        }
    }

    private void renderSearchMeta(GuiGraphicsExtractor g) {
        Rect sr = layout.searchRow();
        String countTxt = switch (snapshot.view()) {
            case "BUY", "SEARCH" -> "全" + snapshot.buyItems().size() + "品";
            case "SELL" -> "全" + snapshot.sellItems().size() + "枠";
            case "HUB" -> snapshot.traders().size() + "商人";
            case "DELIVERY" -> "日替わり";
            default -> "";
        };
        if (!countTxt.isEmpty()) {
            String shown = trim(countTxt, searchCountReserve);
            int tx = sr.right() - font.width(shown);
            int ty = sr.y() + Math.max(1, (sr.height() - 8) / 2);
            g.text(font, shown, tx, ty, McUiPalette.TEXT_SECONDARY, false);
        }
    }

    private void renderFooterMeta(GuiGraphicsExtractor g) {
        Rect ft = layout.footer();
        int ftH = Math.min(15, ft.height());
        int ftY = ft.y() + Math.max(0, (ft.height() - ftH) / 2);
        int textY = ftY + Math.max(1, (ftH - 8) / 2);
        PaginationState paging = currentPagination();
        boolean showPaging = isPaginationVisible(paging);

        int leftEnd = ft.right();
        if (showPaging) {
            int nextX = ft.right() - PAGE_BTN_W;
            int prevX = nextX - PAGE_LABEL_W - PAGE_GAP * 2 - PAGE_BTN_W;
            int labelCenterX = prevX + PAGE_BTN_W + PAGE_GAP + PAGE_LABEL_W / 2;
            String pageTxt = paging.label();
            g.text(font, pageTxt, labelCenterX - font.width(pageTxt) / 2, textY, McUiPalette.TEXT_TITLE, false);
            leftEnd = prevX - 4;
        }

        int availW = Math.max(0, leftEnd - ft.x());
        if (availW < 16) {
            return;
        }
        String notice = snapshot.notice();
        if (!notice.isEmpty()) {
            McGuiChrome.drawDarkCounter(g, ft.x(), ftY, availW, ftH);
            g.text(font, trim(notice, availW - 6), ft.x() + 3, textY, McUiPalette.DARK_YELLOW, true);
        } else {
            String hint = switch (snapshot.view()) {
                case "SELL" -> "ホバーで詳細 · クリックで売却";
                case "HUB" -> "クリックで商人を開く";
                case "DELIVERY" -> "報酬と進捗を確認";
                default -> "ホバーで詳細 · クリックで購入";
            };
            g.text(font, trim(hint, availW), ft.x(), textY, McUiPalette.TEXT_SECONDARY, false);
        }
    }

    private List<Component> renderRightContent(GuiGraphicsExtractor g, double emx, double emy) {
        Rect grid = layout.itemGrid();
        McGuiChrome.drawInsetWell(g, grid.x(), grid.y(), grid.width(), grid.height(), McUiPalette.WELL_BG);

        return switch (snapshot.view()) {
            case "HUB" -> renderHubGrid(g, emx, emy);
            case "SELL" -> renderSellGrid(g, emx, emy);
            case "DELIVERY" -> renderDeliveryView(g);
            case "BUY", "SEARCH" -> renderBuyGrid(g, emx, emy);
            default -> List.of();
        };
    }

    private List<Component> renderHubGrid(GuiGraphicsExtractor g, double emx, double emy) {
        List<TraderCard> traders = snapshot.traders();
        if (traders.isEmpty()) {
            g.centeredText(
                    font,
                    "商人データ待機中...",
                    (layout.itemGrid().x() + layout.itemGrid().right()) / 2,
                    layout.itemGrid().y() + 24,
                    McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        List<Rect> cells = layout.hubCells(traders.size());
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            TraderCard card = traders.get(i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            int accent = card.unlocked() ? McUiPalette.traderAccent(card.id()) : McUiPalette.ACCENT_NONE;
            McGuiChrome.drawStoneCard(
                    g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, !card.unlocked(), accent);

            int slotX = cell.x() + 5;
            int slotY = cell.y() + 4;
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered && card.unlocked(), !card.unlocked());
            ItemStack icon = resolveItemStack(card.iconMaterial(), 1);
            g.item(icon, slotX + 1, slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered && card.unlocked());

            int textX = slotX + 21;
            int textW = Math.max(12, cell.right() - 4 - textX);
            g.text(
                    font,
                    trim(card.name(), textW),
                    textX,
                    cell.y() + 5,
                    card.unlocked() ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED,
                    false);
            g.text(
                    font,
                    trim(card.genre(), textW),
                    textX,
                    cell.y() + 15,
                    card.unlocked() ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_ON_DISABLED,
                    false);

            if (cell.height() >= 36) {
                String status = card.unlocked() ? (card.tierName().isEmpty() ? "解放済み" : card.tierName()) : "未訪問";
                int statusCol = card.unlocked() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ON_DISABLED;
                String countStr = card.itemCount() + "品";
                int countW = font.width(countStr);
                g.text(
                        font,
                        trim(status, Math.max(12, cell.width() - countW - 12)),
                        cell.x() + 5,
                        cell.bottom() - 11,
                        statusCol,
                        false);
                g.text(
                        font,
                        countStr,
                        cell.right() - countW - 4,
                        cell.bottom() - 11,
                        card.unlocked() ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_ON_DISABLED,
                        false);
            }

            if (hovered) {
                hoveredTip = buildHubTooltip(card);
            }
        }
        return hoveredTip;
    }

    private List<Component> renderBuyGrid(GuiGraphicsExtractor g, double emx, double emy) {
        List<BuyEntry> items = snapshot.buyItems();
        if (items.isEmpty()) {
            String emptyMsg = "SEARCH".equals(snapshot.view()) ? "検索結果がありません" : "販売商品がありません";
            g.centeredText(
                    font,
                    emptyMsg,
                    (layout.itemGrid().x() + layout.itemGrid().right()) / 2,
                    layout.itemGrid().y() + 24,
                    McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
        int start = currentPageStart(items.size(), perPage);
        int count = Math.min(perPage, items.size() - start);
        List<Rect> cells = layout.gridCells(count, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            BuyEntry entry = items.get(start + i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            boolean soldOut = entry.stockMax() > 0 && entry.stockRemaining() <= 0;
            // B-238: equipment rows are locked unless the strict v2 quote guard passes.
            boolean equipmentBlocked =
                    entry.equipment()
                            && entry.resolveEquipmentRejectReason(snapshot.equipmentContractVersion()) != null;
            boolean locked =
                    entry.lockedByTier()
                            || equipmentBlocked
                            || ("SEARCH".equals(snapshot.view()) && !entry.traderUnlocked());

            McGuiChrome.drawDenseSlotTile(g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, locked || soldOut);
            int sx = cell.x() + (cell.width() - 18) / 2;
            int sy = cell.y() + 3;
            McGuiChrome.drawVanillaItemSlot(g, sx, sy, hovered && !locked && !soldOut, locked || soldOut);

            ItemStack icon = resolveItemStack(entry.material(), entry.amount());
            g.item(icon, sx + 1, sy + 1);
            if (entry.amount() > 1) {
                g.itemDecorations(font, icon, sx + 1, sy + 1);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, sx, sy, hovered && !locked && !soldOut);

            if (locked) {
                String lockMark = entry.lockedByTier() ? "Lv." + entry.minTier() : "未";
                int availW = Math.max(4, sx - (cell.x() + 3));
                float badgeScale = Math.min(0.66f, Math.max(0.50f, availW / (float) Math.max(1, font.width(lockMark))));
                var pose = g.pose();
                pose.pushMatrix();
                try {
                    pose.translate(cell.x() + 2, cell.y() + 2);
                    pose.scale(badgeScale, badgeScale);
                    g.text(font, lockMark, 0, 0, McUiPalette.TEXT_DANGER, false);
                } finally {
                    pose.popMatrix();
                }
            }

            String tagText;
            int tagCol;
            if (soldOut) {
                tagText = "売切";
                tagCol = McUiPalette.DARK_CORAL_RED;
            } else if (locked) {
                tagText =
                        entry.finalPriceMinor() > 0
                                ? ShopLayoutMath.formatCompactPrice(entry.finalPriceMinor(), snapshot.currencyScale())
                                : "未解放";
                tagCol = McUiPalette.DARK_CORAL_RED;
            } else if (entry.finalPriceMinor() > 0 && entry.basePriceMinor() > entry.finalPriceMinor()) {
                tagText = ShopLayoutMath.formatCompactPrice(entry.finalPriceMinor(), snapshot.currencyScale());
                tagCol = McUiPalette.DARK_GREEN;
            } else {
                tagText = ShopLayoutMath.formatCompactPrice(entry.finalPriceMinor(), snapshot.currencyScale());
                tagCol = McUiPalette.DARK_GOLD;
            }
            int tagH = Math.min(12, Math.max(9, cell.bottom() - (sy + 21)));
            McGuiChrome.drawMicroPriceTag(g, font, cell.x() + 3, sy + 20, cell.width() - 6, tagH, tagText, tagCol);

            if (hovered) {
                hoveredTip = buildBuyTooltip(entry);
            }
        }
        return hoveredTip;
    }

    private List<Component> renderSellGrid(GuiGraphicsExtractor g, double emx, double emy) {
        List<SellEntry> items = snapshot.sellItems();
        if (items.isEmpty()) {
            g.centeredText(
                    font,
                    "売却できるアイテムがありません",
                    (layout.itemGrid().x() + layout.itemGrid().right()) / 2,
                    layout.itemGrid().y() + 24,
                    McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
        int start = currentPageStart(items.size(), perPage);
        int count = Math.min(perPage, items.size() - start);
        List<Rect> cells = layout.gridCells(count, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            SellEntry entry = items.get(start + i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            McGuiChrome.drawDenseSlotTile(g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, !entry.sellable());
            int sx = cell.x() + (cell.width() - 18) / 2;
            int sy = cell.y() + 3;
            McGuiChrome.drawVanillaItemSlot(g, sx, sy, hovered && entry.sellable(), !entry.sellable());

            ItemStack icon = resolveItemStack(entry.material(), entry.count());
            if (!entry.enchantSummary().isEmpty()) {
                icon.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            }
            g.item(icon, sx + 1, sy + 1);
            g.itemDecorations(font, icon, sx + 1, sy + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, sx, sy, hovered && entry.sellable());

            if (entry.enchantBonusMinor() > 0) {
                var pose = g.pose();
                pose.pushMatrix();
                try {
                    pose.translate(cell.x() + 2, cell.y() + 2);
                    pose.scale(0.75f, 0.75f);
                    g.text(font, "★", 0, 0, McUiPalette.TEXT_ACCENT_BLUE, false);
                } finally {
                    pose.popMatrix();
                }
            }

            String tagText =
                    entry.sellable()
                            ? ShopLayoutMath.formatCompactSignedPrice(entry.unitSellMinor(), snapshot.currencyScale())
                            : "不可";
            int tagCol = entry.sellable() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_TEXT_MUTED;
            int tagH = Math.min(12, Math.max(9, cell.bottom() - (sy + 21)));
            McGuiChrome.drawMicroPriceTag(g, font, cell.x() + 3, sy + 20, cell.width() - 6, tagH, tagText, tagCol);

            if (hovered) {
                hoveredTip = buildSellTooltip(entry);
            }
        }
        return hoveredTip;
    }

    private List<Component> renderDeliveryView(GuiGraphicsExtractor g) {
        Rect grid = layout.itemGrid();
        DeliveryCard d = snapshot.delivery();
        if (!d.available()) {
            g.centeredText(
                    font,
                    "本日の納品依頼はありません",
                    (grid.x() + grid.right()) / 2,
                    grid.y() + 36,
                    McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int cardW = Math.min(grid.width() - 16, 240);
        int cardH = Math.min(grid.height() - 32, 120);
        int cx = grid.x() + (grid.width() - cardW) / 2;
        int cy = grid.y() + Math.max(6, (grid.height() - cardH - 24) / 2);
        McGuiChrome.drawStoneCard(g, cx, cy, cardW, cardH, false, false, McUiPalette.traderAccent(activeModelId()));

        g.text(font, "本日の納品クエスト", cx + 8, cy + 7, McUiPalette.TEXT_TITLE, false);
        McGuiChrome.drawVanillaItemSlot(g, cx + 8, cy + 20, false, false);
        ItemStack reqStack = resolveItemStack(d.material(), Math.max(1, d.requiredAmount()));
        g.item(reqStack, cx + 9, cy + 21);
        String delName = localizeItemName(d.itemName(), d.material(), reqStack);
        g.text(font, trim(delName + " ×" + d.requiredAmount(), cardW - 38), cx + 30, cy + 25, McUiPalette.TEXT_PRIMARY, false);

        int req = Math.max(1, d.requiredAmount());
        float pct = Math.min(1.0f, d.heldAmount() / (float) req);
        int barX = cx + 8;
        int barY = cy + 44;
        int barW = cardW - 16;
        g.text(
                font,
                "所持 " + d.heldAmount() + " / " + req,
                barX,
                barY,
                d.heldAmount() >= req ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_PRIMARY,
                false);
        McGuiChrome.drawVillagerMoodBar(g, barX, barY + 11, barW, 6, pct, d.heldAmount() >= req ? 80 : 50);

        int ry = barY + 23;
        String rewardMoney = "報酬: " + formatMinor(d.rewardCoinsMinor(), snapshot.currencyScale()) + "  評判 +" + d.rewardRep();
        g.text(font, trim(rewardMoney, cardW - 16), cx + 8, ry, McUiPalette.TEXT_PRICE_GOLD, false);
        if (!d.bonusItemName().isEmpty()) {
            g.text(font, trim("おまけ: " + d.bonusItemName(), cardW - 16), cx + 8, ry + 11, McUiPalette.TEXT_SELL_GREEN, false);
        }
        if (deliverBtn != null) {
            deliverBtn.setPosition(cx + (cardW - deliverBtn.getWidth()) / 2, cy + cardH + 5);
        }
        return List.of();
    }

    private List<Component> buildHubTooltip(TraderCard c) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(c.name() + " [" + c.genre() + "]").withStyle(ChatFormatting.GOLD));
        if (c.unlocked()) {
            lines.add(
                    Component.literal("ランク: " + nonEmpty(c.tierName(), "Lv." + c.tier()) + " (評判 " + c.reputation() + ")")
                            .withStyle(ChatFormatting.GREEN));
            if (c.tierDiscountBps() > 0 || c.haggleDiscountBps() != 0) {
                lines.add(
                        Component.literal(
                                        "割引: 店 "
                                                + ShopLayoutMath.formatBpsPercent(c.tierDiscountBps())
                                                + " / "
                                                + formatHaggleBadge(c.haggleDiscountBps()))
                                .withStyle(ChatFormatting.YELLOW));
            }
            lines.add(Component.literal("商品数: " + c.itemCount() + "品").withStyle(ChatFormatting.GRAY));
            if (!c.deliveryStatus().isEmpty()) {
                String normalizedDelivery = c.deliveryStatus().replace("納品未", "未納品");
                lines.add(Component.literal("納品: " + normalizedDelivery).withStyle(ChatFormatting.AQUA));
            }
            lines.add(Component.literal("クリックして商人と話す").withStyle(ChatFormatting.YELLOW));
        } else {
            lines.add(Component.literal("未訪問（街で話しかけると解放）").withStyle(ChatFormatting.RED));
        }
        return lines;
    }

    private List<Component> buildBuyTooltip(BuyEntry e) {
        List<Component> lines = new ArrayList<>();
        ItemStack icon = resolveItemStack(e.material(), e.amount());
        String itemTitle = localizeItemName(e.displayName(), e.material(), icon);
        lines.add(Component.literal(itemTitle + (e.amount() > 1 ? " ×" + e.amount() : "")).withStyle(ChatFormatting.WHITE));
        if (!e.lockedByTier() && e.finalPriceMinor() > 0 && e.basePriceMinor() > e.finalPriceMinor()) {
            lines.add(
                    Component.literal("価格: ")
                            .withStyle(ChatFormatting.GRAY)
                            .append(
                                    Component.literal(formatMinor(e.basePriceMinor(), snapshot.currencyScale()))
                                            .withStyle(ChatFormatting.GRAY, ChatFormatting.STRIKETHROUGH))
                            .append(Component.literal(" → ").withStyle(ChatFormatting.DARK_GRAY))
                            .append(
                                    Component.literal(formatMinor(e.finalPriceMinor(), snapshot.currencyScale()))
                                            .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)));
        } else if (e.lockedByTier() && e.finalPriceMinor() <= 0) {
            lines.add(Component.literal("価格: 未解放").withStyle(ChatFormatting.GRAY));
        } else {
            lines.add(
                    Component.literal("価格: " + formatMinor(e.finalPriceMinor(), snapshot.currencyScale()))
                            .withStyle(e.lockedByTier() ? ChatFormatting.GRAY : ChatFormatting.GOLD));
        }
        if (snapshot.haggleDiscountBps() != 0 && !e.lockedByTier() && !e.priceBreakdown().contains("交渉")) {
            lines.add(Component.literal(formatHaggleBadge(snapshot.haggleDiscountBps())).withStyle(ChatFormatting.YELLOW));
        }
        if (!e.priceBreakdown().isEmpty()) {
            lines.add(Component.literal(e.priceBreakdown()).withStyle(ChatFormatting.AQUA));
        }
        for (String loreLine : e.lore()) {
            if (!loreLine.isEmpty()) {
                lines.add(Component.literal(loreLine).withStyle(ChatFormatting.GRAY));
            }
        }
        if (e.stockMax() > 0) {
            lines.add(Component.literal("在庫: " + e.stockRemaining() + " / " + e.stockMax()).withStyle(ChatFormatting.GRAY));
        }
        if (e.dailyLimit() > 0) {
            lines.add(Component.literal("日次上限: " + e.dailyBought() + " / " + e.dailyLimit()).withStyle(ChatFormatting.GRAY));
        }
        if (e.lockedByTier()) {
            lines.add(Component.literal("必要ランク: Lv." + e.minTier()).withStyle(ChatFormatting.RED));
        } else if (e.stockMax() > 0 && e.stockRemaining() <= 0) {
            lines.add(Component.literal("売り切れ（補充待ち）").withStyle(ChatFormatting.RED));
        } else if ("SEARCH".equals(snapshot.view())) {
            lines.add(Component.literal("販売: " + e.traderName() + " (クリックで開く)").withStyle(ChatFormatting.YELLOW));
        } else if (e.equipment()) {
            // B-238 equipment: show the shared reject reason, or the mail-claim guidance.
            EquipmentRejectReason reject =
                    e.resolveEquipmentRejectReason(snapshot.equipmentContractVersion());
            if (reject != null) {
                lines.add(
                        Component.literal(reject.displayMessageJa())
                                .withStyle(ChatFormatting.RED));
                if (!e.traderLocationHint().isBlank()) {
                    lines.add(Component.literal(e.traderLocationHint()).withStyle(ChatFormatting.YELLOW));
                }
            } else {
                lines.add(Component.literal("クリックで購入").withStyle(ChatFormatting.GREEN));
                lines.add(
                        Component.literal("購入確定後は郵便で届きます: " + EquipmentRejectReason.CLAIM_HINT_JA)
                                .withStyle(ChatFormatting.AQUA));
            }
        } else {
            lines.add(Component.literal("クリックで購入").withStyle(ChatFormatting.GREEN));
        }
        return lines;
    }

    private List<Component> buildSellTooltip(SellEntry e) {
        List<Component> lines = new ArrayList<>();
        ItemStack icon = resolveItemStack(e.material(), e.count());
        String itemTitle = localizeItemName(e.displayName(), e.material(), icon);
        lines.add(Component.literal(itemTitle + " ×" + e.count()).withStyle(ChatFormatting.WHITE));
        if (e.cursed()) {
            lines.add(Component.literal("⚠ 呪い付きアイテム").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        }
        for (String summaryLine : e.enchantSummary()) {
            if (summaryLine != null && !summaryLine.isBlank()) {
                lines.add(Component.literal(summaryLine).withStyle(sellEnchantColor(summaryLine)));
            }
        }
        if (e.sellable()) {
            lines.add(Component.literal("1個売却価格: " + formatMinor(e.unitSellMinor(), snapshot.currencyScale())).withStyle(ChatFormatting.GREEN));
            lines.add(Component.literal("基本価格: " + formatMinor(e.baseMinor(), snapshot.currencyScale())).withStyle(ChatFormatting.GRAY));
            if (e.enchantBonusMinor() > 0) {
                lines.add(Component.literal("エンチャント査定: +" + formatMinor(e.enchantBonusMinor(), snapshot.currencyScale())).withStyle(ChatFormatting.AQUA));
            }
            if (e.gachaPrize()) {
                lines.add(Component.literal("ガチャ景品 (エンチャボーナス0)").withStyle(ChatFormatting.YELLOW));
            }
            lines.add(Component.literal("左クリック: 1個売却 / Shift+クリック: 全部売却").withStyle(ChatFormatting.YELLOW));
        } else {
            lines.add(Component.literal("売却不可: " + nonEmpty(e.rejectReason(), "対象外")).withStyle(ChatFormatting.RED));
        }
        return lines;
    }

    private static ChatFormatting sellEnchantColor(String line) {
        if (line.contains("呪い")
                || line.contains("binding_curse")
                || line.contains("vanishing_curse")) {
            return ChatFormatting.RED;
        }
        if (containsLevelOver255(line)) {
            return ChatFormatting.AQUA;
        }
        return ChatFormatting.GRAY;
    }

    private static boolean containsLevelOver255(String line) {
        int n = line.length();
        for (int i = 0; i < n; ) {
            char c = line.charAt(i);
            if (c >= '0' && c <= '9') {
                long val = 0L;
                while (i < n && line.charAt(i) >= '0' && line.charAt(i) <= '9') {
                    val = Math.min(1_000_000_000L, val * 10L + (line.charAt(i) - '0'));
                    i++;
                }
                if (val > 255L) {
                    return true;
                }
            } else {
                i++;
            }
        }
        return false;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            unfocusBoxesIfOutside(event.x(), event.y());
            return true;
        }
        unfocusBoxesIfOutside(event.x(), event.y());

        if (event.button() == 0 && layout != null) {
            if (layout.modelPreview().contains(event.x(), event.y())) {
                draggingModel = true;
                return true;
            }
            if (layout.speechBox().contains(event.x(), event.y())) {
                typewriterFinished = true;
                return true;
            }
            if (layout.itemGrid().contains(event.x(), event.y())) {
                boolean shiftDown = event.hasShiftDown();
                return handleGridClick(event.x(), event.y(), shiftDown);
            }
        }
        return false;
    }

    private boolean handleGridClick(double mx, double my, boolean shiftDown) {
        String view = snapshot.view();
        if ("HUB".equals(view)) {
            List<TraderCard> traders = snapshot.traders();
            List<Rect> cells = layout.hubCells(traders.size());
            for (int i = 0; i < cells.size(); i++) {
                if (cells.get(i).contains(mx, my)) {
                    TraderCard card = traders.get(i);
                    if (card.unlocked()) {
                        ShopNetworking.openTrader(card.id());
                    }
                    return true;
                }
            }
        } else if ("BUY".equals(view) || "SEARCH".equals(view)) {
            List<BuyEntry> items = snapshot.buyItems();
            int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            int start = currentPageStart(items.size(), perPage);
            List<Rect> cells = layout.gridCells(Math.min(perPage, items.size() - start), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            for (int i = 0; i < cells.size(); i++) {
                if (cells.get(i).contains(mx, my)) {
                    BuyEntry entry = items.get(start + i);
                    if ("SEARCH".equals(view)) {
                        if (entry.traderUnlocked() && !entry.traderId().isEmpty()) {
                            ShopNetworking.openTrader(entry.traderId());
                        }
                    } else if (!entry.lockedByTier() && (entry.stockMax() <= 0 || entry.stockRemaining() > 0)) {
                        if (entry.equipment()) {
                            // B-238: strict v2 quote-bound purchase only; blocked rows send nothing.
                            ShopNetworking.buyEquipment(entry);
                        } else {
                            // B-238 §6.1/§6.2: normal rows go through buyNormal, which sends
                            // contractVersion=2 + itemKey + viewEpoch when the snapshot root is
                            // strict v2 (legacy position-only framing only for pre-B-238 roots).
                            ShopNetworking.buyNormal(entry, 1);
                        }
                    }
                    return true;
                }
            }
        } else if ("SELL".equals(view)) {
            List<SellEntry> items = snapshot.sellItems();
            int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            int start = currentPageStart(items.size(), perPage);
            List<Rect> cells = layout.gridCells(Math.min(perPage, items.size() - start), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            for (int i = 0; i < cells.size(); i++) {
                if (cells.get(i).contains(mx, my)) {
                    SellEntry entry = items.get(start + i);
                    if (entry.sellable()) {
                        int qty = shiftDown ? Math.max(1, entry.count()) : 1;
                        ShopNetworking.sell(snapshot.traderId(), entry.playerSlot(), qty);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingModel && event.button() == 0) {
            previewYawDeg += (float) dx * 2.2f;
            previewPitchDeg = Mth.clamp(previewPitchDeg - (float) dy * 1.4f, -35.0f, 35.0f);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingModel) {
            draggingModel = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0 && layout != null && layout.itemGrid().contains(mouseX, mouseY)) {
            PaginationState paging = currentPagination();
            int delta = scrollY < 0.0 ? 1 : -1;
            if ((delta > 0 && paging.hasNext()) || (delta < 0 && paging.hasPrev())) {
                stepPage(delta);
                return true;
            }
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
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if (talkInput != null && talkInput.isFocused()) {
                submitTalkInput();
                return true;
            }
            if (searchInput != null && searchInput.isFocused()) {
                submitSearchInput();
                return true;
            }
        }
        if (talkInput != null && talkInput.isFocused()) {
            return talkInput.keyPressed(event) || super.keyPressed(event);
        }
        if (searchInput != null && searchInput.isFocused()) {
            return searchInput.keyPressed(event) || super.keyPressed(event);
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return super.charTyped(event);
    }

    @Override
    public void onClose() {
        draggingModel = false;
        notifyServerCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(returnScreen);
        }
    }

    @Override
    public void removed() {
        draggingModel = false;
        notifyServerCloseOnce();
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!closeNotified) {
            closeNotified = true;
            ShopNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void unfocusBoxesIfOutside(double mx, double my) {
        if (talkInput != null && !talkInput.isMouseOver(mx, my)) {
            talkInput.setFocused(false);
            if (getFocused() == talkInput) {
                setFocused(null);
            }
        }
        if (searchInput != null && !searchInput.isMouseOver(mx, my)) {
            searchInput.setFocused(false);
            if (getFocused() == searchInput) {
                setFocused(null);
            }
        }
    }

    private void submitTalkInput() {
        if (talkInput == null) {
            return;
        }
        String text = talkInput.getValue().trim();
        if (text.isEmpty()) {
            return;
        }
        if (submitTalk(text)) {
            talkInput.setValue("");
        }
    }

    private boolean submitTalk(String text) {
        if ("HUB".equals(snapshot.view())
                || snapshot.traderId().isEmpty()
                || ShopClientState.get().isAiThinking()
                || snapshot.haggleLocked()) {
            return false;
        }
        return ShopNetworking.talk(snapshot.traderId(), text);
    }

    private void submitSearchInput() {
        if (searchInput == null) {
            return;
        }
        ShopNetworking.search(searchInput.getValue());
    }

    private void switchTab(String tab) {
        localScrollIndex = 0;
        if ("HUB".equalsIgnoreCase(tab)) {
            ShopNetworking.openHub();
            return;
        }
        if (!snapshot.traderId().isEmpty()) {
            ShopNetworking.switchTab(snapshot.traderId(), tab);
        }
    }

    private void submitDelivery() {
        if (!snapshot.traderId().isEmpty()) {
            ShopNetworking.deliver(snapshot.traderId());
        }
    }

    private int currentPageStart(int itemCount, int perPage) {
        return ShopLayoutMath.computePagination(
                        snapshot.page(), snapshot.totalPages(), localScrollIndex, itemCount, perPage)
                .clampedScrollIndex();
    }

    private void stepPage(int delta) {
        int itemCount = currentViewItemCount();
        int perPage = currentPerPage(itemCount);
        PaginationState paging = ShopLayoutMath.computePagination(
                snapshot.page(), snapshot.totalPages(), localScrollIndex, itemCount, perPage);
        localScrollIndex = paging.clampedScrollIndex();
        if (delta < 0 && paging.clampedScrollIndex() > 0) {
            localScrollIndex = Math.max(0, paging.clampedScrollIndex() - perPage);
            return;
        }
        if (delta > 0 && paging.clampedScrollIndex() + perPage < itemCount) {
            localScrollIndex = paging.clampedScrollIndex() + perPage;
            return;
        }
        int next = Math.max(0, Math.min(Math.max(0, snapshot.totalPages() - 1), snapshot.page() + delta));
        if (next != snapshot.page()) {
            localScrollIndex = 0;
            ShopNetworking.page(snapshot.traderId(), next);
        }
    }

    private int currentViewItemCount() {
        return switch (snapshot.view()) {
            case "BUY", "SEARCH" -> snapshot.buyItems().size();
            case "SELL" -> snapshot.sellItems().size();
            default -> 0;
        };
    }

    private int currentPerPage(int itemCount) {
        return visibleItemCount(itemCount, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
    }

    private PaginationState currentPagination() {
        int itemCount = currentViewItemCount();
        int perPage = currentPerPage(itemCount);
        return ShopLayoutMath.computePagination(
                snapshot.page(), snapshot.totalPages(), localScrollIndex, itemCount, perPage);
    }

    private boolean isPaginationVisible(PaginationState paging) {
        String view = snapshot.view();
        if ("BUY".equals(view) || "SEARCH".equals(view)) {
            return true;
        }
        return "SELL".equals(view) && (paging.hasPrev() || paging.hasNext());
    }

    private int visibleItemCount(int total, int cellHeight) {
        if (layout == null) {
            return Math.max(1, total);
        }
        return Math.max(1, layout.gridCells(Math.max(1, total), cellHeight).size());
    }

    private String activeModelId() {
        if (!snapshot.modelId().isEmpty()) {
            return snapshot.modelId();
        }
        if (!snapshot.traderId().isEmpty()) {
            return snapshot.traderId();
        }
        return "general";
    }

    private String effectiveSpeechText() {
        if (!snapshot.speechText().isEmpty()) {
            return snapshot.speechText();
        }
        if ("HUB".equals(snapshot.view()) || snapshot.traderId().isEmpty()) {
            return "いらっしゃい！右の商人カードから気になるお店を選んでね。";
        }
        return "いらっしゃい！何か探してるのかい？";
    }

    private static String emotionLabel(String emotion) {
        return switch (ShopSnapshot.normalizeEmotion(emotion)) {
            case "HAPPY" -> "上機嫌";
            case "THINKING" -> "思案中";
            case "ANNOYED" -> "不機嫌";
            case "DEAL" -> "商談成立";
            default -> "平常";
        };
    }

    private static ItemStack resolveItemStack(String material, int amount) {
        int safeAmt = Math.max(1, Math.min(64, amount));
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.CHEST, safeAmt);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.CHEST, safeAmt);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.CHEST);
        if (item == Items.AIR) {
            item = Items.CHEST;
        }
        return new ItemStack(item, safeAmt);
    }

    private static String formatBalanceWhole(long minor, int scale) {
        int s = Math.max(0, Math.min(4, scale));
        long div = 1L;
        for (int i = 0; i < s; i++) {
            div *= 10L;
        }
        long whole = minor / div;
        return String.format(Locale.ROOT, "¥%,d", whole);
    }

    private static String formatMinor(long minor, int scale) {
        return "¥" + formatMinorPlain(minor, scale);
    }

    private static String formatMinorPlain(long minor, int scale) {
        int s = Math.max(0, Math.min(4, scale));
        if (s == 0) {
            return String.format(Locale.ROOT, "%,d", minor);
        }
        long div = 1L;
        for (int i = 0; i < s; i++) {
            div *= 10L;
        }
        long whole = minor / div;
        long frac = Math.abs(minor % div);
        String sign = (minor < 0 && whole == 0) ? "-" : "";
        return String.format(Locale.ROOT, "%s%,d.%0" + s + "d", sign, whole, frac);
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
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

    private static String extractPlainText(FormattedCharSequence seq) {
        if (seq == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        seq.accept((index, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });
        return sb.toString();
    }

    private String trimWithEllipsis(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        if (font.width(text) <= limit) {
            return text + ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private static String localizeItemName(String displayName, String material, ItemStack icon) {
        String trimmed = displayName == null ? "" : displayName.trim();
        String mat = material == null ? "" : material.trim();
        String strippedMat = mat.startsWith("minecraft:") ? mat.substring("minecraft:".length()) : mat;
        boolean isRawEnum =
                trimmed.isEmpty()
                        || trimmed.equalsIgnoreCase(mat)
                        || trimmed.equalsIgnoreCase(strippedMat)
                        || trimmed.equalsIgnoreCase(strippedMat.replace('_', ' '));
        if (isRawEnum && icon != null && !icon.isEmpty()) {
            return icon.getHoverName().getString();
        }
        return trimmed;
    }

    private static String formatHaggleCompact(int bps) {
        if (bps > 0) {
            return "交渉-" + ShopLayoutMath.formatBpsPercent(bps);
        }
        if (bps < 0) {
            return "割増+" + ShopLayoutMath.formatBpsPercent(bps);
        }
        return "交渉0%";
    }

    private static String formatHaggleBadge(int bps) {
        if (bps > 0) {
            return "交渉割引 " + ShopLayoutMath.formatBpsPercent(bps);
        }
        if (bps < 0) {
            return "交渉割増 +" + ShopLayoutMath.formatBpsPercent(bps);
        }
        return "交渉 0%";
    }

    private static String nonEmpty(String primary, String fallback) {
        return (primary != null && !primary.isEmpty()) ? primary : (fallback == null ? "" : fallback);
    }

    // --- Bot-test / Integration Helpers ---

    public void setPreviewYawForTest(float yawDeg) {
        this.previewYawDeg = yawDeg;
    }

    public void finishTypewriterForTest() {
        this.typewriterFinished = true;
    }

    public void submitTalkForTest(String text) {
        if ("HUB".equals(snapshot.view()) || snapshot.traderId().isEmpty()) {
            return;
        }
        ShopNetworking.talk(snapshot.traderId(), text);
    }

    public void clickTabForTest(String tab) {
        switchTab(tab);
    }

    public void openTraderForTest(String traderId) {
        localScrollIndex = 0;
        ShopNetworking.openTrader(traderId);
    }

    public void openHubForTest() {
        localScrollIndex = 0;
        ShopNetworking.openHub();
    }

    public boolean hoverCardIndexForTest(int index) {
        if (index < 0) {
            return false;
        }
        Layout activeLayout = layout != null ? layout : ShopLayoutMath.compute(width, height);
        String view = snapshot.view();
        Rect target = null;
        if ("HUB".equals(view)) {
            if (index < snapshot.traders().size()) {
                target = activeLayout.hubCell(index);
            }
        } else if ("BUY".equals(view) || "SEARCH".equals(view)) {
            int total = snapshot.buyItems().size();
            if (index < total) {
                int perPage = Math.max(1, activeLayout.gridCells(total, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT).size());
                int targetPage = index / perPage;
                localScrollIndex = targetPage * perPage;
                target = activeLayout.gridCell(index - localScrollIndex, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            }
        } else if ("SELL".equals(view)) {
            int total = snapshot.sellItems().size();
            if (index < total) {
                int perPage = Math.max(1, activeLayout.gridCells(total, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT).size());
                int targetPage = index / perPage;
                localScrollIndex = targetPage * perPage;
                target = activeLayout.gridCell(index - localScrollIndex, ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            }
        }
        if (target == null || target.isEmpty()) {
            return false;
        }
        this.testMouseX = target.x() + target.width() * 0.5;
        this.testMouseY = target.y() + target.height() * 0.5;
        return true;
    }

    public void clearHoverForTest() {
        this.testMouseX = null;
        this.testMouseY = null;
    }
}
