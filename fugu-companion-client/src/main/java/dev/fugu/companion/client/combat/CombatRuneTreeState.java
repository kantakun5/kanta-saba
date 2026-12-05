package dev.fugu.companion.client.combat;

import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeNodeView;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Thread-safe singleton state for the dual-layer radial rune tree and pure-Java PoE-style
 * radial canvas camera, zoom, hit-test, and viewport fit geometry.
 */
public final class CombatRuneTreeState {
    private static final CombatRuneTreeState INSTANCE = new CombatRuneTreeState();

    private volatile TreeSnapshot latest = TreeSnapshot.EMPTY;
    private volatile long receivedAtMs;

    private CombatRuneTreeState() {}

    public static CombatRuneTreeState get() {
        return INSTANCE;
    }

    public TreeSnapshot onSnapshotBytes(byte[] bytes) {
        TreeSnapshot decoded = CombatTreeProtocolCodec.decodeSnapshotS2C(bytes);
        this.latest = decoded;
        this.receivedAtMs = System.currentTimeMillis();
        return decoded;
    }

    public TreeSnapshot onSnapshot(TreeSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        this.latest = snapshot;
        this.receivedAtMs = System.currentTimeMillis();
        return snapshot;
    }

    public TreeSnapshot snapshot() {
        return latest;
    }

    public List<String> summaryLines() {
        TreeSnapshot snap = latest;
        return snap == null ? List.of() : snap.summaryLines();
    }

    public boolean hasSummaryLines() {
        return !summaryLines().isEmpty();
    }

    public boolean hasSnapshot() {
        return receivedAtMs > 0L;
    }

    public long receivedAtMs() {
        return receivedAtMs;
    }

    public void clear() {
        this.latest = TreeSnapshot.EMPTY;
        this.receivedAtMs = 0L;
    }

    /** Pure-Java PoE radial canvas camera, zoom-around-cursor, minimap, search, and node hit-test helper. */
    public static final class CanvasViewport {
        public static final float MIN_ZOOM = 0.14f;
        public static final float MAX_ZOOM = 1.80f;
        public static final float DEFAULT_ZOOM = 0.17f;
        public static final float PAN_LIMIT = 1300.0f;

        private static final double TOUCH_PADDING_PX = 3.0;
        private static final double MIN_NODE_RADIUS_PX = 5.0;
        private static final double NODE_BOUNDS_PAD_WORLD = 22.0;
        private static final double MINIMAP_BOUNDS_PAD_WORLD = 80.0;

        private CanvasViewport() {}

        public record CameraState(double panX, double panY, float zoom) {}

        public record PanOffset(double panX, double panY) {}

        public record TreeBounds(double minX, double maxX, double minY, double maxY) {}

        public record ScreenPoint(double x, double y) {}

        public record MinimapViewportRect(int x, int y, int w, int h) {}

        private record MinimapProjection(
                double minX, double maxX, double minY, double maxY, double offsetX, double offsetY, double scale) {}

        public static float clampZoom(float zoom) {
            if (!Float.isFinite(zoom)) {
                return DEFAULT_ZOOM;
            }
            return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
        }

        public static PanOffset clampPan(double panX, double panY) {
            double x = Double.isFinite(panX) ? Math.max(-PAN_LIMIT, Math.min(PAN_LIMIT, panX)) : 0.0;
            double y = Double.isFinite(panY) ? Math.max(-PAN_LIMIT, Math.min(PAN_LIMIT, panY)) : 0.0;
            return new PanOffset(x, y);
        }

        public static double worldToScreenX(double wx, double centerX, double panX, float zoom) {
            double safeZoom = sanitizePositiveZoom(zoom);
            return centerX + (wx + panX) * safeZoom;
        }

        public static double worldToScreenY(double wy, double centerY, double panY, float zoom) {
            double safeZoom = sanitizePositiveZoom(zoom);
            return centerY + (wy + panY) * safeZoom;
        }

        public static double screenToWorldX(double sx, double centerX, double panX, float zoom) {
            double safeZoom = sanitizePositiveZoom(zoom);
            return (sx - centerX) / safeZoom - panX;
        }

        public static double screenToWorldY(double sy, double centerY, double panY, float zoom) {
            double safeZoom = sanitizePositiveZoom(zoom);
            return (sy - centerY) / safeZoom - panY;
        }

