package dev.fugu.map.core.mesh;

import java.util.Objects;

/**
 * 純 Java 関数型プローブ経由で 16x16 2D タイルを生成する。
 *
 * <p>プローブ座標は (local x 0..15, world y, local z 0..15)。
 * 地上モードは最高不透過ブロックを採用し、洞窟/ネザーモードは
 * y=122（または min(122,maxY)）から下向きに走査して最初に連続 2 ブロック以上の
 * 空洞を抜けた直下の固体（不透過）表面を採用する。空洞が無い列は
 * y=64 付近の最近傍固体への安全フォールバックを行う。</p>
 *
 * <p>結果は 256 セルの RGB（バイオーム乗算＋法線陰影適用済み）、
 * 標高バイト（0..255 正規化）、陰影バイト、採用表面 Y を保持する。</p>
 */
public final class Tile2DBuilder {

    public static final int TILE_SIZE = 16;
    public static final int CELLS = TILE_SIZE * TILE_SIZE;
    public static final int NETHER_SCAN_TOP_Y = 122;
    public static final int CAVE_AIR_RUN_MINIMUM = 2;
    public static final int FALLBACK_Y = 64;

    public Tile2DBuilder() {
    }

    @FunctionalInterface
    public interface BlockProbe {
        ProbeCell probe(int x, int y, int z);
    }

    /** 1 セルのプローブ結果。rgb は 0x000000..0xFFFFFF。 */
    public record ProbeCell(boolean isAir, boolean opaque, int baseRgb, int biomeRgb, boolean biomeTinted) {
        public static final ProbeCell AIR = new ProbeCell(true, false, 0x000000, 0xFFFFFF, false);

        public ProbeCell {
            requireRgb(baseRgb, "baseRgb");
            requireRgb(biomeRgb, "biomeRgb");
        }

        private static void requireRgb(int rgb, String name) {
            if (rgb < 0 || rgb > 0xFFFFFF) {
                throw new IllegalArgumentException(name + " out of range 0x000000..0xFFFFFF: " + rgb);
            }
        }

        public static ProbeCell air() {
            return AIR;
        }

        public static ProbeCell solid(int baseRgb) {
            return new ProbeCell(false, true, baseRgb, 0xFFFFFF, false);
        }

        public static ProbeCell solid(int baseRgb, int biomeRgb, boolean biomeTinted) {
            return new ProbeCell(false, true, baseRgb, biomeRgb, biomeTinted);
        }

        /** 非空気だが不透過ではないセル（水・ガラス等）。 */
        public static ProbeCell nonOpaque(int baseRgb) {
            return new ProbeCell(false, false, baseRgb, 0xFFFFFF, false);
        }

        public static ProbeCell nonOpaque(int baseRgb, int biomeRgb, boolean biomeTinted) {
            return new ProbeCell(false, false, baseRgb, biomeRgb, biomeTinted);
        }
    }

    public enum Mode {
        SURFACE,
        CAVE_NETHER
    }

    /** 生成された 16x16 タイル。配列は防御コピーで保持する。 */
    public record Tile2D(int[] colorsRgb, byte[] elevations, byte[] shades, int[] surfaceYs) {
        public Tile2D {
            if (colorsRgb == null || colorsRgb.length != CELLS
                    || elevations == null || elevations.length != CELLS
                    || shades == null || shades.length != CELLS
                    || surfaceYs == null || surfaceYs.length != CELLS) {
                throw new IllegalArgumentException("Tile2D arrays must all have length " + CELLS);
            }
            colorsRgb = colorsRgb.clone();
            elevations = elevations.clone();
            shades = shades.clone();
            surfaceYs = surfaceYs.clone();
        }

        @Override
        public int[] colorsRgb() {
            return colorsRgb.clone();
        }

        @Override
        public byte[] elevations() {
            return elevations.clone();
        }

        @Override
        public byte[] shades() {
            return shades.clone();
        }

