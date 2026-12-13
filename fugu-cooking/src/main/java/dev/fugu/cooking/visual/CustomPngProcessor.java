package dev.fugu.cooking.visual;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * B-240 user PNG intake: pre-decode IHDR bomb defence, square-preservation / aspect-ratio
 * downscale to {@code <=32x32}, full metadata strip via ARGB re-encode, and the
 * <=32-colour palette + character-grid conversion used for AI voxelisation.
 */
public final class CustomPngProcessor {
    public static final int MAX_BYTES = 65_536;
    public static final int MAX_DIMENSION = 2048;
    public static final long MAX_PIXELS = 4_194_304L;
    public static final int MAX_OUTPUT = 32;
    public static final int MAX_PALETTE = 32;
    public static final int ALPHA_VISIBLE = 32;

    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final String PALETTE_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUV";

    public record NormalizedPng(byte[] pngBytes, int width, int height) {
        public NormalizedPng {
            pngBytes = pngBytes == null ? new byte[0] : pngBytes.clone();
        }

        @Override
        public byte[] pngBytes() {
            return pngBytes == null ? new byte[0] : pngBytes.clone();
        }
    }

    /** Palette (char order {@code 0-9A-V}) plus row strings; {@code '.'} marks transparency. */
    public record PaletteCharGrid(
            int width,
            int height,
            List<String> paletteHex,
            List<String> gridRows) {
        public PaletteCharGrid {
            paletteHex = paletteHex == null ? List.of() : List.copyOf(paletteHex);
            gridRows = gridRows == null ? List.of() : List.copyOf(gridRows);
        }

        /** Prompt-ready text block ({@code PALETTE: ...} + {@code GRID (WxH):} rows). */
        public String toPromptText() {
            StringBuilder sb = new StringBuilder();
            sb.append("PALETTE:");
            for (int i = 0; i < paletteHex.size(); i++) {
                sb.append(' ').append(PALETTE_CHARS.charAt(i)).append('=').append(paletteHex.get(i)).append(',');
            }
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) == ',') {
                sb.deleteCharAt(sb.length() - 1);
            }
            sb.append("\nGRID (").append(width).append('x').append(height).append("):\n");
            sb.append(String.join("\n", gridRows));
            return sb.toString();
        }
    }

    private CustomPngProcessor() {}

    /**
     * Validates and normalizes one user PNG.
     *
     * @throws IllegalArgumentException on any contract violation (checked before {@code ImageIO.read})
     */
    public static NormalizedPng normalize(byte[] raw) {
        int[] dims = validateHeader(raw);
        BufferedImage decoded;
        try {
            decoded = ImageIO.read(new ByteArrayInputStream(raw));
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("png decode failed", ex);
        }
        if (decoded == null) {
            throw new IllegalArgumentException("png decode failed");
        }
        if (decoded.getWidth() != dims[0] || decoded.getHeight() != dims[1]) {
            throw new IllegalArgumentException("png header/decode dimension mismatch");
        }
        int w = decoded.getWidth();
        int h = decoded.getHeight();
        int outW;
        int outH;
        if (w == h && (w == 16 || w == 24 || w == 32)) {
            outW = w;
            outH = h;
        } else {
            double scale = Math.min(1.0, (double) MAX_OUTPUT / Math.max(w, h));
            outW = Math.max(1, (int) Math.round(w * scale));
            outH = Math.max(1, (int) Math.round(h * scale));
        }
        BufferedImage out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    (w > 64 || h > 64) ? RenderingHints.VALUE_INTERPOLATION_BILINEAR
                            : RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(decoded, 0, 0, outW, outH, null);
        } finally {
            g.dispose();
        }
        // Visible-pixel check runs on the shrunk/re-rendered image (alpha >= ALPHA_VISIBLE),
        // matching toPaletteAndCharGrid so a registered art can never be all-transparent here.
        int visible = 0;
        for (int y = 0; y < outH; y++) {
            for (int x = 0; x < outW; x++) {
                if ((out.getRGB(x, y) >>> 24) >= ALPHA_VISIBLE) {
                    visible++;
                }
            }
        }
        if (visible < 1) {
            throw new IllegalArgumentException("png has no visible pixels");
        }
        return new NormalizedPng(encodePng(out), outW, outH);
    }

    /** Pre-decode checks only; returns {@code [width, height]} from IHDR. */
    public static int[] validateHeader(byte[] raw) {
        if (raw == null || raw.length < 1 || raw.length > MAX_BYTES) {
            throw new IllegalArgumentException("png length out of range: " + (raw == null ? -1 : raw.length));
        }
        if (raw.length < 24) {
            throw new IllegalArgumentException("png too short for IHDR");
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (raw[i] != PNG_SIGNATURE[i]) {
                throw new IllegalArgumentException("invalid png signature");
            }
        }
        int ihdrLen = readIntBE(raw, 8);
        if (ihdrLen != 13) {
            throw new IllegalArgumentException("first chunk is not a 13-byte IHDR");
        }
        String type = new String(raw, 12, 4, StandardCharsets.US_ASCII);
        if (!"IHDR".equals(type)) {
            throw new IllegalArgumentException("first chunk is not IHDR");
        }
        int w = readIntBE(raw, 16);
        int h = readIntBE(raw, 20);
        if (w < 1 || w > MAX_DIMENSION || h < 1 || h > MAX_DIMENSION) {
            throw new IllegalArgumentException("png dimension out of range: " + w + "x" + h);
        }
        if ((long) w * (long) h > MAX_PIXELS) {
            throw new IllegalArgumentException("png pixel count exceeds limit");
        }
        return new int[] {w, h};
    }

    /**
     * Converts a normalized (<=32x32) PNG to at most 32 palette colours plus a character grid.
     * Transparent pixels (alpha {@code <32}) become {@code '.'}.
     */
    public static PaletteCharGrid toPaletteAndCharGrid(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) {
            throw new IllegalArgumentException("png bytes empty");
        }
        // Header validation failures are fatal: never hand unvalidated bytes to ImageIO.read.
        int[] dims = validateHeader(pngBytes);
        byte[] source = pngBytes;
        if (dims[0] > MAX_OUTPUT || dims[1] > MAX_OUTPUT) {
            source = normalize(pngBytes).pngBytes();
        }
        BufferedImage img;
        try {
            img = ImageIO.read(new ByteArrayInputStream(source));
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("png decode failed", ex);
        }
        if (img == null) {
            throw new IllegalArgumentException("png decode failed");
        }
        if (dims[0] <= MAX_OUTPUT && dims[1] <= MAX_OUTPUT
                && (img.getWidth() != dims[0] || img.getHeight() != dims[1])) {
            throw new IllegalArgumentException("png header/decode dimension mismatch");
        }
        int w = img.getWidth();
        int h = img.getHeight();
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        Map<Integer, Integer> firstSeen = new HashMap<>();
        int seq = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = img.getRGB(x, y);
                if ((argb >>> 24) < ALPHA_VISIBLE) {
                    continue;
                }
                counts.merge(argb, 1, Integer::sum);
                firstSeen.putIfAbsent(argb, seq++);
            }
        }
        if (counts.isEmpty()) {
            throw new IllegalArgumentException("png has no visible pixels");
        }
        List<Integer> byFrequency = new ArrayList<>(counts.keySet());
        byFrequency.sort((a, b) -> {
            int byCount = Integer.compare(counts.get(b), counts.get(a));
            if (byCount != 0) {
                return byCount;
            }
            return Integer.compare(firstSeen.getOrDefault(a, 0), firstSeen.getOrDefault(b, 0));
        });
        List<Integer> palette = new ArrayList<>(byFrequency.subList(0, Math.min(MAX_PALETTE, byFrequency.size())));
        List<String> paletteHex = new ArrayList<>();
        for (int argb : palette) {
            paletteHex.add(formatHex(argb));
        }
        List<String> rows = new ArrayList<>(h);
        for (int y = 0; y < h; y++) {
            StringBuilder row = new StringBuilder(w);
            for (int x = 0; x < w; x++) {
                int argb = img.getRGB(x, y);
                if ((argb >>> 24) < ALPHA_VISIBLE) {
                    row.append('.');
                } else {
                    int idx = nearestPalette(argb, palette);
                    row.append(PALETTE_CHARS.charAt(idx));
                }
            }
            rows.add(row.toString());
        }
        return new PaletteCharGrid(w, h, paletteHex, rows);
    }

    /** Renders a validated 24x24 AI icon grid + palette into PNG bytes. */
    public static byte[] renderIcon24ToPng(List<String> iconRows, Map<String, String> palette) {
        if (iconRows == null || iconRows.size() != 24) {
            throw new IllegalArgumentException("icon_24 must have 24 rows");
        }
        Map<String, String> safePalette = palette == null ? Map.of() : palette;
        BufferedImage img = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 24; y++) {
            String row = iconRows.get(y);
            if (row == null || row.length() != 24) {
                throw new IllegalArgumentException("icon_24 row " + y + " must have 24 chars");
            }
            for (int x = 0; x < 24; x++) {
                char c = row.charAt(x);
                if (c == '.') {
                    img.setRGB(x, y, 0);
                    continue;
                }
                String hex = safePalette.get(String.valueOf(c));
                Integer argb = parseHexColor(hex);
                img.setRGB(x, y, argb == null ? 0 : argb);
            }
        }
        return encodePng(img);
    }

    /** Counts non-{@code '.'} cells of an icon grid. */
    public static int countVisible(List<String> rows) {
        int count = 0;
        if (rows != null) {
            for (String row : rows) {
                if (row == null) {
                    continue;
                }
                for (int i = 0; i < row.length(); i++) {
                    if (row.charAt(i) != '.') {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    /** Parses {@code #RRGGBB} / {@code #RRGGBBAA}; returns {@code null} when malformed. */
    public static Integer parseHexColor(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        if (!s.startsWith("#")) {
            return null;
        }
        String hex = s.substring(1);
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            boolean hexDigit = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hexDigit) {
                return null;
            }
        }
        try {
            if (hex.length() == 6) {
                int rgb = Integer.parseInt(hex, 16);
                return 0xFF000000 | rgb;
            }
            if (hex.length() == 8) {
                // #RRGGBBAA form (design palette text contract)
                long v = Long.parseLong(hex, 16);
                int r = (int) ((v >>> 24) & 0xFF);
                int g = (int) ((v >>> 16) & 0xFF);
                int b = (int) ((v >>> 8) & 0xFF);
                int a = (int) (v & 0xFF);
                return (a << 24) | (r << 16) | (g << 8) | b;
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    /** Formats as {@code #RRGGBBAA} (design palette text contract). */
    public static String formatHex(int argb) {
        return String.format(Locale.ROOT, "#%02X%02X%02X%02X",
                (argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }

    private static int nearestPalette(int argb, List<Integer> palette) {
        int best = 0;
        long bestDist = Long.MAX_VALUE;
        int r1 = (argb >>> 16) & 0xFF;
        int g1 = (argb >>> 8) & 0xFF;
        int b1 = argb & 0xFF;
        int a1 = (argb >>> 24) & 0xFF;
        for (int i = 0; i < palette.size(); i++) {
            int p = palette.get(i);
            long dr = r1 - ((p >>> 16) & 0xFF);
            long dg = g1 - ((p >>> 8) & 0xFF);
            long db = b1 - (p & 0xFF);
            long da = a1 - ((p >>> 24) & 0xFF);
            long dist = dr * dr + dg * dg + db * db + da * da;
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
                if (dist == 0) {
                    break;
                }
            }
        }
        return best;
    }

    private static byte[] encodePng(BufferedImage img) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(img, "png", baos)) {
                throw new IllegalArgumentException("png encode unavailable");
            }
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("png encode failed", ex);
        }
        return baos.toByteArray();
    }

    private static int readIntBE(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}