        /**
         * Zooms by {@code zoomFactor} while keeping the world coordinate under
         * {@code (cursorScreenX, cursorScreenY)} stationary.
         */
        public static CameraState zoomAroundCursor(
                double cursorScreenX,
                double cursorScreenY,
                double centerX,
                double centerY,
                double panX,
                double panY,
                float oldZoom,
                float zoomFactor) {
            float safeOldZoom = clampZoom(oldZoom);
            float safeFactor = (!Float.isFinite(zoomFactor) || zoomFactor <= 0.0f) ? 1.0f : zoomFactor;
            float newZoom = clampZoom(safeOldZoom * safeFactor);

            double worldX = screenToWorldX(cursorScreenX, centerX, panX, safeOldZoom);
            double worldY = screenToWorldY(cursorScreenY, centerY, panY, safeOldZoom);

            double rawPanX = (cursorScreenX - centerX) / newZoom - worldX;
            double rawPanY = (cursorScreenY - centerY) / newZoom - worldY;
            PanOffset clamped = clampPan(rawPanX, rawPanY);
            return new CameraState(clamped.panX(), clamped.panY(), newZoom);
        }

        public static double nodeRadiusPx(String tier, float zoom) {
            double safeZoom = sanitizePositiveZoom(zoom);
            String normalized = tier == null ? "" : tier.trim().toUpperCase(Locale.ROOT);
            double base = switch (normalized) {
                case "CORE" -> 18.0;
                case "KEYSTONE" -> 16.0;
                case "NOTABLE" -> 13.0;
                case "MINOR" -> 10.0;
                default -> 10.0;
            };
            return Math.max(MIN_NODE_RADIUS_PX, base * safeZoom);
        }

        public static Optional<TreeNodeView> hitTestNode(
                List<TreeNodeView> nodes,
                double mouseX,
                double mouseY,
                double centerX,
                double centerY,
                double panX,
                double panY,
                float zoom) {
            if (nodes == null || nodes.isEmpty() || !Double.isFinite(mouseX) || !Double.isFinite(mouseY)) {
                return Optional.empty();
            }
            TreeNodeView best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;
            for (TreeNodeView node : nodes) {
                if (node == null) {
                    continue;
                }
                double sx = worldToScreenX(node.x(), centerX, panX, zoom);
                double sy = worldToScreenY(node.y(), centerY, panY, zoom);
                double hitRadius = nodeRadiusPx(node.tier(), zoom) + TOUCH_PADDING_PX;
                double dx = mouseX - sx;
                double dy = mouseY - sy;
                double distSq = dx * dx + dy * dy;
                if (distSq <= hitRadius * hitRadius && distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = node;
                }
            }
            return Optional.ofNullable(best);
        }

        /**
         * Computes a clean initial zoom so the entire radial tree fits comfortably inside
         * {@code viewportW x viewportH} centered at {@code (0, 0)}.
         */
        public static float fitZoomForBounds(List<TreeNodeView> nodes, int viewportW, int viewportH) {
            if (nodes == null || nodes.isEmpty() || viewportW <= 0 || viewportH <= 0) {
                return DEFAULT_ZOOM;
            }
            double maxAbsX = 0.0;
            double maxAbsY = 0.0;
            boolean anyNode = false;
            for (TreeNodeView node : nodes) {
                if (node == null) {
                    continue;
                }
                anyNode = true;
                maxAbsX = Math.max(maxAbsX, Math.abs((double) node.x()));
                maxAbsY = Math.max(maxAbsY, Math.abs((double) node.y()));
            }
            if (!anyNode) {
                return DEFAULT_ZOOM;
            }
            double spanX = maxAbsX + NODE_BOUNDS_PAD_WORLD;
            double spanY = maxAbsY + NODE_BOUNDS_PAD_WORLD;
            double usableW = Math.max(40.0, viewportW - Math.min(48.0, viewportW * 0.10));
            double usableH = Math.max(40.0, viewportH - Math.min(76.0, viewportH * 0.24));
            float fit = (float) Math.min((usableW * 0.5) / spanX, (usableH * 0.5) / spanY);
            return clampZoom(fit);
        }

        /** Computes padded world bounding box for minimap projection. */
        public static TreeBounds computeBounds(List<TreeNodeView> nodes) {
            if (nodes == null || nodes.isEmpty()) {
                return new TreeBounds(
                        -MINIMAP_BOUNDS_PAD_WORLD,
                        MINIMAP_BOUNDS_PAD_WORLD,
                        -MINIMAP_BOUNDS_PAD_WORLD,
                        MINIMAP_BOUNDS_PAD_WORLD);
            }
            double minX = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            boolean anyNode = false;
            for (TreeNodeView node : nodes) {
                if (node == null) {
                    continue;
                }
                anyNode = true;
                minX = Math.min(minX, node.x());
                maxX = Math.max(maxX, node.x());
                minY = Math.min(minY, node.y());
                maxY = Math.max(maxY, node.y());
            }
            if (!anyNode) {
                return new TreeBounds(
                        -MINIMAP_BOUNDS_PAD_WORLD,
                        MINIMAP_BOUNDS_PAD_WORLD,
                        -MINIMAP_BOUNDS_PAD_WORLD,
                        MINIMAP_BOUNDS_PAD_WORLD);
            }
            return new TreeBounds(
                    minX - MINIMAP_BOUNDS_PAD_WORLD,
                    maxX + MINIMAP_BOUNDS_PAD_WORLD,
                    minY - MINIMAP_BOUNDS_PAD_WORLD,
                    maxY + MINIMAP_BOUNDS_PAD_WORLD);
        }

