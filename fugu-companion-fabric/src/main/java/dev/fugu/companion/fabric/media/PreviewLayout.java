package dev.fugu.companion.fabric.media;

/**
 * Layout for the click-to-view screen. Destination size and source size are separate:
 * {@code width}/{@code height} are the fitted on-screen size, while
 * {@code uWidth}/{@code vHeight} and {@code textureWidth}/{@code textureHeight} always describe
 * the whole decoded image. Passing the fitted size as the source size samples only the top-left
 * part of the texture.
 */
public record PreviewLayout(
        int x,
        int y,
        int width,
        int height,
        int uWidth,
        int vHeight,
        int textureWidth,
        int textureHeight) {

    /** Fits the whole image inside the preview area without upscaling. */
    public static PreviewLayout fit(int frameW, int frameH, int screenW, int screenH) {
        int fw = Math.max(1, frameW);
        int fh = Math.max(1, frameH);
        int maxW = Math.max(1, screenW - 40);
        int maxH = Math.max(1, screenH - 70);
        double scale = Math.min(1.0, Math.min(maxW / (double) fw, maxH / (double) fh));
        int dw = Math.max(1, (int) Math.round(fw * scale));
        int dh = Math.max(1, (int) Math.round(fh * scale));
        int x = (screenW - dw) / 2;
        int y = Math.max(8, (screenH - 36 - dh) / 2);
        return new PreviewLayout(x, y, dw, dh, fw, fh, fw, fh);
    }
}
