package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatRuneTreeState;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.CameraState;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.MinimapViewportRect;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.PanOffset;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.ScreenPoint;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.TreeBounds;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeNodeView;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeSnapshot;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * PoE-scale 360-degree radial constellation rune tree UI with smooth pan/zoom,
 * search highlighting, interactive minimap, unlock-vs-equip 1-click toggling,
 * and clamped trade-off tooltips.
 */
public final class CombatRuneTreeScreen extends Screen {
    private static final int TOP_BAR_H = 46;
    private static final int BOTTOM_BAR_H = 24;
    private static final int MINIMAP_W = 104;
    private static final int MINIMAP_H = 82;
    private static final int MINIMAP_MARGIN = 6;
    private static final int[] RADIAL_RINGS = {120, 260, 420, 600, 780};

    private record ViewTabDef(String id, String fullLabel, String compactLabel, int color) {}

    private static final List<ViewTabDef> VIEW_TABS = List.of(
            new ViewTabDef("combat", "⚔ 戦闘", "⚔戦", 0xFFEF4444),
            new ViewTabDef("life", "🌿 生活", "🌿生", 0xFF22C55E),
            new ViewTabDef("hunter", "狩人", "狩", 0xFFF59E0B),
            new ViewTabDef("warrior", "戦士", "戦", 0xFFEF4444),
            new ViewTabDef("mage", "魔導", "魔", 0xFF38BDF8),
            new ViewTabDef("assassin", "暗殺", "暗", 0xFFA855F7),
            new ViewTabDef("priest", "聖職", "聖", 0xFFFACC15),
            new ViewTabDef("necromancer", "死霊", "死", 0xFFC084FC));

    private final Screen returnScreen;
    private final Map<String, Button> tabButtons = new LinkedHashMap<>();

    private TreeSnapshot snapshot;
    private Map<String, TreeNodeView> nodeById = Map.of();
    private TreeBounds bounds = CanvasViewport.computeBounds(List.of());
    private String lastView = "";

    private double panX;
    private double panY;
    private float zoom = CanvasViewport.DEFAULT_ZOOM;
    private boolean cameraInitialized;

    private boolean draggingCanvas;
    private boolean draggingMinimap;
    private boolean showSummaryPanel;
    private String pressedNodeId = "";
    private double pressMouseX;
    private double pressMouseY;
    private double maxPressDragDistSq;

    private EditBox searchBox;
    private String searchQuery = "";
    private List<TreeNodeView> searchMatches = List.of();
    private Set<String> searchMatchIds = Set.of();
    private int searchMatchIndex;

    private String hoveredNodeId = "";
    private String noticeText = "";
    private long noticeExpiresMs;

    private Double testCursorX;
    private Double testCursorY;

    private Button respecBtn;
    private Button summaryBtn;
    private int badgeAreaLeft = 4;
    private int badgeAreaRight = 300;
    private int bottomStatusX = 200;

    public CombatRuneTreeScreen(Screen returnScreen) {
        super(Component.literal("ルーンツリー"));
        this.returnScreen = returnScreen;
        applySnapshot(CombatRuneTreeState.get().snapshot(), true);
    }

    public void onSnapshotUpdated(TreeSnapshot updated) {
        if (updated == null) {
            return;
        }
        boolean viewChanged = !updated.view().equalsIgnoreCase(lastView);
        applySnapshot(updated, viewChanged);
        refreshChromeState();
    }

    private void applySnapshot(TreeSnapshot snap, boolean resetCamera) {
        this.snapshot = snap == null ? TreeSnapshot.EMPTY : snap;
        Map<String, TreeNodeView> map = new LinkedHashMap<>(this.snapshot.nodes().size() * 2);
        for (TreeNodeView node : this.snapshot.nodes()) {
            map.put(node.id(), node);
        }
        this.nodeById = Map.copyOf(map);
        this.bounds = CanvasViewport.computeBounds(this.snapshot.nodes());
        this.lastView = this.snapshot.view();
        if (!this.snapshot.notice().isBlank()) {
            this.noticeText = this.snapshot.notice();
            this.noticeExpiresMs = System.currentTimeMillis() + 4_500L;
        }
        rebuildSearchMatches();
        if (resetCamera && width > 0 && height > 0) {
            fitCameraToTree();
        } else if (resetCamera) {
            this.cameraInitialized = false;
        }
    }