        /** Projects a world coordinate onto the minimap box while preserving aspect ratio. */
        public static ScreenPoint worldToMinimap(
                double wx, double wy, TreeBounds bounds, int mapX, int mapY, int mapW, int mapH) {
            if (mapW <= 0 || mapH <= 0) {
                return new ScreenPoint(mapX, mapY);
            }
            MinimapProjection proj = minimapProjection(bounds, mapX, mapY, mapW, mapH);
            double safeWx = Double.isFinite(wx) ? wx : 0.0;
            double safeWy = Double.isFinite(wy) ? wy : 0.0;
            double sx = proj.offsetX() + (safeWx - proj.minX()) * proj.scale();
            double sy = proj.offsetY() + (safeWy - proj.minY()) * proj.scale();
            return new ScreenPoint(sx, sy);
        }

        /** Converts a minimap click position into a clamped camera pan centering that world point. */
        public static CameraState minimapClickToPan(
                double clickX, double clickY, TreeBounds bounds, int mapX, int mapY, int mapW, int mapH) {
            if (mapW <= 0 || mapH <= 0 || !Double.isFinite(clickX) || !Double.isFinite(clickY)) {
                return new CameraState(0.0, 0.0, DEFAULT_ZOOM);
            }
            MinimapProjection proj = minimapProjection(bounds, mapX, mapY, mapW, mapH);
            double clampedClickX = Math.max(mapX, Math.min(mapX + mapW, clickX));
            double clampedClickY = Math.max(mapY, Math.min(mapY + mapH, clickY));
            double rawWx = proj.minX() + (clampedClickX - proj.offsetX()) / proj.scale();
            double rawWy = proj.minY() + (clampedClickY - proj.offsetY()) / proj.scale();
            double wx = Math.max(proj.minX(), Math.min(proj.maxX(), rawWx));
            double wy = Math.max(proj.minY(), Math.min(proj.maxY(), rawWy));
            PanOffset clamped = clampPan(-wx, -wy);
            return new CameraState(clamped.panX(), clamped.panY(), DEFAULT_ZOOM);
        }

        /** Computes the camera viewport rectangle projected onto the minimap box. */
        public static MinimapViewportRect viewportRectOnMinimap(
                int canvasW,
                int canvasH,
                double panX,
                double panY,
                float zoom,
                TreeBounds bounds,
                int mapX,
                int mapY,
                int mapW,
                int mapH) {
            return viewportRectOnMinimap(
                    canvasW, canvasH, 0, canvasH, panX, panY, zoom, bounds, mapX, mapY, mapW, mapH);
        }

        /**
         * Computes the camera viewport rectangle projected onto the minimap box for a canvas
         * spanning {@code [canvasTop, canvasBottom)} inside a screen of width {@code screenW}.
         */
        public static MinimapViewportRect viewportRectOnMinimap(
                int screenW,
                int screenH,
                int canvasTop,
                int canvasBottom,
                double panX,
                double panY,
                float zoom,
                TreeBounds bounds,
                int mapX,
                int mapY,
                int mapW,
                int mapH) {
            if (mapW <= 0 || mapH <= 0) {
                return new MinimapViewportRect(mapX, mapY, 0, 0);
            }
            int effectiveTop = Math.max(0, canvasTop);
            int effectiveBottom = Math.max(effectiveTop, canvasBottom);
            int canvasH = effectiveBottom - effectiveTop;
            if (screenW <= 0 || screenH <= 0 || canvasH <= 0) {
                return new MinimapViewportRect(mapX, mapY, mapW, mapH);
            }
            double centerX = screenW * 0.5;
            double centerY = (effectiveTop + effectiveBottom) * 0.5;
            double safePanX = Double.isFinite(panX) ? panX : 0.0;
            double safePanY = Double.isFinite(panY) ? panY : 0.0;
            double worldLeft = screenToWorldX(0.0, centerX, safePanX, zoom);
            double worldTop = screenToWorldY(effectiveTop, centerY, safePanY, zoom);
            double worldRight = screenToWorldX(screenW, centerX, safePanX, zoom);
            double worldBottom = screenToWorldY(effectiveBottom, centerY, safePanY, zoom);

            ScreenPoint tl = worldToMinimap(worldLeft, worldTop, bounds, mapX, mapY, mapW, mapH);
            ScreenPoint br = worldToMinimap(worldRight, worldBottom, bounds, mapX, mapY, mapW, mapH);

            int maxRight = mapX + mapW;
            int maxBottom = mapY + mapH;
            int left = (int) Math.round(Math.max(mapX, Math.min(maxRight - 1, tl.x())));
            int top = (int) Math.round(Math.max(mapY, Math.min(maxBottom - 1, tl.y())));
            int right = (int) Math.round(Math.max(left + 1, Math.min(maxRight, br.x())));
            int bottom = (int) Math.round(Math.max(top + 1, Math.min(maxBottom, br.y())));
            return new MinimapViewportRect(left, top, right - left, bottom - top);
        }

