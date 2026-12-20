package dev.fugu.companion.fabric.client.koma;

import dev.fugu.companion.client.koma.KomaClientState;
import dev.fugu.companion.client.koma.KomaLayoutMath;
import dev.fugu.companion.client.koma.KomaLayoutMath.Layout;
import dev.fugu.companion.client.koma.KomaLayoutMath.Rect;
import dev.fugu.companion.client.koma.KomaLayoutMath.SelectionCardLayout;
import dev.fugu.companion.client.koma.KomaPhysicsEngine;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.FrameState;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.Particle;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.Shockwave;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.SoundCue;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.TopPose;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.TrailPoint;
import dev.fugu.companion.client.koma.KomaSnapshot;
import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import dev.fugu.companion.client.koma.KomaSnapshot.EntryView;
import dev.fugu.companion.client.koma.KomaSnapshot.OutcomeRow;
import dev.fugu.companion.client.koma.KomaSnapshot.ParticipantView;
import dev.fugu.companion.client.koma.KomaSnapshot.ResultView;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Vanilla stone & spruce companion UI for Koma Loot Battle ({@code B-176}).
 */
public final class FuguKomaBattleScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int TIER_GRAND_COLOR = 0xFFC59A3D;
    private static final int TIER_MEDIUM_COLOR = 0xFF7B3FA0;
    private static final int TIER_SMALL_COLOR = 0xFF3B8AC4;
    private static final int TIER_CONFIRMED_COLOR = 0xFF47A036;
    private static final int TIER_DARK_PILL_GRAND = 0xFFFFD54F;
    private static final int TIER_DARK_PILL_MEDIUM = 0xFFDF9BFF;
    private static final int TIER_DARK_PILL_SMALL = 0xFF7CE8FF;
    private static final int TIER_DARK_PILL_CONFIRMED = 0xFF7CFFB2;
    private static final int TIER_STONE_GRAND = 0xFF7A4800;
    private static final int TIER_STONE_MEDIUM = 0xFF5E1F8A;
    private static final int TIER_STONE_SMALL = 0xFF104E7A;
    private static final int TIER_STONE_CONFIRMED = 0xFF135E2A;
    private static final int WOOD_RIM_OUTER = 0xFF3B2616;
    private static final int WOOD_RIM_INNER = 0xFF5D3E24;
    private static final int[] BOWL_RING_COLORS = {
        0xFF7F776A, 0xFF9B9283, 0xFFB4AA99, 0xFFC8BEAD
    };
    private static final int CENTER_CLASH_GOLD = 0xFFC59A3D;

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();
    private KomaSnapshot snapshot;
    private Layout layout;
    private int currentPage;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;

    private String cachedEncId = "";
    private String cachedEntryId = "";
    private long cachedSeed = Long.MIN_VALUE;
    private KomaPhysicsEngine cachedEngine;
    private float prevElapsedSec = -1.0f;

    private Rect headerClassicRect = new Rect(0, 0, 0, 0);
    private Rect headerCloseRect = new Rect(0, 0, 0, 0);

    public FuguKomaBattleScreen(Screen parent) {
        super(Component.literal("コマ決戦"));
        this.parent = parent;
        this.snapshot = KomaClientState.get().snapshot();
    }

    public void markServerClosed() {
        this.serverClosed = true;
    }

    public void onSnapshotUpdated(KomaSnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        int totalPages = totalSelectionPages(orderedEntries(updated).size());
        if (currentPage >= totalPages) {
            currentPage = Math.max(0, totalPages - 1);
        }
        if (!"ANIMATING_BATTLE".equalsIgnoreCase(updated.phase())) {
            prevElapsedSec = -1.0f;
        }
    }

    public KomaSnapshot currentSnapshot() {
        return snapshot == null ? KomaSnapshot.EMPTY : snapshot;
    }

    public static boolean isBackToMenuAllowed(KomaSnapshot snap) {
        return snap == null || !"ANIMATING_BATTLE".equalsIgnoreCase(snap.phase());
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return isBackToMenuAllowed(currentSnapshot());
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : "コマ決戦の抽選演出中はメニューへ戻れません";
    }

    public int entryCardCount() {
        KomaSnapshot snap = currentSnapshot();
        List<EntryView> pageEntries = pageEntries(orderedEntries(snap));
        return pageEntries.size();
    }

    public Rect entryCardRect(int index) {
        ensureLayout();
        List<EntryView> pageEntries = pageEntries(orderedEntries(currentSnapshot()));
        List<SelectionCardLayout> cards = layout.selectionCards(pageEntries.size());
        if (index < 0 || index >= cards.size()) {
            return null;
        }
        return cards.get(index).cardRect();
    }

    public boolean clickEntryByIndex(int index) {
        KomaSnapshot snap = currentSnapshot();
        if (!isSelectionPhase(snap.phase()) || snap.viewerConfirmed()) {
            return false;
        }
        List<EntryView> pageEntries = pageEntries(orderedEntries(snap));
        if (index < 0 || index >= pageEntries.size()) {
            return false;
        }
        EntryView entry = pageEntries.get(index);
        if (entry.hasWinner()) {
            return false;
        }
        playUiSound("minecraft:ui.button.click", 0.55f, 1.2f);
        return KomaNetworking.select(snap.encounterId(), entry.id());
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = KomaClientState.get().snapshot();
        }
        layout = KomaLayoutMath.compute(width, height);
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
                snapshot = KomaClientState.get().snapshot();
            }
            ensureLayout();
            hitZones.clear();

            Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(
                    g, panel.x(), panel.y(), panel.width(), panel.height());

            String phase = snapshot.phase().toUpperCase(Locale.ROOT);
            FrameState battleFrame = null;
            if ("ANIMATING_BATTLE".equals(phase) && snapshot.hasActiveBattle()) {
                battleFrame = sampleBattleFrame();
            }

            renderHeader(g, mouseX, mouseY, battleFrame);

            List<Component> tooltipLines = null;
            Rect hoveredCardRect = null;
            if (battleFrame != null) {
                renderBattlePhase(g, battleFrame);
            } else if ("RESULT".equals(phase) && snapshot.hasResult()) {
                renderResultPhase(g);
            } else {
                SelectionRenderResult sel = renderSelectionPhase(g, mouseX, mouseY);
                tooltipLines = sel.tooltipLines();
                hoveredCardRect = sel.hoveredCardRect();
            }

            renderFooter(g, mouseX, mouseY, battleFrame);
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            if (tooltipLines != null && !tooltipLines.isEmpty()) {
                drawClampedTooltip(g, tooltipLines, hoveredCardRect, mouseX, mouseY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguKomaBattleScreen render failed", t);
            }
        }
    }

    private record SelectionRenderResult(List<Component> tooltipLines, Rect hoveredCardRect) {}

    private void renderHeader(
            GuiGraphicsExtractor g, int mouseX, int mouseY, FrameState battleFrame) {
        Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.width(), h.height(), McUiPalette.TAB_ACTIVE_GOLD);

        int btnH = Math.min(16, h.height() - 4);
        int btnY = h.y() + (h.height() - btnH) / 2;
        int cursor = h.right() - 4;

        int closeW = 16;
        headerCloseRect = new Rect(cursor - closeW, btnY, closeW, btnH);
        drawWoodButton(g, headerCloseRect, "✕", mouseX, mouseY, true, 0xFFB84A4A, this::onClose);
        cursor = headerCloseRect.x() - 3;

        int classicW = Math.max(38, font.width("旧GUI") + 10);
        headerClassicRect = new Rect(cursor - classicW, btnY, classicW, btnH);
        drawWoodButton(
                g,
                headerClassicRect,
                "旧GUI",
                mouseX,
                mouseY,
                !snapshot.encounterId().isEmpty(),
                0xFF6B5A48,
                () -> {
                    playUiSound("minecraft:ui.button.click", 0.55f, 1.0f);
                    KomaNetworking.classic(snapshot.encounterId());
                });
        cursor = headerClassicRect.x() - 4;

        if (snapshot.remainingSeconds() > 0 && !"RESULT".equalsIgnoreCase(snapshot.phase())) {
            String timerStr = "残り " + snapshot.remainingSeconds() + "秒";
            int timerW = font.width(timerStr) + 8;
            Rect tr = new Rect(cursor - timerW, btnY + 1, timerW, btnH - 2);
            g.fill(tr.x(), tr.y(), tr.right(), tr.bottom(), McUiPalette.COUNTER_BG);
            g.outline(tr.x(), tr.y(), tr.width(), tr.height(), McUiPalette.WOOD_BORDER_DARK);
            int timerCol =
                    snapshot.remainingSeconds() <= 5
                            ? McUiPalette.DARK_RED
                            : McUiPalette.DARK_GOLD;
            g.centeredText(font, timerStr, tr.x() + tr.width() / 2, tr.y() + 3, timerCol);
            cursor = tr.x() - 4;
        }

        boolean battleVictory =
                battleFrame != null
                        && (battleFrame.winnerBannerVisible()
                                || "VICTORY".equalsIgnoreCase(battleFrame.subPhase()));
        String phaseLabel = battleVictory ? "★ 勝者決定！" : phaseBadgeLabel(snapshot.phase());
        int phaseW = font.width(phaseLabel) + 10;
        Rect pr = new Rect(cursor - phaseW, btnY + 1, phaseW, btnH - 2);
        int phaseBg = battleVictory ? 0xFF7A5610 : phaseBadgeBg(snapshot.phase());
        int phaseOutline = battleVictory ? 0xFFE0A838 : McUiPalette.WOOD_BORDER_DARK;
        g.fill(pr.x(), pr.y(), pr.right(), pr.bottom(), phaseBg);
        g.outline(pr.x(), pr.y(), pr.width(), pr.height(), phaseOutline);
        g.centeredText(
                font,
                phaseLabel,
                pr.x() + pr.width() / 2,
                pr.y() + 3,
                battleVictory ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_PRIMARY);
        cursor = pr.x() - 5;

        // B-237 back-to-menu: panel top band, or header left of the right element group.
        Rect panel = layout.panel();
        int rightReserved = h.right() - pr.x() + 4;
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
            boolean locked = !fuguCanReturnToMenu() || HubMenuReturnGuard.isRaidLocked();
            boolean hovered = backRect.contains(mouseX, mouseY);
            HubBackButtons.drawStoneBackButton(
                    g,
                    font,
                    backRect.x(),
                    backRect.y(),
                    backRect.width(),
                    backRect.height(),
                    hovered,
                    !locked);
            hitZones.add(
                    new HitZone(
                            new Rect(
                                    backRect.x(),
                                    backRect.y(),
                                    backRect.width(),
                                    backRect.height()),
                            () ->
                                    HubBackButtons.triggerReturn(
                                            this,
                                            "koma_loot",
                                            () -> isBackToMenuAllowed(currentSnapshot()),
                                            this::notifyServerCloseOnce),
                            true));
            if (hovered && locked) {
                g.setComponentTooltipForNextFrame(
                        font,
                        List.of(Component.literal(HubMenuReturnGuard.lockReason(this))),
                        mouseX,
                        mouseY);
            }
            backInHeader = backRect.y() >= h.y() && backRect.y() < h.bottom();
        }

        int titleX = h.x() + 9;
        int titleMaxW = Math.max(24, cursor - titleX);
        if (backInHeader) {
            titleMaxW = Math.max(24, Math.min(titleMaxW, backRect.x() - 5 - titleX));
        }
        String title = snapshot.title().isBlank() ? "コマ決戦" : snapshot.title();
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, trim(title, titleMaxW), titleX, ty, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private SelectionRenderResult renderSelectionPhase(
            GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<EntryView> ordered = orderedEntries(snapshot);
        List<EntryView> pageItems = pageEntries(ordered);
        List<SelectionCardLayout> cardLayouts = layout.selectionCards(pageItems.size());
        boolean selecting = isSelectionPhase(snapshot.phase());
        boolean canSelect = selecting && !snapshot.viewerConfirmed();
        List<Component> hoveredTip = null;
        Rect hoveredRect = null;

        for (int i = 0; i < cardLayouts.size(); i++) {
            SelectionCardLayout cl = cardLayouts.get(i);
            EntryView entry = pageItems.get(i);
            Rect card = cl.cardRect();
            Rect az = cl.avatarZoneRect();
            List<ParticipantView> contenders = contendersForEntry(snapshot, entry.id());
            boolean isMine =
                    !entry.id().isEmpty() && entry.id().equals(snapshot.viewerChoiceEntryId());
            boolean cardHovered = cl.outerRect().contains(mouseX, mouseY);
            boolean interactiveHover = cardHovered && canSelect && !entry.hasWinner();

            McGuiChrome.drawStoneCard(
                    g,
                    card.x(),
                    card.y(),
                    card.width(),
                    card.height(),
                    interactiveHover,
                    entry.hasWinner(),
                    McUiPalette.ACCENT_NONE);

            int tierBarCol = entry.hasWinner() ? TIER_CONFIRMED_COLOR : tierColor(entry.tier());
            g.fill(card.x() + 1, card.y() + 1, card.right() - 1, card.y() + 4, tierBarCol);
            if (isMine && !entry.hasWinner()) {
                g.outline(card.x(), card.y(), card.width(), card.height(), McUiPalette.TAB_ACTIVE_GOLD);
            }

            int iconX = card.x() + 5;
            int iconY = card.y() + 7;
            McGuiChrome.drawInsetWell(g, iconX - 1, iconY - 1, 18, 18, McUiPalette.WELL_BG);
            ItemStack stack = resolveItemStack(entry.iconMaterialKey());
            g.item(stack, iconX, iconY);
            if (entry.enchantedGlint()) {
                g.fill(iconX + 12, iconY + 1, iconX + 15, iconY + 2, McUiPalette.DARK_AQUA);
                g.fill(iconX + 13, iconY, iconX + 14, iconY + 3, McUiPalette.DARK_AQUA);
                g.fill(iconX + 2, iconY + 12, iconX + 4, iconY + 13, McUiPalette.DARK_GOLD);
            }

            int textX = iconX + 20;
            int textW = Math.max(20, card.right() - 4 - textX);
            int nameY = card.y() + 7;
            if (nameY + 8 <= card.bottom() - 2) {
                g.text(
                        font,
                        trim(entry.displayName(), textW),
                        textX,
                        nameY,
                        McUiPalette.TEXT_PRIMARY,
                        false);
            }
            int tierY = nameY + 10;
            if (tierY + 8 <= card.bottom() - 2) {
                String tierTxt = entry.hasWinner() ? "確定済" : tierLabel(entry.tier());
                int tierCol = entry.hasWinner() ? TIER_STONE_CONFIRMED : tierStoneTextColor(entry.tier());
                g.text(font, trim(tierTxt, textW), textX, tierY, tierCol, false);
            }

            int badgeLeftLimit = card.right() - 4;
            if (isMine && !entry.hasWinner()) {
                String mineTag = "▶ 選択中";
                int rw = font.width(mineTag) + 6;
                int rx = Math.max(card.x() + 2, card.right() - rw - 3);
                int ry = card.bottom() - 14;
                g.fill(rx, ry, rx + rw, ry + 11, McUiPalette.COUNTER_BG);
                g.outline(rx, ry, rw, 11, McUiPalette.TAB_ACTIVE_GOLD);
                g.centeredText(font, mineTag, rx + rw / 2, ry + 2, McUiPalette.DARK_GOLD);
                badgeLeftLimit = rx - 3;
            }

            String tags = buildCompactRewardTags(entry);
            int tagsY = Math.max(iconY + 20, tierY + 10);
            int tagsMaxW = Math.max(12, badgeLeftLimit - (card.x() + 5));
            if (!tags.isEmpty() && tagsY + 8 <= card.bottom() - 2) {
                int tagCol = entry.hasWinner() ? McUiPalette.INK_SECONDARY : McUiPalette.TEXT_PRICE_GOLD;
                g.text(font, trim(tags, tagsMaxW), card.x() + 5, tagsY, tagCol, false);
            }

            renderAvatarZone(g, az, entry, contenders);

            if (canSelect && !entry.hasWinner()) {
                final String entryId = entry.id();
                hitZones.add(
                        new HitZone(
                                cl.outerRect(),
                                () -> {
                                    playUiSound("minecraft:ui.button.click", 0.55f, 1.2f);
                                    KomaNetworking.select(snapshot.encounterId(), entryId);
                                },
                                true));
            }
            if (cardHovered) {
                hoveredTip = buildEntryTooltip(entry, contenders);
                hoveredRect = cl.outerRect();
            }
        }
        return new SelectionRenderResult(hoveredTip, hoveredRect);
    }

    private void renderAvatarZone(
            GuiGraphicsExtractor g, Rect az, EntryView entry, List<ParticipantView> contenders) {
        g.fill(az.x(), az.y(), az.right(), az.bottom(), 0x44373737);
        if (entry.hasWinner()) {
            int colorIdx = participantColorIndex(snapshot, entry.confirmedWinnerId());
            int teamCol = KomaPhysicsEngine.teamColor(colorIdx);
            int pillW = Math.min(az.width(), font.width("✔ " + entry.confirmedWinnerName()) + 16);
            int px = az.x();
            int py = az.y() + Math.max(0, (az.height() - 13) / 2);
            g.fill(px, py, px + pillW, py + 13, 0xFF13381E);
            g.outline(px, py, pillW, 13, TIER_CONFIRMED_COLOR);
            g.fill(px + 2, py + 2, px + 6, py + 11, teamCol);
            g.text(
                    font,
                    trim("✔ " + entry.confirmedWinnerName(), Math.max(12, pillW - 10)),
                    px + 8,
                    py + 3,
                    TIER_DARK_PILL_CONFIRMED,
                    true);
            return;
        }
        if (contenders.isEmpty()) {
            g.text(
                    font,
                    "空き枠",
                    az.x() + 3,
                    az.y() + Math.max(1, (az.height() - 8) / 2),
                    McUiPalette.INK_SECONDARY,
                    false);
            return;
        }
        int rowH = 13;
        int cursorX = az.x() + 1;
        int chipY = az.height() >= 28 ? az.y() + 1 : az.y() + Math.max(0, (az.height() - rowH) / 2);
        if (contenders.size() >= 2) {
            String clash = "⚔ " + contenders.size() + "人競合";
            int cw = font.width(clash) + 6;
            if (cursorX + cw <= az.right()) {
                g.fill(cursorX, chipY, cursorX + cw, chipY + rowH, 0xFF6B1616);
                g.outline(cursorX, chipY, cw, rowH, 0xFFD95F43);
                g.centeredText(font, clash, cursorX + cw / 2, chipY + 3, McUiPalette.DARK_TEXT_PRIMARY);
                cursorX += cw + 2;
            }
        }
        int shownMax = Math.min(3, contenders.size());
        int rendered = 0;
        for (int i = 0; i < shownMax; i++) {
            ParticipantView pv = contenders.get(i);
            String mvp = pv.mvpLabel().isEmpty() ? "" : "★";
            String label = trim(mvp + pv.name(), Math.min(90, Math.max(24, az.width() - 18)));
            int chipW = 13 + font.width(label) + 4;
            int overflowReserve = (contenders.size() > shownMax && i == shownMax - 1) ? 26 : 0;
            if (cursorX + chipW + overflowReserve > az.right()) {
                if (chipY + rowH * 2 + 2 <= az.bottom() && cursorX > az.x() + 2) {
                    cursorX = az.x() + 1;
                    chipY += rowH + 1;
                } else {
                    int rem = az.right() - cursorX - overflowReserve - 16;
                    if (rem < 18) {
                        break;
                    }
                    label = trim(mvp + pv.name(), rem);
                    chipW = 13 + font.width(label) + 4;
                }
            }
            int teamCol = KomaPhysicsEngine.teamColor(pv.colorIndex());
            g.fill(cursorX, chipY, cursorX + chipW, chipY + rowH, McUiPalette.COUNTER_BG);
            g.outline(cursorX, chipY, chipW, rowH, pv.mvpLabel().isEmpty() ? teamCol : McUiPalette.TAB_ACTIVE_GOLD);
            drawPlayerAvatar(g, pv.playerId(), pv.name(), teamCol, cursorX + 2, chipY + 2, 8);
            g.text(
                    font,
                    label,
                    cursorX + 12,
                    chipY + 3,
                    pv.mvpLabel().isEmpty() ? McUiPalette.DARK_TEXT_PRIMARY : McUiPalette.DARK_GOLD,
                    true);
            cursorX += chipW + 2;
            rendered++;
        }
        int overflow = contenders.size() - rendered;
        if (overflow > 0 && az.right() - cursorX >= 20) {
            String more = "+" + overflow + "名";
            int mw = font.width(more) + 6;
            g.fill(cursorX, chipY, cursorX + mw, chipY + rowH, McUiPalette.MICRO_TAG_BG);
            g.outline(cursorX, chipY, mw, rowH, McUiPalette.MICRO_TAG_LIGHT);
            g.centeredText(font, more, cursorX + mw / 2, chipY + 3, McUiPalette.DARK_TEXT_PRIMARY);
        }
    }

    private FrameState sampleBattleFrame() {
        BattleView bv = snapshot.activeBattle();
        KomaPhysicsEngine engine = ensureEngine(snapshot.encounterId(), bv, snapshot.participants());
        float curSec = KomaClientState.get().currentBattleElapsedSec();
        if (prevElapsedSec >= 0.0f) {
            for (SoundCue cue : engine.drainSoundCues(prevElapsedSec, curSec)) {
                switch (cue) {
                    case CLASH -> playUiSound("minecraft:block.anvil.land", 0.45f, 1.35f);
                    case KNOCKOUT -> playUiSound("minecraft:entity.item.break", 0.6f, 0.95f);
                    case VICTORY -> playUiSound("minecraft:ui.toast.challenge_complete", 0.65f, 1.15f);
                }
            }
        }
        prevElapsedSec = curSec;
        return engine.sample(curSec, FovClientSettings.reduceMotion());
    }

    private void renderBattlePhase(GuiGraphicsExtractor g, FrameState fs) {
        BattleView bv = snapshot.activeBattle();
        boolean reduceMotion = FovClientSettings.reduceMotion();
        int sx = reduceMotion ? 0 : Math.round(fs.shakeX());
        int sy = reduceMotion ? 0 : Math.round(fs.shakeY());

        Rect area = layout.battleStadiumArea();
        McGuiChrome.drawTiledBlock(
                g, McGuiChrome.DARK_OAK_PLANKS_TEX, area.x(), area.y(), area.width(), area.height(), 16, 0xFF7A6A58);
        g.outline(area.x(), area.y(), area.width(), area.height(), McUiPalette.WOOD_BORDER_DARK);

        int cx = Math.round(layout.stadiumCenterX()) + sx;
        int cy = Math.round(layout.stadiumCenterY()) + sy;
        int rPx = Math.max(24, Math.round(layout.stadiumRadiusPx()));

        g.enableScissor(area.x() + 1, area.y() + 1, area.right() - 1, area.bottom() - 1);
        try {
            drawStadiumDish(g, cx, cy, rPx);
            for (Particle p : fs.particles()) {
                if (p.confetti()) {
                    int px = cx + Math.round(p.x() * rPx * 0.92f);
                    int py = cy + Math.round(p.y() * rPx * 0.92f);
                    int sz = Math.max(2, Math.round(p.size()));
                    int pCol = withAlpha(p.argb(), Math.round(p.alpha() * 230));
                    g.fill(px - sz / 2, py - sz / 2, px + (sz + 1) / 2, py + (sz + 1) / 2, pCol);
                }
            }
            for (Shockwave sw : fs.shockwaves()) {
                int swX = cx + Math.round(sw.x() * rPx * 0.85f);
                int swY = cy + Math.round(sw.y() * rPx * 0.85f);
                int swR = Math.max(4, Math.round(sw.radius() * rPx * 0.85f));
                int col = withAlpha(sw.argb(), Math.round(sw.alpha() * 235));
                drawCircleOutline(g, swX, swY, swR, col);
                drawCircleOutline(g, swX, swY, Math.max(2, swR - 1), col);
                drawCircleOutline(g, swX, swY, swR + 1, withAlpha(sw.argb(), Math.round(sw.alpha() * 160)));
                if (sw.alpha() > 0.35f && (Math.abs(sw.x()) > 0.01f || Math.abs(sw.y()) > 0.01f)) {
                    for (int k = 0; k < 6; k++) {
                        double a = k * (Math.PI / 3.0) + sw.radius();
                        for (int step = 3; step <= 11; step++) {
                            int bx = swX + (int) Math.round(Math.cos(a) * step);
                            int by = swY + (int) Math.round(Math.sin(a) * step);
                            g.fill(bx, by, bx + 2, by + 2, withAlpha(0xFFFFF4D6, Math.round(sw.alpha() * 235)));
                        }
                    }
                }
            }
            for (TopPose top : fs.tops()) {
                if (top.alpha() > 0.03f) {
                    drawTaperedRibbonTrail(g, top, cx, cy, rPx);
                }
            }
            for (TopPose top : fs.tops()) {
                if (top.alpha() > 0.03f) {
                    drawSpinningTop(g, top, cx, cy, rPx);
                }
            }
            for (Particle p : fs.particles()) {
                if (!p.confetti()) {
                    int px = cx + Math.round(p.x() * rPx * 0.85f);
                    int py = cy + Math.round(p.y() * rPx * 0.85f);
                    int sz = Math.max(2, Math.round(p.size()));
                    int pCol = withAlpha(p.argb(), Math.round(p.alpha() * 255));
                    g.fill(px - sz / 2, py - sz / 2, px + (sz + 1) / 2, py + (sz + 1) / 2, pCol);
                }
            }
            drawTopNameplates(g, fs.tops(), area, cx, cy, rPx);
            if (!fs.calloutText().isEmpty()) {
                Rect callRect = layout.calloutBannerRect();
                String callout = trim(fs.calloutText(), callRect.width() - 12);
                McGuiChrome.drawParchmentSpeechBox(
                        g, callRect.x(), callRect.y(), callRect.width(), callRect.height(), callRect.x() + callRect.width() / 2, fs.winnerBannerVisible(), false);
                int col = fs.winnerBannerVisible() ? McUiPalette.INK_AMBER : McUiPalette.PARCHMENT_TEXT;
                g.centeredText(font, callout, callRect.x() + callRect.width() / 2, callRect.y() + 6, col);
            }
        } finally {
            g.disableScissor();
        }

        renderBattleSidebar(g, bv, fs);
    }

    private void drawStadiumDish(GuiGraphicsExtractor g, int cx, int cy, int rPx) {
        fillCircle(g, cx, cy, rPx + 4, WOOD_RIM_OUTER);
        fillCircle(g, cx, cy, rPx + 1, WOOD_RIM_INNER);
        drawCircleOutline(g, cx, cy, rPx + 1, McUiPalette.WOOD_BEVEL_LIGHT);
        int[] ringRadii = {rPx - 2, Math.round(rPx * 0.80f), Math.round(rPx * 0.58f), Math.round(rPx * 0.34f)};
        for (int i = 0; i < ringRadii.length; i++) {
            fillCircle(g, cx, cy, Math.max(4, ringRadii[i]), BOWL_RING_COLORS[i]);
        }
        int crossR = Math.max(8, Math.round(rPx * 0.72f));
        g.fill(cx - crossR, cy, cx + crossR + 1, cy + 1, 0x38554E42);
        g.fill(cx, cy - crossR, cx + 1, cy + crossR + 1, 0x38554E42);
        int clashR = Math.max(6, Math.round(rPx * 0.16f));
        drawCircleOutline(g, cx, cy, clashR, CENTER_CLASH_GOLD);
        drawCircleOutline(g, cx, cy, Math.max(3, clashR - 3), 0x88C59A3D);
    }

    private void drawTaperedRibbonTrail(
            GuiGraphicsExtractor g, TopPose top, int cx, int cy, int rPx) {
        List<TrailPoint> trail = top.trail();
        if (trail.isEmpty()) {
            return;
        }
        int tCol = KomaPhysicsEngine.teamColor(top.colorIndex());
        float prevX = cx + top.x() * rPx * 0.85f;
        float prevY = cy + top.y() * rPx * 0.85f;
        int total = trail.size();
        for (int k = 0; k < total; k++) {
            TrailPoint tp = trail.get(k);
            float nx = cx + tp.x() * rPx * 0.85f;
            float ny = cy + tp.y() * rPx * 0.85f;
            float tNorm = 1.0f - (k / (float) total);
            int segRad = Math.max(2, Math.round(2.0f + 4.0f * tNorm));
            int ta = Math.max(16, Math.round(tp.alpha() * 215));
            int segCol = withAlpha(tCol, ta);
            int steps = Math.max(2, (int) Math.ceil(Math.hypot(nx - prevX, ny - prevY) / 2.0));
            for (int s = 0; s <= steps; s++) {
                float f = s / (float) steps;
                fillCircle(g, Math.round(prevX + (nx - prevX) * f), Math.round(prevY + (ny - prevY) * f), segRad, segCol);
            }
            prevX = nx;
            prevY = ny;
        }
    }

    private void drawSpinningTop(
            GuiGraphicsExtractor g, TopPose top, int cx, int cy, int rPx) {
        int tx = cx + Math.round(top.x() * rPx * 0.85f);
        int ty = cy + Math.round(top.y() * rPx * 0.85f);
        int rad = Math.max(11, Math.round(15.5f * top.scale()));
        int a255 = Math.max(12, Math.min(255, Math.round(top.alpha() * 255)));
        int teamCol = KomaPhysicsEngine.teamColor(top.colorIndex());

        fillOval(g, tx + 2, ty + 4, rad, Math.max(7, rad - 3), withAlpha(0xFF000000, Math.round(top.alpha() * 100)));
        fillCircle(g, tx, ty, rad + 1, withAlpha(0xFF1A1410, a255));
        if (!top.mvpLabel().isEmpty()) {
            drawCircleOutline(g, tx, ty, rad + 2, withAlpha(0xFFE0A838, a255));
            drawCircleOutline(g, tx, ty, rad + 3, withAlpha(0x88FFE070, a255));
        }
        fillCircle(g, tx, ty, rad, withAlpha(0xFF7B6B58, a255));
        fillCircle(g, tx, ty, Math.max(7, rad - 2), withAlpha(teamCol, a255));

        for (int k = 0; k < 8; k++) {
            double a = top.angleRad() + k * (Math.PI * 0.25);
            int spokeCol = (k % 2 == 0) ? withAlpha(0xFFF4EAD2, a255) : withAlpha(0xFF2B241B, a255);
            double px = -Math.sin(a);
            double py = Math.cos(a);
            for (int step = 5; step <= rad - 1; step++) {
                double bx = tx + Math.cos(a) * step;
                double by = ty + Math.sin(a) * step;
                for (int w = -1; w <= 1; w++) {
                    int sx = (int) Math.round(bx + px * w * 0.7);
                    int sy = (int) Math.round(by + py * w * 0.7);
                    g.fill(sx, sy, sx + 1, sy + 1, spokeCol);
                }
            }
            if (k % 2 == 0 && !FovClientSettings.reduceMotion()) {
                for (int d = 1; d <= 3; d++) {
                    double arcA = a + d * 0.12 * Math.signum(top.spinSpeed() == 0 ? 1 : top.spinSpeed());
                    int ax = tx + (int) Math.round(Math.cos(arcA) * (rad + 3));
                    int ay = ty + (int) Math.round(Math.sin(arcA) * (rad + 3));
                    g.fill(ax, ay, ax + 1, ay + 1, withAlpha(0xFFF4EAD2, Math.round(top.alpha() * 170)));
                }
            }
        }

        if (top.alpha() > 0.35f) {
            ClientPacketListener conn = minecraft == null ? null : minecraft.getConnection();
            PlayerInfo info = (conn != null && top.playerId() != null) ? conn.getPlayerInfo(top.playerId()) : null;
            if (info != null) {
                fillCircle(g, tx, ty, 6, withAlpha(0xFF1A1410, a255));
                PlayerFaceExtractor.extractRenderState(g, info.getSkin(), tx - 5, ty - 5, 10);
            } else {
                fillCircle(g, tx, ty, 6, withAlpha(0xFFF4EAD2, a255));
                drawCircleOutline(g, tx, ty, 6, withAlpha(0xFF2B241B, a255));
                String initCh = (top.name() != null && !top.name().isBlank()) ? top.name().substring(0, 1).toUpperCase(Locale.ROOT) : "?";
                g.centeredText(font, initCh, tx, ty - 4, McUiPalette.INK_PRIMARY);
            }
        }
    }

    private void drawTopNameplates(
            GuiGraphicsExtractor g, List<TopPose> tops, Rect area, int cx, int cy, int rPx) {
        record Plate(TopPose top, int tx, int ty, int rad, int pw, String tag, int teamCol, int a255) {}
        List<Plate> active = new ArrayList<>();
        for (TopPose top : tops) {
            if (top.alpha() <= 0.35f) continue;
            int tx = cx + Math.round(top.x() * rPx * 0.85f);
            int ty = cy + Math.round(top.y() * rPx * 0.85f);
            int rad = Math.max(11, Math.round(15.5f * top.scale()));
            String raw = (top.mvpLabel().isEmpty() ? "" : "★") + top.name();
            String tag = trim(raw, Math.min(96, area.width() - 12));
            int pw = Math.min(96, font.width(tag) + 8);
            int a255 = Math.max(12, Math.min(255, Math.round(top.alpha() * 255)));
            active.add(new Plate(top, tx, ty, rad, pw, tag, KomaPhysicsEngine.teamColor(top.colorIndex()), a255));
        }
        active.sort(Comparator.comparingInt(Plate::ty));
        List<Rect> placed = new ArrayList<>(active.size());
        int minY = area.y() + 23;
        int maxY = area.bottom() - 14;
        for (int i = 0; i < active.size(); i++) {
            Plate p = active.get(i);
            int px = Math.max(area.x() + 2, Math.min(area.right() - 2 - p.pw(), p.tx() - p.pw() / 2));
            int belowY = Math.max(minY, Math.min(maxY, p.ty() + p.rad() + 4));
            int aboveY = Math.max(minY, Math.min(maxY, p.ty() - p.rad() - 15));
            Rect cand = new Rect(px, belowY, p.pw(), 12);
            boolean collides = false;
            for (Rect r : placed) {
                if (r.intersects(cand)) { collides = true; break; }
            }
            if (collides || (i == 0 && active.size() > 1 && active.get(1).ty() - p.ty() < p.rad() + 18)) {
                Rect candAbove = new Rect(px, aboveY, p.pw(), 12);
                boolean aboveCollides = false;
                for (Rect r : placed) {
                    if (r.intersects(candAbove)) { aboveCollides = true; break; }
                }
                if (!aboveCollides) cand = candAbove;
            }
            placed.add(cand);
            g.fill(cand.x(), cand.y(), cand.right(), cand.bottom(), withAlpha(0xDD141210, p.a255()));
            g.outline(cand.x(), cand.y(), cand.width(), cand.height(), withAlpha(p.top().winner() ? 0xFFE0A838 : p.teamCol(), p.a255()));
            g.centeredText(font, p.tag(), cand.x() + cand.width() / 2, cand.y() + 2, withAlpha(0xFFF2F2F2, p.a255()));
        }
    }

    private void renderBattleSidebar(
            GuiGraphicsExtractor g, BattleView bv, FrameState fs) {
        Rect show = layout.battleEntryShowcase();
        EntryView target = findEntry(snapshot, bv.contestedEntryId());
        McGuiChrome.drawStoneCard(
                g, show.x(), show.y(), show.width(), show.height(), false, false, McUiPalette.ACCENT_NONE);
        if (target != null) {
            g.fill(show.x() + 1, show.y() + 1, show.right() - 1, show.y() + 4, tierColor(target.tier()));
            String hdr = "争奪お宝 (" + Math.max(1, bv.battleIndex()) + "/" + Math.max(1, bv.totalBattles()) + ")";
            g.text(font, trim(hdr, show.width() - 10), show.x() + 5, show.y() + 6, McUiPalette.TEXT_TITLE, false);
            int iconBoxX = show.x() + 5;
            int iconBoxY = show.y() + 17;
            McGuiChrome.drawInsetWell(g, iconBoxX, iconBoxY, 34, 34, McUiPalette.WELL_BG);
            drawScaledItem(g, resolveItemStack(target.iconMaterialKey()), iconBoxX + 1, iconBoxY + 1, 2.0f);
            int tx = iconBoxX + 38;
            int tw = Math.max(24, show.right() - 4 - tx);
            g.text(font, trim(target.displayName(), tw), tx, iconBoxY + 2, McUiPalette.TEXT_PRIMARY, false);
            g.text(font, trim(tierLabel(target.tier()), tw), tx, iconBoxY + 14, tierStoneTextColor(target.tier()), false);
            int ly = iconBoxY + 37;
            for (int i = 0; i < Math.min(2, target.loreLines().size()); i++) {
                if (ly + 8 > show.bottom() - 2) {
                    break;
                }
                g.text(
                        font,
                        trim(target.loreLines().get(i), show.width() - 10),
                        show.x() + 5,
                        ly,
                        McUiPalette.INK_SECONDARY,
                        false);
                ly += 10;
            }
        }

        Rect roster = layout.battleRosterArea();
        McGuiChrome.drawInsetWell(
                g, roster.x(), roster.y(), roster.width(), roster.height(), McUiPalette.WELL_BG);
        int barH = 8;
        int barY = roster.bottom() - barH - 4;
        int y = roster.y() + 4;
        for (TopPose top : fs.tops()) {
            if (y + 13 > barY - 2) {
                break;
            }
            int teamCol = KomaPhysicsEngine.teamColor(top.colorIndex());
            g.fill(roster.x() + 4, y + 1, roster.x() + 8, y + 10, teamCol);
            String status = top.winner() ? "★ 勝利！" : (top.knockedOut() ? "✖ 脱落" : "回転中");
            int statusCol =
                    top.winner()
                            ? McUiPalette.DARK_GOLD
                            : (top.knockedOut() ? McUiPalette.DARK_RED : McUiPalette.DARK_GREEN);
            int sw = font.width(status) + 4;
            g.text(font, status, roster.right() - 4 - sw, y + 2, statusCol, true);
            String name = trim((top.mvpLabel().isEmpty() ? "" : "★") + top.name(), Math.max(20, roster.width() - sw - 20));
            g.text(font, name, roster.x() + 11, y + 2, McUiPalette.DARK_TEXT_PRIMARY, true);
            y += 13;
        }
        McGuiChrome.drawProgressBar(
                g, roster.x() + 4, barY, roster.width() - 8, barH, fs.progress(), McUiPalette.BAR_MID);
    }

    private void renderResultPhase(GuiGraphicsExtractor g) {
        ResultView rv = snapshot.result();
        Rect banner = layout.resultSummaryBanner();
        McGuiChrome.drawStoneCard(
                g, banner.x(), banner.y(), banner.width(), banner.height(), false, false, TIER_GRAND_COLOR);
        String headline = rv.headline().isBlank() ? "コマ決戦 結果発表" : rv.headline();
        g.text(
                font,
                trim(headline, banner.width() - 16),
                banner.x() + 8,
                banner.y() + 6,
                McUiPalette.TEXT_PRIMARY,
                false);
        if (rv.viewerLostAnyBattle()) {
            int cc = rv.consolationCoinsGranted() > 0 ? rv.consolationCoinsGranted() : snapshot.consolationCoins();
            int cp = rv.consolationProofsGranted() > 0 ? rv.consolationProofsGranted() : snapshot.consolationProofs();
            String con = "敗者慰労: +" + cc + "コイン / 狩人の証 +" + cp;
            int cw = font.width(con) + 10;
            int cx = banner.x() + 8;
            int cy = banner.y() + 18;
            g.fill(cx, cy, cx + cw, cy + 13, McUiPalette.COUNTER_BG);
            g.outline(cx, cy, cw, 13, TIER_GRAND_COLOR);
            g.text(font, con, cx + 5, cy + 3, TIER_DARK_PILL_GRAND, true);
        } else {
            g.text(
                    font, "決戦終了 — 獲得品が配布されました", banner.x() + 8, banner.y() + 20, TIER_STONE_CONFIRMED, false);
        }

        Rect list = layout.resultListArea();
        McGuiChrome.drawInsetWell(g, list.x(), list.y(), list.width(), list.height(), McUiPalette.WELL_BG);
        List<OutcomeRow> outcomes = rv.outcomes();
        List<Rect> rows = layout.resultRows(outcomes.size());
        for (int i = 0; i < rows.size(); i++) {
            Rect rr = rows.get(i);
            OutcomeRow row = outcomes.get(i);
            boolean viewerWon = snapshot.viewerId().equals(row.winnerId());
            int rowBg = viewerWon ? McUiPalette.PARCHMENT_BG : McUiPalette.SLOT_TILE_BG;
            int rowOut = viewerWon ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.SLOT_TILE_OUTLINE;
            g.fill(rr.x() + 2, rr.y(), rr.right() - 2, rr.bottom(), rowBg);
            g.outline(rr.x() + 2, rr.y(), rr.width() - 4, rr.height(), rowOut);
            g.fill(rr.x() + 3, rr.y() + 1, rr.x() + 6, rr.bottom() - 1, tierColor(row.tier()));

            g.item(resolveItemStack(row.iconMaterialKey()), rr.x() + 8, rr.y() + 3);
            String tierTag = tierLabel(row.tier());
            int tw = font.width(tierTag) + 8;
            int tx = rr.x() + 27;
            g.fill(tx, rr.y() + 5, tx + tw, rr.y() + 17, McUiPalette.MICRO_TAG_BG);
            g.centeredText(font, tierTag, tx + tw / 2, rr.y() + 7, tierDarkPillColor(row.tier()));

            String winLabel = "→ " + (row.winnerName().isBlank() ? "確定" : row.winnerName());
            int ww = font.width(winLabel) + 6;
            int wx = rr.right() - 6 - ww;
            g.text(
                    font,
                    winLabel,
                    wx,
                    rr.y() + 7,
                    viewerWon ? TIER_STONE_GRAND : McUiPalette.TEXT_PRIMARY,
                    false);
            int nameX = tx + tw + 6;
            int nameMaxW = Math.max(24, wx - 4 - nameX);
            g.text(
                    font,
                    trim(row.entryName(), nameMaxW),
                    nameX,
                    rr.y() + 7,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        }
    }

    private void renderFooter(
            GuiGraphicsExtractor g, int mouseX, int mouseY, FrameState battleFrame) {
        Rect f = layout.footer();
        boolean selecting = isSelectionPhase(snapshot.phase());
        int orderedCount = orderedEntries(snapshot).size();
        int totalPages = totalSelectionPages(orderedCount);
        boolean showPaging = selecting && totalPages > 1;

        Rect st = layout.footerStatusRect();
        if (selecting) {
            float total = Math.max(1.0f, snapshot.totalPhaseSeconds());
            float ratio = Math.max(0.0f, Math.min(1.0f, snapshot.remainingSeconds() / total));
            int barCol = snapshot.remainingSeconds() <= 5 ? McUiPalette.BAR_LOW : McUiPalette.BAR_GOOD;
            McGuiChrome.drawProgressBar(g, st.x(), st.y(), st.width(), 5, ratio, barCol);
            String status;
            int statusCol = McUiPalette.TEXT_PRIMARY;
            if (snapshot.viewerConfirmed()) {
                status = "✔ 獲得確定済み（観戦中）";
                statusCol = TIER_STONE_CONFIRMED;
            } else if (!snapshot.viewerChoiceEntryId().isEmpty()) {
                EntryView chosen = findEntry(snapshot, snapshot.viewerChoiceEntryId());
                String cname = chosen == null ? snapshot.viewerChoiceEntryId() : chosen.displayName();
                status = "選択中: " + cname + " (全員選択で3秒短縮)";
            } else {
                status = "お宝をクリックして希望 (全員選択で3秒短縮)";
            }
            int maxStatusW = showPaging ? st.width() : (layout.classicButton().x() - 4 - st.x());
            g.text(font, trim(status, Math.max(40, maxStatusW)), st.x(), st.y() + 8, statusCol, false);
        } else {
            boolean battleVictory =
                    battleFrame != null
                            && (battleFrame.winnerBannerVisible()
                                    || "VICTORY".equalsIgnoreCase(battleFrame.subPhase()))
                            && !battleFrame.winnerName().isEmpty();
            String status = battleVictory
                    ? "★ " + battleFrame.winnerName() + " が獲得！"
                    : ("ANIMATING_BATTLE".equalsIgnoreCase(snapshot.phase())
                            ? "コマ激突演出中！"
                            : "結果を確認して閉じてください");
            int statusCol = battleVictory ? TIER_STONE_GRAND : McUiPalette.TEXT_PRIMARY;
            int maxStatusW = layout.closeButton().x() - 6 - st.x();
            g.text(font, trim(status, Math.max(40, maxStatusW)), st.x(), st.y() + 6, statusCol, false);
        }

        if (showPaging) {
            Rect prev = layout.prevPageButton();
            Rect next = layout.nextPageButton();
            drawStoneButton(g, prev, "<", mouseX, mouseY, currentPage > 0, () -> {
                playUiSound("minecraft:ui.button.click", 0.5f, 1.1f);
                currentPage = Math.max(0, currentPage - 1);
            });
            String pageStr = (currentPage + 1) + "/" + totalPages;
            int midX = (prev.right() + next.x()) / 2;
            g.centeredText(font, pageStr, midX, f.y() + Math.max(2, (f.height() - 8) / 2), McUiPalette.TEXT_PRIMARY);
            drawStoneButton(g, next, ">", mouseX, mouseY, currentPage + 1 < totalPages, () -> {
                playUiSound("minecraft:ui.button.click", 0.5f, 1.1f);
                currentPage = Math.min(totalPages - 1, currentPage + 1);
            });
        }

        if (selecting) {
            boolean canCancel = !snapshot.viewerConfirmed() && !snapshot.viewerChoiceEntryId().isEmpty();
            drawStoneButton(g, layout.classicButton(), "選択解除", mouseX, mouseY, canCancel, () -> {
                playUiSound("minecraft:ui.button.click", 0.5f, 0.9f);
                KomaNetworking.cancel(snapshot.encounterId());
            });
        }
        drawStoneButton(g, layout.closeButton(), "閉じる", mouseX, mouseY, true, this::onClose);
    }

    private List<Component> buildEntryTooltip(EntryView entry, List<ParticipantView> contenders) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(entry.displayName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        lines.add(Component.literal("ティア: " + tierLabel(entry.tier())).withStyle(ChatFormatting.AQUA));
        for (String lore : entry.loreLines()) {
            if (lore != null && !lore.isBlank()) {
                lines.add(Component.literal(lore).withStyle(ChatFormatting.GRAY));
            }
        }
        String bonus = buildCompactRewardTags(entry);
        if (!bonus.isEmpty()) {
            lines.add(Component.literal("報酬: " + bonus).withStyle(ChatFormatting.YELLOW));
        }
        if (entry.hasWinner()) {
            lines.add(Component.literal("獲得確定: " + entry.confirmedWinnerName()).withStyle(ChatFormatting.GREEN));
        } else if (contenders.isEmpty()) {
            lines.add(Component.literal("志望者: なし").withStyle(ChatFormatting.DARK_GRAY));
        } else {
            StringBuilder sb = new StringBuilder("志望者 (" + contenders.size() + "名): ");
            for (int i = 0; i < contenders.size(); i++) {
                if (i > 0) sb.append(", ");
                ParticipantView pv = contenders.get(i);
                if (!pv.mvpLabel().isEmpty()) sb.append("★");
                sb.append(pv.name());
            }
            lines.add(Component.literal(sb.toString()).withStyle(contenders.size() >= 2 ? ChatFormatting.RED : ChatFormatting.WHITE));
        }
        if (entry.hasWinner()) {
            lines.add(Component.literal("確定済み").withStyle(ChatFormatting.DARK_GRAY));
        } else if (snapshot.viewerConfirmed()) {
            lines.add(Component.literal("獲得確定済み（観戦中）").withStyle(ChatFormatting.AQUA));
        } else if (entry.id().equals(snapshot.viewerChoiceEntryId())) {
            lines.add(Component.literal("現在選択中").withStyle(ChatFormatting.GOLD));
        } else if (isSelectionPhase(snapshot.phase())) {
            lines.add(Component.literal("クリックで選択").withStyle(ChatFormatting.GREEN));
        }
        return lines;
    }

    private void drawClampedTooltip(
            GuiGraphicsExtractor g, List<Component> rawLines, Rect hoveredCardRect, int mouseX, int mouseY) {
        int maxTextW = Math.max(80, Math.min(220, width - 24));
        List<FormattedCharSequence> wrapped = new ArrayList<>();
        int boxTextW = 0;
        for (Component c : rawLines) {
            for (FormattedCharSequence seq : font.split(c, maxTextW)) {
                wrapped.add(seq);
                boxTextW = Math.max(boxTextW, font.width(seq));
            }
        }
        if (wrapped.isEmpty()) {
            return;
        }
        int padX = 6;
        int padY = 5;
        int lineH = 10;
        int boxW = boxTextW + padX * 2;
        int boxH = wrapped.size() * lineH + padY * 2 - 2;
        int minX = 4;
        int minY = 4;
        int maxX = Math.max(minX, width - 4 - boxW);
        int maxY = Math.max(minY, height - 4 - boxH);
        int tx;
        int ty;
        if (hoveredCardRect != null) {
            if (hoveredCardRect.right() + 6 + boxW <= width - 4) {
                tx = hoveredCardRect.right() + 6;
            } else if (hoveredCardRect.x() - 6 - boxW >= 4) {
                tx = hoveredCardRect.x() - 6 - boxW;
            } else {
                tx = Math.max(minX, Math.min(maxX, mouseX + 12));
            }
            ty = Math.max(minY, Math.min(maxY, hoveredCardRect.y()));
        } else {
            tx = Math.max(minX, Math.min(maxX, mouseX + 10));
            ty = Math.max(minY, Math.min(maxY, mouseY - 12));
        }

        g.nextStratum();
        g.fill(tx + 1, ty, tx + boxW - 1, ty + boxH, 0xF0100010);
        g.fill(tx, ty + 1, tx + boxW, ty + boxH - 1, 0xF0100010);
        g.outline(tx + 1, ty + 1, boxW - 2, boxH - 2, 0x805000FF);
        int ly = ty + padY;
        for (FormattedCharSequence line : wrapped) {
            g.text(font, line, tx + padX, ly, McUiPalette.DARK_TEXT_PRIMARY, true);
            ly += lineH;
        }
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
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            if (!isBackToMenuAllowed(currentSnapshot())) {
                return true;
            }
            onClose();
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
        if (!serverClosed && !closeNotified && snapshot != null && snapshot.open() && !snapshot.encounterId().isEmpty()) {
            closeNotified = true;
            KomaNetworking.close(snapshot.encounterId());
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void ensureLayout() {
        if (layout == null) {
            layout = KomaLayoutMath.compute(width, height);
        }
    }

    private KomaPhysicsEngine ensureEngine(
            String encId, BattleView bv, List<ParticipantView> participants) {
        if (cachedEngine != null
                && encId.equals(cachedEncId)
                && bv.contestedEntryId().equals(cachedEntryId)
                && bv.battleSeed() == cachedSeed) {
            return cachedEngine;
        }
        cachedEncId = encId;
        cachedEntryId = bv.contestedEntryId();
        cachedSeed = bv.battleSeed();
        cachedEngine = KomaPhysicsEngine.create(bv, participants);
        prevElapsedSec = -1.0f;
        return cachedEngine;
    }

    private static boolean isSelectionPhase(String phase) {
        String p = phase == null ? "" : phase.toUpperCase(Locale.ROOT);
        return "SELECTING".equals(p) || "RESELECTING".equals(p);
    }

    private static List<EntryView> orderedEntries(KomaSnapshot snap) {
        List<EntryView> list = new ArrayList<>(snap.entries());
        list.sort(Comparator.comparing(EntryView::hasWinner));
        return list;
    }

    private List<EntryView> pageEntries(List<EntryView> ordered) {
        if (ordered.isEmpty()) {
            return List.of();
        }
        int perPage = KomaLayoutMath.MAX_CARDS_PER_PAGE;
        int totalPages = totalSelectionPages(ordered.size());
        int safePage = Math.max(0, Math.min(totalPages - 1, currentPage));
        int start = safePage * perPage;
        int end = Math.min(ordered.size(), start + perPage);
        return ordered.subList(start, end);
    }

    private static int totalSelectionPages(int count) {
        return Math.max(1, (count + KomaLayoutMath.MAX_CARDS_PER_PAGE - 1) / KomaLayoutMath.MAX_CARDS_PER_PAGE);
    }

    private static List<ParticipantView> contendersForEntry(KomaSnapshot snap, String entryId) {
        List<ParticipantView> out = new ArrayList<>();
        if (entryId == null || entryId.isEmpty()) {
            return out;
        }
        for (ParticipantView p : snap.participants()) {
            if (entryId.equals(p.choiceEntryId())) {
                out.add(p);
            }
        }
        return out;
    }

    private static EntryView findEntry(KomaSnapshot snap, String entryId) {
        if (entryId == null || entryId.isEmpty()) {
            return null;
        }
        for (EntryView e : snap.entries()) {
            if (entryId.equals(e.id())) {
                return e;
            }
        }
        return null;
    }

    private static int participantColorIndex(KomaSnapshot snap, UUID playerId) {
        if (playerId != null) {
            for (int i = 0; i < snap.participants().size(); i++) {
                ParticipantView pv = snap.participants().get(i);
                if (playerId.equals(pv.playerId())) {
                    return pv.colorIndex();
                }
            }
        }
        return 0;
    }

    private void drawPlayerAvatar(
            GuiGraphicsExtractor g, UUID playerId, String name, int teamCol, int x, int y, int size) {
        ClientPacketListener conn = minecraft == null ? null : minecraft.getConnection();
        PlayerInfo info = (conn != null && playerId != null) ? conn.getPlayerInfo(playerId) : null;
        if (info != null) {
            PlayerFaceExtractor.extractRenderState(g, info.getSkin(), x, y, size);
            return;
        }
        g.fill(x, y, x + size, y + size, teamCol);
        g.outline(x, y, size, size, 0xFF1A1410);
        String ch = (name != null && !name.isBlank()) ? name.substring(0, 1).toUpperCase(Locale.ROOT) : "?";
        g.centeredText(font, ch, x + size / 2, y + Math.max(0, (size - 8) / 2), McUiPalette.DARK_TEXT_PRIMARY);
    }

    private static void fillCircle(GuiGraphicsExtractor g, int cx, int cy, int r, int argb) {
        if (r <= 0) {
            return;
        }
        int r2 = r * r;
        for (int dy = -r; dy <= r; dy++) {
            int dx = (int) Math.floor(Math.sqrt(r2 - dy * dy));
            g.fill(cx - dx, cy + dy, cx + dx + 1, cy + dy + 1, argb);
        }
    }

    private static void fillOval(GuiGraphicsExtractor g, int cx, int cy, int rx, int ry, int argb) {
        if (rx <= 0 || ry <= 0) {
            return;
        }
        for (int dy = -ry; dy <= ry; dy++) {
            double norm = (double) dy / ry;
            int dx = (int) Math.floor(rx * Math.sqrt(Math.max(0.0, 1.0 - norm * norm)));
            g.fill(cx - dx, cy + dy, cx + dx + 1, cy + dy + 1, argb);
        }
    }

    private static void drawCircleOutline(GuiGraphicsExtractor g, int cx, int cy, int r, int argb) {
        if (r <= 0) {
            return;
        }
        int steps = Math.max(24, r * 6);
        for (int i = 0; i < steps; i++) {
            double a = (2.0 * Math.PI * i) / steps;
            int px = cx + (int) Math.round(Math.cos(a) * r);
            int py = cy + (int) Math.round(Math.sin(a) * r);
            g.fill(px, py, px + 1, py + 1, argb);
        }
    }

    private void drawWoodButton(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            int mouseX,
            int mouseY,
            boolean enabled,
            int baseBg,
            Runnable action) {
        boolean hovered = enabled && r.contains(mouseX, mouseY);
        int bg = !enabled ? McUiPalette.DISABLED_BTN_BG : (hovered ? 0xFF8C6E52 : baseBg);
        g.fill(r.x(), r.y(), r.right(), r.bottom(), bg);
        g.outline(r.x(), r.y(), r.width(), r.height(), hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.WOOD_BORDER_DARK);
        g.centeredText(
                font,
                trim(label, Math.max(8, r.width() - 4)),
                r.x() + r.width() / 2,
                r.y() + Math.max(2, (r.height() - 8) / 2),
                McUiPalette.WOOD_HEADER_TEXT);
        hitZones.add(new HitZone(r, action, enabled));
    }

    private void drawStoneButton(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            int mouseX,
            int mouseY,
            boolean enabled,
            Runnable action) {
        boolean hovered = enabled && r.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                g, r.x(), r.y(), r.width(), r.height(), hovered, !enabled, McUiPalette.ACCENT_NONE);
        int textCol = enabled ? McUiPalette.TEXT_PRIMARY : McUiPalette.DISABLED_BTN_TEXT;
        String shown = trim(label, Math.max(8, r.width() - 4));
        int tx = r.x() + Math.max(2, (r.width() - font.width(shown)) / 2);
        int ty = r.y() + Math.max(2, (r.height() - 8) / 2);
        g.text(font, shown, tx, ty, textCol, false);
        hitZones.add(new HitZone(r, action, enabled));
    }

    private static void drawScaledItem(
            GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.item(stack, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }

    private static ItemStack resolveItemStack(String materialKey) {
        if (materialKey != null && !materialKey.isBlank()) {
            Identifier id = Identifier.tryParse(materialKey.trim().toLowerCase(Locale.ROOT));
            if (id != null) {
                Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.CHEST);
                if (item != Items.AIR) {
                    ItemStack stack = new ItemStack(item);
                    if (!stack.isEmpty()) {
                        return stack;
                    }
                }
            }
        }
        return new ItemStack(Items.CHEST);
    }

    private void playUiSound(String soundId, float volume, float pitch) {
        if (minecraft == null || minecraft.player == null || soundId == null || soundId.isBlank()) {
            return;
        }
        Identifier id = Identifier.tryParse(soundId);
        if (id == null) {
            return;
        }
        SoundEvent ev = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
        if (ev != null) {
            minecraft.player.playSound(ev, volume, pitch);
        }
    }

    private static int tierColor(String tier) {
        return switch (tier == null ? "" : tier.toUpperCase(Locale.ROOT)) {
            case "GRAND" -> TIER_GRAND_COLOR;
            case "MEDIUM" -> TIER_MEDIUM_COLOR;
            default -> TIER_SMALL_COLOR;
        };
    }

    private static int tierDarkPillColor(String tier) {
        return switch (tier == null ? "" : tier.toUpperCase(Locale.ROOT)) {
            case "GRAND" -> TIER_DARK_PILL_GRAND;
            case "MEDIUM" -> TIER_DARK_PILL_MEDIUM;
            default -> TIER_DARK_PILL_SMALL;
        };
    }

    private static int tierStoneTextColor(String tier) {
        return switch (tier == null ? "" : tier.toUpperCase(Locale.ROOT)) {
            case "GRAND" -> TIER_STONE_GRAND;
            case "MEDIUM" -> TIER_STONE_MEDIUM;
            default -> TIER_STONE_SMALL;
        };
    }

    private static String tierLabel(String tier) {
        return switch (tier == null ? "" : tier.toUpperCase(Locale.ROOT)) {
            case "GRAND" -> "特賞";
            case "MEDIUM" -> "中賞";
            default -> "小賞";
        };
    }

    private static String phaseBadgeLabel(String phase) {
        return switch (phase == null ? "" : phase.toUpperCase(Locale.ROOT)) {
            case "RESELECTING" -> "敗者再選択";
            case "ANIMATING_BATTLE" -> "⚔ コマ決戦中！";
            case "RESULT" -> "結果発表";
            default -> "お宝選択";
        };
    }

    private static int phaseBadgeBg(String phase) {
        return switch (phase == null ? "" : phase.toUpperCase(Locale.ROOT)) {
            case "RESELECTING" -> 0xFF6A4814;
            case "ANIMATING_BATTLE" -> 0xFF7A1C1C;
            case "RESULT" -> 0xFF1F5428;
            default -> 0xFF2B4A6E;
        };
    }

    private static String buildCompactRewardTags(EntryView entry) {
        StringBuilder sb = new StringBuilder();
        if (entry.coins() > 0) sb.append("+").append(entry.coins()).append("C");
        if (entry.proofs() > 0) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append("証+").append(entry.proofs());
        }
        if (entry.ticketCount() > 0) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append("券×").append(entry.ticketCount());
        }
        if (entry.combatSkillRollTier() > 0) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append("スキルT").append(entry.combatSkillRollTier());
        }
        return sb.toString();
    }

    private String trim(String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    private static int withAlpha(int argb, int alpha) {
        return ((Math.max(0, Math.min(255, alpha)) & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }
}