    @Override
    protected void init() {
        tabButtons.clear();
        boolean compact = width < 520;
        int row1Y = 3;
        int row1H = 18;
        int gap = 2;
        int groupGap = compact ? 4 : 8;
        int usableW = Math.max(240, width - 8);
        int primaryW = compact ? 38 : 56;
        int jobW = Math.max(26, Math.min(compact ? 54 : 64, (usableW - primaryW * 2 - groupGap - gap * 6) / 6));

        int x = 4;
        for (int i = 0; i < VIEW_TABS.size(); i++) {
            ViewTabDef def = VIEW_TABS.get(i);
            int w = i < 2 ? primaryW : jobW;
            String label = compact ? def.compactLabel() : def.fullLabel();
            Button btn =
                    addRenderableWidget(
                            Button.builder(Component.literal(label), b -> switchTreeView(def.id()))
                                    .bounds(x, row1Y, w, row1H)
                                    .build());
            tabButtons.put(def.id(), btn);
            x += w + (i == 1 ? groupGap : gap);
        }

        int row2Y = 24;
        int row2H = 18;
        int closeW = 20;
        int closeX = Math.max(4, width - closeW - 4);
        int searchW = width >= 540 ? 128 : 90;
        int searchX = Math.max(120, closeX - 4 - searchW);
        int backW = compact ? 58 : 70;
        addRenderableWidget(
                HubBackButtons.create(
                        this,
                        new BackToMenuButtonMath.Rect(4, row2Y, backW, row2H),
                        "combat_passives",
                        () -> {
                            pressedNodeId = "";
                            draggingCanvas = false;
                            draggingMinimap = false;
                        }));
        badgeAreaLeft = 4 + backW + 4;
        badgeAreaRight = Math.max(badgeAreaLeft + 60, searchX - 4);

        searchBox = new EditBox(font, searchX, row2Y, searchW, row2H, Component.literal("検索"));
        searchBox.setMaxLength(48);
        searchBox.setHint(Component.literal("検索/代償 (Enter移動)"));
        searchBox.setValue(searchQuery);
        searchBox.setResponder(this::onSearchChanged);
        addRenderableWidget(searchBox);

        addRenderableWidget(
                Button.builder(Component.literal("×"), b -> onClose())
                        .bounds(closeX, row2Y, closeW, row2H)
                        .tooltip(Tooltip.create(Component.literal("閉じる (ESC)")))
                        .build());

        int botY = height - 21;
        int botH = 18;
        int bx = 4;
        int recenterW = compact ? 50 : 58;
        addRenderableWidget(
                Button.builder(Component.literal("中央戻す"), b -> fitCameraToTree())
                        .bounds(bx, botY, recenterW, botH)
                        .tooltip(Tooltip.create(Component.literal("全体表示へ戻す (R)")))
                        .build());
        bx += recenterW + 3;

        int respecW = compact ? 86 : 132;
        String respecLabel = compact ? "無料リスペック" : "現在ツリー無料リスペック";
        respecBtn =
                addRenderableWidget(
                        Button.builder(Component.literal(respecLabel), b -> respecCurrentTree())
                                .bounds(bx, botY, respecW, botH)
                                .tooltip(Tooltip.create(Component.literal("現在表示中のツリーのSPを無料返還 (戦闘外)")))
                                .build());
        bx += respecW + 3;

        int summaryW = compact ? 38 : 48;
        summaryBtn =
                addRenderableWidget(
                        Button.builder(
                                        Component.literal(compact ? "効果" : "効果一覧"),
                                        b -> showSummaryPanel = !showSummaryPanel)
                                .bounds(bx, botY, summaryW, botH)
                                .build());
        bottomStatusX = bx + summaryW + 6;

        if (!cameraInitialized) {
            fitCameraToTree();
        }
        refreshChromeState();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xFA090D16);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        double effectiveMouseX = testCursorX != null ? testCursorX : mouseX;
        double effectiveMouseY = testCursorY != null ? testCursorY : mouseY;

        int canvasTop = TOP_BAR_H;
        int canvasBottom = Math.max(canvasTop + 1, height - BOTTOM_BAR_H);
        double cx = width * 0.5;
        double cy = (canvasTop + canvasBottom) * 0.5;

        // Interactive radial constellation canvas
        graphics.enableScissor(0, canvasTop, width, canvasBottom);
        try {
            drawStarfieldAndRings(graphics, cx, cy, canvasTop, canvasBottom);
            drawEdges(graphics, cx, cy, canvasTop, canvasBottom);

            boolean inCanvas =
                    effectiveMouseY >= canvasTop
                            && effectiveMouseY < canvasBottom
                            && !isOverMinimap(effectiveMouseX, effectiveMouseY)
                            && !isOverSummaryPanel(effectiveMouseX, effectiveMouseY, canvasBottom);
            TreeNodeView hovered =
                    inCanvas
                            ? CanvasViewport.hitTestNode(
                                            snapshot.nodes(),
                                            effectiveMouseX,
                                            effectiveMouseY,
                                            cx,
                                            cy,
                                            panX,
                                            panY,
                                            zoom)
                                    .orElse(null)
                            : null;
            hoveredNodeId = hovered == null ? "" : hovered.id();

            drawNodes(graphics, cx, cy, canvasTop, canvasBottom, hovered);
        } finally {
            graphics.disableScissor();
        }

        // Top and bottom chrome bars
        graphics.fill(0, 0, width, TOP_BAR_H, 0xF20B111E);
        graphics.horizontalLine(0, width - 1, TOP_BAR_H - 1, 0xFF1E293B);
        graphics.fill(0, canvasBottom, width, height, 0xF20B111E);
        graphics.horizontalLine(0, width - 1, canvasBottom, 0xFF1E293B);

        drawSpBadges(graphics);
        drawBottomStatus(graphics, canvasBottom);
        if (showSummaryPanel) {
            drawSummaryMiniPanel(graphics, canvasBottom);
        }
        drawMinimap(graphics);

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        drawActiveTabHighlight(graphics);

