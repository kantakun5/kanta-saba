package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.DragResult;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.fabric.client.raid.RaidHudOverlay;
import java.util.EnumMap;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * MMO-style drag-and-drop Combat HUD layout editor for free positioning, scaling, and opacity.
 */
public final class CombatHudLayoutScreen extends Screen {
    private static final int TOOLBAR_HEIGHT = 44;
    private static final int TOOLBAR_Y = 6;
    private static final int TOOLBAR_BOTTOM = TOOLBAR_Y + TOOLBAR_HEIGHT;
    private static final HudPart[] DRAW_ORDER = {
        HudPart.SKILL_BAR,
        HudPart.HINT_PANEL,
        HudPart.DUMMY_PANEL,
        HudPart.RAID_HUD,
        HudPart.RAID_BANNER
    };
    private static final HudPart[] HIT_ORDER = {
        HudPart.RAID_BANNER,
        HudPart.RAID_HUD,
        HudPart.DUMMY_PANEL,
        HudPart.HINT_PANEL,
        HudPart.SKILL_BAR
    };

    private final Screen returnScreen;
    private final EnumMap<HudPart, ScreenRect> partRects = new EnumMap<>(HudPart.class);
    private final EnumMap<HudPart, Button> partButtons = new EnumMap<>(HudPart.class);

    private HudPart selectedPart;
    private HudPart draggingPart;
    private double dragOffsetX;
    private double dragOffsetY;
    private boolean snappedX;
    private boolean snappedY;

    private int toolbarX;
    private int toolbarW;
    private int scaleLabelX;
    private int scaleLabelW;
    private int opacityLabelX;
    private int opacityLabelW;
    private int row2Y;

    public CombatHudLayoutScreen(Screen returnScreen) {
        this(returnScreen, HudPart.SKILL_BAR);
    }

    public CombatHudLayoutScreen(Screen returnScreen, HudPart initialPart) {
        super(Component.literal("HUD配置・サイズ編集"));
        this.returnScreen = returnScreen;
        this.selectedPart = initialPart != null ? initialPart : HudPart.SKILL_BAR;
    }

