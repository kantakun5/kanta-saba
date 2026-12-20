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
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.life.LifeHudOverlay;
import dev.fugu.companion.fabric.client.map.MapNavHudOverlay;
import dev.fugu.companion.fabric.client.map.MinimapHudOverlay;
import dev.fugu.companion.fabric.client.raid.RaidHudOverlay;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Unified MMO-style drag-and-drop HUD layout and Jukebox playback bar design editor.
 */
public final class CombatHudLayoutScreen extends Screen {
    private static final int TOOLBAR_HEIGHT_COMPACT_1ROW = 44;
    private static final int TOOLBAR_HEIGHT_JUKEBOX_1ROW = 64;
    // 2-row toolbar: Row1a/Row1b (part selectors split across two rows) + Row2 (scale/opacity/align) + action row
    // (全リセット/保存). Context Row3 (jukebox or minimap settings) adds one more row.
    private static final int TOOLBAR_HEIGHT_COMPACT_2ROW = 84;
    private static final int TOOLBAR_HEIGHT_JUKEBOX_2ROW = 104;
    private static final int TOOLBAR_Y = 6;
    private static final String HELPER_TEXT = "左ドラッグ:移動 / ホイール:拡縮 / 矢印:微調整 / Shift:解除";
    static final HudPart[] DRAW_ORDER = {
        HudPart.JUKEBOX_HUD,
        HudPart.SKILL_BAR,
        HudPart.HINT_PANEL,
        HudPart.DUMMY_PANEL,
        HudPart.TARGET_BAR,
        HudPart.RAID_HUD,
        HudPart.RAID_BANNER,
        HudPart.PET_HUD,
        HudPart.MINIMAP_HUD,
        HudPart.MAP_NAV_HUD,
        HudPart.LIFE_HUD
    };
    static final HudPart[] HIT_ORDER = {
        HudPart.LIFE_HUD,
        HudPart.MAP_NAV_HUD,
        HudPart.MINIMAP_HUD,
        HudPart.PET_HUD,
        HudPart.RAID_BANNER,
        HudPart.RAID_HUD,
        HudPart.TARGET_BAR,
        HudPart.DUMMY_PANEL,
        HudPart.HINT_PANEL,
        HudPart.SKILL_BAR,
        HudPart.JUKEBOX_HUD
    };

    private final Screen returnScreen;
    private final EnumMap<HudPart, ScreenRect> partRects = new EnumMap<>(HudPart.class);
    private final EnumMap<HudPart, Button> partButtons = new EnumMap<>(HudPart.class);
    private final List<Button> row1aButtons = new ArrayList<>();
    private final List<Button> row1bButtons = new ArrayList<>();
    private final List<Button> row2Buttons = new ArrayList<>();
    private final List<Button> row3Buttons = new ArrayList<>();
    private final List<Button> rowActionButtons = new ArrayList<>();

    private HudPart selectedPart;
    private HudPart draggingPart;
    private double dragOffsetX;
    private double dragOffsetY;
    private boolean snappedX;
    private boolean snappedY;
    private long lastRenderNanos;

    private int toolbarX;
    private int toolbarW;
    private Button jbStyleBtn;
    private Button jbCoverBtn;
    private Button jbVizBtn;
    private Button jbPosModeBtn;
    private Button mapShapeBtn;
    private Button mapRotationBtn;
    private Button mapCaveBtn;
    private Button mapZoomBtn;
    private int actionRowY;
    private boolean showAllPartsPreview;
    private Button showAllPartsBtn;
    private HudOverlapSolver.EditorOverlapReport currentOverlapReport;
    private int scaleLabelX;
    private int scaleLabelW;
    private int opacityLabelX;
    private int opacityLabelW;
    private int row2Y;

    public CombatHudLayoutScreen(Screen returnScreen) {
        this(returnScreen, HudPart.SKILL_BAR);
    }

    public CombatHudLayoutScreen(Screen returnScreen, HudPart initialPart) {
        super(Component.literal("HUD配置・デザイン編集"));
        this.returnScreen = returnScreen;
        this.selectedPart = initialPart != null ? initialPart : HudPart.SKILL_BAR;
    }

