package dev.fugu.market;

import java.awt.Color;
import java.awt.image.BufferedImage;
import org.bukkit.map.MapPalette;

/**
 * Fast RGB555 -> Minecraft MapPalette quantizer and tile slicer.
 * Precomputes a 32,768-entry LUT once so multi-tile renders run in ~1-3ms off the main thread.
 */
public final class MarketMapPalette {
    private static final int LUT_SIZE = 32 * 32 * 32;
    private static volatile byte[] rgb555Lut;

    private MarketMapPalette() {}

    public static byte matchRgb(int argb) {
        byte[] lut = ensureLut();
        int r5 = (argb >>> 19) & 0x1F;
        int g5 = (argb >>> 11) & 0x1F;
        int b5 = (argb >>> 3) & 0x1F;
        return lut[(r5 << 10) | (g5 << 5) | b5];
    }

    @SuppressWarnings({"deprecation", "removal"})
    public static Color colorOf(byte mapColor) {
        return MapPalette.getColor(mapColor);
    }

    /**
     * Slices a full board image ({@code cols*128 x rows*128}) into row-major map-byte tiles.
     */
    public static byte[][] quantizeTiles(BufferedImage image, int cols, int rows) {
        int tileCount = cols * rows;
        int fullW = cols * MarketBoardSize.TILE_PIXELS;
        int fullH = rows * MarketBoardSize.TILE_PIXELS;
        if (image.getWidth() != fullW || image.getHeight() != fullH) {
            throw new IllegalArgumentException(
                    "image size mismatch: expected " + fullW + "x" + fullH + ", got " + image.getWidth() + "x" + image.getHeight());
        }
        int[] pixels = image.getRGB(0, 0, fullW, fullH, null, 0, fullW);
        byte[] lut = ensureLut();
        byte[][] tiles = new byte[tileCount][MarketBoardSize.TILE_PIXELS * MarketBoardSize.TILE_PIXELS];
        int tileIdx = 0;
        for (int row = 0; row < rows; row++) {
            int baseY = row * MarketBoardSize.TILE_PIXELS;
            for (int col = 0; col < cols; col++) {
                int baseX = col * MarketBoardSize.TILE_PIXELS;
                byte[] dst = tiles[tileIdx++];
                int dstIdx = 0;
                for (int ty = 0; ty < MarketBoardSize.TILE_PIXELS; ty++) {
                    int srcRow = (baseY + ty) * fullW + baseX;
                    for (int tx = 0; tx < MarketBoardSize.TILE_PIXELS; tx++) {
                        int argb = pixels[srcRow + tx];
                        int r5 = (argb >>> 19) & 0x1F;
                        int g5 = (argb >>> 11) & 0x1F;
                        int b5 = (argb >>> 3) & 0x1F;
                        dst[dstIdx++] = lut[(r5 << 10) | (g5 << 5) | b5];
                    }
                }
            }
        }
        return tiles;
    }

    /**
     * Reconstructs an exact Minecraft-quantized preview image from quantized tiles (useful for visual QA).
     */
    @SuppressWarnings({"deprecation", "removal"})
    public static BufferedImage reconstructPreview(byte[][] tiles, int cols, int rows) {
        int fullW = cols * MarketBoardSize.TILE_PIXELS;
        int fullH = rows * MarketBoardSize.TILE_PIXELS;
        BufferedImage out = new BufferedImage(fullW, fullH, BufferedImage.TYPE_INT_RGB);
        int[] rgbLut = new int[256];
        for (int i = 0; i < 256; i++) {
            try {
                Color c = MapPalette.getColor((byte) i);
                rgbLut[i] = c == null ? 0 : c.getRGB();
            } catch (RuntimeException ex) {
                rgbLut[i] = 0;
            }
        }
        int tileIdx = 0;
        for (int row = 0; row < rows; row++) {
            int baseY = row * MarketBoardSize.TILE_PIXELS;
            for (int col = 0; col < cols; col++) {
                int baseX = col * MarketBoardSize.TILE_PIXELS;
                byte[] tile = tiles[tileIdx++];
                int srcIdx = 0;
                for (int ty = 0; ty < MarketBoardSize.TILE_PIXELS; ty++) {
                    for (int tx = 0; tx < MarketBoardSize.TILE_PIXELS; tx++) {
                        out.setRGB(baseX + tx, baseY + ty, rgbLut[tile[srcIdx++] & 0xFF]);
                    }
                }
            }
        }
        return out;
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static byte[] ensureLut() {
        byte[] existing = rgb555Lut;
        if (existing != null) {
            return existing;
        }
        synchronized (MarketMapPalette.class) {
            if (rgb555Lut != null) {
                return rgb555Lut;
            }
            byte[] lut = new byte[LUT_SIZE];
            for (int r5 = 0; r5 < 32; r5++) {
                int r = (r5 << 3) | (r5 >>> 2);
                for (int g5 = 0; g5 < 32; g5++) {
                    int g = (g5 << 3) | (g5 >>> 2);
                    int base = (r5 << 10) | (g5 << 5);
                    for (int b5 = 0; b5 < 32; b5++) {
                        int b = (b5 << 3) | (b5 >>> 2);
                        lut[base | b5] = MapPalette.matchColor(r, g, b);
                    }
                }
            }
            rgb555Lut = lut;
            return lut;
        }
    }
}
