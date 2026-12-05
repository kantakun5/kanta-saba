package dev.fugu.companion.fabric.client;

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
 * Polished 2-pane RPG Trader Shop screen with live 3D Blockbench/JSON trader preview,
 * emotion & cursor head-tracking, typewriter speech bubble, AI haggle input, and
 * responsive BUY / SELL / DELIVERY / SEARCH / HUB views.
 */
public final class TraderShopScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final float MODEL_FIT_HEIGHT = 2.75f;
    private static final float MODEL_PIVOT_Y = -1.35f;
    private static final float DEFAULT_PREVIEW_YAW = 22.0f;
    private static final float DEFAULT_PREVIEW_PITCH = -6.0f;

    private final Screen returnScreen;
    private ShopSnapshot snapshot;
    private Layout layout;
    private Rect balancePillRect;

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

        String prevTalk = talkInput != null ? talkInput.getValue() : "";
        String prevSearch =
                searchInput != null
                        ? searchInput.getValue()
                        : (snapshot.searchQuery() == null ? "" : snapshot.searchQuery());

        // Left pane quick chips (3 small buttons)
        Rect chips = layout.quickChips();
        int chipGap = 3;
        int chipW = Math.max(20, (chips.width() - chipGap * 2) / 3);
        int chipWLast = Math.max(20, chips.width() - chipW * 2 - chipGap * 2);
        chipGreetBtn =
                addRenderableWidget(
                        Button.builder(
                                        Component.literal("挨拶する"),
                                        b -> submitTalk("こんにちは！今日もいい品揃えだね。"))
                                .bounds(chips.x(), chips.y(), chipW, chips.height())
                                .build());
        chipDiscountBtn =
                addRenderableWidget(
                        Button.builder(
                                        Component.literal("少し負けて！"),
                                        b -> submitTalk("もう少し安くしてもらえませんか？"))
                                .bounds(chips.x() + chipW + chipGap, chips.y(), chipW, chips.height())
                                .build());
        chipRecommendBtn =
                addRenderableWidget(
                        Button.builder(
                                        Component.literal("おすすめは？"),
                                        b -> submitTalk("今日のおすすめ商品を教えてください！"))
                                .bounds(
                                        chips.x() + (chipW + chipGap) * 2,
                                        chips.y(),
                                        chipWLast,
                                        chips.height())
                                .build());

        // Left pane free-text negotiation row
        Rect inRect = layout.inputBox();
        talkInput = new EditBox(font, inRect.x(), inRect.y(), inRect.width(), inRect.height(), Component.literal("会話入力"));
        talkInput.setMaxLength(120);
        talkInput.setHint(Component.literal("話しかける・値切る (Enter)...").withStyle(ChatFormatting.GRAY));
        talkInput.setValue(prevTalk);
        addRenderableWidget(talkInput);

        Rect sendRect = layout.sendButton();
        sendBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("送信"), b -> submitTalkInput())
                                .bounds(sendRect.x(), sendRect.y(), sendRect.width(), sendRect.height())
                                .build());

        // Right pane header: search + balance + close
        Rect rh = layout.rightHeader();
        int closeW = 38;
        int balanceReserve = Math.min(96, Math.max(60, rh.width() / 4));
        int searchBtnW = 30;
        int searchBoxW = Math.max(40, rh.width() - closeW - balanceReserve - searchBtnW - 10);
        int rhH = Math.min(20, rh.height());
        int rhY = rh.y() + Math.max(0, (rh.height() - rhH) / 2);

        searchInput =
                new EditBox(font, rh.x(), rhY, searchBoxW, rhH, Component.literal("アイテム検索"));
        searchInput.setMaxLength(80);
        searchInput.setHint(Component.literal("アイテム検索...").withStyle(ChatFormatting.GRAY));
        searchInput.setValue(prevSearch);
        addRenderableWidget(searchInput);

        searchBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("検索"), b -> submitSearchInput())
                                .bounds(rh.x() + searchBoxW + 3, rhY, searchBtnW, rhH)
                                .build());

        closeBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("閉じる"), b -> onClose())
                                .bounds(rh.right() - closeW, rhY, closeW, rhH)
                                .build());

        int pillLeft = rh.x() + searchBoxW + 3 + searchBtnW + 4;
        int pillRight = rh.right() - closeW - 4;
        balancePillRect = new Rect(pillLeft, rhY, Math.max(0, pillRight - pillLeft), rhH);

        // Right pane tab bar: 購入 / 売却 / 納品 / 全商人 (evenly spanning full tabBar width)
        Rect tb = layout.tabBar();
        int tabGap = 3;
        int tabW = Math.max(24, (tb.width() - tabGap * 3) / 4);
        int tabWLast = Math.max(24, tb.width() - (tabW + tabGap) * 3);
        int tabH = Math.min(20, tb.height());
        int tabY = tb.y() + Math.max(0, (tb.height() - tabH) / 2);

        tabBuyBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("購入"), b -> switchTab("BUY"))
                                .bounds(tb.x(), tabY, tabW, tabH)
                                .build());
        tabSellBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("売却"), b -> switchTab("SELL"))
                                .bounds(tb.x() + (tabW + tabGap), tabY, tabW, tabH)
                                .build());
        tabDeliveryBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("納品"), b -> switchTab("DELIVERY"))
                                .bounds(tb.x() + (tabW + tabGap) * 2, tabY, tabW, tabH)
                                .build());
        tabHubBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("全商人"), b -> switchTab("HUB"))
                                .bounds(tb.x() + (tabW + tabGap) * 3, tabY, tabWLast, tabH)
                                .build());

        // Delivery action button (visible only in DELIVERY view)
        Rect grid = layout.itemGrid();
        int delW = Math.min(120, Math.max(76, grid.width() / 2));
        deliverBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("納品する"), b -> submitDelivery())
                                .bounds(grid.x() + (grid.width() - delW) / 2, grid.bottom() - 32, delW, 20)
                                .build());

        // Footer pagination
        Rect ft = layout.footer();
        int pageBtnW = 38;
        int ftH = Math.min(18, ft.height());
        int ftY = ft.y() + Math.max(0, (ft.height() - ftH) / 2);
        prevPageBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("< 前"), b -> stepPage(-1))
                                .bounds(ft.x(), ftY, pageBtnW, ftH)
                                .build());
        nextPageBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("次 >"), b -> stepPage(1))
                                .bounds(ft.x() + pageBtnW + 38, ftY, pageBtnW, ftH)
                                .build());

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
                talkInput.setHint(Component.literal("商人を選ぶと交渉できます").withStyle(ChatFormatting.GRAY));
            } else if (snap.haggleLocked()) {
                talkInput.setHint(Component.literal("交渉終了（ロック中）").withStyle(ChatFormatting.GRAY));
            } else {
                talkInput.setHint(Component.literal("話しかける・値切る (Enter)...").withStyle(ChatFormatting.GRAY));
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

            // Outer Minecraft /menu-aligned stone container panel + etched vertical divider
            Rect panel = layout.panel();
            McGuiChrome.drawContainerPanel(graphics, panel.x(), panel.y(), panel.width(), panel.height());
            Rect lp = layout.leftPane();
            McGuiChrome.drawDividerVertical(graphics, lp.right() + 3, lp.y() + 2, lp.height() - 4);

            renderLeftHeader(graphics);
            renderModelStage(graphics, emx, emy);
            renderSpeechBubble(graphics);

            renderRightHeaderBalance(graphics);
            renderFooterMeta(graphics);

            List<Component> hoveredTooltip = renderRightContent(graphics, emx, emy);

            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
            renderActiveTabIndicator(graphics);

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
        McGuiChrome.drawStoneCard(g, h.x(), h.y(), h.width(), h.height(), false, false, accent);

        int textLeft = h.x() + (accent != McUiPalette.ACCENT_NONE ? 6 : 4);
        int textRightPad = 4;
        String titleName = hasTrader ? nonEmpty(snapshot.traderName(), snapshot.traderId()) : "商人ハブ";
        String genre = hasTrader ? snapshot.traderGenre() : "全9名のトレーダー";

        if (h.height() >= 22) {
            String tierBadge = hasTrader ? buildTierBadge() : "";
            int tierW = tierBadge.isEmpty() ? 0 : font.width(tierBadge) + 6;
            String leftLine = genre.isEmpty() ? titleName : titleName + " · " + genre;
            int maxTitleW = Math.max(16, h.right() - textRightPad - textLeft - tierW);
            g.text(font, trim(leftLine, maxTitleW), textLeft, h.y() + 2, McUiPalette.TEXT_PRIMARY, false);
            if (!tierBadge.isEmpty()) {
                g.text(
                        font,
                        tierBadge,
                        h.right() - font.width(tierBadge) - textRightPad,
                        h.y() + 2,
                        McUiPalette.TEXT_PRICE_GOLD,
                        false);
            }

            // Second line: Mood bar + Haggle discount badge + remaining turns
            if (hasTrader) {
                int row2Y = h.y() + 13;
                int mood = snapshot.mood();
                String moodLbl = "機嫌" + mood;
                g.text(font, moodLbl, textLeft, row2Y, McUiPalette.TEXT_TITLE, false);
                int barX = textLeft + font.width(moodLbl) + 3;
                int barW = Math.max(20, Math.min(48, h.width() / 4));
                int barY = row2Y + 1;
                McGuiChrome.drawProgressBar(
                        g, barX, barY, barW, 6, mood / 100.0f, McUiPalette.moodBarColor(mood));

                int hagglePct = snapshot.haggleDiscountBps() / 100;
                int remTurns = Math.max(0, snapshot.haggleTurnsMax() - snapshot.haggleTurnsUsed());
                String haggleStr =
                        formatHaggleBadge(snapshot.haggleDiscountBps())
                                + " 残" + remTurns + "/" + snapshot.haggleTurnsMax();
                int haggleCol =
                        hagglePct > 0
                                ? McUiPalette.TEXT_PRICE_GOLD
                                : (hagglePct < 0 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_SECONDARY);
                int maxHaggleW = Math.max(16, h.right() - textRightPad - (barX + barW + 4));
                String trimmedHaggle = trim(haggleStr, maxHaggleW);
                g.text(
                        font,
                        trimmedHaggle,
                        h.right() - font.width(trimmedHaggle) - textRightPad,
                        row2Y,
                        haggleCol,
                        false);
            } else {
                g.text(
                        font,
                        trim("右のカードから商人を選択", h.right() - textRightPad - textLeft),
                        textLeft,
                        h.y() + 13,
                        McUiPalette.TEXT_SECONDARY,
                        false);
            }
        } else {
            g.text(
                    font,
                    trim(titleName + " " + genre, h.right() - textRightPad - textLeft),
                    textLeft,
                    h.y() + 4,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        }
    }

    private String buildTierBadge() {
        String tName = snapshot.tierName().isEmpty() ? "Lv." + snapshot.tier() : snapshot.tierName();
        int tierDiscPct = snapshot.tierDiscountBps() / 100;
        return tierDiscPct > 0 ? tName + "(-" + tierDiscPct + "%)" : tName;
    }

    private void renderModelStage(GuiGraphicsExtractor g, double emx, double emy) {
        Rect stage = layout.modelPreview();
        McGuiChrome.drawStageWell(g, stage.x(), stage.y(), stage.width(), stage.height());

        int x0 = stage.x() + 2;
        int y0 = stage.y() + 2;
        int x1 = stage.right() - 2;
        int y1 = Math.max(y0 + 1, stage.bottom() - 14);
        int cx = (stage.x() + stage.right()) / 2;

        LoadedTraderModel model = TraderBbModelLoader.loadOrGet(activeModelId());
        float timeSec = (System.currentTimeMillis() - animEpochMs) / 1000.0f;
        float normDx = (float) ((emx - cx) / Math.max(24.0, stage.width() * 0.5));
        float normDy = (float) ((emy - (stage.y() + stage.height() * 0.35)) / Math.max(24.0, stage.height() * 0.5));
        float cursorYawRad = Mth.clamp(-normDx * 0.35f, -0.35f, 0.35f);
        float cursorPitchRad = Mth.clamp(normDy * 0.25f, -0.35f, 0.35f);

        String emotion = ShopClientState.get().isAiThinking() ? "THINKING" : snapshot.emotion();
        TraderBbModelLoader.applyPose(model, emotion, timeSec, cursorYawRad, cursorPitchRad);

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
        if (hasTrader) {
            // Emotion pill at top-right of stage
            String emoLabel = emotionLabel(emotion);
            int emoCol = McUiPalette.emotionBadgeColor(emotion);
            int pillW = font.width(emoLabel) + 8;
            int px = stage.right() - pillW - 4;
            int py = stage.y() + 4;
            g.fill(px, py, px + pillW, py + 12, McUiPalette.STAGE_BADGE_BG);
            g.outline(px, py, pillW, 12, McUiPalette.CARD_BEVEL_DARK);
            g.text(font, emoLabel, px + 4, py + 2, emoCol, true);
        }

        String dragHint = draggingModel ? "回転中..." : "ドラッグで回転";
        g.centeredText(font, dragHint, cx, stage.bottom() - 10, McUiPalette.DARK_TEXT_MUTED);
    }

    private void renderSpeechBubble(GuiGraphicsExtractor g) {
        Rect box = layout.speechBox();
        boolean thinking = ShopClientState.get().isAiThinking();
        int pointerX = (box.x() + box.right()) / 2;
        McGuiChrome.drawParchmentSpeechBox(g, box.x(), box.y(), box.width(), box.height(), pointerX, thinking);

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

        int padX = 5;
        int padY = 4;
        int maxTextW = Math.max(16, box.width() - padX * 2);
        List<FormattedCharSequence> lines = font.split(Component.literal(display), maxTextW);
        int lineH = 10;
        int maxLines = Math.max(1, (box.height() - padY * 2) / lineH);
        if (box.width() > 4 && box.height() > 4) {
            g.enableScissor(box.x() + 2, box.y() + 2, box.right() - 2, box.bottom() - 2);
            try {
                int count = Math.min(lines.size(), maxLines);
                for (int i = 0; i < count; i++) {
                    g.text(font, lines.get(i), box.x() + padX, box.y() + padY + i * lineH, textCol, false);
                }
            } finally {
                g.disableScissor();
            }
        }
        if (!thinking && !typewriterFinished) {
            g.text(font, "▼", box.right() - 10, box.bottom() - 10, McUiPalette.PARCHMENT_THINKING, false);
        }
    }

    private void renderRightHeaderBalance(GuiGraphicsExtractor g) {
        if (balancePillRect == null || balancePillRect.width() < 12 || balancePillRect.height() < 6) {
            return;
        }
        McGuiChrome.drawDarkCounter(
                g,
                balancePillRect.x(),
                balancePillRect.y(),
                balancePillRect.width(),
                balancePillRect.height());
        String bal = trim(formatMinor(snapshot.balanceMinor(), snapshot.currencyScale()), Math.max(8, balancePillRect.width() - 6));
        int balX = balancePillRect.right() - 3 - font.width(bal);
        int balY = balancePillRect.y() + Math.max(0, (balancePillRect.height() - 8) / 2);
        g.text(font, bal, balX, balY, McUiPalette.DARK_GOLD, true);
    }

    private void renderFooterMeta(GuiGraphicsExtractor g) {
        Rect ft = layout.footer();
        int ftH = Math.min(18, ft.height());
        int ftY = ft.y() + Math.max(0, (ft.height() - ftH) / 2);
        int textY = ftY + Math.max(0, (ftH - 8) / 2);
        PaginationState paging = currentPagination();
        boolean showPaging = isPaginationVisible(paging);
        int noticeStartX = ft.x() + 4;
        if (showPaging) {
            String pageTxt = paging.label();
            int pageCenterX = ft.x() + 38 + 19;
            g.text(font, pageTxt, pageCenterX - font.width(pageTxt) / 2, textY, McUiPalette.TEXT_TITLE, false);
            noticeStartX = ft.x() + 38 + 38 + 38 + 6;
        }
        String notice = snapshot.notice();
        if (!notice.isEmpty()) {
            int availW = Math.max(16, ft.right() - noticeStartX - 2);
            if (availW >= 24) {
                McGuiChrome.drawDarkCounter(g, noticeStartX, ftY, availW, ftH);
                g.text(font, trim(notice, availW - 8), noticeStartX + 4, textY, McUiPalette.DARK_YELLOW, true);
            }
        }
    }

    private void renderActiveTabIndicator(GuiGraphicsExtractor g) {
        Button active = switch (snapshot.view()) {
            case "BUY" -> tabBuyBtn;
            case "SELL" -> tabSellBtn;
            case "DELIVERY" -> tabDeliveryBtn;
            case "HUB" -> tabHubBtn;
            default -> null;
        };
        if (active != null) {
            McGuiChrome.drawActiveTabMarker(g, active.getX(), active.getY(), active.getWidth(), active.getHeight());
        }
    }

    private List<Component> renderRightContent(GuiGraphicsExtractor g, double emx, double emy) {
        Rect grid = layout.itemGrid();
        McGuiChrome.drawInsetWell(g, grid.x() - 2, grid.y() - 2, grid.width() + 4, grid.height() + 4, McUiPalette.WELL_BG);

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
            g.centeredText(font, "商人データ待機中...", (layout.itemGrid().x() + layout.itemGrid().right()) / 2, layout.itemGrid().y() + 24, McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        List<Rect> cells = layout.hubCells(traders.size());
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            TraderCard card = traders.get(i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            int accent = card.unlocked() ? McUiPalette.traderAccent(card.id()) : McUiPalette.ACCENT_NONE;
            McGuiChrome.drawStoneCard(g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, !card.unlocked(), accent);
            McGuiChrome.drawItemSlot(g, cell.x() + 6, cell.y() + 4, hovered && card.unlocked());

            ItemStack icon = resolveItemStack(card.iconMaterial(), 1);
            g.item(icon, cell.x() + 7, cell.y() + 5);

            int textX = cell.x() + 27;
            int textW = Math.max(16, cell.width() - 31);
            g.text(font, trim(card.name(), textW), textX, cell.y() + 5, card.unlocked() ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED, false);
            g.text(font, trim(card.genre(), textW), textX, cell.y() + 16, card.unlocked() ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_ON_DISABLED, false);

            if (cell.height() >= 42) {
                String status = card.unlocked() ? (card.tierName().isEmpty() ? "解放済み" : card.tierName()) : "未訪問";
                int statusCol = card.unlocked() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ON_DISABLED;
                String countStr = card.itemCount() + "品";
                int countW = font.width(countStr);
                g.text(font, trim(status, Math.max(16, cell.width() - countW - 14)), cell.x() + 6, cell.bottom() - 12, statusCol, false);
                g.text(font, countStr, cell.right() - countW - 5, cell.bottom() - 12, card.unlocked() ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_ON_DISABLED, false);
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
            g.centeredText(font, emptyMsg, (layout.itemGrid().x() + layout.itemGrid().right()) / 2, layout.itemGrid().y() + 24, McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
        int start = Math.max(0, Math.min(localScrollIndex, Math.max(0, items.size() - perPage)));
        int count = Math.min(perPage, items.size() - start);
        List<Rect> cells = layout.gridCells(count, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            BuyEntry entry = items.get(start + i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            boolean soldOut = entry.stockMax() > 0 && entry.stockRemaining() <= 0;
            boolean locked = entry.lockedByTier() || ("SEARCH".equals(snapshot.view()) && !entry.traderUnlocked());
            McGuiChrome.drawStoneCard(
                    g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, locked || soldOut, McUiPalette.ACCENT_NONE);
            McGuiChrome.drawItemSlot(g, cell.x() + 4, cell.y() + 4, hovered && !locked && !soldOut);

            ItemStack icon = resolveItemStack(entry.material(), entry.amount());
            g.item(icon, cell.x() + 5, cell.y() + 5);
            if (entry.amount() > 1) {
                g.itemDecorations(font, icon, cell.x() + 5, cell.y() + 5);
            }

            int tx = cell.x() + 26;
            int tw = Math.max(16, cell.width() - 31);
            String itemTitle = localizeItemName(entry.displayName(), entry.material(), icon);
            g.text(font, trim(itemTitle, tw), tx, cell.y() + 5, (locked || soldOut) ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.TEXT_PRIMARY, false);

            // Price line (strikethrough base price + bold dark-gold discounted price when discounted)
            int priceY = cell.y() + 17;
            if (locked) {
                String lockedPriceStr =
                        entry.finalPriceMinor() > 0
                                ? formatMinor(entry.finalPriceMinor(), snapshot.currencyScale())
                                : "未解放";
                g.text(font, trim(lockedPriceStr, tw), tx, priceY, McUiPalette.TEXT_ON_DISABLED, false);
            } else if (entry.finalPriceMinor() > 0 && entry.basePriceMinor() > entry.finalPriceMinor()) {
                Component baseComp =
                        Component.literal(formatMinor(entry.basePriceMinor(), snapshot.currencyScale()))
                                .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.STRIKETHROUGH);
                String finalStr = formatMinor(entry.finalPriceMinor(), snapshot.currencyScale());
                Component finalComp = Component.literal(finalStr).withStyle(ChatFormatting.BOLD);
                int baseW = font.width(baseComp);
                int finalW = font.width(finalComp);
                int totalW = baseW + finalW + 4;
                if (totalW <= tw) {
                    g.text(font, baseComp, tx, priceY, McUiPalette.TEXT_MUTED, false);
                    g.text(font, finalComp, tx + baseW + 4, priceY, McUiPalette.TEXT_PRICE_GOLD, false);
                } else {
                    float ratio = tw / (float) Math.max(1, totalW);
                    if (ratio >= 0.52f) {
                        var pose = g.pose();
                        pose.pushMatrix();
                        try {
                            pose.translate(tx, priceY);
                            pose.scale(ratio, ratio);
                            g.text(font, baseComp, 0, 0, McUiPalette.TEXT_MUTED, false);
                            g.text(font, finalComp, baseW + 4, 0, McUiPalette.TEXT_PRICE_GOLD, false);
                        } finally {
                            pose.popMatrix();
                        }
                    } else {
                        String trimmedFinal = trim(finalStr, tw);
                        Component trimmedBold = Component.literal(trimmedFinal).withStyle(ChatFormatting.BOLD);
                        if (font.width(trimmedBold) <= tw) {
                            g.text(font, trimmedBold, tx, priceY, McUiPalette.TEXT_PRICE_GOLD, false);
                        } else {
                            g.text(font, trimmedFinal, tx, priceY, McUiPalette.TEXT_PRICE_GOLD, false);
                        }
                    }
                }
            } else {
                String finalStr =
                        entry.finalPriceMinor() > 0
                                ? formatMinor(entry.finalPriceMinor(), snapshot.currencyScale())
                                : "無料";
                g.text(font, trim(finalStr, tw), tx, priceY, McUiPalette.TEXT_PRIMARY, false);
            }

            // Bottom badge row: stock + daily limit or search trader label
            int botY = cell.bottom() - 12;
            if (locked) {
                String lockStr = entry.lockedByTier() ? "要Lv." + entry.minTier() : "未開放";
                g.text(font, lockStr, cell.x() + 5, botY, McUiPalette.TEXT_DANGER, false);
            } else if (soldOut) {
                g.text(font, "売切", cell.x() + 5, botY, McUiPalette.TEXT_DANGER, false);
            } else if ("SEARCH".equals(snapshot.view())) {
                g.text(font, trim(entry.traderName(), cell.width() - 10), cell.x() + 5, botY, McUiPalette.TEXT_ACCENT_BLUE, false);
            } else {
                String stockStr = entry.stockMax() > 0 ? "在庫" + entry.stockRemaining() + "/" + entry.stockMax() : "在庫∞";
                g.text(font, stockStr, cell.x() + 5, botY, McUiPalette.TEXT_SECONDARY, false);
                if (entry.dailyLimit() > 0) {
                    String limStr = "日" + entry.dailyBought() + "/" + entry.dailyLimit();
                    g.text(font, limStr, cell.right() - font.width(limStr) - 5, botY, McUiPalette.TEXT_MUTED, false);
                }
            }

            if (hovered) {
                hoveredTip = buildBuyTooltip(entry);
            }
        }
        return hoveredTip;
    }

    private List<Component> renderSellGrid(GuiGraphicsExtractor g, double emx, double emy) {
        List<SellEntry> items = snapshot.sellItems();
        if (items.isEmpty()) {
            g.centeredText(font, "売却できるアイテムがありません", (layout.itemGrid().x() + layout.itemGrid().right()) / 2, layout.itemGrid().y() + 24, McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
        int start = Math.max(0, Math.min(localScrollIndex, Math.max(0, items.size() - perPage)));
        int count = Math.min(perPage, items.size() - start);
        List<Rect> cells = layout.gridCells(count, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
        List<Component> hoveredTip = List.of();
        for (int i = 0; i < cells.size(); i++) {
            SellEntry entry = items.get(start + i);
            Rect cell = cells.get(i);
            boolean hovered = cell.contains(emx, emy);
            McGuiChrome.drawStoneCard(
                    g, cell.x(), cell.y(), cell.width(), cell.height(), hovered, !entry.sellable(), McUiPalette.ACCENT_NONE);
            McGuiChrome.drawItemSlot(g, cell.x() + 4, cell.y() + 4, hovered && entry.sellable());

            ItemStack icon = resolveItemStack(entry.material(), entry.count());
            g.item(icon, cell.x() + 5, cell.y() + 5);
            g.itemDecorations(font, icon, cell.x() + 5, cell.y() + 5);

            int tx = cell.x() + 26;
            int tw = Math.max(16, cell.width() - 29);
            String itemTitle = localizeItemName(entry.displayName(), entry.material(), icon);
            g.text(font, trim(itemTitle, tw), tx, cell.y() + 5, entry.sellable() ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED, false);

            if (entry.sellable()) {
                String price = "+" + formatMinor(entry.unitSellMinor(), snapshot.currencyScale());
                g.text(font, trim(price, tw), tx, cell.y() + 17, McUiPalette.TEXT_SELL_GREEN, false);
                if (entry.enchantBonusMinor() > 0) {
                    g.text(font, "★エンチャ査定", cell.x() + 5, cell.bottom() - 12, McUiPalette.TEXT_ACCENT_BLUE, false);
                } else if (entry.gachaPrize()) {
                    g.text(font, "ガチャ景品", cell.x() + 5, cell.bottom() - 12, McUiPalette.TEXT_MUTED, false);
                } else {
                    g.text(font, "クリック売却", cell.x() + 5, cell.bottom() - 12, McUiPalette.TEXT_SECONDARY, false);
                }
            } else {
                g.text(font, "売却不可", tx, cell.y() + 17, McUiPalette.TEXT_ON_DISABLED, false);
            }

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
            g.centeredText(font, "本日の納品依頼はありません", (grid.x() + grid.right()) / 2, grid.y() + 36, McUiPalette.DARK_TEXT_PRIMARY);
            return List.of();
        }
        int cardW = Math.min(grid.width() - 20, 260);
        int cardH = Math.min(grid.height() - 16, 138);
        int cx = grid.x() + (grid.width() - cardW) / 2;
        int cy = grid.y() + Math.max(8, (grid.height() - cardH - 26) / 2);
        McGuiChrome.drawStoneCard(g, cx, cy, cardW, cardH, false, false, McUiPalette.traderAccent(activeModelId()));

        g.text(font, "本日の納品クエスト", cx + 10, cy + 8, McUiPalette.TEXT_TITLE, false);
        McGuiChrome.drawItemSlot(g, cx + 10, cy + 23, false);
        ItemStack reqStack = resolveItemStack(d.material(), Math.max(1, d.requiredAmount()));
        g.item(reqStack, cx + 11, cy + 24);
        String delName = localizeItemName(d.itemName(), d.material(), reqStack);
        g.text(font, trim(delName + " ×" + d.requiredAmount(), cardW - 42), cx + 32, cy + 28, McUiPalette.TEXT_PRIMARY, false);

        // Progress bar
        int barX = cx + 10;
        int barY = cy + 48;
        int barW = cardW - 20;
        int req = Math.max(1, d.requiredAmount());
        float pct = Math.min(1.0f, d.heldAmount() / (float) req);
        int fillCol = d.heldAmount() >= req ? McUiPalette.BAR_GOOD : McUiPalette.BAR_MID;
        McGuiChrome.drawProgressBar(g, barX, barY, barW, 11, pct, fillCol);
        g.centeredText(font, "所持 " + d.heldAmount() + " / " + req, cx + cardW / 2, barY + 1, McUiPalette.DARK_TEXT_PRIMARY);

        int ry = cy + 68;
        String rewardMoney = "報酬: " + formatMinor(d.rewardCoinsMinor(), snapshot.currencyScale()) + "  評判 +" + d.rewardRep();
        g.text(font, trim(rewardMoney, cardW - 20), cx + 10, ry, McUiPalette.TEXT_PRICE_GOLD, false);
        if (!d.bonusItemName().isEmpty()) {
            g.text(font, trim("おまけ: " + d.bonusItemName(), cardW - 20), cx + 10, ry + 13, McUiPalette.TEXT_SELL_GREEN, false);
        }
        if (deliverBtn != null) {
            deliverBtn.setPosition(cx + (cardW - deliverBtn.getWidth()) / 2, cy + cardH + 6);
        }
        return List.of();
    }

    private List<Component> buildHubTooltip(TraderCard c) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(c.name() + " [" + c.genre() + "]").withStyle(ChatFormatting.GOLD));
        if (c.unlocked()) {
            lines.add(Component.literal("ランク: " + nonEmpty(c.tierName(), "Lv." + c.tier()) + " (評判 " + c.reputation() + ")").withStyle(ChatFormatting.GREEN));
            if (c.tierDiscountBps() > 0 || c.haggleDiscountBps() != 0) {
                lines.add(
                        Component.literal(
                                        "割引: 店"
                                                + (c.tierDiscountBps() / 100)
                                                + "% / "
                                                + formatHaggleBadge(c.haggleDiscountBps()))
                                .withStyle(ChatFormatting.YELLOW));
            }
            lines.add(Component.literal("商品数: " + c.itemCount() + "品").withStyle(ChatFormatting.GRAY));
            if (!c.deliveryStatus().isEmpty()) {
                lines.add(Component.literal("納品: " + c.deliveryStatus()).withStyle(ChatFormatting.AQUA));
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
        if (snapshot.haggleDiscountBps() != 0 && !e.lockedByTier()) {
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
        if (e.lockedByTier()) {
            lines.add(Component.literal("必要ランク: Lv." + e.minTier()).withStyle(ChatFormatting.RED));
        } else if (e.stockMax() > 0 && e.stockRemaining() <= 0) {
            lines.add(Component.literal("売り切れ（補充待ち）").withStyle(ChatFormatting.RED));
        } else if ("SEARCH".equals(snapshot.view())) {
            lines.add(Component.literal("販売: " + e.traderName() + " (クリックで開く)").withStyle(ChatFormatting.YELLOW));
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
            int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
            int start = Math.max(0, Math.min(localScrollIndex, Math.max(0, items.size() - perPage)));
            List<Rect> cells = layout.gridCells(Math.min(perPage, items.size() - start), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
            for (int i = 0; i < cells.size(); i++) {
                if (cells.get(i).contains(mx, my)) {
                    BuyEntry entry = items.get(start + i);
                    if ("SEARCH".equals(view)) {
                        if (entry.traderUnlocked() && !entry.traderId().isEmpty()) {
                            ShopNetworking.openTrader(entry.traderId());
                        }
                    } else if (!entry.lockedByTier() && (entry.stockMax() <= 0 || entry.stockRemaining() > 0)) {
                        ShopNetworking.buy(snapshot.traderId(), entry.index(), 1);
                    }
                    return true;
                }
            }
        } else if ("SELL".equals(view)) {
            List<SellEntry> items = snapshot.sellItems();
            int perPage = visibleItemCount(items.size(), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
            int start = Math.max(0, Math.min(localScrollIndex, Math.max(0, items.size() - perPage)));
            List<Rect> cells = layout.gridCells(Math.min(perPage, items.size() - start), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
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
            int step = Math.max(1, layout.columns());
            int itemCount = currentViewItemCount();
            int perPage = currentPerPage(itemCount);
            int maxScroll = Math.max(0, itemCount - perPage);
            localScrollIndex = Math.max(0, Math.min(localScrollIndex, maxScroll));
            if (scrollY < 0.0 && localScrollIndex < maxScroll) {
                localScrollIndex = Math.min(maxScroll, localScrollIndex + step);
                return true;
            } else if (scrollY > 0.0 && localScrollIndex > 0) {
                localScrollIndex = Math.max(0, localScrollIndex - step);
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
            return talkInput.keyPressed(event) || super.keyPressed(event); // allow E while typing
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
        ShopNetworking.close();
        if (minecraft != null) {
            minecraft.gui.setScreen(returnScreen);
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

    private void stepPage(int delta) {
        int itemCount = currentViewItemCount();
        int perPage = currentPerPage(itemCount);
        PaginationState paging = ShopLayoutMath.computePagination(
                snapshot.page(), snapshot.totalPages(), localScrollIndex, itemCount, perPage);
        localScrollIndex = paging.clampedScrollIndex();
        if (delta < 0 && localScrollIndex > 0) {
            localScrollIndex = Math.max(0, localScrollIndex - perPage);
            return;
        }
        if (delta > 0 && localScrollIndex + perPage < itemCount) {
            localScrollIndex = Math.min(Math.max(0, itemCount - perPage), localScrollIndex + perPage);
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
        return visibleItemCount(itemCount, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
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
        int perPage = Math.max(1, layout.gridCells(Math.max(1, total), cellHeight).size());
        return perPage;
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
            case "THINKING" -> "思考中";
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

    private static String formatHaggleBadge(int haggleDiscountBps) {
        int pct = haggleDiscountBps / 100;
        if (pct > 0) {
            return "交渉割引 " + pct + "%";
        }
        if (pct < 0) {
            return "割増 +" + Math.abs(pct) + "%";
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
                int perPage = Math.max(1, activeLayout.gridCells(total, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT).size());
                if (index < localScrollIndex || index >= localScrollIndex + perPage) {
                    localScrollIndex = Math.max(0, Math.min(index, Math.max(0, total - perPage)));
                }
                target = activeLayout.gridCell(index - localScrollIndex, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
            }
        } else if ("SELL".equals(view)) {
            int total = snapshot.sellItems().size();
            if (index < total) {
                int perPage = Math.max(1, activeLayout.gridCells(total, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT).size());
                if (index < localScrollIndex || index >= localScrollIndex + perPage) {
                    localScrollIndex = Math.max(0, Math.min(index, Math.max(0, total - perPage)));
                }
                target = activeLayout.gridCell(index - localScrollIndex, ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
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