        /**
         * Returns whether {@code node} matches {@code query} across metadata fields or special
         * aliases ({@code "代償"} / {@code "keystone"}).
         */
        public static boolean matchesSearch(TreeNodeView node, String query) {
            if (node == null || query == null) {
                return false;
            }
            String q = query.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) {
                return false;
            }
            if ("代償".equals(q) || "keystone".equals(q)) {
                if (!node.drawback().isBlank() || "KEYSTONE".equalsIgnoreCase(node.tier())) {
                    return true;
                }
            }
            return containsIgnoreCase(node.name(), q)
                    || containsIgnoreCase(node.branch(), q)
                    || containsIgnoreCase(node.benefit(), q)
                    || containsIgnoreCase(node.drawback(), q)
                    || containsIgnoreCase(node.synergy(), q)
                    || containsIgnoreCase(node.id(), q)
                    || containsIgnoreCase(node.tier(), q);
        }

        /** Returns all non-null nodes matching {@code query} in input order. */
        public static List<TreeNodeView> searchNodes(List<TreeNodeView> nodes, String query) {
            if (nodes == null || nodes.isEmpty() || query == null || query.isBlank()) {
                return List.of();
            }
            List<TreeNodeView> matches = new ArrayList<>();
            for (TreeNodeView node : nodes) {
                if (matchesSearch(node, query)) {
                    matches.add(node);
                }
            }
            return List.copyOf(matches);
        }

        /** Returns a clamped camera state centered on {@code node} at {@code targetZoom}. */
        public static CameraState focusNode(TreeNodeView node, float targetZoom) {
            float zoom = clampZoom(targetZoom);
            if (node == null) {
                return new CameraState(0.0, 0.0, zoom);
            }
            PanOffset pan = clampPan(-node.x(), -node.y());
            return new CameraState(pan.panX(), pan.panY(), zoom);
        }

        private static boolean containsIgnoreCase(String field, String lowerQuery) {
            return field != null && !field.isEmpty() && field.toLowerCase(Locale.ROOT).contains(lowerQuery);
        }

        private static MinimapProjection minimapProjection(
                TreeBounds bounds, int mapX, int mapY, int mapW, int mapH) {
            TreeBounds b =
                    bounds == null
                            ? new TreeBounds(
                                    -MINIMAP_BOUNDS_PAD_WORLD,
                                    MINIMAP_BOUNDS_PAD_WORLD,
                                    -MINIMAP_BOUNDS_PAD_WORLD,
                                    MINIMAP_BOUNDS_PAD_WORLD)
                            : bounds;
            double minX = Double.isFinite(b.minX()) ? b.minX() : -MINIMAP_BOUNDS_PAD_WORLD;
            double maxX = Double.isFinite(b.maxX()) ? b.maxX() : MINIMAP_BOUNDS_PAD_WORLD;
            double minY = Double.isFinite(b.minY()) ? b.minY() : -MINIMAP_BOUNDS_PAD_WORLD;
            double maxY = Double.isFinite(b.maxY()) ? b.maxY() : MINIMAP_BOUNDS_PAD_WORLD;
            if (maxX <= minX) {
                double midX = (minX + maxX) * 0.5;
                minX = midX - MINIMAP_BOUNDS_PAD_WORLD;
                maxX = midX + MINIMAP_BOUNDS_PAD_WORLD;
            }
            if (maxY <= minY) {
                double midY = (minY + maxY) * 0.5;
                minY = midY - MINIMAP_BOUNDS_PAD_WORLD;
                maxY = midY + MINIMAP_BOUNDS_PAD_WORLD;
            }
            double spanX = maxX - minX;
            double spanY = maxY - minY;
            double safeW = Math.max(1.0, mapW);
            double safeH = Math.max(1.0, mapH);
            double scale = Math.min(safeW / spanX, safeH / spanY);
            double offsetX = mapX + (safeW - spanX * scale) * 0.5;
            double offsetY = mapY + (safeH - spanY * scale) * 0.5;
            return new MinimapProjection(minX, maxX, minY, maxY, offsetX, offsetY, scale);
        }

        private static double sanitizePositiveZoom(float zoom) {
            return (!Float.isFinite(zoom) || zoom <= 0.0f) ? DEFAULT_ZOOM : zoom;
        }
    }
}
