package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.HuntLobbyClientState;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath.LobbyLayout;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath.Rect;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import dev.fugu.companion.client.boss.HuntLobbySnapshot.BossEntry;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MC UI v2 stone-panel {@code /hunt} lobby screen displaying all selectable raid bosses,
 * live status, detailed boss mechanics guide, and quick-action stone buttons.
 */
public final class HuntLobbyScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    // Header title: brighter warm ivory than body text on the wood header
    // (WOOD_HEADER_TEXT 0xFFFFF7E6 / DARK_TEXT_PRIMARY 0xFFF2F2F2), so it never sinks.
    private static final int HEADER_TITLE_COLOR = 0xFFFFFFFF;
    private static final int HEADER_ACCENT_CRIMSON = 0xFF9E1F28;
    private static final int ASHVALD_ACCENT_MOLTEN = 0xFFE04824;
    private static final int ASHVALD_CARD_BG = 0xFF34181C;
    private static final int ASHVALD_CARD_BG_HOVER = 0xFF472025;
    private static final int ASHVALD_CARD_BG_SELECTED = 0xFF522024;
    private static final int CARD_WELL_BG = 0xFF28262A;
    private static final int CARD_WELL_BG_HOVER = 0xFF36333A;
    private static final int CARD_WELL_BG_SELECTED = 0xFF3E3526;
    private static final int STATUS_WELL_BG = 0xFF1D1C20;
    private static final int DETAIL_WELL_BG = 0xFF1F1E22;
    private static final int BADGE_IDLE_BG = 0xFF254B34;
    private static final int BADGE_ACTIVE_BG = 0xFF8C1E26;
    private static final int BADGE_SELECTED_BG = 0xFF8C6322;
    private static final int BADGE_ASHVALD_BG = 0xFFB8321E;

    private static final int BTN_STONE_BG = 0xFF9E9E9E;
    private static final int BTN_STONE_HOVER = 0xFFB5B2A8;
    private static final int BTN_START_BG = 0xFF2E7D47;
    private static final int BTN_START_HOVER = 0xFF3A9858;
    private static final int BTN_START_ASHVALD_BG = 0xFFB85E1A;
    private static final int BTN_START_ASHVALD_HOVER = 0xFFD47426;
    private static final int BTN_JOIN_BG = 0xFF335B85;
    private static final int BTN_JOIN_HOVER = 0xFF4272A3;
    private static final int BTN_VOTE_BG = 0xFF8C6322;
    private static final int BTN_VOTE_HOVER = 0xFFA8782B;
    private static final int BTN_STOP_BG = 0xFF8C1D24;
    private static final int BTN_STOP_HOVER = 0xFFA82730;
    private static final int BTN_CLOSE_BG = 0xFF7B2626;
    private static final int BTN_CLOSE_HOVER = 0xFF9C3232;

    // Ashvald-only gothic emblem (custom pixel-art vector, drawn with g.fill — never a vanilla item)
    private static final int EMBLEM_BG = 0xFF2A1216;
    private static final int EMBLEM_GOLD = 0xFFC9A86A;
    private static final int EMBLEM_IRON = 0xFF45404E;
    private static final int EMBLEM_CORE_DARK = 0xFF9E2B12;
    private static final int EMBLEM_CORE = 0xFFFF6A26;
    private static final int EMBLEM_BLADE = 0xFFE8E2D4;
    private static final int EMBLEM_BLADE_DARK = 0xFF8A8578;
    // 16x16: gold crown spires / black-iron band / molten core diamond / vertical greatsword.
    // G=gold K=black iron R=core-dark O=core-bright S=blade D=blade-shadow .=dark-red well
    private static final String[] ASHVALD_EMBLEM = {
        "..G....GG....G..",
        "..G....GG....G..",
        "..GG...GG...GG..",
        ".GGG..GGGG..GGG.",
        ".KKKKKKKKKKKKKK.",
        "..KK.RRSDRR.KK..",
        "...KROOSDOORK...",
        "...KROOSDOORK...",
        "....ROOSDOOR....",
        ".....ROSDOR.....",
        "......OSDO......",
        "....GGGSDGGG....",
        ".......KK.......",
        ".......KK.......",
        ".......GG.......",
        ".......KK......."
    };

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();
    private HuntLobbySnapshot snapshot;
    private LobbyLayout layout;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;

    public HuntLobbyScreen(Screen parent) {
        super(Component.literal("協力ハント ロビー"));
        this.parent = parent;
        this.snapshot = HuntLobbyClientState.get().current();
    }

    public void markServerClosed() {
        this.serverClosed = true;
    }

    public HuntLobbySnapshot currentSnapshot() {
        return snapshot == null ? HuntLobbySnapshot.EMPTY : snapshot;
    }

    public void onSnapshotUpdated(HuntLobbySnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        recomputeLayout();
    }

    public void clickBossForBot(String bossId) {
        if (bossId == null || bossId.isBlank()) {
            return;
        }
        playClick();
        HuntLobbyNetworking.sendAction("select:" + bossId);
    }

    public void clickActionForBot(String action) {
        if (action == null || action.isBlank()) {
            return;
        }
        playClick();
        HuntLobbyNetworking.sendAction(action);
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || snapshot == HuntLobbySnapshot.EMPTY) {
            snapshot = HuntLobbyClientState.get().current();
        }
        recomputeLayout();
    }

    private void recomputeLayout() {
        HuntLobbySnapshot snap = currentSnapshot();
        int bossCount = Math.max(1, snap.bosses().size());
        layout = HuntLobbyLayoutMath.compute(width, height, bossCount, snap.isAdmin());
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = HuntLobbyClientState.get().current();
            }
            if (layout == null
                    || layout.panel().isEmpty()
                    || layout.bossCards().size() != Math.max(1, snapshot.bosses().size())
                    || (snapshot.isAdmin() == layout.btnStop().isEmpty())) {
                recomputeLayout();
            }
            hitZones.clear();

            Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(
                    g, panel.x(), panel.y(), panel.width(), panel.height());

            renderHeader(g, mouseX, mouseY);
            List<Component> hoveredTooltip = new ArrayList<>();
            hoveredTooltip.addAll(renderStatusBar(g, mouseX, mouseY));
            renderBossCards(g, mouseX, mouseY);
            hoveredTooltip.addAll(renderDetailWell(g, mouseX, mouseY));
            renderActionButtons(g, mouseX, mouseY);

            super.extractRenderState(g, mouseX, mouseY, partialTick);
            if (!hoveredTooltip.isEmpty()) {
                g.setComponentTooltipForNextFrame(font, hoveredTooltip, mouseX, mouseY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("HuntLobbyScreen render failed", t);
            }
        }
    }

    private void renderHeader(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.width(), h.height(), HEADER_ACCENT_CRIMSON);

        int btnSize = Math.max(14, h.height() - 6);
        Rect closeR = new Rect(h.right() - btnSize - 4, h.y() + (h.height() - btnSize) / 2, btnSize, btnSize);
        drawAccentButton(
                g,
                closeR,
                "×",
                closeR.contains(mouseX, mouseY),
                true,
                BTN_CLOSE_BG,
                BTN_CLOSE_HOVER,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
        hitZones.add(new HitZone(closeR, this::onClose, true));

        boolean active = snapshot.active();
        String badgeText = active ? "戦闘中" : "待機中";
        int badgeW = Math.max(38, font.width(badgeText) + 12);
        int badgeH = Math.max(13, h.height() - 7);
        int badgeX = closeR.x() - badgeW - 5;
        int badgeY = h.y() + (h.height() - badgeH) / 2;
        int badgeBg = active ? BADGE_ACTIVE_BG : BADGE_IDLE_BG;
        int badgeOutline = active ? 0xFFFF6B6B : 0xFF6BD88C;
        g.fill(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH, badgeBg);
        g.outline(badgeX, badgeY, badgeW, badgeH, badgeOutline);
        int btx = badgeX + (badgeW - font.width(badgeText)) / 2;
        int bty = badgeY + Math.max(1, (badgeH - 8) / 2);
        g.text(font, badgeText, btx, bty, McUiPalette.DARK_TEXT_PRIMARY, true);

        // B-237 back-to-menu: panel top band, or header left of the close/badge group on short screens.
        Rect panel = layout.panel();
        int rightReserved = (btnSize + 4) + (badgeW + 5) + 4;
        BackToMenuButtonMath.Rect backRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width,
                        height,
                        panel.x(),
                        panel.y(),
                        panel.width(),
                        18,
                        h.x(),
                        h.y(),
                        h.width(),
                        h.height(),
                        rightReserved);
        boolean backInHeader = false;
        if (!backRect.isEmpty()) {
            boolean raidLocked = HubMenuReturnGuard.isRaidLocked();
            boolean hovered = backRect.contains(mouseX, mouseY);
            HubBackButtons.drawStoneBackButton(
                    g,
                    font,
                    backRect.x(),
                    backRect.y(),
                    backRect.width(),
                    backRect.height(),
                    hovered,
                    !raidLocked);
            hitZones.add(
                    new HitZone(
                            new Rect(
                                    backRect.x(),
                                    backRect.y(),
                                    backRect.width(),
                                    backRect.height()),
                            () ->
                                    HubBackButtons.triggerReturn(
                                            this, "hunt", () -> true, this::notifyServerCloseOnce),
                            true));
            if (hovered && raidLocked) {
                g.setComponentTooltipForNextFrame(
                        font,
                        List.of(Component.literal(HubMenuReturnGuard.lockReason(this))),
                        mouseX,
                        mouseY);
            }
            backInHeader = backRect.y() >= h.y() && backRect.y() < h.bottom();
        }

        int titleX = h.x() + 10;
        int titleMaxW = Math.max(32, badgeX - 6 - titleX);
        if (backInHeader) {
            titleMaxW = Math.max(24, Math.min(titleMaxW, backRect.x() - 6 - titleX));
        }
        String title = trimText(font, "協力ハント ロビー", titleMaxW);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        // 01 P2: drop-shadowed warm-white title on a slightly dark cushion band
        // so it stays readable against the wood-grain header (shadow alone
        // loses to the grain in the 01 screenshot).
        // V3.11: deepened cushion (0x80 -> 0x99) so the warm-white wood-header
        // title stays legible against the bright grain streaks.
        g.fill(titleX - 4, ty - 2, titleX + font.width(title) + 4, ty + 10, 0x99180F08);
        g.text(font, title, titleX, ty, HEADER_TITLE_COLOR, true);
    }

    private List<Component> renderStatusBar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect s = layout.statusBar();
        McGuiChrome.drawInsetWell(g, s.x(), s.y(), s.width(), s.height(), STATUS_WELL_BG);

        List<String> lines = snapshot.statusLines();
        if (lines.isEmpty()) {
            String fallback = snapshot.inArena() ? "闘技場に待機中 — ボスを選んで開始" : "ボスを選択して闘技場へ参加してください";
            if (s.contains(mouseX, mouseY)
                    && font.width(fallback) > Math.max(12, s.width() - 10)) {
                return List.of(Component.literal(fallback));
            }
            g.text(
                    font,
                    trimText(font, fallback, Math.max(12, s.width() - 10)),
                    s.x() + 5,
                    s.y() + Math.max(2, (s.height() - 9) / 2),
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return List.of();
        }

        // Organize into exactly two clean 1.0f lines: arena status + selected boss on line 1,
        // HP guideline + reward summary on line 2. Long English ids are stripped first so
        // nothing trails off the right edge mid-token.
        List<String> cleaned = new ArrayList<>();
        boolean shortened = false;
        for (String raw : lines) {
            String c = compactStatusLine(raw);
            if (raw != null && !c.equals(raw.trim())) {
                shortened = true;
            }
            if (!c.isEmpty()) {
                cleaned.add(c);
            }
        }
        if (cleaned.isEmpty()) {
            cleaned.add("ボスを選択してください");
        }
        String line1;
        String line2 = "";
        if (cleaned.size() == 1) {
            line1 = cleaned.get(0);
        } else if (cleaned.size() == 2) {
            line1 = cleaned.get(0);
            line2 = cleaned.get(1);
        } else {
            int hpIndex = -1;
            for (int i = 0; i < cleaned.size(); i++) {
                String c = cleaned.get(i);
                if (c.contains("HP") || c.contains("目安") || c.contains("報酬")) {
                    hpIndex = i;
                    break;
                }
            }
            if (hpIndex > 0) {
                List<String> head = new ArrayList<>(cleaned.subList(0, hpIndex));
                List<String> tail = new ArrayList<>(cleaned.subList(hpIndex, cleaned.size()));
                line1 = String.join(" / ", head);
                line2 = String.join(" / ", tail);
            } else {
                int split = Math.max(1, cleaned.size() - 2);
                line1 = String.join(" / ", cleaned.subList(0, split));
                line2 = String.join(" / ", cleaned.subList(split, cleaned.size()));
            }
        }

        int maxW = Math.max(16, s.width() - 10);
        g.enableScissor(s.x() + 2, s.y() + 1, s.right() - 2, s.bottom() - 1);
        try {
            if (line2.isEmpty() || s.height() < 22) {
                int ty = s.y() + Math.max(2, (s.height() - 9) / 2);
                drawText1f(g, line1, s.x() + 5, ty, maxW, McUiPalette.DARK_TEXT_PRIMARY, true);
            } else {
                int y1 = s.y() + (s.height() >= 26 ? 3 : 2);
                int y2 = y1 + 10;
                drawText1f(g, line1, s.x() + 5, y1, maxW, McUiPalette.DARK_TEXT_MUTED, true);
                drawText1f(g, line2, s.x() + 5, y2, maxW, McUiPalette.DARK_GOLD, true);
            }
        } finally {
            g.disableScissor();
        }

        boolean trimmed =
                font.width(line1) > maxW || (!line2.isEmpty() && font.width(line2) > maxW);
        if (s.contains(mouseX, mouseY) && (shortened || trimmed)) {
            List<Component> tip = new ArrayList<>();
            for (String raw : lines) {
                if (raw != null && !raw.isBlank()) {
                    tip.add(Component.literal(raw));
                }
            }
            return tip;
        }
        return List.of();
    }

    private void renderBossCards(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<BossEntry> bosses = snapshot.bosses();
        List<Rect> cardRects = layout.bossCards();
        BossEntry selectedBoss = snapshot.selectedBoss();
        String selectedId = selectedBoss == null ? "" : selectedBoss.id();

        int count = Math.min(bosses.size(), cardRects.size());
        for (int i = 0; i < count; i++) {
            BossEntry boss = bosses.get(i);
            Rect card = cardRects.get(i);
            boolean selected = !selectedId.isEmpty() && selectedId.equalsIgnoreCase(boss.id());
            boolean hovered = card.contains(mouseX, mouseY);
            boolean isAshvald = isAshvald(boss);

            int bg;
            if (isAshvald) {
                bg = selected
                        ? ASHVALD_CARD_BG_SELECTED
                        : (hovered ? ASHVALD_CARD_BG_HOVER : ASHVALD_CARD_BG);
            } else {
                bg = selected
                        ? CARD_WELL_BG_SELECTED
                        : (hovered ? CARD_WELL_BG_HOVER : CARD_WELL_BG);
            }
            McGuiChrome.drawInsetWell(g, card.x(), card.y(), card.width(), card.height(), bg);

            if (isAshvald) {
                int accent = selected ? 0xFFFF6A2B : ASHVALD_ACCENT_MOLTEN;
                g.fill(card.x() + 1, card.y() + 1, card.right() - 1, card.y() + 3, accent);
            } else if (selected) {
                g.fill(
                        card.x() + 1,
                        card.y() + 1,
                        card.right() - 1,
                        card.y() + 3,
                        McUiPalette.CREATIVE_TAB_GOLD);
            }

            if (selected) {
                int border = isAshvald ? 0xFFFF8A3D : McUiPalette.CREATIVE_TAB_GOLD;
                g.outline(card.x(), card.y(), card.width(), card.height(), border);
            } else if (hovered) {
                g.outline(card.x(), card.y(), card.width(), card.height(), McUiPalette.CARD_OUTLINE_HOVER);
            }

            g.enableScissor(card.x() + 1, card.y() + 1, card.right() - 1, card.bottom() - 1);
            try {
                int iconX = card.x() + 4;
                int iconY = card.y() + 5;
                if (isAshvald) {
                    drawAshvaldEmblem(g, iconX, iconY, 16);
                } else {
                    g.item(resolveIcon(boss.iconItemId()), iconX, iconY);
                }

                if (selected) {
                    String selLabel = "選択中";
                    int bw = Math.min(card.width() - 24, font.width(selLabel) + 6);
                    int bh = 11;
                    int bx = card.right() - bw - 3;
                    int by = card.y() + 6;
                    g.fill(bx, by, bx + bw, by + bh, isAshvald ? BADGE_ASHVALD_BG : BADGE_SELECTED_BG);
                    g.outline(bx, by, bw, bh, 0xFFFFE082);
                    drawCentered1f(
                            g, selLabel, bx, by, bw, bh, McUiPalette.DARK_TEXT_PRIMARY, true);
                } else {
                    String keyHint = "[" + (i + 1) + "]";
                    int kw = font.width(keyHint);
                    g.text(
                            font,
                            keyHint,
                            card.right() - kw - 4,
                            card.y() + 7,
                            McUiPalette.DARK_TEXT_MUTED,
                            true);
                }

                int textMaxW = Math.max(16, card.width() - 8);
                int nameY = card.y() + (card.height() < 58 ? 23 : 24);
                // Three 1.0f rows (name / difficulty / HP) spread evenly to the card bottom.
                int rowStep = Math.max(10, Math.min(17, (card.bottom() - 3 - nameY - 9) / 2));
                String shortName = compactBossName(boss.displayName(), textMaxW);
                int nameColor =
                        isAshvald
                                ? (selected ? 0xFFFFF5E4 : 0xFFFFC5A3)
                                : (selected ? McUiPalette.TAB_ACTIVE_LIGHT : McUiPalette.DARK_TEXT_PRIMARY);
                drawText1f(g, shortName, card.x() + 4, nameY, textMaxW, nameColor, true);

                int diffY = nameY + rowStep;
                int diffColor = ensureBrightOnDark(0xFF000000 | (boss.difficultyColorRgb() & 0x00FFFFFF));
                drawText1f(g, boss.difficulty(), card.x() + 4, diffY, textMaxW, diffColor, true);

                int hpY = diffY + rowStep;
                if (hpY + 9 <= card.bottom() - 2) {
                    String hpLabel = "HP " + formatHp(boss.soloHp());
                    int hpColor = boss.virtualHp() ? 0xFFFF9A66 : McUiPalette.DARK_GOLD;
                    drawText1f(g, hpLabel, card.x() + 4, hpY, textMaxW, hpColor, true);
                }
            } finally {
                g.disableScissor();
            }

            final String targetId = boss.id();
            hitZones.add(
                    new HitZone(
                            card,
                            () -> {
                                playClick();
                                HuntLobbyNetworking.sendAction("select:" + targetId);
                            },
                            true));
        }
    }

    private List<Component> renderDetailWell(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect d = layout.detailWell();
        McGuiChrome.drawInsetWell(g, d.x(), d.y(), d.width(), d.height(), DETAIL_WELL_BG);

        BossEntry boss = snapshot.selectedBoss();
        if (boss == null) {
            g.text(
                    font,
                    "ボス情報を読み込み中…",
                    d.x() + 8,
                    d.y() + Math.max(4, (d.height() - 8) / 2),
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return List.of();
        }

        boolean isAshvald = isAshvald(boss);
        if (isAshvald) {
            g.fill(d.x() + 1, d.y() + 1, d.x() + 3, d.bottom() - 1, ASHVALD_ACCENT_MOLTEN);
        } else {
            g.fill(d.x() + 1, d.y() + 1, d.x() + 3, d.bottom() - 1, McUiPalette.CREATIVE_TAB_GOLD);
        }

        List<Component> tooltip = List.of();
        g.enableScissor(d.x() + 3, d.y() + 2, d.right() - 2, d.bottom() - 2);
        try {
            boolean twoColumn = d.width() >= 250;
            if (twoColumn) {
                int leftW = Math.min(184, Math.max(130, (d.width() - 16) * 42 / 100));
                int leftX = d.x() + 6;
                int divX = leftX + leftW + 4;
                int rightX = divX + 6;
                int rightW = Math.max(40, d.right() - 5 - rightX);

                boolean rewards = renderDetailLeftColumn(
                        g, boss, leftX, d.y() + 4, leftW, d.height() - 8, isAshvald, mouseX, mouseY);

                g.fill(divX, d.y() + 5, divX + 1, d.bottom() - 5, 0xFF3E3B42);
                g.fill(divX + 1, d.y() + 5, divX + 2, d.bottom() - 5, 0xFF121114);

                tooltip = renderDetailRightColumn(
                        g, boss, rightX, d.y() + 4, rightW, d.height() - 8, mouseX, mouseY);
                if (rewards) tooltip = rewardTooltip();
            } else {
                int innerW = Math.max(40, d.width() - 12);
                int topH = Math.max(28, d.height() / 2);
                boolean rewards = renderDetailLeftColumn(
                        g, boss, d.x() + 6, d.y() + 3, innerW, topH, isAshvald, mouseX, mouseY);
                tooltip =
                        renderDetailRightColumn(
                                g,
                                boss,
                                d.x() + 6,
                                d.y() + 3 + topH,
                                innerW,
                                Math.max(16, d.height() - topH - 6),
                                mouseX,
                                mouseY);
                if (rewards) tooltip = rewardTooltip();
            }
        } finally {
            g.disableScissor();
        }
        return tooltip;
    }

    private static List<Component> rewardTooltip() {
        return List.of(
                Component.literal("討伐報酬: ボススキル枠＋ふぐコイン"),
                Component.literal("お宝コマバトル"),
                Component.literal("限定装備・ガチャチケット・狩人の証"));
    }

    private boolean renderDetailLeftColumn(
            GuiGraphicsExtractor g,
            BossEntry boss,
            int x,
            int y,
            int w,
            int h,
            boolean isAshvald, int mouseX, int mouseY) {
        int slotSize = 20;
        if (isAshvald) {
            drawAshvaldEmblem(g, x, y, slotSize);
        } else {
            McGuiChrome.drawInsetWell(g, x, y, slotSize, slotSize, 0xFF2D2B30);
            g.item(resolveIcon(boss.iconItemId()), x + 2, y + 2);
        }

        int tx = x + slotSize + 5;
        int tw = Math.max(20, w - slotSize - 5);
        int nameColor = isAshvald ? 0xFFFFB28A : McUiPalette.WOOD_HEADER_TEXT;
        drawText1f(g, boss.displayName(), tx, y + 1, tw, nameColor, true);

        int diffColor = ensureBrightOnDark(0xFF000000 | (boss.difficultyColorRgb() & 0x00FFFFFF));
        drawText1f(g, boss.difficulty(), tx, y + 11, tw, diffColor, true);

        int cy = y + slotSize + 4;
        int bottom = y + h;
        int lineCount = isAshvald ? 5 : 4;
        int step = detailRowStep(Math.max(0, bottom - cy), lineCount);

        if (cy + 9 <= bottom) {
            drawText1f(
                    g, "推奨: " + boss.recommendedPlayers(), x, cy, w, McUiPalette.DARK_TEXT_PRIMARY, true);
            cy += step;
        }
        if (cy + 9 <= bottom) {
            String hpText = "HP: ソロ " + formatHp(boss.soloHp()) + "・4人 " + formatHp(boss.partyHp());
            drawText1f(
                    g, hpText, x, cy, w, boss.virtualHp() ? 0xFFFF9A66 : McUiPalette.DARK_GOLD, true);
            cy += step;
        }
        int rewardTop = cy;
        if (cy + 9 <= bottom) {
            drawText1f(g, "確定: ボススキル枠＋コイン", x, cy, w, 0xFFD8B870, true);
            cy += step;
        }
        if (cy + 9 <= bottom) {
            drawText1f(g, "お宝コマバトル: 限定装備など", x, cy, w, McUiPalette.DARK_GOLD, true);
            cy += step;
        }
        if (isAshvald && cy + 9 <= bottom) {
            drawText1f(g, "残りHP 55%で大剣が発火", x, cy, w, 0xFFFF9A66, true);
        }
        return new Rect(x, rewardTop, w, Math.max(0, Math.min(cy, bottom) - rewardTop)).contains(mouseX, mouseY);
    }

    private List<Component> renderDetailRightColumn(
            GuiGraphicsExtractor g, BossEntry boss, int x, int y, int w, int h, int mouseX, int mouseY) {
        g.text(font, "【技ガイド】", x, y, McUiPalette.DARK_GOLD, true);

        List<String> lore = boss.moveLoreLines();
        if (lore.isEmpty()) {
            g.text(font, "技データなし", x, y + 12, McUiPalette.DARK_TEXT_MUTED, true);
            return List.of();
        }

        int listTop = y + 11;
        int availH = Math.max(12, h - 11);
        int rowStep = detailRowStep(availH, lore.size());
        int cy = listTop;
        List<Component> tooltip = List.of();
        for (String line : lore) {
            if (cy + 9 > y + h) {
                break;
            }
            int color =
                    line.contains("溶鉄覚醒") || line.contains("第2形態") || line.contains("40%")
                            ? 0xFFFFC599
                            : McUiPalette.DARK_TEXT_PRIMARY;
            // Keep the original line verbatim when it fits; otherwise show the natural
            // short form (never shrunken text) and offer the full line on hover.
            String shown = "ashvald".equals(boss.id()) || font.width(line) > w
                    ? HuntLobbyLayoutMath.compactGuideLine(line) : line;
            drawText1f(g, shown, x, cy, w, color, true);
            if (tooltip.isEmpty()
                    && !shown.equals(line)
                    && new Rect(x, cy, w, Math.max(10, rowStep)).contains(mouseX, mouseY)) {
                tooltip = List.of(Component.literal(line));
            }
            cy += rowStep;
        }
        return tooltip;
    }

    private void renderActionButtons(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        BossEntry selected = snapshot.selectedBoss();
        boolean ashvaldSelected = selected != null && isAshvald(selected);

        addActionButton(
                g,
                layout.btnBack(),
                "戻る",
                "menu",
                mouseX,
                mouseY,
                BTN_STONE_BG,
                BTN_STONE_HOVER,
                McUiPalette.TEXT_PRIMARY,
                false);
        addActionButton(
                g,
                layout.btnJoin(),
                "闘技場へ",
                "join",
                mouseX,
                mouseY,
                BTN_JOIN_BG,
                BTN_JOIN_HOVER,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
        addActionButton(
                g,
                layout.btnStart(),
                "ボス戦開始",
                "start",
                mouseX,
                mouseY,
                ashvaldSelected ? BTN_START_ASHVALD_BG : BTN_START_BG,
                ashvaldSelected ? BTN_START_ASHVALD_HOVER : BTN_START_HOVER,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
        addActionButton(
                g,
                layout.btnVote(),
                "開始投票",
                "vote",
                mouseX,
                mouseY,
                BTN_VOTE_BG,
                BTN_VOTE_HOVER,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
        addActionButton(
                g,
                layout.btnLeave(),
                "退出",
                "leave",
                mouseX,
                mouseY,
                BTN_STONE_BG,
                BTN_STONE_HOVER,
                McUiPalette.TEXT_PRIMARY,
                false);

        if (snapshot.isAdmin() && !layout.btnStop().isEmpty()) {
            addActionButton(
                    g,
                    layout.btnStop(),
                    "強制終了",
                    "stop",
                    mouseX,
                    mouseY,
                    BTN_STOP_BG,
                    BTN_STOP_HOVER,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        }
    }

    private void addActionButton(
            GuiGraphicsExtractor g,
            Rect rect,
            String label,
            String action,
            int mouseX,
            int mouseY,
            int bgArgb,
            int hoverArgb,
            int textArgb,
            boolean shadow) {
        if (rect == null || rect.isEmpty()) {
            return;
        }
        boolean hovered = rect.contains(mouseX, mouseY);
        drawAccentButton(g, rect, label, hovered, true, bgArgb, hoverArgb, textArgb, shadow);
        hitZones.add(
                new HitZone(
                        rect,
                        () -> {
                            playClick();
                            HuntLobbyNetworking.sendAction(action);
                        },
                        true));
    }

    private void drawAccentButton(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            boolean hovered,
            boolean enabled,
            int bgArgb,
            int hoverArgb,
            int textArgb,
            boolean shadow) {
        if (r.isEmpty()) {
            return;
        }
        int bg = !enabled ? McUiPalette.DISABLED_BTN_BG : (hovered ? hoverArgb : bgArgb);
        int outline =
                hovered && enabled
                        ? McUiPalette.CARD_OUTLINE_HOVER
                        : McUiPalette.PANEL_OUTLINE;
        g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.bottom() - 1, bg);
        if (r.width() >= 4 && r.height() >= 4) {
            g.fill(r.x() + 1, r.y() + 1, r.right() - 2, r.y() + 2, 0x48FFFFFF);
            g.fill(r.x() + 1, r.y() + 2, r.x() + 2, r.bottom() - 2, 0x38FFFFFF);
            g.fill(r.x() + 2, r.bottom() - 2, r.right() - 1, r.bottom() - 1, 0x55000000);
            g.fill(r.right() - 2, r.y() + 2, r.right() - 1, r.bottom() - 2, 0x45000000);
        }
        g.outline(r.x(), r.y(), r.width(), r.height(), outline);
        drawCentered1f(
                g,
                label,
                r.x(),
                r.y(),
                r.width(),
                r.height(),
                enabled ? textArgb : McUiPalette.DISABLED_BTN_TEXT,
                shadow);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 0) {
            for (int i = hitZones.size() - 1; i >= 0; i--) {
                HitZone hz = hitZones.get(i);
                if (hz.enabled() && hz.rect().contains(event.x(), event.y())) {
                    hz.action().run();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            playClick();
            HuntLobbyNetworking.sendAction("start");
            return true;
        }
        int bossIdx = -1;
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_5) {
            bossIdx = key - GLFW.GLFW_KEY_1;
        } else if (key >= GLFW.GLFW_KEY_KP_1 && key <= GLFW.GLFW_KEY_KP_5) {
            bossIdx = key - GLFW.GLFW_KEY_KP_1;
        }
        if (bossIdx >= 0 && bossIdx < snapshot.bosses().size()) {
            BossEntry boss = snapshot.bosses().get(bossIdx);
            playClick();
            HuntLobbyNetworking.sendAction("select:" + boss.id());
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        notifyServerCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        notifyServerCloseOnce();
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            HuntLobbyNetworking.sendAction("close");
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // All lobby text is drawn at integer 1.0f scale; overflow is trimmed with an ellipsis.
    private void drawText1f(
            GuiGraphicsExtractor g, String text, int x, int y, int maxWidth, int colorArgb, boolean shadow) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return;
        }
        g.text(font, trimText(font, text, maxWidth), x, y, colorArgb, shadow);
    }

    private void drawCentered1f(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int w,
            int h,
            int colorArgb,
            boolean shadow) {
        if (text == null || text.isEmpty() || w <= 4 || h <= 4) {
            return;
        }
        String shown = trimText(font, text, Math.max(6, w - 4));
        int tx = x + Math.max(1, (w - font.width(shown)) / 2);
        int ty = y + Math.max(1, (h - 9) / 2);
        g.text(font, shown, tx, ty, colorArgb, shadow);
    }

    private static int detailRowStep(int availH, int lines) {
        if (lines <= 0) {
            return 11;
        }
        return Math.max(10, Math.min(13, availH / lines));
    }

    // Display compaction lives in HuntLobbyLayoutMath (pure Java, unit-tested there);
    // raw status lines stay untouched on the wire and in the hover tooltip.
    private static String compactStatusLine(String raw) {
        return HuntLobbyLayoutMath.compactStatusLine(raw);
    }

    // Ashvald gothic emblem: dark-crimson well + antique-gold rim, black-iron crown spires,
    // molten core diamond and the vertical greatsword silhouette, all as 1px g.fill cells
    // mapped onto the requested size (16 in cards, 20 in the detail well).
    private static void drawAshvaldEmblem(GuiGraphicsExtractor g, int x, int y, int size) {
        if (size <= 0) {
            return;
        }
        g.fill(x, y, x + size, y + size, EMBLEM_BG);
        g.outline(x, y, size, size, EMBLEM_GOLD);
        int cells = ASHVALD_EMBLEM.length;
        for (int row = 0; row < ASHVALD_EMBLEM.length; row++) {
            String line = ASHVALD_EMBLEM[row];
            int cellY0 = y + row * size / cells;
            int cellY1 = y + (row + 1) * size / cells;
            if (cellY1 <= cellY0) {
                cellY1 = cellY0 + 1;
            }
            for (int col = 0; col < line.length(); col++) {
                int color = emblemColor(line.charAt(col));
                if (color == 0) {
                    continue;
                }
                int cellX0 = x + col * size / cells;
                int cellX1 = x + (col + 1) * size / cells;
                if (cellX1 <= cellX0) {
                    cellX1 = cellX0 + 1;
                }
                g.fill(cellX0, cellY0, cellX1, cellY1, color);
            }
        }
    }

    private static int emblemColor(char c) {
        return switch (c) {
            case 'G' -> EMBLEM_GOLD;
            case 'K' -> EMBLEM_IRON;
            case 'R' -> EMBLEM_CORE_DARK;
            case 'O' -> EMBLEM_CORE;
            case 'S' -> EMBLEM_BLADE;
            case 'D' -> EMBLEM_BLADE_DARK;
            default -> 0;
        };
    }

    private String compactBossName(String displayName, int maxWidth) {
        if (displayName == null || displayName.isEmpty()) {
            return "";
        }
        if (font.width(displayName) <= maxWidth) {
            return displayName;
        }
        int dot = displayName.indexOf('・');
        if (dot >= 0 && dot + 1 < displayName.length()) {
            return displayName.substring(dot + 1);
        }
        return displayName;
    }

    private static ItemStack resolveIcon(String itemId) {
        if (itemId != null && !itemId.isBlank()) {
            Identifier parsed = Identifier.tryParse(itemId.trim().toLowerCase(Locale.ROOT));
            if (parsed != null) {
                Item item = BuiltInRegistries.ITEM.getOptional(parsed).orElse(null);
                if (item != null && item != Items.AIR) {
                    return new ItemStack(item);
                }
            }
        }
        return new ItemStack(Items.NETHERITE_SWORD);
    }

    private static boolean isAshvald(BossEntry boss) {
        return boss != null && "ashvald".equalsIgnoreCase(boss.id());
    }

    private static String formatHp(long hp) {
        return String.format(Locale.US, "%,d", Math.max(0L, hp));
    }

    private static int ensureBrightOnDark(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int luma = (r * 3 + g * 6 + b) / 10;
        if (luma >= 105) {
            return argb;
        }
        r = Math.min(255, r + 42);
        g = Math.min(255, g + 34);
        b = Math.min(255, b + 28);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static String trimText(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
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

    private void playClick() {
        if (minecraft == null || minecraft.getSoundManager() == null) {
            return;
        }
        Identifier id = Identifier.tryParse("minecraft:ui.button.click");
        if (id == null) {
            return;
        }
        SoundEvent ev = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
        if (ev != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(ev, 1.15f, 0.55f));
        }
    }
}