    @Override
    protected void init() {
        partButtons.clear();
        row1aButtons.clear();
        row1bButtons.clear();
        row2Buttons.clear();
        row3Buttons.clear();
        rowActionButtons.clear();
        CombatClientSettings settings = CombatClientSettings.get();
        if (minecraft != null && minecraft.gameDirectory != null) {
            settings.ensureLoaded(minecraft.gameDirectory.toPath());
            MapClientSettings.get().ensureLoaded(minecraft.gameDirectory.toPath());
        }
        // Suppress live map overlays while the editor draws its own previews.
        MinimapHudOverlay.setExternalEditorSuppressed(true);
        MapNavHudOverlay.setExternalEditorSuppressed(true);

        boolean twoPartRows = useTwoPartRows();
        // Keep width <= 348px in 2-row mode so default top-left PET_HUD (right=142) and top-right RAID_HUD (left=500)
        // stay completely clear of the floating toolbar at 640x360 while every part label remains unclipped.
        int maxToolbarW = twoPartRows ? 348 : (DRAW_ORDER.length >= 5 ? 440 : 350);
        int maxFitW = Math.max(8, width - 8);
        toolbarW = Math.min(maxFitW, Math.min(Math.max(300, width - 12), maxToolbarW));
        toolbarX = HudToolbarPlacement.toolbarX(width, toolbarW);
        int innerX = toolbarX + 4;
        int innerW = toolbarW - 8;
        int gap = 2;

        // Row 1 (or Row 1a + Row 1b when >= 6 parts): Part selectors + Reset All + Save
        int ty = toolbarY();
        int partCount = DRAW_ORDER.length;
        int rx;
        if (twoPartRows) {
            int row1aY = ty + 2;
            int row1bY = ty + 22;
            int row1aCount = (partCount + 1) / 2;
            int row1bCount = partCount - row1aCount;

            int avail1a = Math.max(row1aCount, innerW - gap * (row1aCount - 1));
            int base1aW = avail1a / row1aCount;
            int extra1a = avail1a - base1aW * row1aCount;
            rx = innerX;
            for (int i = 0; i < row1aCount; i++) {
                HudPart part = DRAW_ORDER[i];
                int btnW = base1aW + (i < extra1a ? 1 : 0);
                Button btn =
                        addRenderableWidget(
                                Button.builder(partLabel(part, btnW), b -> selectPart(part))
                                        .bounds(rx, row1aY, btnW, 18)
                                        .build());
                partButtons.put(part, btn);
                row1aButtons.add(btn);
                rx += btnW + gap;
            }

            // Row1b: remaining parts only. 全リセット/保存 live on the compact action
            // row below Row2/context so every part label fits at 640x360 (no clipping).
            int avail1b = Math.max(row1bCount, innerW - gap * (row1bCount - 1));
            int base1bW = row1bCount > 0 ? avail1b / row1bCount : 0;
            int extra1b = row1bCount > 0 ? avail1b - base1bW * row1bCount : 0;
            rx = innerX;
            for (int i = 0; i < row1bCount; i++) {
                HudPart part = DRAW_ORDER[row1aCount + i];
                int btnW = base1bW + (i < extra1b ? 1 : 0);
                Button btn =
                        addRenderableWidget(
                                Button.builder(partLabel(part, btnW), b -> selectPart(part))
                                        .bounds(rx, row1bY, btnW, 18)
                                        .build());
                partButtons.put(part, btn);
                row1bButtons.add(btn);
                rx += btnW + gap;
            }
            // Compact action row (y synced in syncToolbarPositions):
            // 全表示: OFF/ON | 全リセット | 保存 | ← メニュー. At 640x360 (innerW=340) the widths are
            // 98/76/74/86px, so every label fits without clipping.
            int actionAvail = Math.max(4, innerW - gap * 3);
            int wShowAllWide = Math.max(1, actionAvail * 29 / 100);
            int wResetAllWide = Math.max(1, actionAvail * 23 / 100);
            int wSaveWide = Math.max(1, actionAvail * 22 / 100);
            int wBackWide = Math.max(1, actionAvail - wShowAllWide - wResetAllWide - wSaveWide);
            int actionPlaceholderY = ty + 62;
            showAllPartsBtn =
                    addRenderableWidget(
                            Button.builder(
                                            Component.literal(showAllPartsLabel(wShowAllWide)),
                                            btn -> setShowAllPartsPreview(!showAllPartsPreview))
                                    .bounds(innerX, actionPlaceholderY, wShowAllWide, 18)
                                    .build());
            rowActionButtons.add(showAllPartsBtn);
            rowActionButtons.add(
                    addRenderableWidget(
                            Button.builder(Component.literal("全リセット"), btn -> {
                                        settings.resetAllHudLayouts();
                                        MapClientSettings.get().resetToDefaults();
                                        refreshToolbarLabels();
                                    })
                                    .bounds(
                                            innerX + wShowAllWide + gap,
                                            actionPlaceholderY,
                                            wResetAllWide,
                                            18)
                                    .build()));
            rowActionButtons.add(
                    addRenderableWidget(
                            Button.builder(Component.literal("保存"), btn -> onClose())
                                    .bounds(
                                            innerX + wShowAllWide + gap + wResetAllWide + gap,
                                            actionPlaceholderY,
                                            wSaveWide,
                                            18)
                                    .build()));
            rowActionButtons.add(
                    addRenderableWidget(
                            HubBackButtons.create(
                                    this,
                                    new BackToMenuButtonMath.Rect(
                                            innerX + wShowAllWide + gap + wResetAllWide + gap + wSaveWide + gap,
                                            actionPlaceholderY,
                                            wBackWide,
                                            18),
                                    "hud_layout",
                                    () -> {
                                        draggingPart = null;
                                        snappedX = false;
                                        snappedY = false;
                                        CombatClientSettings.get().flush();
                                        MapClientSettings.get().flush();
                                        MinimapHudOverlay.setExternalEditorSuppressed(false);
                                        MapNavHudOverlay.setExternalEditorSuppressed(false);
                                    })));
        } else {
            int row1Y = ty + 2;
            int totalButtons = partCount + 4;
            int avail1 = Math.max(totalButtons, innerW - gap * (totalButtons - 1));
            int wSave = Math.max(30, Math.min(44, avail1 * 9 / 100));
            int wResetAll = Math.max(44, Math.min(56, avail1 * 12 / 100));
            int wShowAll = Math.max(40, Math.min(62, avail1 * 15 / 100));
            int wBack = Math.max(48, Math.min(74, avail1 * 13 / 100));
            int partsBudget = Math.max(partCount * 20, avail1 - wShowAll - wResetAll - wSave - wBack);
            if (partsBudget + wShowAll + wResetAll + wSave + wBack > avail1) {
                partsBudget = Math.max(partCount, avail1 - wShowAll - wResetAll - wSave - wBack);
            }
            int basePartW = partsBudget / partCount;
            int extraPartPx = partsBudget - basePartW * partCount;

            rx = innerX;
            for (int i = 0; i < partCount; i++) {
                HudPart part = DRAW_ORDER[i];
                int btnW = basePartW + (i < extraPartPx ? 1 : 0);
                Button btn =
                        addRenderableWidget(
                                Button.builder(partLabel(part, btnW), b -> selectPart(part))
                                        .bounds(rx, row1Y, btnW, 18)
                                        .build());
                partButtons.put(part, btn);
                row1aButtons.add(btn);
                rx += btnW + gap;
            }
            showAllPartsBtn =
                    addRenderableWidget(
                            Button.builder(
                                            Component.literal(showAllPartsLabel(wShowAll)),
                                            btn -> setShowAllPartsPreview(!showAllPartsPreview))
                                    .bounds(rx, row1Y, wShowAll, 18)
                                    .build());
            row1aButtons.add(showAllPartsBtn);
            rx += wShowAll + gap;
            row1aButtons.add(
                    addRenderableWidget(
                            Button.builder(Component.literal("全リセット"), btn -> {
                                        settings.resetAllHudLayouts();
                                        MapClientSettings.get().resetToDefaults();
                                        refreshToolbarLabels();
                                    })
                                    .bounds(rx, row1Y, wResetAll, 18)
                                    .build()));
            rx += wResetAll + gap;
            row1aButtons.add(
                    addRenderableWidget(
                            Button.builder(Component.literal("保存"), btn -> onClose())
                                    .bounds(rx, row1Y, wSave, 18)
                                    .build()));
            rx += wSave + gap;
            int finalBackW = Math.max(1, (innerX + innerW) - rx);
            row1aButtons.add(
                    addRenderableWidget(
                            HubBackButtons.create(
                                    this,
                                    new BackToMenuButtonMath.Rect(rx, row1Y, finalBackW, 18),
                                    "hud_layout",
                                    () -> {
                                        draggingPart = null;
                                        snappedX = false;
                                        snappedY = false;
                                        CombatClientSettings.get().flush();
                                        MapClientSettings.get().flush();
                                        MinimapHudOverlay.setExternalEditorSuppressed(false);
                                        MapNavHudOverlay.setExternalEditorSuppressed(false);
                                    })));
        }

        // Row 2: Scale -/+ , Opacity -/+ , Align L/C/R , Reset Part
        row2Y = ty + (twoPartRows ? 42 : 22);
        int pmW = Math.max(14, Math.min(18, innerW / 24));
        int alignW = Math.max(24, Math.min(28, innerW / 14));
        int alignCenterW = Math.max(30, Math.min(36, innerW / 11));
        int rem = Math.max(0, innerW - pmW * 4 - (alignW * 3 + alignCenterW) - gap * 9);
        int lbl1W = rem / 2;
        int lbl2W = rem - lbl1W;

        rx = innerX;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("-"), btn -> {
                                    settings.stepHudScale(selectedPart, -CombatHudLayout.SCALE_STEP);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, pmW, 18)
                                .build()));
        rx += pmW + gap;
        scaleLabelX = rx;
        scaleLabelW = lbl1W;
        rx += lbl1W + gap;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("+"), btn -> {
                                    settings.stepHudScale(selectedPart, CombatHudLayout.SCALE_STEP);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, pmW, 18)
                                .build()));
        rx += pmW + gap;

        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("-"), btn -> {
                                    settings.stepHudOpacity(selectedPart, -CombatHudLayout.OPACITY_STEP);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, pmW, 18)
                                .build()));
        rx += pmW + gap;
        opacityLabelX = rx;
        opacityLabelW = lbl2W;
        rx += lbl2W + gap;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("+"), btn -> {
                                    settings.stepHudOpacity(selectedPart, CombatHudLayout.OPACITY_STEP);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, pmW, 18)
                                .build()));
        rx += pmW + gap;

        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("左"), btn -> {
                                    seedJukeboxCustomFromDisplayedRect(settings, selectedPart);
                                    settings.alignHudX(selectedPart, 0.0f);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, alignW, 18)
                                .build()));
        rx += alignW + gap;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("中央"), btn -> {
                                    seedJukeboxCustomFromDisplayedRect(settings, selectedPart);
                                    settings.alignHudX(selectedPart, 0.5f);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, alignCenterW, 18)
                                .build()));
        rx += alignCenterW + gap;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("右"), btn -> {
                                    seedJukeboxCustomFromDisplayedRect(settings, selectedPart);
                                    settings.alignHudX(selectedPart, 1.0f);
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, alignW, 18)
                                .build()));
        rx += alignW + gap;
        row2Buttons.add(
                addRenderableWidget(
                        Button.builder(Component.literal("標準"), btn -> {
                                    settings.resetHudPart(selectedPart);
                                    if (selectedPart == HudPart.MINIMAP_HUD) {
                                        MapClientSettings.get().resetToDefaults();
                                    }
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row2Y, alignW, 18)
                                .build()));

        // Row 3: Jukebox playback bar design controls (visible only when JUKEBOX_HUD is selected)
        int row3Y = row2Y + 20;
        int avail3 = innerW - gap * 3;
        int wStyle = avail3 * 41 / 100;
        int wCover = avail3 * 20 / 100;
        int wViz = avail3 * 19 / 100;
        int wPos = avail3 - wStyle - wCover - wViz;

        rx = innerX;
        jbStyleBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    settings.cycleJukeboxHudStyle();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, wStyle, 18)
                                .build());
        row3Buttons.add(jbStyleBtn);
        rx += wStyle + gap;
        jbCoverBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    settings.toggleJukeboxHudShowCover();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, wCover, 18)
                                .build());
        row3Buttons.add(jbCoverBtn);
        rx += wCover + gap;
        jbVizBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    settings.toggleJukeboxHudShowVisualizer();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, wViz, 18)
                                .build());
        row3Buttons.add(jbVizBtn);
        rx += wViz + gap;
        jbPosModeBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    settings.toggleJukeboxHudCustomPosition();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, wPos, 18)
                                .build());
        row3Buttons.add(jbPosModeBtn);

        // Row 3 (MINIMAP_HUD selected only): 4 minimap settings editing MapClientSettings
        // directly (形状 / 回転 / 洞窟 / ズーム). Shown instead of the jukebox controls.
        int mapBtnAvail = Math.max(4, innerW - gap * 3);
        int mapBtnW = mapBtnAvail / 4;
        int mapBtnExtra = mapBtnAvail - mapBtnW * 4;
        rx = innerX;
        mapShapeBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    MapClientSettings.get().cycleShape();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, mapBtnW + (mapBtnExtra > 0 ? 1 : 0), 18)
                                .build());
        row3Buttons.add(mapShapeBtn);
        rx += mapBtnW + (mapBtnExtra > 0 ? 1 : 0) + gap;
        mapRotationBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    MapClientSettings.get().cycleRotation();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, mapBtnW + (mapBtnExtra > 1 ? 1 : 0), 18)
                                .build());
        row3Buttons.add(mapRotationBtn);
        rx += mapBtnW + (mapBtnExtra > 1 ? 1 : 0) + gap;
        mapCaveBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    MapClientSettings.get().cycleCaveMode();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, mapBtnW + (mapBtnExtra > 2 ? 1 : 0), 18)
                                .build());
        row3Buttons.add(mapCaveBtn);
        rx += mapBtnW + (mapBtnExtra > 2 ? 1 : 0) + gap;
        mapZoomBtn =
                addRenderableWidget(
                        Button.builder(Component.empty(), btn -> {
                                    MapClientSettings.get().cycleZoom();
                                    refreshToolbarLabels();
                                })
                                .bounds(rx, row3Y, Math.max(1, (innerX + innerW) - rx), 18)
                                .build());
        row3Buttons.add(mapZoomBtn);

        refreshToolbarLabels();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(graphics, width, height);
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

        // Horizontal and vertical center guide lines (warm oak gold when snapped during drag)
        int cx = width / 2;
        int cy = height / 2;
        int guideIdle = (0x38 << 24) | (McUiPalette.CREATIVE_TAB_GOLD & 0x00FFFFFF);
        if (snappedX) {
            graphics.fill(cx - 1, 0, cx + 1, height, McUiPalette.CREATIVE_TAB_GOLD);
        } else {
            graphics.fill(cx, 0, cx + 1, height, guideIdle);
        }
        if (snappedY) {
            graphics.fill(0, cy - 1, width, cy + 1, McUiPalette.CREATIVE_TAB_GOLD);
        } else {
            graphics.fill(0, cy, width, cy + 1, guideIdle);
        }

        // Render live HUD previews identically to gameplay
        CombatHudState hudState = CombatHudState.get();
        CombatStateSnapshot liveSnap = hudState.snapshot().orElse(null);
        CombatStateSnapshot skillSnap =
                liveSnap != null && liveSnap.isCombatMode() ? liveSnap : CombatHudOverlay.previewSnapshot();
        DummySnapshot dummySnap =
                liveSnap != null && liveSnap.dummy().active() ? liveSnap.dummy() : CombatHudOverlay.previewDummy();
        TargetSnapshot targetSnap =
                liveSnap != null && liveSnap.target().active() ? liveSnap.target() : CombatHudOverlay.previewTarget();
        long now = System.currentTimeMillis();
        long nowNanos = System.nanoTime();
        double dtSec = lastRenderNanos == 0L ? (1.0 / 60.0) : (nowNanos - lastRenderNanos) / 1_000_000_000.0;
        lastRenderNanos = nowNanos;

        partRects.clear();
        List<HudPart> visibleOrder = new ArrayList<>(DRAW_ORDER.length);
        for (HudPart part : DRAW_ORDER) {
            if (part != selectedPart && isPartVisibleInPreview(part)) {
                visibleOrder.add(part);
            }
        }
        if (isPartVisibleInPreview(selectedPart)) {
            visibleOrder.add(selectedPart);
        }
        for (HudPart part : visibleOrder) {
            partRects.put(
                    part,
                    renderPart(
                            graphics,
                            hudState,
                            skillSnap,
                            dummySnap,
                            targetSnap,
                            now,
                            dtSec,
                            settings,
                            part));
        }
        HudOverlapSolver.EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(partRects);
        currentOverlapReport = report;

        HudToolbarPlacement.Placement placement = toolbarPlacement();
        int ty = placement.toolbarY();
        int toolbarH = toolbarHeight();
        int hy = placement.helperY();
        int helperW = measuredHelperWidth();
        int helperX = helperW > 0 ? (width - helperW) / 2 : 0;
        int exclX;
        int exclW;
        int exclY;
        int exclH;
        if (hy >= 0 && helperW > 0) {
            int exclLeft = Math.min(toolbarX, helperX) - 2;
            int exclRight = Math.max(toolbarX + toolbarW, helperX + helperW) + 2;
            int exclTop = Math.min(ty, hy) - 2;
            int exclBottom = Math.max(ty + toolbarH, hy + 11) + 2;
            exclX = exclLeft;
            exclW = exclRight - exclLeft;
            exclY = exclTop;
            exclH = exclBottom - exclTop;
        } else {
            exclX = toolbarX - 2;
            exclW = toolbarW + 4;
            exclY = ty - 2;
            exclH = toolbarH + 4;
        }
        int belowExclY = exclY + exclH;

        HudPart hovered =
                draggingPart != null
                        ? draggingPart
                        : (rectsOverlap(mouseX, mouseY, 1, 1, exclX, exclY, exclW, exclH)
                                ? null
                                : partAt(mouseX, mouseY));
        for (HudPart part : visibleOrder) {
            ScreenRect rect = partRects.get(part);
            if (rect == null || rect.width() <= 0 || rect.height() <= 0) {
                continue;
            }
            boolean selected = part == selectedPart;
            boolean isHovered = part == hovered;
            List<HudPart> others =
                    report != null && report.overlapsByPart() != null ? report.overlapsByPart().get(part) : null;
            boolean hasOverlap = others != null && !others.isEmpty();
            int frameIdle = (0x88 << 24) | (McUiPalette.SLOT_TILE_OUTLINE & 0x00FFFFFF);
            int frameColor =
                    selected
                            ? McUiPalette.CREATIVE_TAB_GOLD
                            : (hasOverlap
                                    ? McUiPalette.BAR_LOW
                                    : (isHovered ? McUiPalette.PANEL_BEVEL_LIGHT : frameIdle));
            graphics.outline(rect.x() - 1, rect.y() - 1, rect.width() + 2, rect.height() + 2, frameColor);
            if (hasOverlap && selected) {
                graphics.outline(
                        rect.x() - 2, rect.y() - 2, rect.width() + 4, rect.height() + 4, McUiPalette.BAR_LOW);
            }
            if (selected) {
                drawCornerHandle(graphics, rect.x() - 2, rect.y() - 2, 4, McUiPalette.CREATIVE_TAB_GOLD);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() - 2, 4, McUiPalette.CREATIVE_TAB_GOLD);
                drawCornerHandle(graphics, rect.x() - 2, rect.y() + rect.height() - 2, 4, McUiPalette.CREATIVE_TAB_GOLD);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() + rect.height() - 2, 4, McUiPalette.CREATIVE_TAB_GOLD);
            } else {
                int handleIdle = (0xAA << 24) | (McUiPalette.SLOT_TILE_OUTLINE & 0x00FFFFFF);
                drawCornerHandle(graphics, rect.x() - 1, rect.y() - 1, 3, handleIdle);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() - 1, 3, handleIdle);
                drawCornerHandle(graphics, rect.x() - 1, rect.y() + rect.height() - 2, 3, handleIdle);
                drawCornerHandle(graphics, rect.x() + rect.width() - 2, rect.y() + rect.height() - 2, 3, handleIdle);
            }

            boolean showPill = selected || isHovered;
            if (!showPill) {
                continue;
            }
            HudPartConfig cfg = settings.hudLayout(part);
            String pill = part.displayName() + " 拡大" + cfg.scalePercent() + "% 透明" + cfg.opacityPercent() + "%";
            if (hasOverlap) {
                pill = pill + " ⚠重なり:" + others.get(0).displayName();
            }
            pill = trim(pill, Math.max(8, width - 16));
            int pillW = Math.min(Math.max(1, width - 8), font.width(pill) + 8);
            int pillH = 12;
            int px = Math.max(2, Math.min(width - pillW - 2, rect.x()));
            int pyAbove = rect.y() - pillH - 2;
            int pyBelow = rect.y() + rect.height() + 2;
            boolean aboveOk = pyAbove >= 2 && !rectsOverlap(px, pyAbove, pillW, pillH, exclX, exclY, exclW, exclH);
            boolean belowOk =
                    pyBelow + pillH <= height - 2
                            && !rectsOverlap(px, pyBelow, pillW, pillH, exclX, exclY, exclW, exclH);
            int py;
            if (aboveOk) {
                py = pyAbove;
            } else if (belowOk) {
                py = pyBelow;
            } else if (belowExclY + pillH <= height - 2) {
                py = belowExclY;
            } else {
                py = Math.max(2, Math.min(Math.max(2, height - pillH - 2), rect.y() + 2));
            }
            graphics.fill(px, py, px + pillW, py + pillH, selected ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.PANEL_BG);
            int pillOutline =
                    selected ? McUiPalette.CREATIVE_TAB_GOLD : (hasOverlap ? McUiPalette.BAR_LOW : McUiPalette.CARD_OUTLINE);
            graphics.outline(px, py, pillW, pillH, pillOutline);
            graphics.text(font, pill, px + 4, py + 2, McUiPalette.TEXT_PRIMARY, false);
        }

        // Floating toolbar card (stone panel, MC UI v2)
        McGuiChrome.drawTexturedContainerPanel(graphics, toolbarX, ty, toolbarW, toolbarH);
        drawToolbarReadoutPill(graphics, scaleLabelX, row2Y, scaleLabelW, 18, scaleLabelText());
        drawToolbarReadoutPill(graphics, opacityLabelX, row2Y, opacityLabelW, 18, opacityLabelText());

        // Compact 1-line helper hint beside the toolbar (omitted when it would leave the screen
        // or overlap the preview; width/position match the placement resolution above).
        if (hy >= 0 && helperW > 0) {
            String trimmedHelper = trimmedHelperText();
            graphics.fill(helperX, hy, helperX + helperW, hy + 11, McUiPalette.COUNTER_BG);
            graphics.outline(helperX, hy, helperW, 11, McUiPalette.PANEL_OUTLINE);
            graphics.centeredText(font, trimmedHelper, width / 2, hy + 2, McUiPalette.DARK_TEXT_PRIMARY);
        }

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
                CombatClientSettings settings = CombatClientSettings.get();
                ScreenRect rect = partRects.get(hit);
                if (hit == HudPart.JUKEBOX_HUD && !settings.jukeboxHudCustomPosition() && rect != null) {
                    ScreenRect customRect = seedJukeboxCustomFromDisplayedRect(settings, hit);
                    if (customRect != null) {
                        partRects.put(hit, customRect);
                        rect = customRect;
                    }
                }
                dragOffsetX = Math.max(0.0, Math.min(rect.width(), event.x() - rect.x()));
                dragOffsetY = Math.max(0.0, Math.min(rect.height(), event.y() - rect.y()));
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
                CombatClientSettings settings = CombatClientSettings.get();
                int dragW = rect.width();
                int dragH = rect.height();
                if (draggingPart == HudPart.JUKEBOX_HUD) {
                    ScreenRect customSize = computeJukeboxCustomRect(settings);
                    dragW = customSize.width();
                    dragH = customSize.height();
                }
                double topLeftX = event.x() - dragOffsetX;
                double topLeftY = event.y() - dragOffsetY;
                boolean snap = !(isShiftHeld() || event.hasShiftDown());
                DragResult res =
                        CombatHudLayout.positionFromTopLeft(
                                width, height, dragW, dragH, topLeftX, topLeftY, snap);
                settings.setHudPositionTransient(draggingPart, res.xRatio(), res.yRatio());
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
                if (selectedPart == HudPart.JUKEBOX_HUD && !settings.jukeboxHudCustomPosition()) {
                    ScreenRect seeded = seedJukeboxCustomFromDisplayedRect(settings, selectedPart);
                    if (seeded != null) {
                        partRects.put(selectedPart, seeded);
                        rect = seeded;
                    }
                }
                HudPartConfig next =
                        CombatHudLayout.nudgePosition(
                                width,
                                height,
                                rect.width(),
                                rect.height(),
                                settings.hudLayout(selectedPart),
                                dx,
                                dy);
                settings.setHudPosition(selectedPart, next.xRatio(), next.yRatio());
                return true;
            }
        }
        return super.keyPressed(event);
    }

    private ScreenRect computeJukeboxCustomRect(CombatClientSettings settings) {
        JukeboxHudLayout.HudLayout customLayout = JukeboxHudLayout.computeStyled(
                JukeboxHudLayout.HudContext.simple(width, height),
                settings.jukeboxHudStyle(),
                settings.jukeboxHudShowCover(),
                settings.jukeboxHudShowVisualizer(),
                true,
                settings.hudLayout(HudPart.JUKEBOX_HUD));
        var p = customLayout.hudPanel();
        return new ScreenRect(p.x(), p.y(), p.width(), p.height());
    }

    private ScreenRect seedJukeboxCustomFromDisplayedRect(CombatClientSettings settings, HudPart part) {
        if (part != HudPart.JUKEBOX_HUD || settings.jukeboxHudCustomPosition()) {
            return partRects.get(part);
        }
        ScreenRect displayed = partRects.get(HudPart.JUKEBOX_HUD);
        ScreenRect customSize = computeJukeboxCustomRect(settings);
        if (displayed != null) {
            DragResult seeded =
                    CombatHudLayout.positionFromTopLeft(
                            width,
                            height,
                            customSize.width(),
                            customSize.height(),
                            displayed.x(),
                            displayed.y(),
                            false);
            settings.setJukeboxHudCustomPosition(true);
            settings.setHudPositionTransient(HudPart.JUKEBOX_HUD, seeded.xRatio(), seeded.yRatio());
        } else {
            settings.setJukeboxHudCustomPosition(true);
        }
        return computeJukeboxCustomRect(settings);
    }

    @Override
    public void onClose() {
        draggingPart = null;
        snappedX = false;
        snappedY = false;
        CombatClientSettings.get().flush();
        MapClientSettings.get().flush();
        MinimapHudOverlay.setExternalEditorSuppressed(false);
        MapNavHudOverlay.setExternalEditorSuppressed(false);
        if (minecraft != null) {
            minecraft.gui.setScreen(returnScreen);
        }
    }

    @Override
    public void removed() {
        draggingPart = null;
        snappedX = false;
        snappedY = false;
        CombatClientSettings.get().flush();
        MapClientSettings.get().flush();
        MinimapHudOverlay.setExternalEditorSuppressed(false);
        MapNavHudOverlay.setExternalEditorSuppressed(false);
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    public HudPart selectedPart() {
        return selectedPart;
    }

    public boolean isShowAllPartsPreview() {
        return showAllPartsPreview;
    }

    public void setShowAllPartsPreview(boolean showAll) {
        this.showAllPartsPreview = showAll;
        partRects.keySet().removeIf(p -> !isPartVisibleInPreview(p));
        HudOverlapSolver.EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(partRects);
        currentOverlapReport = report;
        refreshToolbarLabels();
    }

    public Map<HudPart, List<HudPart>> currentOverlaps() {
        HudOverlapSolver.EditorOverlapReport report = currentOverlapReport;
        if (report == null || report.overlapsByPart() == null) {
            return new EnumMap<>(HudPart.class);
        }
        EnumMap<HudPart, List<HudPart>> copy = new EnumMap<>(HudPart.class);
        for (Map.Entry<HudPart, List<HudPart>> entry : report.overlapsByPart().entrySet()) {
            if (entry.getKey() != null) {
                copy.put(entry.getKey(), entry.getValue() == null ? List.of() : List.copyOf(entry.getValue()));
            }
        }
        return copy;
    }

    public int currentOverlapPairCount() {
        return currentOverlapReport != null ? currentOverlapReport.pairCount() : 0;
    }

    public void selectPart(HudPart part) {
        if (part != null) {
            this.selectedPart = part;
            partRects.keySet().removeIf(p -> !isPartVisibleInPreview(p));
            HudOverlapSolver.EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(partRects);
            currentOverlapReport = report;
            refreshToolbarLabels();
        }
    }

    public ScreenRect partRect(HudPart part) {
        return part == null ? null : partRects.get(part);
    }

    private static boolean useTwoPartRows() {
        return DRAW_ORDER.length >= 6;
    }

    private static boolean isRaidPart(HudPart part) {
        return part == HudPart.RAID_HUD || part == HudPart.RAID_BANNER;
    }

    public static boolean isPartVisibleInPreview(HudPart part, HudPart selectedPart, boolean showAllParts) {
        if (part == null) {
            return false;
        }
        if (showAllParts) {
            return true;
        }
        if (isRaidPart(selectedPart)) {
            // レイド中はミニマップ非表示（確定仕様）に合わせ、MINIMAP_HUD のみ隠す。
            // DUMMY_PANEL / JUKEBOX_HUD / MAP_NAV_HUD 等は実戦レイド中の重なりが見えるよう残す。
            return part != HudPart.MINIMAP_HUD;
        }
        return part != HudPart.RAID_HUD && part != HudPart.RAID_BANNER;
    }

    private boolean isPartVisibleInPreview(HudPart part) {
        return isPartVisibleInPreview(part, selectedPart, showAllPartsPreview);
    }

    private boolean hasContextRow() {
        return selectedPart == HudPart.JUKEBOX_HUD || selectedPart == HudPart.MINIMAP_HUD;
    }

    private HudToolbarPlacement.Placement toolbarPlacement() {
        // Top-center/top parts (MAP_NAV_HUD, TARGET_BAR, RAID_BANNER, RAID_HUD) would sit
        // behind the top toolbar, so they always force the toolbar to the bottom.
        // MINIMAP_HUD instead resolves dynamically against its actual preview rect
        // (B-242j C1): the top candidate is kept when it clears the framed preview.
        boolean forceBottom =
                selectedPart == HudPart.MAP_NAV_HUD
                        || selectedPart == HudPart.TARGET_BAR
                        || selectedPart == HudPart.RAID_BANNER
                        || selectedPart == HudPart.RAID_HUD;
        ScreenRect previewRect =
                selectedPart == HudPart.MINIMAP_HUD ? minimapPreviewRect() : null;
        return HudToolbarPlacement.resolve(
                width, height, toolbarW, toolbarHeight(), TOOLBAR_Y, forceBottom, previewRect, 2, measuredHelperWidth());
    }

    private String trimmedHelperText() {
        if (font == null) {
            return "";
        }
        HudOverlapSolver.EditorOverlapReport report = currentOverlapReport;
        String text =
                report != null && report.pairCount() > 0
                        ? "⚠重なり" + report.pairCount() + "組(実戦は自動退避) | " + HELPER_TEXT
                        : HELPER_TEXT;
        return trim(text, Math.max(1, Math.min(width - 4, Math.max(40, width - 16))));
    }

    /** Measured helper width, or {@code -1} when no font is available (helper omitted). */
    private int measuredHelperWidth() {
        if (font == null) {
            return -1;
        }
        return font.width(trimmedHelperText()) + 10;
    }

    private int toolbarY() {
        return toolbarPlacement().toolbarY();
    }

    private ScreenRect minimapPreviewRect() {
        int[] base =
                minecraft != null
                        ? MinimapHudOverlay.measureBaseSize(minecraft)
                        : MinimapHudOverlay.measureBaseSize();
        HudPartConfig cfg = CombatClientSettings.get().hudLayout(HudPart.MINIMAP_HUD);
        ScreenRect raw =
                CombatHudLayout.computeRect(
                        width, height, base[0], base[1], CombatClientSettings.get().hudLayout(HudPart.MINIMAP_HUD));
        CombatHudLayout.ViewportFitRect fit =
                CombatHudLayout.computeViewportFitRect(width, height, base[0], base[1], cfg);
        return fit.effectiveScale() < cfg.scale() ? fit.rect() : raw;
    }

    private int toolbarHeight() {
        boolean twoPartRows = useTwoPartRows();
        if (hasContextRow()) {
            return twoPartRows ? TOOLBAR_HEIGHT_JUKEBOX_2ROW : TOOLBAR_HEIGHT_JUKEBOX_1ROW;
        }
        return twoPartRows ? TOOLBAR_HEIGHT_COMPACT_2ROW : TOOLBAR_HEIGHT_COMPACT_1ROW;
    }

    private static boolean rectsOverlap(
            int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
        return ax < bx + bw && bx < ax + aw && ay < by + bh && by < ay + ah;
    }

    private void syncToolbarPositions() {
        int ty = toolbarY();
        int row1aY = ty + 2;
        int row1bY = ty + 22;
        row2Y = ty + (useTwoPartRows() ? 42 : 22);
        int row3Y = row2Y + 20;
        actionRowY = hasContextRow() ? row3Y + 20 : row2Y + 20;
        for (Button btn : row1aButtons) {
            btn.setY(row1aY);
        }
        for (Button btn : row1bButtons) {
            btn.setY(row1bY);
        }
        for (Button btn : row2Buttons) {
            btn.setY(row2Y);
        }
        for (Button btn : row3Buttons) {
            btn.setY(row3Y);
        }
        for (Button btn : rowActionButtons) {
            btn.setY(actionRowY);
        }
    }

    private HudPart partAt(double mx, double my) {
        if (isPartVisibleInPreview(selectedPart)) {
            ScreenRect selectedRect = partRects.get(selectedPart);
            if (selectedRect != null && selectedRect.contains(mx, my)) {
                return selectedPart;
            }
        }
        for (HudPart part : HIT_ORDER) {
            if (part == selectedPart || !isPartVisibleInPreview(part)) {
                continue;
            }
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
            TargetSnapshot targetSnap,
            long now,
            double dtSec,
            CombatClientSettings settings,
            HudPart part) {
        return switch (part) {
            case JUKEBOX_HUD -> JukeboxNowPlayingHud.renderPreviewAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hudLayout(HudPart.JUKEBOX_HUD),
                    settings.jukeboxHudStyle(),
                    settings.jukeboxHudShowCover(),
                    settings.jukeboxHudShowVisualizer(),
                    settings.jukeboxHudCustomPosition(),
                    now,
                    dtSec);
            case SKILL_BAR -> CombatHudOverlay.renderSkillBarAt(
                    graphics,
                    font,
                    hudState,
                    skillSnap,
                    width,
                    height,
                    now,
                    settings.hudLayout(HudPart.SKILL_BAR),
                    false);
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
            case TARGET_BAR -> CombatHudOverlay.renderTargetBarAt(
                    graphics,
                    font,
                    width,
                    height,
                    targetSnap,
                    settings.hudLayout(HudPart.TARGET_BAR),
                    now,
                    false);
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
            case PET_HUD -> PetStatusHudOverlay.renderPreviewAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hudLayout(HudPart.PET_HUD));
            case MINIMAP_HUD -> renderMapPreview(graphics, settings, HudPart.MINIMAP_HUD);
            case MAP_NAV_HUD -> renderMapPreview(graphics, settings, HudPart.MAP_NAV_HUD);
            case LIFE_HUD -> LifeHudOverlay.renderPreviewAt(
                    graphics,
                    font,
                    width,
                    height,
                    settings.hudLayout(HudPart.LIFE_HUD));
        };
    }

    private ScreenRect renderMapPreview(
            GuiGraphicsExtractor graphics, CombatClientSettings settings, HudPart part) {
        HudPartConfig cfg = settings.hudLayout(part);
        boolean minimap = part == HudPart.MINIMAP_HUD;
        int baseW;
        int baseH;
        if (minimap) {
            int[] base =
                    minecraft != null
                            ? MinimapHudOverlay.measureBaseSize(minecraft)
                            : MinimapHudOverlay.measureBaseSize();
            baseW = base[0];
            baseH = base[1];
        } else {
            int[] base = MapNavHudOverlay.measureBaseSize();
            baseW =
                    base != null && base.length > 0 && base[0] > 0
                            ? base[0]
                            : MapNavHudOverlay.BASE_WIDTH;
            baseH =
                    base != null && base.length > 1 && base[1] > 0
                            ? base[1]
                            : MapNavHudOverlay.BASE_HEIGHT;
        }
        CombatHudLayout.ViewportFitRect fit =
                CombatHudLayout.computeViewportFitRect(width, height, baseW, baseH, cfg);
        ScreenRect rect = fit.rect();
        if (minimap) {
            MinimapHudOverlay.renderAt(
                    graphics, minecraft, rect.x(), rect.y(), fit.effectiveScale(), cfg.opacity(), true);
        } else {
            MapNavHudOverlay.renderAt(
                    graphics, minecraft, rect.x(), rect.y(), fit.effectiveScale(), cfg.opacity(), true);
        }
        return rect;
    }

    private void refreshToolbarLabels() {
        syncToolbarPositions();
        for (var entry : partButtons.entrySet()) {
            Button btn = entry.getValue();
            if (btn != null) {
                btn.setMessage(partLabel(entry.getKey(), btn.getWidth()));
            }
        }
        if (showAllPartsBtn != null) {
            showAllPartsBtn.setMessage(Component.literal(showAllPartsLabel(showAllPartsBtn.getWidth())));
        }

        boolean jbSelected = selectedPart == HudPart.JUKEBOX_HUD;
        CombatClientSettings settings = CombatClientSettings.get();
        JukeboxHudStyle style = settings.jukeboxHudStyle();
        boolean notSlim = style != JukeboxHudStyle.SLIM_SEEK;

        if (jbStyleBtn != null) {
            jbStyleBtn.visible = jbSelected;
            jbStyleBtn.active = jbSelected;
            jbStyleBtn.setMessage(Component.literal("デザイン: " + style.displayName()));
        }
        if (jbCoverBtn != null) {
            jbCoverBtn.visible = jbSelected;
            jbCoverBtn.active = jbSelected && notSlim;
            jbCoverBtn.setMessage(Component.literal(settings.jukeboxHudShowCover() ? "ジャケ: ON" : "ジャケ: OFF"));
        }
        if (jbVizBtn != null) {
            jbVizBtn.visible = jbSelected;
            jbVizBtn.active = jbSelected && notSlim;
            jbVizBtn.setMessage(Component.literal(settings.jukeboxHudShowVisualizer() ? "EQ波: ON" : "EQ波: OFF"));
        }
        if (jbPosModeBtn != null) {
            jbPosModeBtn.visible = jbSelected;
            jbPosModeBtn.active = jbSelected;
            jbPosModeBtn.setMessage(Component.literal(settings.jukeboxHudCustomPosition() ? "配置: 自由" : "配置: 自動"));
        }

        boolean mapSelected = selectedPart == HudPart.MINIMAP_HUD;
        MapClientSettings mapSettings = MapClientSettings.get();
        if (mapShapeBtn != null) {
            mapShapeBtn.visible = mapSelected;
            mapShapeBtn.active = mapSelected;
            mapShapeBtn.setMessage(Component.literal("形状:" + mapSettings.shape().displayName()));
        }
        if (mapRotationBtn != null) {
            mapRotationBtn.visible = mapSelected;
            mapRotationBtn.active = mapSelected;
            mapRotationBtn.setMessage(Component.literal("回転:" + mapSettings.rotation().displayName()));
        }
        if (mapCaveBtn != null) {
            mapCaveBtn.visible = mapSelected;
            mapCaveBtn.active = mapSelected;
            mapCaveBtn.setMessage(Component.literal("洞窟:" + mapSettings.caveMode().displayName()));
        }
        if (mapZoomBtn != null) {
            mapZoomBtn.visible = mapSelected;
            mapZoomBtn.active = mapSelected;
            mapZoomBtn.setMessage(Component.literal("ズーム:" + mapSettings.zoomLevel().displayName()));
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

    static String compactPartName(HudPart part) {
        return switch (part) {
            case JUKEBOX_HUD -> "再生バー";
            case SKILL_BAR -> "スキル";
            case HINT_PANEL -> "ガイド";
            case DUMMY_PANEL -> "DPS";
            case TARGET_BAR -> "標的HP";
            case RAID_HUD -> "レイド";
            case RAID_BANNER -> "ボス";
            case PET_HUD -> "ペット";
            case MINIMAP_HUD -> "ミニマップ";
            case MAP_NAV_HUD -> "マップ案内";
            case LIFE_HUD -> "生活HUD";
        };
    }

    private String showAllPartsLabel(int buttonWidth) {
        String full = showAllPartsPreview ? "全表示: ON" : "全表示: OFF";
        String compact = showAllPartsPreview ? "全表示:ON" : "全表示:OFF";
        String shorter = showAllPartsPreview ? "全表示ON" : "全表示OFF";
        if (font == null || buttonWidth <= 0) {
            return buttonWidth >= 56 ? full : compact;
        }
        int maxTextW = Math.max(8, buttonWidth - 6);
        if (font.width(full) <= maxTextW) {
            return full;
        }
        if (font.width(compact) <= maxTextW) {
            return compact;
        }
        if (font.width(shorter) <= maxTextW) {
            return shorter;
        }
        return trim(shorter, maxTextW);
    }

    private String scaleLabelText() {
        HudPartConfig cfg = CombatClientSettings.get().hudLayout(selectedPart);
        return "拡大" + cfg.scalePercent() + "%";
    }

    private String opacityLabelText() {
        HudPartConfig cfg = CombatClientSettings.get().hudLayout(selectedPart);
        return "透明" + cfg.opacityPercent() + "%";
    }

    private void drawToolbarReadoutPill(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String text) {
        if (w <= 4) {
            return;
        }
        g.fill(x, y, x + w, y + h, McUiPalette.WELL_BG);
        g.outline(x, y, w, h, McUiPalette.SLOT_SHADOW);
        String shown = trim(text, Math.max(8, w - 4));
        int tx = x + Math.max(1, (w - font.width(shown)) / 2);
        int ty2 = y + Math.max(1, (h - 8) / 2);
        g.text(font, shown, tx, ty2, McUiPalette.INK_PRIMARY, false);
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
