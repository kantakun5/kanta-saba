package dev.fugu.companion.client.cooking;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parsed dish voxel specification: one of 8 octagonal vessel presets plus up to 64 AI parts.
 * Parsing is total and defensive — malformed JSON yields an empty part list, non-finite or
 * out-of-range numbers are clamped or the offending element is skipped.
 */
public record DishVoxelSpec(
        VesselType vessel,
        int vesselColor,
        int vesselRimColor,
        int fillColor,
        List<VoxelPart> parts,
        String dishName) {

    public static final int MAX_PARTS = 64;

    public enum VesselType {
        BOARD("board", 0xFFA9743F, 0xFF7A4E26, 0x00000000),
        PLATE("plate", 0xFFE6DFD3, 0xFFB8AD9E, 0xFFC46B2B),
        RAMEN("ramen", 0xFFD94B2B, 0xFFF2E3CF, 0xFFD9A441),
        SKILLET("skillet", 0xFF2B2B2E, 0xFF45454A, 0xFFC46B2B),
        DONABE("donabe", 0xFF8C4A2F, 0xFF6E3520, 0xFFD98E4A),
        CAULDRON("cauldron", 0xFF26262A, 0xFF45454A, 0xFFC46B2B),
        PARFAIT("parfait", 0xFFBFE3EA, 0xFFE8F4F7, 0xFFFFC7D9),
        NONE("none", 0, 0, 0);

        private final String id;
        private final int defaultVesselColor;
        private final int defaultRimColor;
        private final int defaultFillColor;

        VesselType(String id, int defaultVesselColor, int defaultRimColor, int defaultFillColor) {
            this.id = id;
            this.defaultVesselColor = defaultVesselColor;
            this.defaultRimColor = defaultRimColor;
            this.defaultFillColor = defaultFillColor;
        }

        public String id() {
            return id;
        }

        public int defaultVesselColor() {
            return defaultVesselColor;
        }

        public int defaultRimColor() {
            return defaultRimColor;
        }

        public int defaultFillColor() {
            return defaultFillColor;
        }

        public static VesselType fromId(String raw) {
            return fromId(raw, PLATE);
        }

        public static VesselType fromId(String raw, VesselType fallback) {
            VesselType fb = fallback == null ? PLATE : fallback;
            if (raw == null || raw.isBlank()) {
                return fb;
            }
            String low = raw.trim().toLowerCase(Locale.ROOT);
            for (VesselType v : values()) {
                if (v.id.equals(low) || v.name().equalsIgnoreCase(low)) {
                    return v;
                }
            }
            return fb;
        }
    }

    /** Normalizes primitive shape names and common AI aliases into one of the 5 supported primitives. */
    public static String normalizeShape(String raw) {
        if (raw == null || raw.isBlank()) {
            return "box";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "box", "cube", "rect", "slab" -> "box";
            case "disc", "cylinder", "cyl", "disk", "ring" -> "disc";
            case "cone", "taper", "frustum", "pyramid", "spike" -> "cone";
            case "dome", "hemisphere", "mound", "half_sphere", "cap" -> "dome";
            case "sphere", "ball", "ellipsoid", "orb", "egg" -> "sphere";
            default -> "box";
        };
    }

    /** One AI voxel part: box, disc, cone/frustum, dome/hemisphere, or sphere/ellipsoid with 3-axis rotation. */
    public record VoxelPart(
            String shape, float x, float y, float z, float w, float h, float d,
            float r, float rTop, float rxDeg, float ryDeg, float rzDeg, int argb) {

        /** Backward-compatible 10-arg constructor (defaults rTop=0, rxDeg=0, rzDeg=0). */
        public VoxelPart(
                String shape, float x, float y, float z, float w, float h, float d,
                float r, float ryDeg, int argb) {
            this(shape, x, y, z, w, h, d, r, 0f, 0f, ryDeg, 0f, argb);
        }

        public VoxelPart {
            shape = normalizeShape(shape);
            x = clampFinite(x, -0.55f, 0.55f, 0f);
            y = clampFinite(y, 0.0f, 0.95f, 0f);
            z = clampFinite(z, -0.55f, 0.55f, 0f);
            w = clampFinite(w, 0.02f, 0.85f, 0.2f);
            h = clampFinite(h, 0.02f, 0.85f, 0.08f);
            d = clampFinite(d, 0.02f, 0.85f, 0.2f);
            r = clampFinite(r, 0.02f, 0.85f, 0.2f);
            rTop = clampFinite(rTop, 0.0f, 0.85f, 0f);
            rxDeg = Float.isFinite(rxDeg) ? wrapDeg(rxDeg) : 0f;
            ryDeg = Float.isFinite(ryDeg) ? wrapDeg(ryDeg) : 0f;
            rzDeg = Float.isFinite(rzDeg) ? wrapDeg(rzDeg) : 0f;
            int alpha = (argb >>> 24) & 0xFF;
            if (alpha == 0) {
                argb |= 0xFF000000;
            }
        }

        public boolean isBox() {
            return "box".equals(shape);
        }

        public boolean isDisc() {
            return "disc".equals(shape);
        }

        public boolean isCone() {
            return "cone".equals(shape);
        }

        public boolean isDome() {
            return "dome".equals(shape);
        }

        public boolean isSphere() {
            return "sphere".equals(shape);
        }

        public boolean isTranslucent() {
            return ((argb >>> 24) & 0xFF) < 255;
        }

        public int alpha() {
            return (argb >>> 24) & 0xFF;
        }

        private static float clampFinite(float v, float min, float max, float fallback) {
            if (!Float.isFinite(v)) {
                return fallback;
            }
            return Math.max(min, Math.min(max, v));
        }

        private static float wrapDeg(float deg) {
            float r = deg % 360f;
            if (r < 0f) {
                r += 360f;
            }
            if (r >= 360f || r == -0.0f) {
                r = 0f;
            }
            return r;
        }
    }

    public DishVoxelSpec {
        vessel = vessel == null ? VesselType.PLATE : vessel;
        if (vesselColor == 0) {
            vesselColor = vessel.defaultVesselColor();
        }
        if (vesselRimColor == 0) {
            vesselRimColor = vessel.defaultRimColor();
        }
        if (fillColor == 0) {
            fillColor = vessel.defaultFillColor();
        }
        List<VoxelPart> safe = parts == null ? List.of() : new ArrayList<>();
        if (parts != null) {
            for (VoxelPart p : parts) {
                if (p != null && safe.size() < MAX_PARTS) {
                    safe.add(p);
                }
            }
        }
        parts = List.copyOf(safe);
        dishName = dishName == null ? "" : dishName;
    }

    /** Wire id of the vessel preset, e.g. {@code "plate"}. */
    public String vesselId() {
        return vessel.id();
    }

    /** Alias for {@link #vesselId()}. */
    public String vesselName() {
        return vessel.id();
    }

    /** Alias for {@link #dishName()}. */
    public String dishNameHint() {
        return dishName;
    }

    /** Board preset with sushi/sashimi geta legs when the dish name hints at raw fish on a board. */
    public boolean usesSushiGeta() {
        if (vessel != VesselType.BOARD || dishName == null || dishName.isBlank()) {
            return false;
        }
        String low = dishName.toLowerCase(Locale.ROOT);
        return low.contains("寿司")
                || low.contains("刺身")
                || low.contains("握り")
                || low.contains("sushi")
                || low.contains("sashimi");
    }

    public static DishVoxelSpec ofVessel(String vesselId, String dishNameHint) {
        VesselType v = VesselType.fromId(vesselId);
        return new DishVoxelSpec(v, v.defaultVesselColor(), v.defaultRimColor(), v.defaultFillColor(), List.of(), dishNameHint);
    }

    public static DishVoxelSpec ofVessel(VesselType vessel, String dishNameHint) {
        VesselType v = vessel == null ? VesselType.PLATE : vessel;
        return new DishVoxelSpec(v, v.defaultVesselColor(), v.defaultRimColor(), v.defaultFillColor(), List.of(), dishNameHint);
    }

    public static DishVoxelSpec ofVessel(VesselType vessel, int vesselColor, int vesselRimColor, int fillColor, String dishNameHint) {
        return new DishVoxelSpec(vessel, vesselColor, vesselRimColor, fillColor, List.of(), dishNameHint);
    }

    /**
     * Parses a dish voxel spec. {@code voxelJson} may be empty, a bare parts array, a
     * {@code {"parts":[...]}} object, or a full AI response object carrying {@code parts}.
     * Never throws: malformed input degrades to the vessel preset with zero parts.
     */
    public static DishVoxelSpec parse(
            String vesselId,
            String vesselColorHex,
            String vesselRimColorHex,
            String fillColorHex,
            String voxelJson,
            String dishNameHint) {
        Map<?, ?> rootObject = null;
        List<?> rawParts = null;
        if (voxelJson != null && !voxelJson.isBlank()) {
            try {
                Object parsed = new MiniJson(voxelJson).parseRoot();
                if (parsed instanceof Map<?, ?> m) {
                    rootObject = m;
                    if (m.get("parts") instanceof List<?> l) {
                        rawParts = l;
                    }
                } else if (parsed instanceof List<?> l) {
                    rawParts = l;
                }
            } catch (RuntimeException ignored) {
                rootObject = null;
                rawParts = null;
            }
        }

        VesselType vesselType;
        if (vesselId != null && !vesselId.isBlank()) {
            vesselType = VesselType.fromId(vesselId);
        } else if (rootObject != null && rootObject.get("vessel") instanceof String vs && !vs.isBlank()) {
            vesselType = VesselType.fromId(vs);
        } else {
            vesselType = VesselType.PLATE;
        }

        int vesselColor = parseColorHex(vesselColorHex, vesselType.defaultVesselColor());
        if ((vesselColorHex == null || vesselColorHex.isBlank()) && rootObject != null) {
            vesselColor = parseColorHex(asString(rootObject.get("vessel_color")), vesselColor);
        }
        int rimColor = parseColorHex(vesselRimColorHex, vesselType.defaultRimColor());
        if ((vesselRimColorHex == null || vesselRimColorHex.isBlank()) && rootObject != null) {
            rimColor = parseColorHex(asString(rootObject.get("vessel_rim_color")), rimColor);
        }
        int fillColor = parseColorHex(fillColorHex, vesselType.defaultFillColor());
        if ((fillColorHex == null || fillColorHex.isBlank()) && rootObject != null) {
            fillColor = parseColorHex(asString(rootObject.get("fill_color")), fillColor);
        }

        List<VoxelPart> parts = new ArrayList<>();
        if (rawParts != null) {
            for (Object item : rawParts) {
                if (parts.size() >= MAX_PARTS) {
                    break;
                }
                VoxelPart part = toPart(item);
                if (part != null) {
                    parts.add(part);
                }
            }
        }
        return new DishVoxelSpec(vesselType, vesselColor, rimColor, fillColor, parts, dishNameHint);
    }

    private static VoxelPart toPart(Object item) {
        if (!(item instanceof Map<?, ?> m)) {
            return null;
        }
        // Reject the whole element when any present numeric field is non-finite (e.g. 1e999).
        for (String key : new String[] {
            "x", "y", "z", "w", "h", "d", "r", "r_top", "rTop",
            "rx", "rxDeg", "rotX", "ry", "ryDeg", "rotY", "rz", "rzDeg", "rotZ", "alpha"
        }) {
            Object v = m.get(key);
            if (v != null && !isFiniteNumber(v)) {
                return null;
            }
        }
        String shape = normalizeShape(asString(m.get("shape")));
        boolean radial = !"box".equals(shape);
        float x = clampNum(num(m.get("x"), 0.0), -0.55, 0.55, 0f);
        float y = clampNum(num(m.get("y"), 0.0), 0.0, 0.95, 0f);
        float z = clampNum(num(m.get("z"), 0.0), -0.55, 0.55, 0f);
        float w = clampNum(num(m.get("w"), radial ? 0.4 : 0.2), 0.02, 0.85, radial ? 0.4f : 0.2f);
        float h = clampNum(num(m.get("h"), 0.08), 0.02, 0.85, 0.08f);
        float d = clampNum(num(m.get("d"), radial ? 0.4 : 0.2), 0.02, 0.85, radial ? 0.4f : 0.2f);
        float r = clampNum(num(m.get("r"), Math.max(w, d) / 2.0), 0.02, 0.85, 0.2f);
        double rTopRaw = num(m.get("r_top"), Double.NaN);
        if (Double.isNaN(rTopRaw)) {
            rTopRaw = num(m.get("rTop"), 0.0);
        }
        float rTop = clampNum(rTopRaw, 0.0, 0.85, 0f);
        float rx = readRotation(m, "rx", "rxDeg", "rotX");
        float ry = readRotation(m, "ry", "ryDeg", "rotY");
        float rz = readRotation(m, "rz", "rzDeg", "rotZ");

        int argb = partColor(m);
        // Alpha clamp [32, 255] per design §5.2.
        int alpha = (argb >>> 24) & 0xFF;
        Object alphaRaw = m.get("alpha");
        if (alphaRaw instanceof Number n && Double.isFinite(n.doubleValue())) {
            alpha = (int) Math.round(n.doubleValue());
        }
        alpha = Math.max(32, Math.min(255, alpha));
        argb = (alpha << 24) | (argb & 0x00FFFFFF);
        return new VoxelPart(shape, x, y, z, w, h, d, r, rTop, rx, ry, rz, argb);
    }

    private static float readRotation(Map<?, ?> m, String k1, String k2, String k3) {
        double raw = num(m.get(k1), Double.NaN);
        if (Double.isNaN(raw)) {
            raw = num(m.get(k2), Double.NaN);
        }
        if (Double.isNaN(raw)) {
            raw = num(m.get(k3), 0.0);
        }
        return Double.isFinite(raw) && Float.isFinite((float) raw) ? (float) raw : 0f;
    }

    private static int partColor(Map<?, ?> m) {
        Object color = m.get("color");
        if (color instanceof String s && !s.isBlank()) {
            return parseColorHex(s, 0xFFC46B2B);
        }
        if (color instanceof Number n && Double.isFinite(n.doubleValue())) {
            return (int) Math.round(n.doubleValue()) | 0xFF000000;
        }
        Object argbRaw = m.get("argb");
        if (argbRaw instanceof Number n && Double.isFinite(n.doubleValue())) {
            return (int) Math.round(n.doubleValue());
        }
        if (argbRaw instanceof String s && !s.isBlank()) {
            return parseColorHex(s, 0xFFC46B2B);
        }
        return 0xFFC46B2B;
    }

    /**
     * Parses {@code #RRGGBB}, {@code #RRGGBBAA}, {@code RRGGBB}, {@code 0xRRGGBB} or
     * {@code 0xAARRGGBB} hex colors into ARGB. Returns {@code fallbackArgb} on any failure.
     */
    public static int parseColorHex(String hex, int fallbackArgb) {
        if (hex == null || hex.isBlank()) {
            return fallbackArgb;
        }
        String s = hex.trim();
        try {
            if (s.startsWith("#")) {
                s = s.substring(1);
            } else if (s.startsWith("0x") || s.startsWith("0X")) {
                s = s.substring(2);
                if (s.length() == 8) {
                    return (int) Long.parseLong(s, 16);
                }
            }
            if (s.length() == 6) {
                return 0xFF000000 | (int) Long.parseLong(s, 16);
            }
            if (s.length() == 8) {
                // #RRGGBBAA form: alpha is the trailing byte.
                int rgba = (int) Long.parseLong(s, 16);
                int alpha = rgba & 0xFF;
                return (alpha << 24) | ((rgba >>> 8) & 0x00FFFFFF);
            }
        } catch (NumberFormatException ignored) {
            // fall through to fallback
        }
        return fallbackArgb;
    }

    private static boolean isFiniteNumber(Object v) {
        if (v instanceof Number n) {
            return Double.isFinite(n.doubleValue());
        }
        return true; // non-numeric junk is handled by defaults downstream
    }

    private static double num(Object v, double fallback) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : fallback;
        }
        return fallback;
    }

    private static float clampNum(double v, double min, double max, float fallback) {
        if (!Double.isFinite(v)) {
            return fallback;
        }
        return (float) Math.max(min, Math.min(max, v));
    }

    private static String asString(Object v) {
        return v instanceof String s ? s : "";
    }

    /** Minimal strict JSON reader for voxel payloads (mirrors the wire codec parser). */
    private static final class MiniJson {
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        MiniJson(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing content");
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("too deep");
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected char '" + c + "'");
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected key");
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                map.put(key, parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}'");
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']'");
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            out.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("control char in string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("bad number");
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("bad fraction");
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("bad exponent");
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                return isFloat ? Double.parseDouble(raw) : Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                return Double.parseDouble(raw);
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("bad literal");
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "'");
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
