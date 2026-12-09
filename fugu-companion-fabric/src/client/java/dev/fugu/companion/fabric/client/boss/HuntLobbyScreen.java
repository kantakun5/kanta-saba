package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.HuntLobbyClientState;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath.LobbyLayout;
import dev.fugu.companion.client.boss.HuntLobbyLayoutMath.Rect;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import dev.fugu.companion.client.boss.HuntLobbySnapshot.BossEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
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
    private static final int BADGE_SELECTED_BG = 0xFFC4881C;
    private static final int BADGE_ASHVALD_BG = 0xFFB8321E;

    private static final int BTN_STONE_BG = 0xFF9E9E9E;
    private static final int BTN_STONE_HOVER = 0xFFB5B2A8;
    private static final int BTN_START_BG = 0xFF2E7D47;
    private static final int BTN_START_HOVER = 0xFF3A9858;
    private static final int BTN_START_ASHVALD_BG = 0xFF9A232B;
    private static final int BTN_START_ASHVALD_HOVER = 0xFFB82D37;
    private static final int BTN_JOIN_BG = 0xFF335B85;
    private static final int BTN_JOIN_HOVER = 0xFF4272A3;
    private static final int BTN_VOTE_BG = 0xFF8C6322;
    private static final int BTN_VOTE_HOVER = 0xFFA8782B;
    private static final int BTN_STOP_BG = 0xFF8C1D24;
    private static final int BTN_STOP_HOVER = 0xFFA82730;
    private static final int BTN_CLOSE_BG = 0xFF7B2626;
    private static final int BTN_CLOSE_HOVER = 0xFF9C3232;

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
            renderStatusBar(g);
            renderBossCards(g, mouseX, mouseY);
            renderDetailWell(g);
            renderActionButtons(g, mouseX, mouseY);

            super.extractRenderState(g, mouseX, mouseY, partialTick);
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

        int titleX = h.x() + 10;
        int titleMaxW = Math.max(32, badgeX - 6 - titleX);
        String title = trimText(font, "協力ハント ロビー", titleMaxW);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, title, titleX, ty, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderStatusBar(GuiGraphicsExtractor g) {
        Rect s = layout.statusBar();
        McGuiChrome.drawInsetWell(g, s.x(), s.y(), s.width(), s.height(), STATUS_WELL_BG);

        List<String> lines = snapshot.statusLines();
        if (lines.isEmpty()) {
            String fallback = snapshot.inArena() ? "闘技場に待機中 — ボスを選んで開始" : "ボスを選択して闘技場へ参加してください";
            g.text(
                    font,
                    trimText(font, fallback, Math.max(12, s.width() - 10)),
                    s.x() + 5,
                    s.y() + Math.max(2, (s.height() - 8) / 2),
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return;
        }

        String line1;
        String line2 = "";
        if (lines.size() == 1) {
            line1 = lines.get(0);
        } else if (lines.size() == 2) {
            line1 = lines.get(0);
            line2 = lines.get(1);
        } else {
            int split = Math.max(1, lines.size() - 2);
            line1 = String.join(" / ", lines.subList(0, split));
            line2 = String.join(" / ", lines.subList(split, lines.size()));
        }

        int maxW = Math.max(16, s.width() - 10);
        g.enableScissor(s.x() + 2, s.y() + 1, s.right() - 2, s.bottom() - 1);
        try {
            if (line2.isEmpty() || s.height() < 20) {
                int ty = s.y() + Math.max(2, (s.height() - 8) / 2);
                drawScaledOrTrimmed(
                        g, line1, s.x() + 5, ty, maxW, 0.80f, McUiPalette.DARK_TEXT_PRIMARY, true);
            } else {
                int y1 = s.y() + 3;
                int y2 = s.y() + Math.min(s.height() - 10, 13);
                drawScaledOrTrimmed(
                        g, line1, s.x() + 5, y1, maxW, 0.80f, McUiPalette.DARK_TEXT_MUTED, true);
                drawScaledOrTrimmed(
                        g, line2, s.x() + 5, y2, maxW, 0.80f, McUiPalette.DARK_GOLD, true);
            }
        } finally {
            g.disableScissor();
        }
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
                ItemStack icon = resolveIcon(boss.iconItemId());
                int iconX = card.x() + 4;
                int iconY = card.y() + 5;
                g.item(icon, iconX, iconY);

                if (selected) {
                    String selLabel = "選択中";
                    int bw = Math.min(card.width() - 24, font.width(selLabel) + 6);
                    int bh = 11;
                    int bx = card.right() - bw - 3;
                    int by = card.y() + 6;
                    g.fill(bx, by, bx + bw, by + bh, isAshvald ? BADGE_ASHVALD_BG : BADGE_SELECTED_BG);
                    g.outline(bx, by, bw, bh, 0xFFFFE082);
                    drawCenteredScaled(
                            g, selLabel, bx, by, bw, bh, 0.78f, McUiPalette.DARK_TEXT_PRIMARY, true);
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
                int nameY = card.y() + 24;
                String shortName = compactBossName(boss.displayName(), textMaxW);
                int nameColor =
                        isAshvald
                                ? 0xFFFFB28A
                                : (selected ? McUiPalette.TAB_ACTIVE_LIGHT : McUiPalette.DARK_TEXT_PRIMARY);
                drawScaledOrTrimmed(g, shortName, card.x() + 4, nameY, textMaxW, 0.78f, nameColor, true);

                int diffY = card.y() + 35;
                int diffColor = ensureBrightOnDark(0xFF000000 | (boss.difficultyColorRgb() & 0x00FFFFFF));
                drawScaledOrTrimmed(
                        g, boss.difficulty(), card.x() + 4, diffY, textMaxW, 0.78f, diffColor, true);

                int hpY = card.bottom() - 11;
                if (hpY >= diffY + 9) {
                    String hpLabel = "HP " + formatHp(boss.soloHp());
                    int hpColor = boss.virtualHp() ? 0xFFFF9A66 : McUiPalette.DARK_GOLD;
                    drawScaledOrTrimmed(g, hpLabel, card.x() + 4, hpY, textMaxW, 0.80f, hpColor, true);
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

    private void renderDetailWell(GuiGraphicsExtractor g) {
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
            return;
        }

        boolean isAshvald = isAshvald(boss);
        if (isAshvald) {
            g.fill(d.x() + 1, d.y() + 1, d.x() + 3, d.bottom() - 1, ASHVALD_ACCENT_MOLTEN);
        } else {
            g.fill(d.x() + 1, d.y() + 1, d.x() + 3, d.bottom() - 1, McUiPalette.CREATIVE_TAB_GOLD);
        }

        g.enableScissor(d.x() + 3, d.y() + 2, d.right() - 2, d.bottom() - 2);
        try {
            boolean twoColumn = d.width() >= 250;
            if (twoColumn) {
                int leftW = Math.min(168, Math.max(122, (d.width() - 16) * 41 / 100));
                int leftX = d.x() + 6;
                int divX = leftX + leftW + 4;
                int rightX = divX + 6;
                int rightW = Math.max(40, d.right() - 5 - rightX);

                renderDetailLeftColumn(g, boss, leftX, d.y() + 4, leftW, d.height() - 8, isAshvald);

                g.fill(divX, d.y() + 5, divX + 1, d.bottom() - 5, 0xFF3E3B42);
                g.fill(divX + 1, d.y() + 5, divX + 2, d.bottom() - 5, 0xFF121114);

                renderDetailRightColumn(g, boss, rightX, d.y() + 4, rightW, d.height() - 8);
            } else {
                int innerW = Math.max(40, d.width() - 12);
                int topH = Math.max(28, d.height() / 2);
                renderDetailLeftColumn(g, boss, d.x() + 6, d.y() + 3, innerW, topH, isAshvald);
                renderDetailRightColumn(
                        g, boss, d.x() + 6, d.y() + 3 + topH, innerW, Math.max(16, d.height() - topH - 6));
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderDetailLeftColumn(
            GuiGraphicsExtractor g,
            BossEntry boss,
            int x,
            int y,
            int w,
            int h,
            boolean isAshvald) {
        int slotSize = 20;
        McGuiChrome.drawInsetWell(
                g, x, y, slotSize, slotSize, isAshvald ? 0xFF3B1A1E : 0xFF2D2B30);
        g.item(resolveIcon(boss.iconItemId()), x + 2, y + 2);

        int tx = x + slotSize + 5;
        int tw = Math.max(20, w - slotSize - 5);
        int nameColor = isAshvald ? 0xFFFFB28A : McUiPalette.WOOD_HEADER_TEXT;
        drawScaledOrTrimmed(g, boss.displayName(), tx, y + 1, tw, 0.76f, nameColor, true);

        int diffColor = ensureBrightOnDark(0xFF000000 | (boss.difficultyColorRgb() & 0x00FFFFFF));
        drawScaledOrTrimmed(g, boss.difficulty(), tx, y + 11, tw, 0.78f, diffColor, true);

        int cy = y + slotSize + 4;
        int bottom = y + h;
        int step = h >= 76 ? 11 : 10;

        if (cy + 8 <= bottom) {
            drawScaledOrTrimmed(
                    g,
                    "推奨: " + boss.recommendedPlayers(),
                    x,
                    cy,
                    w,
                    0.78f,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
            cy += step;
        }
        if (cy + 8 <= bottom) {
            String hpText =
                    boss.virtualHp()
                            ? "仮想HP: ソロ " + formatHp(boss.soloHp()) + " / 4人 " + formatHp(boss.partyHp())
                            : "HP: ソロ " + formatHp(boss.soloHp()) + " / 4人 " + formatHp(boss.partyHp());
            drawScaledOrTrimmed(
                    g,
                    hpText,
                    x,
                    cy,
                    w,
                    0.74f,
                    boss.virtualHp() ? 0xFFFF9A66 : McUiPalette.DARK_GOLD,
                    true);
            cy += step;
        }
        if (cy + 8 <= bottom) {
            drawScaledOrTrimmed(
                    g,
                    "確定: BOSSスキル枠＋コイン",
                    x,
                    cy,
                    w,
                    0.74f,
                    McUiPalette.DARK_GREEN,
                    true);
            cy += step;
        }
        if (cy + 8 <= bottom) {
            drawScaledOrTrimmed(
                    g,
                    "報酬演出: 60fps お宝コマバトル",
                    x,
                    cy,
                    w,
                    0.74f,
                    McUiPalette.DARK_AQUA,
                    true);
        }
    }

    private void renderDetailRightColumn(
            GuiGraphicsExtractor g, BossEntry boss, int x, int y, int w, int h) {
        g.text(font, "【技ガイド】", x, y, McUiPalette.DARK_GOLD, true);

        List<String> lore = boss.moveLoreLines();
        if (lore.isEmpty()) {
            g.text(font, "技データなし", x, y + 12, McUiPalette.DARK_TEXT_MUTED, true);
            return;
        }

        int listTop = y + 11;
        int availH = Math.max(12, h - 11);
        int rowStep = Math.max(9, Math.min(14, availH / Math.max(1, lore.size())));
        int cy = listTop;
        for (String line : lore) {
            if (cy + 7 > y + h) {
                break;
            }
            int color =
                    line.contains("溶鉄覚醒") || line.contains("第2形態") || line.contains("40%")
                            ? 0xFFFFC599
                            : McUiPalette.DARK_TEXT_PRIMARY;
            drawScaledOrTrimmed(g, line, x, cy, w, 0.70f, color, true);
            cy += rowStep;
        }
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
        drawCenteredScaled(
                g,
                label,
                r.x(),
                r.y(),
                r.width(),
                r.height(),
                0.78f,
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
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            HuntLobbyNetworking.sendAction("close");
        }
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void drawScaledOrTrimmed(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int maxWidth,
            float minScale,
            int colorArgb,
            boolean shadow) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return;
        }
        int tw = font.width(text);
        if (tw <= maxWidth) {
            g.text(font, text, x, y, colorArgb, shadow);
            return;
        }
        float scale = Math.max(minScale, (float) maxWidth / (float) tw);
        String shown =
                tw * scale <= maxWidth
                        ? text
                        : trimText(font, text, Math.max(8, (int) Math.floor(maxWidth / scale)));
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y + (1.0f - scale) * 4.0f);
            pose.scale(scale, scale);
            g.text(font, shown, 0, 0, colorArgb, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    private void drawCenteredScaled(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int w,
            int h,
            float minScale,
            int colorArgb,
            boolean shadow) {
        if (text == null || text.isEmpty() || w <= 4 || h <= 4) {
            return;
        }
        int maxW = w - 4;
        int tw = font.width(text);
        if (tw <= maxW) {
            int tx = x + (w - tw) / 2;
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, text, tx, ty, colorArgb, shadow);
            return;
        }
        float scale = Math.max(minScale, (float) maxW / (float) tw);
        String shown =
                tw * scale <= maxW
                        ? text
                        : trimText(font, text, Math.max(6, (int) Math.floor(maxW / scale)));
        float scaledW = font.width(shown) * scale;
        float scaledH = 8.0f * scale;
        float tx = x + Math.max(1.0f, (w - scaledW) * 0.5f);
        float ty = y + Math.max(1.0f, (h - scaledH) * 0.5f);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(tx, ty);
            pose.scale(scale, scale);
            g.text(font, shown, 0, 0, colorArgb, shadow);
        } finally {
            pose.popMatrix();
        }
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