    @Override
    protected void init() {
        partButtons.clear();
        CombatClientSettings settings = CombatClientSettings.get();
        if (minecraft != null && minecraft.gameDirectory != null) {
            settings.ensureLoaded(minecraft.gameDirectory.toPath());
        }

        int maxToolbarW = DRAW_ORDER.length >= 4 ? 440 : 350;
        int maxFitW = Math.max(8, width - 8);
        toolbarW = Math.min(maxFitW, Math.min(Math.max(300, width - 12), maxToolbarW));
        toolbarX = Math.max(4, (width - toolbarW) / 2);
        int innerX = toolbarX + 4;
        int innerW = toolbarW - 8;
        int gap = 2;

        // Row 1: Dynamic part selectors + Reset All + Save (scales cleanly when new HudParts are added)
        int row1Y = TOOLBAR_Y + 2;
        int partCount = DRAW_ORDER.length;
        int totalButtons = partCount + 2;
        int avail1 = innerW - gap * (totalButtons - 1);
        int wSave = Math.max(30, Math.min(44, avail1 * 10 / 100));
        int wResetAll = Math.max(46, Math.min(58, avail1 * 14 / 100));
        int partsBudget = Math.max(partCount * 20, avail1 - wResetAll - wSave);
        if (partsBudget + wResetAll + wSave > avail1) {
            partsBudget = Math.max(partCount, avail1 - wResetAll - wSave);
        }
        int basePartW = partsBudget / partCount;
        int extraPartPx = partsBudget - basePartW * partCount;

        int rx = innerX;
        for (int i = 0; i < partCount; i++) {
            HudPart part = DRAW_ORDER[i];
            int btnW = basePartW + (i < extraPartPx ? 1 : 0);
            Button btn =
                    addRenderableWidget(
                            Button.builder(partLabel(part, btnW), b -> selectPart(part))
                                    .bounds(rx, row1Y, btnW, 18)
                                    .build());
            partButtons.put(part, btn);
            rx += btnW + gap;
        }
        addRenderableWidget(
                Button.builder(Component.literal("全リセット"), btn -> {
                            settings.resetAllHudLayouts();
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row1Y, wResetAll, 18)
                        .build());
        rx += wResetAll + gap;
        int finalSaveW = Math.max(24, (innerX + innerW) - rx);
        addRenderableWidget(
                Button.builder(Component.literal("保存"), btn -> onClose())
                        .bounds(rx, row1Y, finalSaveW, 18)
                        .build());

        // Row 2: Scale -/+ , Opacity -/+ , Align L/C/R , Reset Part
        row2Y = TOOLBAR_Y + 22;
        int pmW = Math.max(14, Math.min(18, innerW / 24));
        int alignW = Math.max(24, Math.min(28, innerW / 14));
        int alignCenterW = Math.max(30, Math.min(36, innerW / 11));
        int rem = innerW - pmW * 4 - (alignW * 3 + alignCenterW) - gap * 9;
        int lbl1W = rem / 2;
        int lbl2W = rem - lbl1W;

        rx = innerX;
        addRenderableWidget(
                Button.builder(Component.literal("-"), btn -> {
                            settings.stepHudScale(selectedPart, -CombatHudLayout.SCALE_STEP);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, pmW, 18)
                        .build());
        rx += pmW + gap;
        scaleLabelX = rx;
        scaleLabelW = lbl1W;
        rx += lbl1W + gap;
        addRenderableWidget(
                Button.builder(Component.literal("+"), btn -> {
                            settings.stepHudScale(selectedPart, CombatHudLayout.SCALE_STEP);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, pmW, 18)
                        .build());
        rx += pmW + gap;

        addRenderableWidget(
                Button.builder(Component.literal("-"), btn -> {
                            settings.stepHudOpacity(selectedPart, -CombatHudLayout.OPACITY_STEP);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, pmW, 18)
                        .build());
        rx += pmW + gap;
        opacityLabelX = rx;
        opacityLabelW = lbl2W;
        rx += lbl2W + gap;
        addRenderableWidget(
                Button.builder(Component.literal("+"), btn -> {
                            settings.stepHudOpacity(selectedPart, CombatHudLayout.OPACITY_STEP);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, pmW, 18)
                        .build());
        rx += pmW + gap;

        addRenderableWidget(
                Button.builder(Component.literal("左"), btn -> {
                            settings.alignHudX(selectedPart, 0.0f);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, alignW, 18)
                        .build());
        rx += alignW + gap;
        addRenderableWidget(
                Button.builder(Component.literal("中央"), btn -> {
                            settings.alignHudX(selectedPart, 0.5f);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, alignCenterW, 18)
                        .build());
        rx += alignCenterW + gap;
        addRenderableWidget(
                Button.builder(Component.literal("右"), btn -> {
                            settings.alignHudX(selectedPart, 1.0f);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, alignW, 18)
                        .build());
        rx += alignW + gap;
        addRenderableWidget(
                Button.builder(Component.literal("標準"), btn -> {
                            settings.resetHudPart(selectedPart);
                            refreshToolbarLabels();
                        })
                        .bounds(rx, row2Y, alignW, 18)
                        .build());

        refreshToolbarLabels();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x5E060B14);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        refreshToolbarLabels();
        CombatClientSettings settings = CombatClientSettings.get();
        if (minecraft != null && minecraft.gameDirectory != null) {
            settings.ensureLoaded(minecraft.gameDirectory.toPath());
        }

        // Subtle 32px grid lines
        for (int gx = 32; gx < width; gx += 32) {
            graphics.fill(gx, 0, gx + 1, height, 0x18FFFFFF);
        }
        for (int gy = 32; gy < height; gy += 32) {
            graphics.fill(0, gy, width, gy + 1, 0x18FFFFFF);
        }

        // Horizontal and vertical center guide lines (bright cyan when snapped during drag)
        int cx = width / 2;
        int cy = height / 2;
        if (snappedX) {
            graphics.fill(cx - 1, 0, cx + 1, height, 0xDD38BDF8);
        } else {
            graphics.fill(cx, 0, cx + 1, height, 0x3838BDF8);
        }
        if (snappedY) {
            graphics.fill(0, cy - 1, width, cy + 1, 0xDD38BDF8);
        } else {
            graphics.fill(0, cy, width, cy + 1, 0x3838BDF8);
        }

        // Render live HUD previews identically to gameplay
        CombatHudState hudState = CombatHudState.get();
        CombatStateSnapshot liveSnap = hudState.snapshot().orElse(null);
        CombatStateSnapshot skillSnap =
                liveSnap != null && liveSnap.isCombatMode() ? liveSnap : CombatHudOverlay.previewSnapshot();
        DummySnapshot dummySnap =
                liveSnap != null && liveSnap.dummy().active() ? liveSnap.dummy() : CombatHudOverlay.previewDummy();
        long now = System.currentTimeMillis();

        for (HudPart part : DRAW_ORDER) {
            partRects.put(
                    part,
                    renderPart(graphics, hudState, skillSnap, dummySnap, now, settings, part));
        }

        HudPart hovered = draggingPart != null ? draggingPart : partAt(mouseX, mouseY);
        for (HudPart part : DRAW_ORDER) {
            ScreenRect rect = partRects.get(part);
            if (rect == null || rect.width() <= 0 || rect.height() <= 0) {
                continue;
            }
            boolean selected = part == selectedPart;
            boolean isHovered = part == hovered;
            int frameColor = selected ? 0xFF38BDF8 : (isHovered ? 0xFFE2E8F0 : 0x8894A3B8);
            graphics.outline(rect.x() - 1, rect.y() - 1, rect.width() + 2, rect.height() + 2, frameColor);
            if (selected) {
                drawCornerHandle(graphics, rect.x() - 2, rect.y() - 2, 4, 0xFF38BDF8);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() - 2, 4, 0xFF38BDF8);
                drawCornerHandle(graphics, rect.x() - 2, rect.y() + rect.height() - 2, 4, 0xFF38BDF8);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() + rect.height() - 2, 4, 0xFF38BDF8);
            } else {
                drawCornerHandle(graphics, rect.x() - 1, rect.y() - 1, 3, 0xAA94A3B8);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() - 1, 3, 0xAA94A3B8);
                drawCornerHandle(graphics, rect.x() - 1, rect.y() + rect.height() - 2, 3, 0xAA94A3B8);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() + rect.height() - 2, 3, 0xAA94A3B8);
            }

            HudPartConfig cfg = settings.hudLayout(part);
            String pill = part.displayName() + " " + cfg.scalePercent() + "% 透" + cfg.opacityPercent() + "%";
            int pillW = font.width(pill) + 8;
            int pillH = 11;
            int px = Math.max(2, Math.min(Math.max(2, width - pillW - 2), rect.x()));
            int minPillTop = TOOLBAR_BOTTOM + 15;
            int pyAbove = rect.y() - pillH - 2;
            int pyBelow = rect.y() + rect.height() + 2;
            int py;
            if (pyAbove >= minPillTop) {
                py = pyAbove;
            } else if (pyBelow + pillH <= height - 2) {
                py = pyBelow;
            } else {
                py = Math.max(minPillTop, Math.min(Math.max(minPillTop, height - pillH - 2), rect.y() + 2));
            }
            graphics.fill(px, py, px + pillW, py + pillH, selected ? 0xE80C2238 : 0xD80B101A);
            graphics.outline(px, py, pillW, pillH, frameColor);
            graphics.text(font, pill, px + 4, py + 2, selected ? 0xFFE0F2FE : 0xFFCBD5E1, true);
        }

        // Floating toolbar card
        graphics.fill(toolbarX, TOOLBAR_Y, toolbarX + toolbarW, TOOLBAR_BOTTOM, 0xE40B111C);
        graphics.outline(toolbarX, TOOLBAR_Y, toolbarW, TOOLBAR_HEIGHT, 0xFF38BDF8);
        drawToolbarReadoutPill(graphics, scaleLabelX, row2Y, scaleLabelW, 18, scaleLabelText());
        drawToolbarReadoutPill(graphics, opacityLabelX, row2Y, opacityLabelW, 18, opacityLabelText());

        // Compact 1-line helper hint directly beneath the top toolbar
        String helper = "左ドラッグ:自由移動 / ホイール:拡縮 / 矢印:微調整 / Shift:スナップ解除";
        String trimmedHelper = trim(helper, Math.max(40, width - 16));
        int hw = font.width(trimmedHelper) + 10;
        int hx = (width - hw) / 2;
        int hy = TOOLBAR_BOTTOM + 2;
        graphics.fill(hx, hy, hx + hw, hy + 11, 0xCC080C14);
        graphics.centeredText(font, trimmedHelper, width / 2, hy + 2, 0xFFCBD5E1);

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 0) {
            HudPart hit = partAt(event.x(), event.y());
            if (hit != null) {
                selectedPart = hit;
                draggingPart = hit;
                ScreenRect rect = partRects.get(hit);
                dragOffsetX = event.x() - rect.x();
                dragOffsetY = event.y() - rect.y();
                snappedX = false;
                snappedY = false;
                refreshToolbarLabels();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingPart != null && event.button() == 0) {
            ScreenRect rect = partRects.get(draggingPart);
            if (rect != null) {
                double topLeftX = event.x() - dragOffsetX;
                double topLeftY = event.y() - dragOffsetY;
                boolean snap = !(isShiftHeld() || event.hasShiftDown());
                DragResult res =
                        CombatHudLayout.positionFromTopLeft(
                                width, height, rect.width(), rect.height(), topLeftX, topLeftY, snap);
                CombatClientSettings.get().setHudPositionTransient(draggingPart, res.xRatio(), res.yRatio());
                snappedX = res.snappedX();
                snappedY = res.snappedY();
                return true;
            }
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingPart != null) {
            draggingPart = null;
            snappedX = false;
            snappedY = false;
            CombatClientSettings.get().flush();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0) {
            HudPart target = partAt(mouseX, mouseY);
            if (target == null) {
                target = selectedPart;
            } else {
                selectedPart = target;
            }
            float delta = scrollY > 0.0 ? CombatHudLayout.SCALE_STEP : -CombatHudLayout.SCALE_STEP;
            CombatClientSettings.get().stepHudScale(target, delta);
            refreshToolbarLabels();
            return true;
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
        int dx = 0;
        int dy = 0;
        if (key == GLFW.GLFW_KEY_LEFT) {
            dx = -2;
        } else if (key == GLFW.GLFW_KEY_RIGHT) {
            dx = 2;
        } else if (key == GLFW.GLFW_KEY_UP) {
            dy = -2;
        } else if (key == GLFW.GLFW_KEY_DOWN) {
            dy = 2;
        }
        if (dx != 0 || dy != 0) {
            ScreenRect rect = partRects.get(selectedPart);
            if (rect != null) {
                CombatClientSettings settings = CombatClientSettings.get();
                HudPartConfig next =
                        CombatHudLayout.nudgePosition(
                                width,
                                height,
                                rect.width(),
                                rect.height(),
                                settings.hudLayout(selectedPart),
                                dx,
                                dy);
                settings.setHudLayout(selectedPart, next);
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        draggingPart = null;
        snappedX = false;
        snappedY = false;
        CombatClientSettings.get().flush();
        if (minecraft != null) {
            minecraft.gui.setScreen(returnScreen);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    public HudPart selectedPart() {
        return selectedPart;
    }

    public void selectPart(HudPart part) {
        if (part != null) {
            this.selectedPart = part;
            refreshToolbarLabels();
        }
    }

    public ScreenRect partRect(HudPart part) {
        return part == null ? null : partRects.get(part);
    }

    private HudPart partAt(double mx, double my) {
        for (HudPart part : HIT_ORDER) {
            ScreenRect rect = partRects.get(part);
            if (rect != null && rect.contains(mx, my)) {
                return part;
            }
        }
        return null;
    }

    private boolean isShiftHeld() {
        return minecraft != null && minecraft.hasShiftDown();
    }

    private ScreenRect renderPart(
            GuiGraphicsExtractor graphics,
            CombatHudState hudState,
            CombatStateSnapshot skillSnap,
            DummySnapshot dummySnap,
            long now,
            CombatClientSettings settings,
            HudPart part) {
        return switch (part) {
            case SKILL_BAR -> CombatHudOverlay.renderSkillBarAt(
                    graphics,
                    font,
                    hudState,
                    skillSnap,
                    width,
                    height,
                    now,
                    settings.hudLayout(HudPart.SKILL_BAR));
            case HINT_PANEL -> CombatHudOverlay.renderHintPanelAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hintMode(),
                    settings.hudLayout(HudPart.HINT_PANEL),
                    true);
            case DUMMY_PANEL -> CombatHudOverlay.renderDummyPanelAt(
                    graphics,
                    font,
                    width,
                    height,
                    dummySnap,
                    settings.hudLayout(HudPart.DUMMY_PANEL));
            case RAID_HUD -> RaidHudOverlay.renderRightPanelPreviewAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hudLayout(HudPart.RAID_HUD));
            case RAID_BANNER -> RaidHudOverlay.renderBannerPreviewAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hudLayout(HudPart.RAID_BANNER));
        };
    }

    private void refreshToolbarLabels() {
        for (var entry : partButtons.entrySet()) {
            Button btn = entry.getValue();
            if (btn != null) {
                btn.setMessage(partLabel(entry.getKey(), btn.getWidth()));
            }
        }
    }

    private Component partLabel(HudPart part, int buttonWidth) {
        String prefix = part == selectedPart ? "▶ " : "";
        String full = prefix + part.displayName();
        if (font == null || buttonWidth <= 0) {
            return Component.literal(full);
        }
        int maxTextW = Math.max(8, buttonWidth - 6);
        if (font.width(full) <= maxTextW) {
            return Component.literal(full);
        }
        String compactPrefix = part == selectedPart ? "▶" : "";
        String compact = compactPrefix + compactPartName(part);
        if (font.width(compact) <= maxTextW) {
            return Component.literal(compact);
        }
        return Component.literal(trim(compact, maxTextW));
    }

    private static String compactPartName(HudPart part) {
        return switch (part) {
            case SKILL_BAR -> "スキル";
            case HINT_PANEL -> "ガイド";
            case DUMMY_PANEL -> "かかし";
            case RAID_HUD -> "レイド";
            case RAID_BANNER -> "ボス";
        };
    }

    private String scaleLabelText() {
        HudPartConfig cfg = CombatClientSettings.get().hudLayout(selectedPart);
        return "サイズ:" + cfg.scalePercent() + "%";
    }

    private String opacityLabelText() {
        HudPartConfig cfg = CombatClientSettings.get().hudLayout(selectedPart);
        return "透明:" + cfg.opacityPercent() + "%";
    }

    private void drawToolbarReadoutPill(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String text) {
        g.fill(x, y, x + w, y + h, 0xD0131C2E);
        g.outline(x, y, w, h, 0xFF3B4861);
        g.centeredText(
                font,
                trim(text, Math.max(8, w - 4)),
                x + w / 2,
                y + (h - 8) / 2,
                0xFFE2E8F0);
    }

    private static void drawCornerHandle(
            GuiGraphicsExtractor g, int x, int y, int size, int color) {
        g.fill(x, y, x + size, y + size, color);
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
}
