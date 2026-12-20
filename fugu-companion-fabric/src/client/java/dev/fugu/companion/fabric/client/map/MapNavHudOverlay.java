package dev.fugu.companion.fabric.client.map;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Top compass navigation bar for Fugu Map (B-242c): stone-framed strip with N/E/S/W ticks around
 * the player yaw, a warm-gold target marker at the relative bearing, the target label and either
 * the distance ({@code 123m}) or {@code 別ディメンション} for cross-dimension targets. In live mode the
 * bar shifts below any vanilla BossBar and auto-completes (cancel + toast) once the target is
 * within {@link MapClientState.NavGuidance#ARRIVAL_DISTANCE_BLOCKS}m.
 *
 * <p>Exposes {@link #renderAt}, {@link #measureBaseSize} and {@link #setExternalEditorSuppressed}
 * so {@code CombatHudLayoutScreen} can position, scale, fade and preview this part cleanly.
 */
public final class MapNavHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "map_nav_hud");

    public static final int BASE_WIDTH = 220;
    public static final int BASE_HEIGHT = 26;
    private static final int TRACK_X = 6;
    private static final int TRACK_Y = 3;
    private static final int TRACK_W = 208;
    private static final int TRACK_H = 10;
    private static final int TEXT_Y = 15;
    private static final double COMPASS_SPAN_DEGREES = 60.0;
    private static final double COMPASS_TICK_STEP_DEGREES = 15.0;
    private static final int BOSS_BAR_CLEARANCE_PX = 30;

    // Minecraft yaw of the four cardinal directions (0 = south, 90 = west, 180 = north, 270 = east).
    private static final Object[][] CARDINALS = {
        {"N", 180.0},
        {"E", 270.0},
        {"S", 0.0},
        {"W", 90.0},
    };

    private static volatile boolean externalEditorSuppressed;
    private static boolean renderErrorLogged;
    private static boolean arrivalCancelSent;
    private static String arrivalTargetSignature = "";

    private static final Field BOSS_EVENTS_FIELD = findBossEventsField();

    private MapNavHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, MapNavHudOverlay::extractRenderState);
    }

    /**
     * Allows an external HUD layout editor screen to suppress the live navigation bar while
     * drawing its own draggable preview via {@link #renderAt}.
     */
    public static void setExternalEditorSuppressed(boolean suppressed) {
        externalEditorSuppressed = suppressed;
    }

    public static boolean isExternalEditorSuppressed() {
        return externalEditorSuppressed;
    }

    public static int[] measureBaseSize() {
        return new int[] {BASE_WIDTH, BASE_HEIGHT};
    }

    /**
     * Renders the compass bar at the supplied top-left anchor. In live mode ({@code preview ==
     * false}) the bar is hidden while {@link CombatHudLayoutScreen} or {@code FuguMapScreen} is
     * open (or while suppressed), shifts down below visible vanilla BossBars, renders only while a
     * navigation target is active, and auto-completes on arrival.
     */
    public static void renderAt(
            GuiGraphicsExtractor gui, Minecraft mc, int x, int y, float scale, float opacity, boolean preview) {
        if (gui == null) {
            return;
        }
        Minecraft client = mc != null ? mc : Minecraft.getInstance();
        if (!preview) {
            if (externalEditorSuppressed) {
                return;
            }
            if (client != null && client.gui != null && client.gui.screen() != null) {
                if (client.gui.screen() instanceof CombatHudLayoutScreen
                        || client.gui.screen() instanceof FuguMapScreen) {
                    return;
                }
            }
        }
        MapClientState state = MapClientState.get();
        MapClientState.NavGuidance guidance = MapNetworking.computeGuidance(client, state);
        if (!preview && !guidance.active()) {
            // Inactive reset lives in the tick-side advanceArrival; drawing only skips.
            return;
        }

        float safeScale = CombatHudLayout.clampScale(scale);
        float op = CombatHudLayout.clampOpacity(opacity);
        // B-297: the live entrance now passes the solver-resolved Y (already below the
        // update notice / actual vanilla BossBar count), so no fixed +30px shift here.
        int drawY = y;
        var pose = gui.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, drawY);
            pose.scale(safeScale, safeScale);
            drawPanelWithOpacity(gui, 0, 0, BASE_WIDTH, BASE_HEIGHT, op);
            drawContents(gui, client, state, guidance, preview, op);
        } finally {
            pose.popMatrix();
        }
    }

    private static void extractRenderState(GuiGraphicsExtractor gui, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_MAP_NAV,
                    client,
                    CombatStudioOverlay.isCutinHidingOtherHud(),
                    externalEditorSuppressed)) {
                return;
            }
            if (client.player == null || client.level == null) {
                return;
            }
            if (client.gameDirectory != null) {
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            }
            if (MapClientState.get().navigation().isEmpty()) {
                return;
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            var cfg = CombatClientSettings.get().hudLayout(HudPart.MAP_NAV_HUD);
            int[] base = measureBaseSize();
            var solved = LiveHudLayoutCoordinator.resolveLive(client, System.currentTimeMillis());
            ScreenRect rect = solved.mapNavRect();
            float drawScale = cfg.scale();
            if (rect != null && rect.width() > 0 && rect.height() > 0) {
                drawScale =
                        CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], cfg)
                                .effectiveScale();
            } else {
                rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], cfg);
            }
            renderAt(gui, client, rect.x(), rect.y(), drawScale, cfg.opacity(), false);
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("MapNavHudOverlay render failed", t);
            }
        }
    }

    static String arrivalSignature(MapClientState.NavGuidance guidance) {
        return guidance.kind()
                + "|"
                + guidance.worldName()
                + "|"
                + Math.round(guidance.targetX() * 10.0)
                + ","
                + Math.round(guidance.targetY() * 10.0)
                + ","
                + Math.round(guidance.targetZ() * 10.0);
    }

    /** Clears the once-per-episode arrival latch (tick-side inactive/session reset). */
    static void resetArrivalTracking() {
        arrivalCancelSent = false;
        arrivalTargetSignature = "";
    }

    /** Arrival toast only when the cancel was just sent and the common gate allows it now. */
    static boolean shouldShowArrivalToast(boolean cancelSentNow, boolean gateAllowed) {
        return cancelSentNow && gateAllowed;
    }

    /**
     * Tick-side arrival advance (called from {@code MapClientMod.onClientTick} only — never
     * from rendering, so preview is untouched). Inactive guidance resets the episode. On
     * arrival the cancel is sent and the latch consumed exactly once; when the common gate
     * blocks at that moment (screen/F1/cut-in/external suppression) the toast is dropped
     * and never shown on return.
     */
    static void advanceArrival(
            Minecraft client, MapClientState state, MapClientState.NavGuidance guidance) {
        if (guidance == null || !guidance.active()) {
            resetArrivalTracking();
            return;
        }
        String signature = arrivalSignature(guidance);
        if (!signature.equals(arrivalTargetSignature)) {
            arrivalTargetSignature = signature;
            arrivalCancelSent = false;
        }
        if (!guidance.arrived()) {
            arrivalCancelSent = false;
            return;
        }
        if (arrivalCancelSent || client == null || client.player == null) {
            return;
        }
        if (MapNetworking.sendNavCancel(client.player.getUUID())) {
            arrivalCancelSent = true;
            boolean gateAllowed =
                    FuguHudGate.allowLiveHud(
                            client, CombatStudioOverlay.isCutinHidingOtherHud(), externalEditorSuppressed);
            if (shouldShowArrivalToast(true, gateAllowed) && state != null) {
                state.pushToast("目的地に到着しました");
            }
        }
    }

    private static void drawContents(
            GuiGraphicsExtractor gui,
            Minecraft client,
            MapClientState state,
            MapClientState.NavGuidance guidance,
            boolean preview,
            float op) {
        Font font = client != null ? client.font : null;
        boolean hasWorld = client != null && client.player != null && client.level != null;
        float playerYaw = hasWorld ? client.player.getYRot() : 0.0f;

        // Display values: live guidance, or a realistic sample in the layout-editor preview.
        String label;
        String distanceText;
        double targetBearingDegrees;
        boolean showTargetMarker;
        if (preview && !guidance.active()) {
            label = "ピン #1";
            distanceText = "123m";
            targetBearingDegrees = 35.0;
            showTargetMarker = true;
        } else {
            label = resolveTargetLabel(state, guidance);
            if (!guidance.sameDimension()) {
                distanceText = "別ディメンション";
                targetBearingDegrees = Double.NaN;
                showTargetMarker = false;
            } else if (Double.isFinite(guidance.horizontalDistance())) {
                distanceText = Math.round(guidance.horizontalDistance()) + "m";
                targetBearingDegrees = guidance.bearingDegrees();
                showTargetMarker = Double.isFinite(targetBearingDegrees);
            } else {
                distanceText = "";
                targetBearingDegrees = Double.NaN;
                showTargetMarker = false;
            }
        }

        // Compass track on a dark counter well.
        drawInsetWellWithOpacity(gui, TRACK_X, TRACK_Y, TRACK_W, TRACK_H, McUiPalette.COUNTER_BG, op);
        double centerX = TRACK_X + TRACK_W / 2.0;
        if (font != null) {
            // Fine 15-degree ticks along the bottom of the track (30-degree ticks are taller).
            int tickColor = applyOp(McUiPalette.DARK_TEXT_MUTED, Math.max(op, 0.92f));
            int trackBottom = TRACK_Y + TRACK_H;
            for (double rel = -COMPASS_SPAN_DEGREES; rel <= COMPASS_SPAN_DEGREES; rel += COMPASS_TICK_STEP_DEGREES) {
                int tickX = (int) Math.round(centerX + (rel / COMPASS_SPAN_DEGREES) * (TRACK_W / 2.0 - 4.0));
                int tickH = ((int) Math.round(rel) % 30 == 0) ? 3 : 2;
                gui.fill(tickX, trackBottom - tickH, tickX + 1, trackBottom, tickColor);
            }
            for (Object[] cardinal : CARDINALS) {
                String letter = (String) cardinal[0];
                double cardinalYaw = (Double) cardinal[1];
                double relative = normalize180(cardinalYaw - playerYaw);
                if (Math.abs(relative) > COMPASS_SPAN_DEGREES) {
                    continue;
                }
                int tickX = (int) Math.round(centerX + (relative / COMPASS_SPAN_DEGREES) * (TRACK_W / 2.0 - 4.0));
                int color =
                        "N".equals(letter) ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_TEXT_MUTED;
                int textX = tickX - font.width(letter) / 2;
                gui.text(font, letter, textX, TRACK_Y, applyOp(color, Math.max(op, 0.92f)), true);
            }
            // Target marker at the relative bearing (clamped to the track edges).
            if (showTargetMarker) {
                double clamped = Math.max(-COMPASS_SPAN_DEGREES, Math.min(COMPASS_SPAN_DEGREES, targetBearingDegrees));
                int markerX = (int) Math.round(centerX + (clamped / COMPASS_SPAN_DEGREES) * (TRACK_W / 2.0 - 4.0));
                int gold = applyOp(McUiPalette.CREATIVE_TAB_GOLD, Math.max(op, 0.92f));
                int top = TRACK_Y;
                gui.fill(markerX - 3, top, markerX + 4, top + 1, gold);
                gui.fill(markerX - 2, top + 1, markerX + 3, top + 2, gold);
                gui.fill(markerX - 1, top + 2, markerX + 2, top + 3, gold);
            }
            // Centre caret = player facing, pinned to the track bottom clear of the cardinal letters.
            int caretX = TRACK_X + TRACK_W / 2;
            int caretColor = applyOp(McUiPalette.DARK_TEXT_PRIMARY, Math.max(op, 0.92f));
            gui.fill(caretX - 2, TRACK_Y + TRACK_H - 2, caretX + 3, TRACK_Y + TRACK_H - 1, caretColor);
            gui.fill(caretX - 1, TRACK_Y + TRACK_H - 1, caretX + 2, TRACK_Y + TRACK_H, caretColor);
        }

        // Label (left, with destination-kind dot) + distance (right) on the stone strip, 1.0x shadowless ink.
        if (font != null) {
            String distance = distanceText == null ? "" : distanceText;
            int distanceW = distance.isEmpty() ? 0 : font.width(distance);
            int dotColor = destinationDotColor(state, guidance, preview);
            int dotX = 6;
            int dotY = TEXT_Y + 1;
            int dotArgb = applyOp(dotColor, Math.max(op, 0.92f));
            gui.fill(dotX + 1, dotY, dotX + 4, dotY + 1, dotArgb);
            gui.fill(dotX, dotY + 1, dotX + 5, dotY + 4, dotArgb);
            gui.fill(dotX + 1, dotY + 4, dotX + 4, dotY + 5, dotArgb);
            int labelX = dotX + 8;
            int labelMaxPx = Math.max(16, BASE_WIDTH - 6 - distanceW - (distanceW > 0 ? 6 : 0) - labelX);
            String shownLabel = trim(font, label, labelMaxPx);
            gui.text(font, shownLabel, labelX, TEXT_Y, applyOp(McUiPalette.TEXT_PRIMARY, op), false);
            if (!distance.isEmpty()) {
                gui.text(
                        font,
                        distance,
                        BASE_WIDTH - 6 - distanceW,
                        TEXT_Y,
                        applyOp(McUiPalette.TEXT_PRIMARY, op),
                        false);
            }
        }
    }

    private static String resolveTargetLabel(MapClientState state, MapClientState.NavGuidance guidance) {
        // Prefer the matching pin's name when the target is a pin/coords at a known pin location.
        if (state != null && guidance != null && guidance.active()) {
            for (MapStateCodec.PinEntry pin : state.pins()) {
                if (pin.worldName().equals(guidance.worldName())
                        && Double.compare(pin.x(), guidance.targetX()) == 0
                        && Double.compare(pin.z(), guidance.targetZ()) == 0
                        && !pin.name().isBlank()) {
                    return pin.name();
                }
            }
        }
        return switch (normalizeKind(guidance)) {
            case "pin" -> "ピン";
            case "player" -> "プレイヤー";
            case "death" -> "死亡地点";
            default -> "目的地";
        };
    }

    static int destinationDotColor(MapClientState state, MapClientState.NavGuidance guidance, boolean preview) {
        if (state != null && guidance != null && guidance.active()) {
            for (MapStateCodec.PinEntry pin : state.pins()) {
                if (pin.worldName().equals(guidance.worldName())
                        && Double.compare(pin.x(), guidance.targetX()) == 0
                        && Double.compare(pin.z(), guidance.targetZ()) == 0) {
                    return MapDyeColor.fromIdOrDefault(pin.dyeColorId()).argb();
                }
            }
        }
        if (preview && (guidance == null || !guidance.active())) {
            return MapDyeColor.FOREST_GREEN.argb();
        }
        return switch (normalizeKind(guidance)) {
            case "death" -> McUiPalette.DARK_CORAL_RED;
            case "player" -> MapDyeColor.STEEL_BLUE.argb();
            case "pin" -> MapDyeColor.FOREST_GREEN.argb();
            default -> McUiPalette.CREATIVE_TAB_GOLD;
        };
    }

    static String normalizeKind(MapClientState.NavGuidance guidance) {
        if (guidance == null || guidance.kind() == null) {
            return "";
        }
        return guidance.kind().trim().toLowerCase(Locale.ROOT);
    }

    private static double normalize180(double degrees) {
        if (!Double.isFinite(degrees)) {
            return Double.NaN;
        }
        double result = degrees % 360.0;
        while (result <= -180.0) {
            result += 360.0;
        }
        while (result > 180.0) {
            result -= 360.0;
        }
        return result == 0.0 ? 0.0 : result;
    }

    // ------------------------------------------------------------------ BossBar avoidance

    /**
     * True when vanilla BossBars are currently shown. {@code Hud#getBossOverlay()} exposes the
     * {@link BossHealthOverlay}; its private {@code events} map is read reflectively (cached field,
     * failures degrade to {@code false} = no shift).
     */
    static boolean hasVisibleBossBar(Minecraft mc) {
        if (mc == null || mc.gui == null || mc.gui.hud == null || BOSS_EVENTS_FIELD == null) {
            return false;
        }
        try {
            BossHealthOverlay overlay = mc.gui.hud.getBossOverlay();
            if (overlay == null) {
                return false;
            }
            Object events = BOSS_EVENTS_FIELD.get(overlay);
            return events instanceof Map<?, ?> eventsMap && !eventsMap.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Field findBossEventsField() {
        try {
            Field field = BossHealthOverlay.class.getDeclaredField("events");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ stone chrome helpers

    private static void drawPanelWithOpacity(GuiGraphicsExtractor gui, int x, int y, int w, int h, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawTexturedContainerPanel(gui, x, y, w, h);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg = applyOp(McUiPalette.PANEL_BG, op);
        int border = applyOp(McUiPalette.PANEL_OUTLINE, op);
        if (w < 8 || h < 8) {
            gui.fill(x, y, x + w, y + h, bg);
            gui.outline(x, y, w, h, border);
            return;
        }
        int light = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        int dark = applyOp(McUiPalette.PANEL_BEVEL_DARK, op);
        gui.fill(x + 3, y + 3, x + w - 3, y + h - 3, bg);
        if (w > 6 && h > 6) {
            McGuiChrome.drawTiledBlock(
                    gui, McGuiChrome.STONE_BLOCK_TEX, x + 3, y + 3, w - 6, h - 6, 16, applyOp(McUiPalette.STONE_GRAIN_TINT, op));
        }
        gui.fill(x + 2, y + 1, x + w - 3, y + 3, light);
        gui.fill(x + 1, y + 2, x + 3, y + h - 3, light);
        gui.fill(x + 3, y + 3, x + 4, y + 4, light);
        gui.fill(x + 3, y + h - 3, x + w - 2, y + h - 1, dark);
        gui.fill(x + w - 3, y + 3, x + w - 1, y + h - 2, dark);
        gui.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, dark);
        gui.fill(x + w - 3, y + 2, x + w - 2, y + 3, bg);
        gui.fill(x + 2, y + h - 3, x + 3, y + h - 2, bg);
        gui.fill(x + 2, y, x + w - 3, y + 1, border);
        gui.fill(x + 3, y + h - 1, x + w - 2, y + h, border);
        gui.fill(x, y + 2, x + 1, y + h - 3, border);
        gui.fill(x + w - 1, y + 3, x + w, y + h - 2, border);
        gui.fill(x + 1, y + 1, x + 2, y + 2, border);
        gui.fill(x + w - 3, y + 1, x + w - 2, y + 2, border);
        gui.fill(x + 1, y + h - 3, x + 2, y + h - 2, border);
        gui.fill(x + 2, y + h - 2, x + 3, y + h - 1, border);
        gui.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, border);
    }

    private static void drawInsetWellWithOpacity(
            GuiGraphicsExtractor gui, int x, int y, int w, int h, int fillArgb, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawInsetWell(gui, x, y, w, h, fillArgb);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int fill = applyOp(fillArgb, op);
        if (w < 3 || h < 3) {
            gui.fill(x, y, x + w, y + h, fill);
            return;
        }
        int shadow = applyOp(McUiPalette.SLOT_SHADOW, op);
        int light = applyOp(McUiPalette.SLOT_LIGHT, op);
        gui.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        gui.fill(x, y, x + w - 1, y + 1, shadow);
        gui.fill(x, y + 1, x + 1, y + h - 1, shadow);
        gui.fill(x + 1, y + h - 1, x + w, y + h, light);
        gui.fill(x + w - 1, y + 1, x + w, y + h - 1, light);
        gui.fill(x + w - 1, y, x + w, y + 1, fill);
        gui.fill(x, y + h - 1, x + 1, y + h, fill);
    }

    private static int applyOp(int argb, float op) {
        return op >= 0.999f ? argb : CombatHudLayout.applyOpacity(argb, op);
    }

    private static String trim(Font font, String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxPx - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxPx);
        }
        return font.plainSubstrByWidth(text, limit) + ellipsis;
    }
}
