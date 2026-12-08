package dev.fugu.lounge.roulette;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immutable canonical European roulette betting spots (all 157 inside and outside bets).
 */
public final class RouletteBetSpot {
    public static final int TOTAL_SPOTS = 157;

    private static final Pattern NUMBER_SPLIT_PATTERN = Pattern.compile("[\\s/,+]+");
    private static final Pattern RANGE_PATTERN = Pattern.compile("^(\\d+)\\s*-\\s*(\\d+)$");

    public static final List<RouletteBetSpot> ALL_SPOTS;
    public static final Map<String, RouletteBetSpot> BY_ID;
    private static final Map<String, RouletteBetSpot> ALIAS_MAP;

    static {
        Map<String, RouletteBetSpot> map = new LinkedHashMap<>();

        // 1. Straight (37): S_0 .. S_36
        for (int n = 0; n <= 36; n++) {
            register(map, new RouletteBetSpot(
                    "S_" + n,
                    RouletteBetType.STRAIGHT,
                    "ストレート " + n,
                    new int[] {n}));
        }

        // 2. Split / Half (60): zero splits (3) + vertical (24) + horizontal (33)
        registerSplit(map, 0, 1);
        registerSplit(map, 0, 2);
        registerSplit(map, 0, 3);
        for (int c = 0; c <= 11; c++) {
            int base = 3 * c + 1;
            registerSplit(map, base, base + 1);
            registerSplit(map, base + 1, base + 2);
        }
        for (int c = 0; c <= 10; c++) {
            for (int r = 1; r <= 3; r++) {
                int a = 3 * c + r;
                registerSplit(map, a, a + 3);
            }
        }

        // 3. Street / Trio (14): zero trios (2) + column streets (12)
        register(map, new RouletteBetSpot(
                "ST_0_1_2",
                RouletteBetType.STREET,
                "トリオ 0/1/2",
                new int[] {0, 1, 2}));
        register(map, new RouletteBetSpot(
                "ST_0_2_3",
                RouletteBetType.STREET,
                "トリオ 0/2/3",
                new int[] {0, 2, 3}));
        for (int c = 0; c <= 11; c++) {
            int s = 3 * c + 1;
            register(map, new RouletteBetSpot(
                    "ST_" + s + "_" + (s + 1) + "_" + (s + 2),
                    RouletteBetType.STREET,
                    "ストリート " + s + "-" + (s + 2),
                    new int[] {s, s + 1, s + 2}));
        }

        // 4. Corner / First Four (23): C_0_1_2_3 (1) + interior corners (22)
        register(map, new RouletteBetSpot(
                "C_0_1_2_3",
                RouletteBetType.CORNER,
                "ファーストフォー 0-3",
                new int[] {0, 1, 2, 3}));
        for (int c = 0; c <= 10; c++) {
            int b1 = 3 * c + 1;
            registerCorner(map, b1, b1 + 1, b1 + 3, b1 + 4);
            int b2 = 3 * c + 2;
            registerCorner(map, b2, b2 + 1, b2 + 3, b2 + 4);
        }

        // 5. Six Line (11): L_<s>_<s+5>
        for (int c = 0; c <= 10; c++) {
            int s = 3 * c + 1;
            int e = s + 5;
            register(map, new RouletteBetSpot(
                    "L_" + s + "_" + e,
                    RouletteBetType.SIX_LINE,
                    "シックスライン " + s + "-" + e,
                    new int[] {s, s + 1, s + 2, s + 3, s + 4, e}));
        }

        // 6. Dozens (3)
        register(map, new RouletteBetSpot("DOZ_1", RouletteBetType.DOZEN, "1st 12 (1-12)", range(1, 12)));
        register(map, new RouletteBetSpot("DOZ_2", RouletteBetType.DOZEN, "2nd 12 (13-24)", range(13, 24)));
        register(map, new RouletteBetSpot("DOZ_3", RouletteBetType.DOZEN, "3rd 12 (25-36)", range(25, 36)));

        // 7. Columns (3)
        register(map, new RouletteBetSpot("COL_1", RouletteBetType.COLUMN, "コラム下段 2:1", steppedRange(1, 34, 3)));
        register(map, new RouletteBetSpot("COL_2", RouletteBetType.COLUMN, "コラム中段 2:1", steppedRange(2, 35, 3)));
        register(map, new RouletteBetSpot("COL_3", RouletteBetType.COLUMN, "コラム上段 2:1", steppedRange(3, 36, 3)));

        // 8. Even Money (6)
        register(map, new RouletteBetSpot("LOW", RouletteBetType.EVEN_MONEY, "1-18 (ロー)", range(1, 18)));
        register(map, new RouletteBetSpot("HIGH", RouletteBetType.EVEN_MONEY, "19-36 (ハイ)", range(19, 36)));
        register(map, new RouletteBetSpot("EVEN", RouletteBetType.EVEN_MONEY, "偶数 (EVEN)", steppedRange(2, 36, 2)));
        register(map, new RouletteBetSpot("ODD", RouletteBetType.EVEN_MONEY, "奇数 (ODD)", steppedRange(1, 35, 2)));
        register(map, new RouletteBetSpot("RED", RouletteBetType.EVEN_MONEY, "赤 (RED)", redNumbers()));
        register(map, new RouletteBetSpot("BLACK", RouletteBetType.EVEN_MONEY, "黒 (BLACK)", blackNumbers()));

        if (map.size() != TOTAL_SPOTS) {
            throw new IllegalStateException("Expected " + TOTAL_SPOTS + " spots but registered " + map.size());
        }

        BY_ID = Collections.unmodifiableMap(map);
        ALL_SPOTS = List.copyOf(map.values());
        ALIAS_MAP = buildAliasMap(BY_ID);
    }

