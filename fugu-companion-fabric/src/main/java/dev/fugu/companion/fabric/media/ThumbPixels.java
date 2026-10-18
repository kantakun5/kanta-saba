package dev.fugu.companion.fabric.media;

/**
 * Area-average scale of packed pixels. Each destination pixel is the coverage-weighted mean of the
 * source rectangle, so a fractional shrink does not snap to the nearest source pixel. Channel order
 * is preserved; the caller chooses the packing.
 */
public final class ThumbPixels {
    private ThumbPixels() {}

    /** Null when the source cannot cover {@code srcWidth * srcHeight}. */
    public static int[] scale(int[] src, int srcWidth, int srcHeight, int destWidth, int destHeight) {
        if (src == null || srcWidth < 1 || srcHeight < 1 || destWidth < 1 || destHeight < 1) {
            return null;
        }
        long need = (long) srcWidth * (long) srcHeight;
        if (need > src.length) {
            return null;
        }
        int[] dest = new int[destWidth * destHeight];
        if (destWidth == srcWidth && destHeight == srcHeight) {
            System.arraycopy(src, 0, dest, 0, dest.length);
            return dest;
        }
        double scaleX = srcWidth / (double) destWidth;
        double scaleY = srcHeight / (double) destHeight;
        for (int y = 0; y < destHeight; y++) {
            double y0 = y * scaleY;
            double y1 = (y + 1) * scaleY;
            int iy0 = (int) Math.floor(y0);
            int iy1 = Math.min(srcHeight, (int) Math.ceil(y1));
            for (int x = 0; x < destWidth; x++) {
                double x0 = x * scaleX;
                double x1 = (x + 1) * scaleX;
                int ix0 = (int) Math.floor(x0);
                int ix1 = Math.min(srcWidth, (int) Math.ceil(x1));
                double a = 0;
                double b = 0;
                double g = 0;
                double r = 0;
                double weight = 0;
                for (int yy = iy0; yy < iy1; yy++) {
                    double yWeight = Math.min(y1, yy + 1.0) - Math.max(y0, yy);
                    if (yWeight <= 0) {
                        continue;
                    }
                    int row = yy * srcWidth;
                    for (int xx = ix0; xx < ix1; xx++) {
                        double xWeight = Math.min(x1, xx + 1.0) - Math.max(x0, xx);
                        if (xWeight <= 0) {
                            continue;
                        }
                        double sample = xWeight * yWeight;
                        int pixel = src[row + xx];
                        a += ((pixel >>> 24) & 255) * sample;
                        b += ((pixel >>> 16) & 255) * sample;
                        g += ((pixel >>> 8) & 255) * sample;
                        r += (pixel & 255) * sample;
                        weight += sample;
                    }
                }
                if (weight <= 0) {
                    weight = 1;
                }
                dest[y * destWidth + x] =
                        (channel(a, weight) << 24)
                                | (channel(b, weight) << 16)
                                | (channel(g, weight) << 8)
                                | channel(r, weight);
            }
        }
        return dest;
    }

    private static int channel(double sum, double weight) {
        int value = (int) Math.round(sum / weight);
        if (value < 0) {
            return 0;
        }
        if (value > 255) {
            return 255;
        }
        return value;
    }
}