        if (!hoveredNodeId.isEmpty()) {
            TreeNodeView hovered = nodeById.get(hoveredNodeId);
            if (hovered != null) {
                drawNodeTooltip(graphics, hovered, (int) effectiveMouseX, (int) effectiveMouseY);
            }
        }
    }

    private void drawStarfieldAndRings(GuiGraphicsExtractor g, double cx, double cy, int top, int bottom) {
        double worldLeft = CanvasViewport.screenToWorldX(0, cx, panX, zoom);
        double worldRight = CanvasViewport.screenToWorldX(width, cx, panX, zoom);
        double worldTop = CanvasViewport.screenToWorldY(top, cy, panY, zoom);
        double worldBottom = CanvasViewport.screenToWorldY(bottom, cy, panY, zoom);

        int gridStep = 200;
        int startGx = (int) Math.floor(worldLeft / gridStep) * gridStep;
        int endGx = (int) Math.ceil(worldRight / gridStep) * gridStep;
        for (int gx = startGx; gx <= endGx; gx += gridStep) {
            int sx = (int) Math.round(CanvasViewport.worldToScreenX(gx, cx, panX, zoom));
            if (sx >= 0 && sx < width) {
                g.fill(sx, top, sx + 1, bottom, gx == 0 ? 0x2A38BDF8 : 0x161E293B);
            }
        }
        int startGy = (int) Math.floor(worldTop / gridStep) * gridStep;
        int endGy = (int) Math.ceil(worldBottom / gridStep) * gridStep;
        for (int gy = startGy; gy <= endGy; gy += gridStep) {
            int sy = (int) Math.round(CanvasViewport.worldToScreenY(gy, cy, panY, zoom));
            if (sy >= top && sy < bottom) {
                g.fill(0, sy, width, sy + 1, gy == 0 ? 0x2A38BDF8 : 0x161E293B);
            }
        }

        double ox = CanvasViewport.worldToScreenX(0.0, cx, panX, zoom);
        double oy = CanvasViewport.worldToScreenY(0.0, cy, panY, zoom);
        for (int radius : RADIAL_RINGS) {
            double sr = radius * zoom;
            if (sr < 6.0 || sr > Math.max(width, height) * 3.0) {
                continue;
            }
            int segments = Math.max(64, Math.min(200, (int) (sr * 0.5)));
            for (int i = 0; i < segments; i++) {
                double angle = (Math.PI * 2.0 * i) / segments;
                int px = (int) Math.round(ox + Math.cos(angle) * sr);
                int py = (int) Math.round(oy + Math.sin(angle) * sr);
                if (px >= 0 && px < width && py >= top && py < bottom) {
                    g.fill(px, py, px + 1, py + 1, 0x2C475569);
                }
            }
        }
    }

    private void drawEdges(GuiGraphicsExtractor g, double cx, double cy, int top, int bottom) {
        long now = System.currentTimeMillis();
        double pulse = 0.5 + 0.5 * Math.sin(now * 0.006);
        int pulseAlpha = 0x99 + (int) (pulse * 0x55);
        int unlockableEdgeColor = (pulseAlpha << 24) | 0x38BDF8;

        for (TreeNodeView node : snapshot.nodes()) {
            if (node.req().isEmpty()) {
                continue;
            }
            double x1 = CanvasViewport.worldToScreenX(node.x(), cx, panX, zoom);
            double y1 = CanvasViewport.worldToScreenY(node.y(), cy, panY, zoom);
            for (String reqId : node.req()) {
                TreeNodeView parent = nodeById.get(reqId);
                if (parent == null) {
                    continue;
                }
                double x2 = CanvasViewport.worldToScreenX(parent.x(), cx, panX, zoom);
                double y2 = CanvasViewport.worldToScreenY(parent.y(), cy, panY, zoom);
                if (Math.max(x1, x2) < -24
                        || Math.min(x1, x2) > width + 24
                        || Math.max(y1, y2) < top - 24
                        || Math.min(y1, y2) > bottom + 24) {
                    continue;
                }

                int branchRgb = CombatTreeProtocolCodec.parseHexRgb(node.color(), 0x38BDF8);
                int color;
                int thickness;
                if (node.unlocked() && parent.unlocked()) {
                    if (node.equipped() && parent.equipped()) {
                        color = 0xEE000000 | branchRgb;
                        thickness = 2;
                    } else {
                        color = 0xBB4B6A94;
                        thickness = 1;
                    }
                } else if ((node.unlocked() && parent.unlockable())
                        || (parent.unlocked() && node.unlockable())) {
                    color = unlockableEdgeColor;
                    thickness = 2;
                } else {
                    color = 0x66283548;
                    thickness = 1;
                }
                drawLine(g, (int) Math.round(x1), (int) Math.round(y1), (int) Math.round(x2), (int) Math.round(y2), thickness, color);
            }
        }
    }

    private void drawNodes(
            GuiGraphicsExtractor g,
            double cx,
            double cy,
            int top,
            int bottom,
            TreeNodeView hovered) {
        long now = System.currentTimeMillis();
        double pulse = 0.5 + 0.5 * Math.sin(now * 0.007);
        int pulseAlpha = 0xAA + (int) (pulse * 0x55);

        for (TreeNodeView node : snapshot.nodes()) {
            double sxD = CanvasViewport.worldToScreenX(node.x(), cx, panX, zoom);
            double syD = CanvasViewport.worldToScreenY(node.y(), cy, panY, zoom);
            double rD = CanvasViewport.nodeRadiusPx(node.tier(), zoom);
            int margin = (int) Math.ceil(rD) + 18;
            if (sxD < -margin || sxD > width + margin || syD < top - margin || syD > bottom + margin) {
                continue;
            }

            int sx = (int) Math.round(sxD);
            int sy = (int) Math.round(syD);
            int r = Math.max(4, (int) Math.round(rD));
            int branchRgb = CombatTreeProtocolCodec.parseHexRgb(node.color(), 0x38BDF8);
            String tier = node.tier().toUpperCase(Locale.ROOT);
            boolean isHovered = hovered != null && hovered.id().equals(node.id());
            boolean isSearchMatch = searchMatchIds.contains(node.id());

            if (isSearchMatch) {
                int ringColor = (pulseAlpha << 24) | 0xFACC15;
                g.outline(sx - r - 4, sy - r - 4, (r + 4) * 2, (r + 4) * 2, ringColor);
            }
            if (isHovered) {
                g.outline(sx - r - 3, sy - r - 3, (r + 3) * 2, (r + 3) * 2, 0xFFFFFFFF);
            }

            int fillColor;
            int borderColor;
            if (node.unlocked() && node.equipped()) {
                fillColor = 0xEE000000 | darkenRgb(branchRgb, 0.48);
                borderColor = "CORE".equals(tier) ? 0xFFFDE047 : (0xFF000000 | branchRgb);
            } else if (node.unlocked()) {
                // Owned but toggled OFF: translucent slate-blue + cool cyan rim
                fillColor = 0xCC1E293B;
                borderColor = 0xFF38BDF8;
            } else if (node.unlockable()) {
                fillColor = 0xDD111827;
                borderColor = (pulseAlpha << 24) | 0xFBBF24;
            } else {
                fillColor = 0xCC0D1320;
                borderColor = 0x88334155;
            }

            if ("CORE".equals(tier)) {
                g.fill(sx - r, sy - r, sx + r, sy + r, fillColor);
                g.outline(sx - r, sy - r, r * 2, r * 2, 0xFFFDE047);
                g.outline(sx - r - 2, sy - r - 2, (r + 2) * 2, (r + 2) * 2, 0xAAF59E0B);
                if (r >= 6) {
                    g.fill(sx - 2, sy - 2, sx + 2, sy + 2, 0xFFFDE047);
                }
            } else if ("KEYSTONE".equals(tier)) {
                g.fill(sx - r, sy - r, sx + r, sy + r, fillColor);
                g.outline(sx - r, sy - r, r * 2, r * 2, borderColor);
                int outerGlow = node.unlocked() && node.equipped() ? (0xBB000000 | branchRgb) : 0x667C3AED;
                g.outline(sx - r - 2, sy - r - 2, (r + 2) * 2, (r + 2) * 2, outerGlow);
                if (node.unlocked() && !node.equipped()) {
                    drawDashedCornerMarkers(g, sx - r, sy - r, r * 2, r * 2, 0xFF38BDF8);
                }
                if (!node.drawback().isEmpty() && r >= 6) {
                    int bx = sx + r - 3;
                    int by = sy - r - 2;
                    g.fill(bx, by, bx + 5, by + 6, 0xFFDC2626);
                    if (zoom >= 0.42f) {
                        g.text(font, "!", bx + 1, by - 1, 0xFFFFFFFF, false);
                    }
                }
                if (node.unlocked() && node.equipped() && r >= 6) {
                    g.fill(sx - 2, sy - 2, sx + 2, sy + 2, 0xFFFDE047);
                }
            } else if ("NOTABLE".equals(tier)) {
                g.fill(sx - r, sy - r, sx + r, sy + r, fillColor);
                g.outline(sx - r, sy - r, r * 2, r * 2, borderColor);
                if (node.unlocked() && node.equipped()) {
                    g.outline(sx - r + 2, sy - r + 2, Math.max(2, (r - 2) * 2), Math.max(2, (r - 2) * 2), 0x88FFFFFF);
                } else if (node.unlocked()) {
                    drawDashedCornerMarkers(g, sx - r, sy - r, r * 2, r * 2, 0xFF38BDF8);
                }
            } else {
                g.fill(sx - r, sy - r, sx + r, sy + r, fillColor);
                g.outline(sx - r, sy - r, r * 2, r * 2, borderColor);
                if (node.unlocked() && !node.equipped()) {
                    drawDashedCornerMarkers(g, sx - r, sy - r, r * 2, r * 2, 0xFF38BDF8);
                }
            }

            boolean showLabel =
                    ("CORE".equals(tier) && zoom >= 0.36f)
                            || ("KEYSTONE".equals(tier) && zoom >= 0.54f)
                            || ("NOTABLE".equals(tier) && zoom >= 0.85f)
                            || zoom >= 1.10f;
            if (showLabel && !node.name().isEmpty()) {
                String label = trim(node.name(), 96);
                int lw = font.width(label);
                int lx = sx - lw / 2;
                int ly = sy + r + 3;
                if (ly + 9 < bottom && ly >= top) {
                    g.fill(lx - 2, ly - 1, lx + lw + 2, ly + 9, 0xB8070B14);
                    int labelColor = node.unlocked() ? (node.equipped() ? 0xFFF8FAFC : 0xFF7DD3FC) : 0xFFCBD5E1;
                    g.text(font, label, lx, ly, labelColor, false);
                }
            }
        }
    }

    private void drawSpBadges(GuiGraphicsExtractor g) {
        int availW = badgeAreaRight - badgeAreaLeft;
        if (availW < 60) {
            return;
        }
        int gap = 3;
        int combatW = (availW - gap * 2) * 30 / 100;
        int lifeW = combatW;
        int jobW = availW - combatW - lifeW - gap * 2;
        int y = 24;
        int h = 18;

        boolean compact = width < 520;
        String combatTxt = (compact ? "戦:" : "戦闘SP:") + snapshot.combatSp() + "/" + snapshot.combatSpTotal();
        String lifeTxt = (compact ? "生:" : "生活SP:") + snapshot.lifeSp() + "/" + snapshot.lifeSpTotal();

        String activeView = normalizeActiveView();
        boolean viewingJob = isJobView(activeView);
        String badgeJobId = viewingJob ? activeView : snapshot.activeJob();
        String jobTag;
        if (viewingJob) {
            jobTag =
                    (badgeJobId.equalsIgnoreCase(snapshot.activeJob()) && !snapshot.activeJobDisplay().isEmpty())
                            ? snapshot.activeJobDisplay()
                            : jobDisplayName(badgeJobId);
        } else {
            jobTag =
                    !snapshot.activeJobDisplay().isEmpty()
                            ? snapshot.activeJobDisplay()
                            : jobDisplayName(badgeJobId);
        }
        String jobPrefix = jobTag.isEmpty() ? (compact ? "職:" : "職SP:") : jobTag + (compact ? ":" : "SP:");
        String jobTxt = jobPrefix + snapshot.jobSp() + "/" + snapshot.jobSpTotal();

        drawPill(g, badgeAreaLeft, y, combatW, h, combatTxt, 0xFF2B1216, 0xFFEF4444, 0xFFFCA5A5);
        drawPill(g, badgeAreaLeft + combatW + gap, y, lifeW, h, lifeTxt, 0xFF0E291A, 0xFF22C55E, 0xFF6EE7B7);
        int jobColor = viewThemeColor(badgeJobId);
        drawPill(g, badgeAreaLeft + combatW + lifeW + gap * 2, y, jobW, h, jobTxt, 0xFF151C2E, jobColor, 0xFFE2E8F0);
    }

    private void drawPill(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String text, int bg, int border, int fg) {
        g.fill(x, y, x + w, y + h, bg);
        g.outline(x, y, w, h, border);
        g.centeredText(font, trim(text, Math.max(8, w - 4)), x + w / 2, y + (h - 8) / 2, fg);
    }

    private void drawActiveTabHighlight(GuiGraphicsExtractor g) {
        String activeView = normalizeActiveView();
        Button active = tabButtons.get(activeView);
        if (active != null) {
            int color = viewThemeColor(activeView);
            g.outline(active.getX() - 1, active.getY() - 1, active.getWidth() + 2, active.getHeight() + 2, color);
            g.fill(active.getX(), active.getY() + active.getHeight() - 2, active.getX() + active.getWidth(), active.getY() + active.getHeight(), color);
        }
    }

    private void drawBottomStatus(GuiGraphicsExtractor g, int canvasBottom) {
        int y = canvasBottom + 7;
        StringBuilder status = new StringBuilder();
        status.append(Math.round(zoom * 100.0f)).append("%");
        if (!searchQuery.isBlank()) {
            if (searchMatches.isEmpty()) {
                status.append("  検索:0件");
            } else {
                int cur = (searchMatchIndex % searchMatches.size()) + 1;
                status.append("  検索:").append(cur).append("/").append(searchMatches.size()).append("件(Enter)");
            }
        }
        if (snapshot.inCombat()) {
            status.append("  [戦闘中: 装備切替不可]");
        }
        long now = System.currentTimeMillis();
        if (!noticeText.isBlank() && now < noticeExpiresMs) {
            status.append("  | ").append(noticeText);
        }
        int maxW = Math.max(20, width - bottomStatusX - 6);
        int color = (!noticeText.isBlank() && now < noticeExpiresMs) ? 0xFFFDE047 : 0xFFCBD5E1;
        g.text(font, trim(status.toString(), maxW), bottomStatusX, y, color, true);
    }

    private void drawSummaryMiniPanel(GuiGraphicsExtractor g, int canvasBottom) {
        int[] rect = summaryPanelRect(canvasBottom);
        if (rect == null) {
            return;
        }
        List<String> lines = snapshot.summaryLines();
        if (lines.isEmpty()) {
            lines = List.of("ルーン効果: 装備中効果なし");
        }
        int px = rect[0];
        int py = rect[1];
        int panelW = rect[2];
        int panelH = rect[3];
        int maxLines = Math.min(lines.size(), Math.max(1, (panelH - 10) / 10));
        g.fill(px, py, px + panelW, py + panelH, 0xE60B111E);
        g.outline(px, py, panelW, panelH, 0xFF38BDF8);
        for (int i = 0; i < maxLines; i++) {
            String line = lines.get(i);
            int color = summaryColorFor(line);
            g.text(font, trim(line, panelW - 10), px + 5, py + 5 + i * 10, color, true);
        }
    }

    private void drawMinimap(GuiGraphicsExtractor g) {
        int[] rect = minimapRect();
        if (rect == null) {
            return;
        }
        int mapX = rect[0];
        int mapY = rect[1];
        int mapW = rect[2];
        int mapH = rect[3];

        g.fill(mapX, mapY, mapX + mapW, mapY + mapH, 0xD80A101C);
        g.outline(mapX, mapY, mapW, mapH, 0xFF334155);

        for (TreeNodeView node : snapshot.nodes()) {
            ScreenPoint pt = CanvasViewport.worldToMinimap(node.x(), node.y(), bounds, mapX + 2, mapY + 2, mapW - 4, mapH - 4);
            int px = (int) Math.round(pt.x());
            int py = (int) Math.round(pt.y());
            int size = ("CORE".equalsIgnoreCase(node.tier()) || "KEYSTONE".equalsIgnoreCase(node.tier())) ? 3 : 2;
            int branchRgb = CombatTreeProtocolCodec.parseHexRgb(node.color(), 0x38BDF8);
            int dotColor;
            if (node.unlocked() && node.equipped()) {
                dotColor = 0xFF000000 | branchRgb;
            } else if (node.unlocked()) {
                dotColor = 0xFF38BDF8;
            } else if (node.unlockable()) {
                dotColor = 0xFFFBBF24;
            } else {
                dotColor = 0xFF475569;
            }
            g.fill(px - size / 2, py - size / 2, px + (size + 1) / 2, py + (size + 1) / 2, dotColor);
        }

        int canvasBottom = Math.max(TOP_BAR_H + 1, height - BOTTOM_BAR_H);
        int canvasH = Math.max(1, canvasBottom - TOP_BAR_H);
        MinimapViewportRect vp = CanvasViewport.viewportRectOnMinimap(width, canvasH, panX, panY, zoom, bounds, mapX + 2, mapY + 2, mapW - 4, mapH - 4);
        g.outline(vp.x(), vp.y(), vp.w(), vp.h(), 0xDDE2E8F0);
    }

    private void drawNodeTooltip(GuiGraphicsExtractor g, TreeNodeView node, int mouseX, int mouseY) {
        int maxCardW = Math.min(248, Math.max(150, width - 16));
        List<TooltipLine> rows = new ArrayList<>();
        String tierLabel = tierDisplay(node.tier());
        String stateBadge;
        int stateColor;
        if (node.unlocked() && node.equipped()) {
            stateBadge = "装備中";
            stateColor = 0xFF6EE7B7;
        } else if (node.unlocked()) {
            stateBadge = "解放済・未装備";
            stateColor = 0xFF38BDF8;
        } else if (node.unlockable()) {
            stateBadge = "解放可 (" + node.cost() + " SP)";
            stateColor = 0xFFFDE047;
        } else {
            stateBadge = "未解放";
            stateColor = 0xFF94A3B8;
        }

        int branchRgb = CombatTreeProtocolCodec.parseHexRgb(node.color(), 0x38BDF8);
        addWrappedTooltipLines(rows, node.name() + " [" + tierLabel + "]", 0xFFF8FAFC, maxCardW - 12);
        addWrappedTooltipLines(rows, "状態: " + stateBadge, stateColor, maxCardW - 12);
        addWrappedTooltipLines(rows, "系統: " + node.branch() + " (" + node.cost() + " SP)", 0xFFCBD5E1, maxCardW - 12);
        if (!node.benefit().isEmpty()) {
            addWrappedTooltipLines(rows, "効果: " + node.benefit(), 0xFF6EE7B7, maxCardW - 12);
        }
        if (!node.drawback().isEmpty()) {
            addWrappedTooltipLines(rows, "代償: " + node.drawback(), 0xFFFCA5A5, maxCardW - 12);
        }
        if (!node.synergy().isEmpty()) {
            addWrappedTooltipLines(rows, "相性: " + node.synergy(), 0xFFFDE047, maxCardW - 12);
        }

        String actionHint;
        int hintColor = 0xFFCBD5E1;
        if (node.unlocked() && !"CORE".equalsIgnoreCase(node.tier())) {
            actionHint = node.equipped() ? "左クリックで装備解除 (戦闘外)" : "左クリックで装備 ON (戦闘外)";
            hintColor = 0xFF7DD3FC;
        } else if (!node.unlocked() && node.unlockable()) {
            actionHint = "左クリックで解放 (" + node.cost() + " SP)";
            hintColor = 0xFFFDE047;
        } else if (!node.reason().isEmpty()) {
            actionHint = node.reason();
            hintColor = 0xFF94A3B8;
        } else {
            actionHint = "";
        }
        if (!actionHint.isEmpty()) {
            addWrappedTooltipLines(rows, actionHint, hintColor, maxCardW - 12);
        }

        int contentW = 0;
        for (TooltipLine line : rows) {
            contentW = Math.max(contentW, font.width(line.text()));
        }
        int cardW = Math.min(maxCardW, Math.max(110, contentW + 12));
        int cardH = rows.size() * 10 + 10;

        int canvasBottom = Math.max(TOP_BAR_H + 1, height - BOTTOM_BAR_H);
        double cx = width * 0.5;
        double cy = (TOP_BAR_H + canvasBottom) * 0.5;
        int nodeSx = (int) Math.round(CanvasViewport.worldToScreenX(node.x(), cx, panX, zoom));
        int nodeR = Math.max(4, (int) Math.round(CanvasViewport.nodeRadiusPx(node.tier(), zoom)));
        String tier = node.tier().toUpperCase(Locale.ROOT);
        boolean showLabel =
                ("CORE".equals(tier) && zoom >= 0.36f)
                        || ("KEYSTONE".equals(tier) && zoom >= 0.54f)
                        || ("NOTABLE".equals(tier) && zoom >= 0.85f)
                        || zoom >= 1.10f;
        int labelHalfW =
                (showLabel && !node.name().isEmpty())
                        ? font.width(trim(node.name(), 96)) / 2 + 4
                        : 0;
        int rightClearX = Math.max(mouseX + 18, Math.max(nodeSx + nodeR + 18, nodeSx + labelHalfW + 4));
        int leftClearRightX = Math.min(mouseX - 18, Math.min(nodeSx - nodeR - 18, nodeSx - labelHalfW - 4));

        int minTy = TOP_BAR_H + 2;
        int maxTy = Math.max(minTy, canvasBottom - cardH - 2);
        int ty = mouseY + 10;
        if (ty > maxTy) {
            ty = mouseY - cardH - 8;
        }
        ty = Math.max(minTy, Math.min(maxTy, ty));

        int tx = rightClearX;
        if (tx + cardW > width - 4) {
            tx = leftClearRightX - cardW;
        }
        tx = Math.max(4, Math.min(width - cardW - 4, tx));

        int[] mm = minimapRect();
        if (mm != null && rectsIntersect(tx, ty, cardW, cardH, mm[0], mm[1], mm[2], mm[3])) {
            int flippedLeftTx = leftClearRightX - cardW;
            if (flippedLeftTx >= 4
                    && !rectsIntersect(flippedLeftTx, ty, cardW, cardH, mm[0], mm[1], mm[2], mm[3])) {
                tx = flippedLeftTx;
            } else {
                int aboveMmTy = mm[1] - 4 - cardH;
                if (aboveMmTy >= minTy) {
                    ty = aboveMmTy;
                } else if (flippedLeftTx >= 4) {
                    tx = flippedLeftTx;
                } else {
                    tx = Math.max(4, mm[0] - cardW - 4);
                }
            }
        }

        g.fill(tx, ty, tx + cardW, ty + cardH, 0xF20B111E);
        g.outline(tx, ty, cardW, cardH, 0xFF000000 | branchRgb);
        for (int i = 0; i < rows.size(); i++) {
            TooltipLine row = rows.get(i);
            g.text(font, row.text(), tx + 6, ty + 5 + i * 10, row.color(), true);
        }
    }

    private static boolean rectsIntersect(int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
        return ax < bx + bw && ax + aw > bx && ay < by + bh && ay + ah > by;
    }

    private record TooltipLine(String text, int color) {}

    private void addWrappedTooltipLines(List<TooltipLine> out, String text, int color, int maxPx) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (font.width(text) <= maxPx) {
            out.add(new TooltipLine(text, color));
            return;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            if (!cur.isEmpty() && font.width(cur.toString() + ch) > maxPx) {
                out.add(new TooltipLine(cur.toString(), color));
                cur.setLength(0);
            }
            cur.append(ch);
            i += Character.charCount(cp);
        }
        if (!cur.isEmpty()) {
            out.add(new TooltipLine(cur.toString(), color));
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            if (searchBox != null && !searchBox.isMouseOver(event.x(), event.y())) {
                searchBox.setFocused(false);
            }
            return true;
        }
        if (searchBox != null) {
            searchBox.setFocused(false);
            if (getFocused() == searchBox) {
                setFocused(null);
            }
        }
        if (event.button() == 0) {
            int canvasBottom = Math.max(TOP_BAR_H + 1, height - BOTTOM_BAR_H);
            if (isOverSummaryPanel(event.x(), event.y(), canvasBottom)) {
                return true;
            }
            if (isOverMinimap(event.x(), event.y())) {
                draggingMinimap = true;
                jumpToMinimap(event.x(), event.y());
                return true;
            }
            if (event.y() >= TOP_BAR_H && event.y() < canvasBottom) {
                double cx = width * 0.5;
                double cy = (TOP_BAR_H + canvasBottom) * 0.5;
                Optional<TreeNodeView> hit = CanvasViewport.hitTestNode(snapshot.nodes(), event.x(), event.y(), cx, cy, panX, panY, zoom);
                pressedNodeId = hit.map(TreeNodeView::id).orElse("");
                pressMouseX = event.x();
                pressMouseY = event.y();
                maxPressDragDistSq = 0.0;
                draggingCanvas = true;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingMinimap && event.button() == 0) {
            jumpToMinimap(event.x(), event.y());
            return true;
        }
        if (draggingCanvas && event.button() == 0) {
            double ddx = event.x() - pressMouseX;
            double ddy = event.y() - pressMouseY;
            maxPressDragDistSq = Math.max(maxPressDragDistSq, ddx * ddx + ddy * ddy);
            double safeZoom = Math.max(CanvasViewport.MIN_ZOOM, zoom);
            PanOffset clamped = CanvasViewport.clampPan(panX + dx / safeZoom, panY + dy / safeZoom);
            panX = clamped.panX();
            panY = clamped.panY();
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == 0 && draggingCanvas) {
            String candidateId = pressedNodeId;
            double rdx = event.x() - pressMouseX;
            double rdy = event.y() - pressMouseY;
            double dragDistSq = Math.max(maxPressDragDistSq, rdx * rdx + rdy * rdy);
            pressedNodeId = "";
            draggingCanvas = false;
            draggingMinimap = false;
            if (!candidateId.isEmpty() && dragDistSq < 25.0) {
                TreeNodeView node = nodeById.get(candidateId);
                if (node != null) {
                    activateNode(node);
                }
            }
            return true;
        }
        boolean wasDragging = draggingCanvas || draggingMinimap;
        pressedNodeId = "";
        draggingCanvas = false;
        draggingMinimap = false;
        if (wasDragging) {
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0) {
            int canvasBottom = Math.max(TOP_BAR_H + 1, height - BOTTOM_BAR_H);
            double cx = width * 0.5;
            double cy = (TOP_BAR_H + canvasBottom) * 0.5;
            float factor = scrollY > 0.0 ? 1.15f : 1.0f / 1.15f;
            CameraState next = CanvasViewport.zoomAroundCursor(mouseX, mouseY, cx, cy, panX, panY, zoom, factor);
            panX = next.panX();
            panY = next.panY();
            zoom = next.zoom();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (searchBox != null && searchBox.isFocused()) {
                searchBox.setFocused(false);
                if (getFocused() == searchBox) {
                    setFocused(null);
                }
                return true;
            }
            onClose();
            return true;
        }
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                focusNextSearchMatch();
                return true;
            }
            return super.keyPressed(event);
        }
        if (key == GLFW.GLFW_KEY_R) {
            fitCameraToTree();
            return true;
        }
        double panStep = 45.0 / Math.max(CanvasViewport.MIN_ZOOM, zoom);
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_A) {
            setClampedPan(panX + panStep, panY);
            return true;
        }
        if (key == GLFW.GLFW_KEY_RIGHT || key == GLFW.GLFW_KEY_D) {
            setClampedPan(panX - panStep, panY);
            return true;
        }
        if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_W) {
            setClampedPan(panX, panY + panStep);
            return true;
        }
        if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_S) {
            setClampedPan(panX, panY - panStep);
            return true;
        }
        if (key == GLFW.GLFW_KEY_EQUAL || key == GLFW.GLFW_KEY_KP_ADD) {
            zoom = CanvasViewport.clampZoom(zoom * 1.15f);
            return true;
        }
        if (key == GLFW.GLFW_KEY_MINUS || key == GLFW.GLFW_KEY_KP_SUBTRACT) {
            zoom = CanvasViewport.clampZoom(zoom / 1.15f);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return super.charTyped(event);
    }

    @Override
    public void onClose() {
        pressedNodeId = "";
        draggingCanvas = false;
        draggingMinimap = false;
        if (minecraft != null) {
            minecraft.gui.setScreen(returnScreen);
        }
    }

    @Override
    public void removed() {
        pressedNodeId = "";
        draggingCanvas = false;
        draggingMinimap = false;
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // --- Helper / Bot-test API ---

    public String currentView() {
        return normalizeActiveView();
    }

    public float zoom() {
        return zoom;
    }

    public double panX() {
        return panX;
    }

    public double panY() {
        return panY;
    }

    public void setCameraForTest(double panX, double panY, float zoom) {
        PanOffset clamped = CanvasViewport.clampPan(panX, panY);
        this.panX = clamped.panX();
        this.panY = clamped.panY();
        this.zoom = CanvasViewport.clampZoom(zoom);
        this.cameraInitialized = true;
    }

    public void setTestCursorForTest(Double mouseX, Double mouseY) {
        this.testCursorX = mouseX;
        this.testCursorY = mouseY;
    }

    public String hoveredNodeId() {
        return hoveredNodeId;
    }

    public void setSearchQueryForTest(String query) {
        String val = query == null ? "" : query;
        if (searchBox != null) {
            searchBox.setValue(val);
        } else {
            onSearchChanged(val);
        }
    }

    public boolean clickNodeByIdForTest(String id) {
        TreeNodeView node = nodeById.get(id);
        if (node == null) {
            return false;
        }
        activateNode(node);
        return true;
    }

    public TreeNodeView findNodeForTest(String id) {
        return nodeById.get(id);
    }

    private void activateNode(TreeNodeView node) {
        if (node == null) {
            return;
        }
        if (!node.unlocked()) {
            CombatTreeNetworking.unlockNode(node.id());
        } else if (!"CORE".equalsIgnoreCase(node.tier())) {
            CombatTreeNetworking.toggleNode(node.id());
        }
    }

    private void switchTreeView(String view) {
        CombatTreeNetworking.switchView(view);
    }

    private void respecCurrentTree() {
        String view = normalizeActiveView();
        if ("combat".equals(view) || "life".equals(view)) {
            CombatTreeNetworking.respecPool(view);
        } else {
            CombatTreeNetworking.respecPool("job:" + view);
        }
    }

    private void onSearchChanged(String next) {
        searchQuery = next == null ? "" : next;
        searchMatchIndex = 0;
        rebuildSearchMatches();
    }

    private void rebuildSearchMatches() {
        searchMatches = CanvasViewport.searchNodes(snapshot.nodes(), searchQuery);
        Set<String> ids = new HashSet<>(searchMatches.size() * 2);
        for (TreeNodeView node : searchMatches) {
            ids.add(node.id());
        }
        searchMatchIds = Set.copyOf(ids);
    }

    private void focusNextSearchMatch() {
        if (searchMatches.isEmpty()) {
            return;
        }
        TreeNodeView target = searchMatches.get(searchMatchIndex % searchMatches.size());
        searchMatchIndex = (searchMatchIndex + 1) % searchMatches.size();
        CameraState next = CanvasViewport.focusNode(target, Math.max(zoom, 0.85f));
        panX = next.panX();
        panY = next.panY();
        zoom = next.zoom();
    }

    private void fitCameraToTree() {
        panX = 0.0;
        panY = 0.0;
        zoom = CanvasViewport.fitZoomForBounds(snapshot.nodes(), width, canvasHeight());
        cameraInitialized = true;
    }

    private void setClampedPan(double x, double y) {
        PanOffset clamped = CanvasViewport.clampPan(x, y);
        panX = clamped.panX();
        panY = clamped.panY();
    }

    private void jumpToMinimap(double mx, double my) {
        int[] rect = minimapRect();
        if (rect == null) {
            return;
        }
        CameraState next = CanvasViewport.minimapClickToPan(mx, my, bounds, rect[0] + 2, rect[1] + 2, rect[2] - 4, rect[3] - 4);
        panX = next.panX();
        panY = next.panY();
    }

    private int[] minimapRect() {
        if (width < 480 || height < 260) {
            return null;
        }
        int mapX = width - MINIMAP_W - MINIMAP_MARGIN;
        int mapY = height - BOTTOM_BAR_H - MINIMAP_H - MINIMAP_MARGIN;
        return new int[] {mapX, mapY, MINIMAP_W, MINIMAP_H};
    }

    private boolean isOverMinimap(double mx, double my) {
        int[] rect = minimapRect();
        return rect != null
                && mx >= rect[0]
                && mx <= rect[0] + rect[2]
                && my >= rect[1]
                && my <= rect[1] + rect[3];
    }

    public double canvasCenterY() {
        int canvasBottom = Math.max(TOP_BAR_H + 1, height - BOTTOM_BAR_H);
        return (TOP_BAR_H + canvasBottom) * 0.5;
    }

    private int[] summaryPanelRect(int canvasBottom) {
        if (!showSummaryPanel) {
            return null;
        }
        List<String> lines = snapshot.summaryLines();
        if (lines.isEmpty()) {
            lines = List.of("ルーン効果: 装備中効果なし");
        }
        int panelW = Math.min(250, Math.max(150, width / 2));
        int maxLines = Math.min(lines.size(), Math.max(4, (canvasBottom - TOP_BAR_H - 20) / 10));
        int panelH = maxLines * 10 + 10;
        int px = 6;
        int py = Math.max(TOP_BAR_H + 4, canvasBottom - panelH - 4);
        return new int[] {px, py, panelW, panelH};
    }

    private boolean isOverSummaryPanel(double mx, double my, int canvasBottom) {
        int[] rect = summaryPanelRect(canvasBottom);
        return rect != null
                && mx >= rect[0]
                && mx <= rect[0] + rect[2]
                && my >= rect[1]
                && my <= rect[1] + rect[3];
    }

    private static boolean isJobView(String view) {
        if (view == null) {
            return false;
        }
        return switch (view.trim().toLowerCase(Locale.ROOT)) {
            case "hunter", "warrior", "mage", "assassin", "priest", "necromancer" -> true;
            default -> false;
        };
    }

    private static String jobDisplayName(String jobId) {
        if (jobId == null) {
            return "";
        }
        return switch (jobId.trim().toLowerCase(Locale.ROOT)) {
            case "hunter" -> "ハンター";
            case "warrior" -> "ウォーリアー";
            case "mage" -> "メイジ";
            case "assassin" -> "アサシン";
            case "priest" -> "プリースト";
            case "necromancer" -> "ネクロマンサー";
            default -> "";
        };
    }

    private int canvasHeight() {
        return Math.max(80, height - TOP_BAR_H - BOTTOM_BAR_H);
    }

    private void refreshChromeState() {
        boolean compact = width < 520;
        String activeView = normalizeActiveView();
        for (ViewTabDef def : VIEW_TABS) {
            Button btn = tabButtons.get(def.id());
            if (btn == null) {
                continue;
            }
            String base = compact ? def.compactLabel() : def.fullLabel();
            boolean selected = def.id().equals(activeView);
            btn.setMessage(Component.literal(selected && !compact ? "▶ " + base : base));
        }
        if (respecBtn != null) {
            respecBtn.active = !snapshot.inCombat();
        }
    }

    private String normalizeActiveView() {
        String view = snapshot.view();
        if (view == null || view.isBlank()) {
            return "combat";
        }
        return view.trim().toLowerCase(Locale.ROOT);
    }

    private static int viewThemeColor(String view) {
        if (view == null) {
            return 0xFF38BDF8;
        }
        return switch (view.trim().toLowerCase(Locale.ROOT)) {
            case "combat" -> 0xFFEF4444;
            case "life" -> 0xFF22C55E;
            case "hunter" -> 0xFFF59E0B;
            case "warrior" -> 0xFFEF4444;
            case "mage" -> 0xFF38BDF8;
            case "assassin" -> 0xFFA855F7;
            case "priest" -> 0xFFFACC15;
            case "necromancer" -> 0xFFC084FC;
            default -> 0xFF38BDF8;
        };
    }

    private static String tierDisplay(String tier) {
        if (tier == null) {
            return "小ノード";
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "CORE" -> "核";
            case "KEYSTONE" -> "キーストーン";
            case "NOTABLE" -> "注目ノード";
            default -> "小ノード";
        };
    }

    private static int summaryColorFor(String line) {
        if (line.startsWith("ルーン効果")) {
            return 0xFFE8A838;
        }
        if (line.startsWith("★")) {
            return 0xFFD8B4FE;
        }
        if (line.startsWith("+")) {
            return 0xFF6EE7B7;
        }
        if (line.startsWith("-")) {
            return 0xFFFCA5A5;
        }
        return 0xFF94A3B8;
    }

    private static void drawDashedCornerMarkers(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        int seg = Math.max(2, Math.min(4, w / 3));
        g.fill(x - 1, y - 1, x - 1 + seg, y, color);
        g.fill(x - 1, y - 1, x, y - 1 + seg, color);
        g.fill(x + w + 1 - seg, y - 1, x + w + 1, y, color);
        g.fill(x + w, y - 1, x + w + 1, y - 1 + seg, color);
        g.fill(x - 1, y + h, x - 1 + seg, y + h + 1, color);
        g.fill(x - 1, y + h + 1 - seg, x, y + h + 1, color);
        g.fill(x + w + 1 - seg, y + h, x + w + 1, y + h + 1, color);
        g.fill(x + w, y + h + 1 - seg, x + w + 1, y + h + 1, color);
    }

    private static void drawLine(
            GuiGraphicsExtractor g, int x1, int y1, int x2, int y2, int thickness, int color) {
        int dx = x2 - x1;
        int dy = y2 - y1;
        int steps = Math.max(Math.abs(dx), Math.abs(dy));
        if (steps == 0) {
            g.fill(x1, y1, x1 + thickness, y1 + thickness, color);
            return;
        }
        int stride = steps > 400 ? Math.max(1, steps / 300) : 1;
        for (int i = 0; i <= steps; i += stride) {
            int px = x1 + (dx * i) / steps;
            int py = y1 + (dy * i) / steps;
            g.fill(px, py, px + thickness, py + thickness, color);
        }
    }

    private static int darkenRgb(int rgb, double factor) {
        int r = (int) Math.round(((rgb >> 16) & 0xFF) * factor);
        int g = (int) Math.round(((rgb >> 8) & 0xFF) * factor);
        int b = (int) Math.round((rgb & 0xFF) * factor);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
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