        @Override
        public int[] surfaceYs() {
            return surfaceYs.clone();
        }

        private static int cellIndex(int x, int z) {
            if (x < 0 || x > 15 || z < 0 || z > 15) {
                throw new IllegalArgumentException("x/z out of range 0..15");
            }
            return z * TILE_SIZE + x;
        }

        public int colorRgbAt(int x, int z) {
            return colorsRgb[cellIndex(x, z)];
        }

        /** 標高バイトを符号なし 0..255 で返す。 */
        public int elevationAt(int x, int z) {
            return elevations[cellIndex(x, z)] & 0xFF;
        }

        /** 陰影バイトを符号なし 0..255 で返す。 */
        public int shadeAt(int x, int z) {
            return shades[cellIndex(x, z)] & 0xFF;
        }

        public int surfaceYAt(int x, int z) {
            return surfaceYs[cellIndex(x, z)];
        }
    }

    private record Selected(int y, ProbeCell cell) {
    }

    public Tile2D build(BlockProbe probe, int minY, int maxY, Mode mode) {
        if (probe == null) {
            throw new IllegalArgumentException("probe must not be null");
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        if (minY > maxY) {
            throw new IllegalArgumentException("minY must be <= maxY");
        }
        ProbeCell[] chosenCells = new ProbeCell[CELLS];
        int[] chosenY = new int[CELLS];
        byte[] elevations = new byte[CELLS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                Selected sel = mode == Mode.SURFACE
                        ? selectSurface(probe, x, z, minY, maxY)
                        : selectCave(probe, x, z, minY, maxY);
                int i = z * 16 + x;
                chosenY[i] = sel.y();
                chosenCells[i] = sel.cell();
                elevations[i] = (byte) elevationByte(sel.y(), minY, maxY);
            }
        }
        int[] colors = new int[CELLS];
        byte[] shades = new byte[CELLS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = z * 16 + x;
                int shade = shadeAt(elevations, x, z);
                shades[i] = (byte) shade;
                colors[i] = applyShade(effectiveRgb(chosenCells[i]), shade);
            }
        }
        return new Tile2D(colors, elevations, shades, chosenY);
    }

    public Tile2D buildSurface(BlockProbe probe, int minY, int maxY) {
        return build(probe, minY, maxY, Mode.SURFACE);
    }

    public Tile2D buildCaveNether(BlockProbe probe, int minY, int maxY) {
        return build(probe, minY, maxY, Mode.CAVE_NETHER);
    }

    public static Tile2D buildTile(BlockProbe probe, int minY, int maxY, Mode mode) {
        return new Tile2DBuilder().build(probe, minY, maxY, mode);
    }

    // ----------------------------------------------------------- selection

    private static Selected selectSurface(BlockProbe probe, int x, int z, int minY, int maxY) {
        for (int y = maxY; y >= minY; y--) {
            ProbeCell c = sample(probe, x, y, z);
            if (!c.isAir() && c.opaque()) {
                return new Selected(y, c);
            }
        }
        for (int y = maxY; y >= minY; y--) {
            ProbeCell c = sample(probe, x, y, z);
            if (!c.isAir()) {
                return new Selected(y, c);
            }
        }
        return new Selected(minY - 1, ProbeCell.AIR);
    }

    private static Selected selectCave(BlockProbe probe, int x, int z, int minY, int maxY) {
        int startY = Math.min(NETHER_SCAN_TOP_Y, maxY);
        int airRun = 0;
        for (int y = startY; y >= minY; y--) {
            ProbeCell c = sample(probe, x, y, z);
            if (c.isAir()) {
                airRun++;
                continue;
            }
            if (c.opaque()) {
                if (airRun >= CAVE_AIR_RUN_MINIMUM) {
                    return new Selected(y, c);
                }
                airRun = 0;
                continue;
            }
            airRun = 0;
        }
        return fallbackCave(probe, x, z, minY, maxY);
    }

    private static Selected fallbackCave(BlockProbe probe, int x, int z, int minY, int maxY) {
        int target = Math.max(minY, Math.min(maxY, FALLBACK_Y));
        ProbeCell atTarget = sample(probe, x, target, z);
        if (!atTarget.isAir() && atTarget.opaque()) {
            return new Selected(target, atTarget);
        }
        int maxDist = Math.max(Math.abs(minY), Math.abs(maxY)) + Math.abs(maxY - minY) + 1;
        for (int dist = 1; dist <= maxDist; dist++) {
            int below = target - dist;
            if (below >= minY) {
                ProbeCell c = sample(probe, x, below, z);
                if (!c.isAir() && c.opaque()) {
                    return new Selected(below, c);
                }
            }
            int above = target + dist;
            if (above <= maxY) {
                ProbeCell c = sample(probe, x, above, z);
                if (!c.isAir() && c.opaque()) {
                    return new Selected(above, c);
                }
            }
            if (below < minY && above > maxY) {
                break;
            }
        }
        for (int y = maxY; y >= minY; y--) {
            ProbeCell c = sample(probe, x, y, z);
            if (!c.isAir()) {
                return new Selected(y, c);
            }
        }
        return new Selected(minY - 1, ProbeCell.AIR);
    }

    private static ProbeCell sample(BlockProbe probe, int x, int y, int z) {
        ProbeCell c = probe.probe(x, y, z);
        return c == null ? ProbeCell.AIR : c;
    }

    // ------------------------------------------------------------- shading

    static int elevationByte(int y, int minY, int maxY) {
        if (y < minY) {
            return 0;
        }
        if (maxY <= minY) {
            return 0;
        }
        long num = (long) (y - minY) * 255L;
        long den = (long) (maxY - minY);
        int v = (int) (num / den);
        return Math.max(0, Math.min(255, v));
    }

    private static int shadeAt(byte[] elevations, int x, int z) {
        int east = elevations[z * 16 + Math.min(15, x + 1)] & 0xFF;
        int west = elevations[z * 16 + Math.max(0, x - 1)] & 0xFF;
        int south = elevations[Math.min(15, z + 1) * 16 + x] & 0xFF;
        int north = elevations[Math.max(0, z - 1) * 16 + x] & 0xFF;
        int gradient = ((east - west) + (south - north)) / 2;
        int shade = 255 - gradient;
        return Math.max(128, Math.min(255, shade));
    }

    public static int effectiveRgb(ProbeCell cell) {
        Objects.requireNonNull(cell, "cell");
        if (cell.isAir()) {
            return 0x000000;
        }
        if (!cell.biomeTinted()) {
            return cell.baseRgb();
        }
        return multiplyRgb(cell.baseRgb(), cell.biomeRgb());
    }

    public static int multiplyRgb(int a, int b) {
        requireRgb(a, "a");
        requireRgb(b, "b");
        int r = (((a >> 16) & 0xFF) * ((b >> 16) & 0xFF)) / 255;
        int g = (((a >> 8) & 0xFF) * ((b >> 8) & 0xFF)) / 255;
        int bl = ((a & 0xFF) * (b & 0xFF)) / 255;
        return (r << 16) | (g << 8) | bl;
    }

    public static int applyShade(int rgb, int shade) {
        requireRgb(rgb, "rgb");
        if (shade < 0 || shade > 255) {
            throw new IllegalArgumentException("shade out of range 0..255: " + shade);
        }
        int r = (((rgb >> 16) & 0xFF) * shade) / 255;
        int g = (((rgb >> 8) & 0xFF) * shade) / 255;
        int b = ((rgb & 0xFF) * shade) / 255;
        return (r << 16) | (g << 8) | b;
    }

    private static void requireRgb(int rgb, String name) {
        if (rgb < 0 || rgb > 0xFFFFFF) {
            throw new IllegalArgumentException(name + " out of range 0x000000..0xFFFFFF: " + rgb);
        }
    }
}