    private final String id;
    private final RouletteBetType type;
    private final String labelJp;
    private final int[] coveredNumbers;
    private final long pocketMask;

    private RouletteBetSpot(String id, RouletteBetType type, String labelJp, int[] coveredNumbers) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = Objects.requireNonNull(type, "type");
        this.labelJp = Objects.requireNonNull(labelJp, "labelJp");
        int[] sorted = coveredNumbers.clone();
        Arrays.sort(sorted);
        if (sorted.length != type.coveredCount()) {
            throw new IllegalArgumentException(id + " expected " + type.coveredCount() + " numbers, got " + sorted.length);
        }
        long mask = 0L;
        for (int n : sorted) {
            if (!RouletteWheel.isValidPocket(n)) {
                throw new IllegalArgumentException("Invalid pocket in spot " + id + ": " + n);
            }
            long bit = 1L << n;
            if ((mask & bit) != 0L) {
                throw new IllegalArgumentException("Duplicate pocket in spot " + id + ": " + n);
            }
            mask |= bit;
        }
        this.coveredNumbers = sorted;
        this.pocketMask = mask;
    }

    public String id() {
        return id;
    }

    public RouletteBetType type() {
        return type;
    }

    public String labelJp() {
        return labelJp;
    }

    public int[] coveredNumbers() {
        return coveredNumbers.clone();
    }

    public long pocketMask() {
        return pocketMask;
    }

    public boolean covers(int pocket) {
        return pocket >= 0 && pocket <= 36 && ((pocketMask & (1L << pocket)) != 0L);
    }

    public long totalPayoutFor(long stakeUnits, int winningPocket) {
        if (stakeUnits < 0L) {
            throw new IllegalArgumentException("stakeUnits must be non-negative: " + stakeUnits);
        }
        return covers(winningPocket) ? Math.multiplyExact(stakeUnits, type.totalMultiplier()) : 0L;
    }

    public static Optional<RouletteBetSpot> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.trim().toUpperCase(Locale.ROOT)));
    }

    public static RouletteBetSpot requireById(String id) {
        return findById(id).orElseThrow(() -> new IllegalArgumentException("Unknown roulette bet spot: " + id));
    }

    /**
     * Parses canonical IDs (case-insensitive) and common user aliases such as "17", "14/17",
     * "half 14 17", "0/1/2/3", "1/2/4/5", "red", "赤", "1-18", "1st12", "col1".
     */
    public static Optional<RouletteBetSpot> parseUserAlias(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }

        String upper = trimmed.toUpperCase(Locale.ROOT);
        RouletteBetSpot direct = BY_ID.get(upper);
        if (direct != null) {
            return Optional.of(direct);
        }

        String normalizedKey = normalizeAliasKey(trimmed);
        RouletteBetSpot aliasHit = ALIAS_MAP.get(normalizedKey);
        if (aliasHit != null) {
            return Optional.of(aliasHit);
        }

        String lower = trimmed.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        Optional<RouletteBetSpot> prefixed = parsePrefixedAlias(lower);
        if (prefixed.isPresent()) {
            return prefixed;
        }

        return parseUnprefixedNumbers(lower);
    }

    private static Optional<RouletteBetSpot> parsePrefixedAlias(String lower) {
        if (lower.startsWith("straight ")) {
            return parseStraightToken(lower.substring("straight ".length()).trim());
        }
        if (lower.startsWith("s ")) {
            return parseStraightToken(lower.substring(2).trim());
        }
        if (lower.startsWith("half ") || lower.startsWith("split ")) {
            String rest = lower.substring(lower.indexOf(' ') + 1).trim();
            return lookupSplitFromTokens(splitNumericTokens(rest));
        }
        if (lower.startsWith("trio ") || lower.startsWith("street ")) {
            String rest = lower.substring(lower.indexOf(' ') + 1).trim();
            Matcher rangeMatcher = RANGE_PATTERN.matcher(rest);
            if (rangeMatcher.matches()) {
                int a = parsePocket(rangeMatcher.group(1));
                int b = parsePocket(rangeMatcher.group(2));
                if (a >= 1 && b == a + 2) {
                    return Optional.ofNullable(BY_ID.get("ST_" + a + "_" + (a + 1) + "_" + b));
                }
            }
            return lookupStreetFromTokens(splitNumericTokens(rest));
        }
        if (lower.startsWith("corner ")) {
            String rest = lower.substring("corner ".length()).trim();
            return lookupCornerFromTokens(splitNumericTokens(rest));
        }
        if (lower.startsWith("sixline ") || lower.startsWith("six_line ") || lower.startsWith("six-line ")
                || lower.startsWith("line ")) {
            String rest = lower.substring(lower.indexOf(' ') + 1).trim();
            Matcher rangeMatcher = RANGE_PATTERN.matcher(rest);
            if (rangeMatcher.matches()) {
                int a = parsePocket(rangeMatcher.group(1));
                int b = parsePocket(rangeMatcher.group(2));
                if (a >= 1 && b == a + 5) {
                    return Optional.ofNullable(BY_ID.get("L_" + a + "_" + b));
                }
            }
            return lookupSixLineFromTokens(splitNumericTokens(rest));
        }
        return Optional.empty();
    }

    private static Optional<RouletteBetSpot> parseUnprefixedNumbers(String lower) {
        if (lower.matches("^s\\d{1,2}$")) {
            return parseStraightToken(lower.substring(1));
        }
        if (lower.matches("^\\d{1,2}$")) {
            return parseStraightToken(lower);
        }

        Matcher rangeMatcher = RANGE_PATTERN.matcher(lower);
        if (rangeMatcher.matches()) {
            int a = parsePocket(rangeMatcher.group(1));
            int b = parsePocket(rangeMatcher.group(2));
            if (a < 0 || b < 0) {
                return Optional.empty();
            }
            if (a == 0 && b == 3) {
                return Optional.ofNullable(BY_ID.get("C_0_1_2_3"));
            }
            if (a >= 1 && b == a + 2) {
                return Optional.ofNullable(BY_ID.get("ST_" + a + "_" + (a + 1) + "_" + b));
            }
            if (a >= 1 && b == a + 5) {
                return Optional.ofNullable(BY_ID.get("L_" + a + "_" + b));
            }
            int min = Math.min(a, b);
            int max = Math.max(a, b);
            return Optional.ofNullable(BY_ID.get("H_" + min + "_" + max));
        }

        int[] nums = parseStrictNumericList(lower);
        if (nums == null) {
            return Optional.empty();
        }
        return switch (nums.length) {
            case 1 -> Optional.ofNullable(BY_ID.get("S_" + nums[0]));
            case 2 -> lookupSplitFromTokens(nums);
            case 3 -> lookupStreetFromTokens(nums);
            case 4 -> lookupCornerFromTokens(nums);
            case 6 -> lookupSixLineFromTokens(nums);
            default -> Optional.empty();
        };
    }

    private static Optional<RouletteBetSpot> parseStraightToken(String token) {
        int n = parsePocket(token);
        return n >= 0 ? Optional.ofNullable(BY_ID.get("S_" + n)) : Optional.empty();
    }

    private static Optional<RouletteBetSpot> lookupSplitFromTokens(int[] nums) {
        if (nums == null || nums.length != 2) {
            return Optional.empty();
        }
        int[] sorted = nums.clone();
        Arrays.sort(sorted);
        return Optional.ofNullable(BY_ID.get("H_" + sorted[0] + "_" + sorted[1]));
    }

    private static Optional<RouletteBetSpot> lookupStreetFromTokens(int[] nums) {
        if (nums == null || nums.length != 3) {
            return Optional.empty();
        }
        int[] sorted = nums.clone();
        Arrays.sort(sorted);
        return Optional.ofNullable(BY_ID.get("ST_" + sorted[0] + "_" + sorted[1] + "_" + sorted[2]));
    }

    private static Optional<RouletteBetSpot> lookupCornerFromTokens(int[] nums) {
        if (nums == null || nums.length != 4) {
            return Optional.empty();
        }
        int[] sorted = nums.clone();
        Arrays.sort(sorted);
        return Optional.ofNullable(BY_ID.get("C_" + sorted[0] + "_" + sorted[1] + "_" + sorted[2] + "_" + sorted[3]));
    }

    private static Optional<RouletteBetSpot> lookupSixLineFromTokens(int[] nums) {
        if (nums == null) {
            return Optional.empty();
        }
        int[] sorted = nums.clone();
        Arrays.sort(sorted);
        if (sorted.length == 2) {
            return Optional.ofNullable(BY_ID.get("L_" + sorted[0] + "_" + sorted[1]));
        }
        if (sorted.length == 6 && sorted[5] == sorted[0] + 5) {
            for (int i = 1; i < 6; i++) {
                if (sorted[i] != sorted[i - 1] + 1) {
                    return Optional.empty();
                }
            }
            return Optional.ofNullable(BY_ID.get("L_" + sorted[0] + "_" + sorted[5]));
        }
        return Optional.empty();
    }

    private static int[] splitNumericTokens(String rest) {
        String cleaned = rest.replace('-', ' ').trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return parseStrictNumericList(cleaned);
    }

    private static int[] parseStrictNumericList(String input) {
        String[] parts = NUMBER_SPLIT_PATTERN.split(input.trim());
        if (parts.length == 0) {
            return null;
        }
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            int n = parsePocket(parts[i]);
            if (n < 0) {
                return null;
            }
            out[i] = n;
        }
        return out;
    }

    private static int parsePocket(String token) {
        if (token == null || !token.matches("^\\d{1,2}$")) {
            return -1;
        }
        int n = Integer.parseInt(token);
        return RouletteWheel.isValidPocket(n) ? n : -1;
    }

    private static String normalizeAliasKey(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", "");
    }

    private static Map<String, RouletteBetSpot> buildAliasMap(Map<String, RouletteBetSpot> byId) {
        Map<String, RouletteBetSpot> aliases = new LinkedHashMap<>();
        addAlias(aliases, byId, "RED", "red", "r", "赤", "aka");
        addAlias(aliases, byId, "BLACK", "black", "b", "黒", "kuro");
        addAlias(aliases, byId, "EVEN", "even", "ev", "偶数", "ぐうすう");
        addAlias(aliases, byId, "ODD", "odd", "od", "奇数", "きすう");
        addAlias(aliases, byId, "LOW", "low", "lo", "1-18", "1..18", "1to18", "ロー", "manque");
        addAlias(aliases, byId, "HIGH", "high", "hi", "19-36", "19..36", "19to36", "ハイ", "passe");
        addAlias(aliases, byId, "DOZ_1", "doz1", "dozen1", "1st12", "1st", "1-12", "d1", "p12");
        addAlias(aliases, byId, "DOZ_2", "doz2", "dozen2", "2nd12", "2nd", "13-24", "d2", "m12");
        addAlias(aliases, byId, "DOZ_3", "doz3", "dozen3", "3rd12", "3rd", "25-36", "d3", "d12");
        addAlias(aliases, byId, "COL_1", "col1", "column1", "c1", "1stcol", "下段");
        addAlias(aliases, byId, "COL_2", "col2", "column2", "c2", "2ndcol", "中段");
        addAlias(aliases, byId, "COL_3", "col3", "column3", "c3", "3rdcol", "上段");
        addAlias(aliases, byId, "C_0_1_2_3", "first4", "firstfour", "0-3", "0/1/2/3", "basket", "ファーストフォー");
        return Collections.unmodifiableMap(aliases);
    }

    private static void addAlias(Map<String, RouletteBetSpot> aliases, Map<String, RouletteBetSpot> byId,
            String spotId, String... keys) {
        RouletteBetSpot spot = byId.get(spotId);
        for (String key : keys) {
            aliases.put(key.toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", ""), spot);
        }
    }

    private static void register(Map<String, RouletteBetSpot> map, RouletteBetSpot spot) {
        if (map.put(spot.id(), spot) != null) {
            throw new IllegalStateException("Duplicate spot ID: " + spot.id());
        }
    }

    private static void registerSplit(Map<String, RouletteBetSpot> map, int a, int b) {
        int min = Math.min(a, b);
        int max = Math.max(a, b);
        register(map, new RouletteBetSpot(
                "H_" + min + "_" + max,
                RouletteBetType.SPLIT,
                "スプリット " + min + "/" + max,
                new int[] {min, max}));
    }

    private static void registerCorner(Map<String, RouletteBetSpot> map, int a, int b, int c, int d) {
        register(map, new RouletteBetSpot(
                "C_" + a + "_" + b + "_" + c + "_" + d,
                RouletteBetType.CORNER,
                "コーナー " + a + "/" + b + "/" + c + "/" + d,
                new int[] {a, b, c, d}));
    }

    private static int[] range(int start, int endInclusive) {
        int[] out = new int[endInclusive - start + 1];
        for (int i = 0; i < out.length; i++) {
            out[i] = start + i;
        }
        return out;
    }

    private static int[] steppedRange(int start, int endInclusive, int step) {
        List<Integer> list = new ArrayList<>();
        for (int n = start; n <= endInclusive; n += step) {
            list.add(n);
        }
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int[] redNumbers() {
        List<Integer> list = new ArrayList<>(18);
        for (int n = 1; n <= 36; n++) {
            if (RouletteWheel.isRed(n)) {
                list.add(n);
            }
        }
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int[] blackNumbers() {
        List<Integer> list = new ArrayList<>(18);
        for (int n = 1; n <= 36; n++) {
            if (RouletteWheel.isBlack(n)) {
                list.add(n);
            }
        }
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    public String toString() {
        return "RouletteBetSpot[id=" + id + ", type=" + type + "]";
    }
}
