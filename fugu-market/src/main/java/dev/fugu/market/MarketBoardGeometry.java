package dev.fugu.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java wall geometry and persistence record for real-time market boards.
 * Coordinates use Minecraft right-handed axes (+X East, +Y Up, +Z South).
 */
public final class MarketBoardGeometry {
    private MarketBoardGeometry() {}

    public enum Facing {
        NORTH(0, -1, -1, 0),
        SOUTH(0, 1, 1, 0),
        EAST(1, 0, 0, -1),
        WEST(-1, 0, 0, 1);

        private final int modX;
        private final int modZ;
        private final int rightX;
        private final int rightZ;

        Facing(int modX, int modZ, int rightX, int rightZ) {
            this.modX = modX;
            this.modZ = modZ;
            this.rightX = rightX;
            this.rightZ = rightZ;
        }

        /** Outward normal from the wall into the air block hosting the GlowItemFrame. */
        public int modX() {
            return modX;
        }

        public int modZ() {
            return modZ;
        }

        /** Viewer-right unit vector when facing the wall board head-on. */
        public int rightX() {
            return rightX;
        }

        public int rightZ() {
            return rightZ;
        }

        public static Facing parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "NORTH" -> NORTH;
                case "SOUTH" -> SOUTH;
                case "EAST" -> EAST;
                case "WEST" -> WEST;
                default -> null;
            };
        }
    }

    public record BlockPos(int x, int y, int z) {}

    public record TilePlacement(
            int col, int row, int tileIndex, BlockPos airPos, BlockPos backingPos) {}

    /**
     * Persistent specification of a mounted market board.
     * {@code originX/Y/Z} is the bottom-left backing wall block (col=0, row=height-1).
     */
    public record BoardRecord(
            String id,
            UUID owner,
            String world,
            int originX,
            int originY,
            int originZ,
            Facing facing,
            MarketBoardSize size,
            String instrument,
            String timeframe,
            String chartStyle,
            boolean autoCycle,
            List<Integer> mapIds,
            long createdAtMs,
            long updatedAtMs) {
        public BoardRecord {
            id = Objects.requireNonNull(id, "id");
            owner = Objects.requireNonNull(owner, "owner");
            world = Objects.requireNonNull(world, "world");
            facing = Objects.requireNonNull(facing, "facing");
            size = Objects.requireNonNull(size, "size");
            instrument = instrument == null ? "" : instrument.trim().toUpperCase(Locale.ROOT);
            timeframe = normalizeTimeframe(timeframe);
            chartStyle = normalizeChartStyle(chartStyle);
            mapIds = mapIds == null ? List.of() : List.copyOf(mapIds);
        }

        public BlockPos originBacking() {
            return new BlockPos(originX, originY, originZ);
        }

        public List<TilePlacement> tiles() {
            return computeTiles(originBacking(), facing, size);
        }

        public String shortId() {
            return id.length() <= 8 ? id : id.substring(0, 8);
        }

        public BoardRecord withDisplay(
                String newInstrument, String newTimeframe, String newChartStyle, boolean newAutoCycle, long nowMs) {
            return new BoardRecord(
                    id,
                    owner,
                    world,
                    originX,
                    originY,
                    originZ,
                    facing,
                    size,
                    newInstrument,
                    newTimeframe,
                    newChartStyle,
                    newAutoCycle,
                    mapIds,
                    createdAtMs,
                    nowMs);
        }

        public BoardRecord withMapIds(List<Integer> newMapIds, long nowMs) {
            return new BoardRecord(
                    id,
                    owner,
                    world,
                    originX,
                    originY,
                    originZ,
                    facing,
                    size,
                    instrument,
                    timeframe,
                    chartStyle,
                    autoCycle,
                    newMapIds,
                    createdAtMs,
                    nowMs);
        }
    }

    /**
     * Computes all tiles in row-major order (row 0 = top, row height-1 = bottom; col 0 = viewer-left).
     * {@code clickedWallBlock} is the bottom-left backing block (col=0, row=height-1).
     */
    public static List<TilePlacement> computeTiles(
            BlockPos clickedWallBlock, Facing facing, MarketBoardSize size) {
        Objects.requireNonNull(clickedWallBlock, "clickedWallBlock");
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(size, "size");
        int w = size.width();
        int h = size.height();
        List<TilePlacement> out = new ArrayList<>(w * h);
        int baseAirX = clickedWallBlock.x() + facing.modX();
        int baseAirY = clickedWallBlock.y();
        int baseAirZ = clickedWallBlock.z() + facing.modZ();
        int idx = 0;
        for (int row = 0; row < h; row++) {
            int y = baseAirY + (h - 1 - row);
            for (int col = 0; col < w; col++) {
                int airX = baseAirX + col * facing.rightX();
                int airZ = baseAirZ + col * facing.rightZ();
                int backX = airX - facing.modX();
                int backZ = airZ - facing.modZ();
                out.add(
                        new TilePlacement(
                                col,
                                row,
                                idx++,
                                new BlockPos(airX, y, airZ),
                                new BlockPos(backX, y, backZ)));
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static boolean airOverlaps(List<TilePlacement> a, List<TilePlacement> b) {
        Set<BlockPos> set = new HashSet<>(a.size() * 2);
        for (TilePlacement tp : a) {
            set.add(tp.airPos());
        }
        for (TilePlacement tp : b) {
            if (set.contains(tp.airPos())) {
                return true;
            }
        }
        return false;
    }

    public static double distanceSquaredToBoard(BoardRecord board, double px, double py, double pz) {
        double cx = board.originX() + board.facing().modX() + ((board.size().width() - 1) * 0.5) * board.facing().rightX() + 0.5;
        double cy = board.originY() + (board.size().height() * 0.5);
        double cz = board.originZ() + board.facing().modZ() + ((board.size().width() - 1) * 0.5) * board.facing().rightZ() + 0.5;
        double dx = px - cx;
        double dy = py - cy;
        double dz = pz - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    public static boolean isDisallowedWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String lower = worldName.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("fugu_raid");
    }

    public static String normalizeTimeframe(String raw) {
        if (raw == null || raw.isBlank()) {
            return "10m";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "1h" -> "1h";
            case "1d" -> "1d";
            default -> "10m";
        };
    }

    public static String normalizeChartStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return "candle";
        }
        return "line".equalsIgnoreCase(raw.trim()) ? "line" : "candle";
    }

    public static String encodeMapIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(ids.size() * 6);
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    public static List<Integer> decodeMapIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = raw.split(",");
        List<Integer> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                out.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableList(out);
    }
}
